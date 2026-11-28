package xyz.metiq.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

private const val TAG = "AudioEngine"
private const val FADE_STEP_MS = 10L
private const val MAX_FADE_MILLIS = 30_000L
private const val BUFFER_BLOCKS = 4
private const val WARMTH_GLIDE = 0.2f
private const val SYNTH_SAMPLE_RATE = 48000
private const val SYNTH_BLOCK_FRAMES = 1024
private const val SYNTH_GLIDE = 0.08
private const val SYNTH_AMPLITUDE = 0.5
private const val SYNTH_GAIN_SMOOTH_SEC = 0.015

const val BINAURAL_ID = "binaural"
const val BINAURAL_CARRIER_MIN_HZ = 100f
const val BINAURAL_CARRIER_MAX_HZ = 500f
const val BINAURAL_BEAT_MIN_HZ = 1f
const val BINAURAL_BEAT_MAX_HZ = 40f
const val BINAURAL_DEFAULT_CARRIER_HZ = 216f
const val BINAURAL_DEFAULT_BEAT_HZ = 10f

@OptIn(ExperimentalCoroutinesApi::class)
class AudioEngine(private val context: Context) {
    private class Layer(
        var volume: Float,
        val warmthEligible: Boolean,
        val pcm: Pcm?,
    ) {
        @Volatile
        var fadeFactor: Float = 1f
        var fadeJob: Job? = null
        var pos: Int = 0
        var curGain: Double = 0.0
        var fc: Float = 18000f
        var bypassed: Boolean = false
        var b0 = 0.0
        var b1 = 0.0
        var b2 = 0.0
        var a1 = 0.0
        var a2 = 0.0
        val x1 = DoubleArray(2)
        val x2 = DoubleArray(2)
        val y1 = DoubleArray(2)
        val y2 = DoubleArray(2)
        var phaseL = 0.0
        var phaseR = 0.0
        var curCarrier = 0.0
        var curBeat = 0.0

        val isSynth: Boolean get() = pcm == null
    }

    private val layers = ConcurrentHashMap<String, Layer>()
    private val dying = ConcurrentLinkedQueue<Layer>()
    private val startJobs = ConcurrentHashMap<String, Job>()
    private val mixerPcm = ConcurrentHashMap<String, Pcm>()
    private val feederScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fadeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val mixLock = Any()
    private var mixJob: Job? = null

    @Volatile
    private var mixTrack: AudioTrack? = null

    @Volatile
    private var masterVolume: Float = 1f

    @Volatile
    private var outputDuck: Float = 1f

    @Volatile
    private var playbackPaused: Boolean = false

    private var fadeJob: Job? = null

    @Volatile
    private var warmth: Float = 0f

    @Volatile
    private var carrierHz: Float = BINAURAL_DEFAULT_CARRIER_HZ

    @Volatile
    private var beatHz: Float = BINAURAL_DEFAULT_BEAT_HZ

    @Volatile
    private var pendingBinauralVolume: Float? = null

    @Volatile
    private var fadeMillis: Long = 0L

    @Volatile
    private var timerFadeMillis: Long = 0L

    private fun fadeSteps(ms: Long = fadeMillis): Int = (ms / FADE_STEP_MS).toInt()

    private fun fadeInGain(progress: Float): Float = sqrt(progress.coerceIn(0f, 1f))

    private fun fadeOutGain(progress: Float): Float =
        if (progress >= 1f) 0f else 10f.pow(-3f * progress.coerceAtLeast(0f))

    private fun Layer.audibleGain(): Float =
        (volume * masterVolume * fadeFactor * outputDuck).coerceIn(0f, 1f)

    fun startLayer(
        id: String,
        assetPath: String,
        volume: Float = 1f,
        warmthEligible: Boolean = false,
    ) {
        if (layers.containsKey(id) || startJobs.containsKey(id)) return
        val job = feederScope.launch {
            val pcm = try {
                PcmStore.awaitPcm(context, id, assetPath)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                return@launch
            }
            if (!isActive) return@launch
            val mixed = mixerPcm.computeIfAbsent(id) { toMixerPcm(pcm) }
            val layer = Layer(volume, warmthEligible, mixed)
            layer.fadeFactor = 0f
            if (!isActive) return@launch
            layers[id] = layer
            if (!isActive) {
                layers.remove(id, layer)
                return@launch
            }
            ensureMixer()
            rampIn(layer)
        }
        job.invokeOnCompletion { startJobs.remove(id, job) }
        startJobs[id] = job
    }

    fun setWarmth(value: Float) {
        warmth = value.coerceIn(0f, 1f)
    }

    fun setFadeMillis(ms: Long) {
        fadeMillis = ms.coerceIn(0L, MAX_FADE_MILLIS)
    }

    fun setTimerFadeMillis(ms: Long) {
        timerFadeMillis = ms.coerceIn(0L, MAX_FADE_MILLIS)
    }

    fun binauralHz(): Pair<Float, Float> = carrierHz to beatHz

    fun setBinaural(carrierHz: Float, beatHz: Float) {
        this.carrierHz = carrierHz.coerceIn(BINAURAL_CARRIER_MIN_HZ, BINAURAL_CARRIER_MAX_HZ)
        this.beatHz = beatHz.coerceIn(BINAURAL_BEAT_MIN_HZ, BINAURAL_BEAT_MAX_HZ)
    }

    fun startBinaural(volume: Float = 1f) {
        val id = BINAURAL_ID
        if (layers.containsKey(id) || startJobs.containsKey(id)) return
        val job = feederScope.launch {
            if (!isActive) return@launch
            val vol = pendingBinauralVolume ?: volume
            pendingBinauralVolume = null
            val layer = Layer(vol, warmthEligible = false, pcm = null)
            layer.curCarrier = carrierHz.toDouble()
            layer.curBeat = beatHz.toDouble()
            layer.fadeFactor = 0f
            pendingBinauralVolume?.let {
                layer.volume = it
                pendingBinauralVolume = null
            }
            if (!isActive) return@launch
            layers[id] = layer
            if (!isActive) {
                layers.remove(id, layer)
                return@launch
            }
            ensureMixer()
            rampIn(layer)
        }
        job.invokeOnCompletion { startJobs.remove(id, job) }
        startJobs[id] = job
    }

    fun stopLayer(id: String, fadeMs: Long = fadeMillis) {
        startJobs.remove(id)?.cancel()
        val l = layers.remove(id) ?: return
        l.fadeJob?.cancel()
        val steps = fadeSteps(fadeMs)
        if (steps <= 0) {
            l.fadeFactor = 0f
            return
        }
        dying.add(l)
        l.fadeJob = fadeScope.launch {
            val from = l.fadeFactor
            for (i in 1..steps) {
                l.fadeFactor = from * fadeOutGain(i.toFloat() / steps)
                delay(FADE_STEP_MS)
            }
            l.fadeFactor = 0f
            dying.remove(l)
        }
    }

    fun setLayerVolume(id: String, volume: Float) {
        if (id == BINAURAL_ID && !layers.containsKey(id)) {
            pendingBinauralVolume = volume
            return
        }
        val l = layers[id] ?: return
        l.volume = volume
    }

    fun setMasterVolume(volume: Float) {
        masterVolume = volume.coerceIn(0f, 1f)
    }

    fun pauseAll(fade: Boolean = true) {
        fadeJob?.cancel()
        playbackPaused = true
        if (!fade) {
            outputDuck = 0f
            runCatching { mixTrack?.pause() }
            return
        }
        fadeJob = fadeScope.launch {
            val steps = fadeSteps()
            for (i in 1..steps) {
                outputDuck = fadeOutGain(i.toFloat() / steps)
                delay(FADE_STEP_MS)
            }
            outputDuck = 0f
            runCatching { mixTrack?.pause() }
        }
    }

    fun resumeAll() {
        fadeJob?.cancel()
        playbackPaused = false
        fadeJob = fadeScope.launch {
            val steps = fadeSteps()
            if (steps <= 0) {
                outputDuck = 1f
                runCatching { mixTrack?.play() }
                return@launch
            }
            outputDuck = 0f
            runCatching { mixTrack?.play() }
            for (i in 1..steps) {
                outputDuck = fadeInGain(i.toFloat() / steps)
                delay(FADE_STEP_MS)
            }
            outputDuck = 1f
        }
    }

    fun release() {
        fadeJob?.cancel()
        startJobs.values.forEach { it.cancel() }
        startJobs.clear()
        layers.values.forEach { it.fadeJob?.cancel() }
        dying.forEach { it.fadeJob?.cancel() }
        layers.clear()
        dying.clear()
        mixJob?.cancel()
    }

    fun activeLayerIds(): Set<String> = layers.keys.toSet()

    fun layerVolume(id: String): Float? = layers[id]?.volume

    fun stopAllTimerFade() {
        layers.keys.toList().forEach { stopLayer(it, timerFadeMillis) }
    }

    private fun rampIn(l: Layer): Job {
        l.fadeJob?.cancel()
        val job = fadeScope.launch {
            val from = l.fadeFactor
            val steps = fadeSteps()
            for (i in 1..steps) {
                l.fadeFactor = from + (1f - from) * fadeInGain(i.toFloat() / steps)
                delay(FADE_STEP_MS)
            }
            l.fadeFactor = 1f
        }
        l.fadeJob = job
        return job
    }

    private fun ensureMixer() {
        synchronized(mixLock) {
            if (mixJob?.isActive == true) return
            mixJob = feederScope.launch {
                runMixer(coroutineContext[Job]!!)
            }
        }
    }

    private suspend fun runMixer(job: Job) {
        val track = try {
            buildMixerTrack()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "Could not create mix AudioTrack", e)
            synchronized(mixLock) { if (mixJob === job) mixJob = null }
            return
        }
        mixTrack = track
        val block = SYNTH_BLOCK_FRAMES
        val buf = ShortArray(block * 2)
        val acc = FloatArray(block * 2)
        val gainGlide = 1.0 - exp(-1.0 / (SYNTH_SAMPLE_RATE * SYNTH_GAIN_SMOOTH_SEC))
        var started = false
        val previousPriority = Process.getThreadPriority(Process.myTid())
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        try {
            while (job.isActive) {
                val snapshot = ArrayList<Layer>(layers.size + dying.size)
                snapshot.addAll(layers.values)
                snapshot.addAll(dying)
                if (snapshot.isEmpty()) {
                    var leave = false
                    synchronized(mixLock) {
                        if (layers.isEmpty() && dying.isEmpty()) {
                            if (mixJob === job) mixJob = null
                            leave = true
                        }
                    }
                    if (leave) break
                    continue
                }
                java.util.Arrays.fill(acc, 0f)
                for (layer in snapshot) {
                    if (layer.isSynth) renderSynth(layer, acc, block, gainGlide)
                    else renderPcm(layer, acc, block, gainGlide)
                }
                for (i in acc.indices) {
                    buf[i] = acc[i].coerceIn(-32768f, 32767f).toInt().toShort()
                }
                var off = 0
                while (off < buf.size && job.isActive) {
                    val n = track.write(buf, off, buf.size - off, AudioTrack.WRITE_BLOCKING)
                    if (n < 0) return
                    off += n
                    if (!started && off > 0) {
                        started = true
                        if (!playbackPaused) track.play()
                    }
                }
            }
        } finally {
            Process.setThreadPriority(previousPriority)
            if (mixTrack === track) mixTrack = null
            runCatching { track.stop() }
            runCatching { track.release() }
            synchronized(mixLock) { if (mixJob === job) mixJob = null }
        }
    }

    private fun renderPcm(l: Layer, acc: FloatArray, block: Int, gainGlide: Double) {
        val src = l.pcm?.data ?: return
        val frames = src.size / 2
        if (frames == 0) return
        if (l.warmthEligible) prepareWarmth(l)
        val target = l.audibleGain().toDouble()
        val filter = l.warmthEligible && !l.bypassed
        for (f in 0 until block) {
            val base = l.pos * 2
            var left = src[base].toDouble()
            var right = src[base + 1].toDouble()
            if (filter) {
                left = biquad(l, 0, left)
                right = biquad(l, 1, right)
            }
            l.pos++
            if (l.pos >= frames) l.pos = 0
            l.curGain += (target - l.curGain) * gainGlide
            val g = l.curGain.toFloat()
            acc[f * 2] += (left * g).toFloat()
            acc[f * 2 + 1] += (right * g).toFloat()
        }
    }

    private fun renderSynth(l: Layer, acc: FloatArray, block: Int, gainGlide: Double) {
        val sr = SYNTH_SAMPLE_RATE
        val amp = SYNTH_AMPLITUDE * Short.MAX_VALUE
        val twoPi = 2.0 * PI
        l.curCarrier += (carrierHz - l.curCarrier) * SYNTH_GLIDE
        l.curBeat += (beatHz - l.curBeat) * SYNTH_GLIDE
        val incL = twoPi * l.curCarrier / sr
        val incR = twoPi * (l.curCarrier + l.curBeat) / sr
        val target = l.audibleGain().toDouble()
        for (f in 0 until block) {
            l.curGain += (target - l.curGain) * gainGlide
            val scale = amp * l.curGain
            acc[f * 2] += (sin(l.phaseL) * scale).toFloat()
            acc[f * 2 + 1] += (sin(l.phaseR) * scale).toFloat()
            l.phaseL += incL
            if (l.phaseL >= twoPi) l.phaseL -= twoPi
            l.phaseR += incR
            if (l.phaseR >= twoPi) l.phaseR -= twoPi
        }
    }

    private fun prepareWarmth(l: Layer) {
        val src = l.pcm?.data ?: return
        if (src.size < 2) return
        val fcMax = SYNTH_SAMPLE_RATE * 0.45f
        val target = warmthCutoffHz(warmth).coerceIn(2200f, fcMax)
        l.fc += (target - l.fc) * WARMTH_GLIDE
        if (warmth == 0f && target - l.fc < 1f) {
            l.bypassed = true
            return
        }
        if (l.bypassed) {
            val base = l.pos * 2
            for (c in 0 until 2) {
                val x0 = src[base + c].toDouble()
                l.x1[c] = x0
                l.x2[c] = x0
                l.y1[c] = x0
                l.y2[c] = x0
            }
            l.bypassed = false
        }
        val w0 = 2.0 * PI * l.fc / SYNTH_SAMPLE_RATE
        val cw = cos(w0)
        val alpha = sin(w0) / (2.0 * 0.70710678)
        val a0 = 1.0 + alpha
        l.b0 = ((1.0 - cw) / 2.0) / a0
        l.b1 = (1.0 - cw) / a0
        l.b2 = l.b0
        l.a1 = (-2.0 * cw) / a0
        l.a2 = (1.0 - alpha) / a0
    }

    private fun biquad(l: Layer, channel: Int, x0: Double): Double {
        val y0 = l.b0 * x0 + l.b1 * l.x1[channel] + l.b2 * l.x2[channel] -
            l.a1 * l.y1[channel] - l.a2 * l.y2[channel]
        val yq = y0.coerceIn(-32768.0, 32767.0)
        l.x2[channel] = l.x1[channel]
        l.x1[channel] = x0
        l.y2[channel] = l.y1[channel]
        l.y1[channel] = yq
        return yq
    }

    private fun warmthCutoffHz(w: Float): Float {
        val fMax = 18000.0
        val fMin = 2200.0
        return (fMax * (fMin / fMax).pow(w.coerceIn(0f, 1f).toDouble())).toFloat()
    }

    /**
     * The headset mixer on this device accepts one stereo stream. A mono track,
     * or a second stream, is opened on an exclusive output and replaces whatever
     * was already playing. Fold every layer into 48 kHz stereo and sum them here.
     */
    private fun toMixerPcm(pcm: Pcm): Pcm {
        if (pcm.sampleRate == SYNTH_SAMPLE_RATE && pcm.channelCount == 2) return pcm
        val ch = pcm.channelCount
        val srcFrames = if (ch == 0) 0 else pcm.data.size / ch
        if (srcFrames <= 0) {
            return Pcm(ShortArray(0), SYNTH_SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO, 2)
        }
        val dstFrames = maxOf(1, ((srcFrames.toLong() * SYNTH_SAMPLE_RATE) / pcm.sampleRate).toInt())
        val out = ShortArray(dstFrames * 2)
        val step = pcm.sampleRate.toDouble() / SYNTH_SAMPLE_RATE
        var pos = 0.0
        for (i in 0 until dstFrames) {
            val i0 = pos.toInt().coerceIn(0, srcFrames - 1)
            val i1 = (i0 + 1).coerceAtMost(srcFrames - 1)
            val frac = pos - i0
            val l0 = pcm.data[i0 * ch].toDouble()
            val l1 = pcm.data[i1 * ch].toDouble()
            val left = l0 + (l1 - l0) * frac
            val r0 = if (ch == 1) l0 else pcm.data[i0 * ch + 1].toDouble()
            val r1 = if (ch == 1) l1 else pcm.data[i1 * ch + 1].toDouble()
            val right = r0 + (r1 - r0) * frac
            out[i * 2] = left.coerceIn(-32768.0, 32767.0).toInt().toShort()
            out[i * 2 + 1] = right.coerceIn(-32768.0, 32767.0).toInt().toShort()
            pos += step
        }
        return Pcm(out, SYNTH_SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO, 2)
    }

    private fun buildMixerTrack(): AudioTrack {
        val minBuf = AudioTrack.getMinBufferSize(
            SYNTH_SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val desired = SYNTH_BLOCK_FRAMES * 2 * 2 * BUFFER_BLOCKS
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SYNTH_SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build()
        val track = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minBuf, desired))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track.setVolume(1f)
        return track
    }
}
