package xyz.metiq.ui.home

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import xyz.metiq.R
import xyz.metiq.audio.AudioEngine
import xyz.metiq.audio.BINAURAL_DEFAULT_BEAT_HZ
import xyz.metiq.audio.BINAURAL_DEFAULT_CARRIER_HZ
import xyz.metiq.audio.BINAURAL_ID
import xyz.metiq.audio.PlaybackService
import kotlin.math.abs

@Stable
internal class MixPlayback {
    val levels = mutableStateMapOf<String, Float>()

    var binder by mutableStateOf<PlaybackService.EngineBinder?>(null)
        private set
    var playing by mutableStateOf(false)
        private set
    private var controller: MediaController? = null

    internal var binauralDefaultVolume = DEFAULT_SOUND_LEVEL
    internal var onBinauralBand: (String?) -> Unit = {}
    internal var onBinauralVolume: (Float) -> Unit = {}
    internal var onBinauralTuning: (Float, Float) -> Unit = { _, _ -> }

    var carrierHz by mutableFloatStateOf(BINAURAL_CARRIER_HZ)
        private set
    var beatHz by mutableFloatStateOf(BINAURAL_DEFAULT_BEAT_HZ)
        private set
    var customCarrierHz by mutableFloatStateOf(BINAURAL_DEFAULT_CARRIER_HZ)
        private set
    var customBeatHz by mutableFloatStateOf(BINAURAL_DEFAULT_BEAT_HZ)
        private set

    fun toggle(id: String) {
        if (id in BINAURAL_BAND_IDS && id in levels && !isFullPreset(id)) {
            add(id, levels[id] ?: binauralDefaultVolume)
            return
        }
        if (id in levels) {
            remove(id)
        } else {
            val level = if (isBinauralKey(id)) {
                levels.entries.firstOrNull { isBinauralKey(it.key) }?.value ?: binauralDefaultVolume
            } else {
                DEFAULT_SOUND_LEVEL
            }
            add(id, level)
        }
    }

    internal fun seedTuning(carrier: Float, beat: Float) {
        carrierHz = clampCarrierHz(carrier)
        beatHz = clampBeatHz(beat)
        customCarrierHz = carrierHz
        customBeatHz = beatHz
    }

    fun setCarrier(hz: Float) {
        carrierHz = clampCarrierHz(hz)
        storeCustomFromLive()
        if (!binauralOn()) return
        binder?.engine?.setBinaural(carrierHz, beatHz)
        leavePresetIfCustomized()
    }

    fun setBeat(hz: Float) {
        beatHz = clampBeatHz(hz)
        storeCustomFromLive()
        if (!binauralOn()) return
        binder?.engine?.setBinaural(carrierHz, beatHz)
        leavePresetIfCustomized()
    }

    fun settleTuning() {
        val nearest = BINAURAL_BANDS.minBy { abs(it.beatHz - beatHz) }
        val carrierIsPreset = abs(carrierHz - BINAURAL_DEFAULT_CARRIER_HZ) < 0.5f
        if (carrierIsPreset && abs(nearest.beatHz - beatHz) <= BINAURAL_BEAT_SNAP_HZ) {
            beatHz = nearest.beatHz
            if (binauralOn()) {
                binder?.engine?.setBinaural(carrierHz, beatHz)
                moveBinauralKey(nearest.id)
            }
            onBinauralBand(nearest.id)
        } else if (binauralOn()) {
            moveBinauralKey(BINAURAL_CUSTOM_ID)
            onBinauralBand(null)
        }
        storeCustomFromLive()
        onBinauralTuning(carrierHz, beatHz)
    }

    /** Mix map with a custom tone written as `hz:carrier:beat` so a saved mix keeps its pitch. */
    fun layerSnapshot(): Map<String, Float> {
        if (BINAURAL_CUSTOM_ID !in levels) return levels.toMap()
        val out = LinkedHashMap<String, Float>(levels.size)
        levels.forEach { (id, level) ->
            if (id == BINAURAL_CUSTOM_ID) out[hzLayerId(carrierHz, beatHz)] = level
            else out[id] = level
        }
        return out
    }

    fun setLevel(id: String, level: Float) {
        val clamped = level.coerceIn(0f, 1f)
        if (id !in levels) {
            if (clamped > 0f) add(id, clamped)
            return
        }
        levels[id] = clamped
        binder?.engine?.setLayerVolume(engineId(id), clamped)
    }

    fun settleLevel(id: String) {
        val level = levels[id] ?: return
        when {
            level <= 0f -> remove(id)
            isBinauralKey(id) -> onBinauralVolume(level)
        }
    }

    fun applyMix(mix: Map<String, Float>) {
        val valid = normalizeMix(mix)
        if (valid.isEmpty() || binder == null) return
        binder?.engine?.setBinaural(carrierHz, beatHz)
        if (!mixMatches(levels, valid)) {
            levels.keys.filter { it !in valid }.forEach { remove(it, stopWhenEmpty = false) }
            valid.forEach { (id, level) -> if (id in levels) setLevel(id, level) else add(id, level) }
        }
        ensurePlaying()
        if (valid.keys.any { isBinauralKey(it) }) {
            onBinauralTuning(carrierHz, beatHz)
            onBinauralBand(valid.keys.firstOrNull { it in BINAURAL_BAND_IDS })
        }
    }

    /** Removes every sound and stops playback. */
    fun clear() {
        if (levels.isEmpty()) return
        levels.keys.toList().forEach { remove(it, stopWhenEmpty = false) }
        controller?.stop()
        playing = false
    }

    fun togglePlayPause() {
        val c = controller ?: return
        if (levels.isEmpty()) return
        if (c.playWhenReady) {
            c.pause()
            playing = false
        } else {
            ensurePlaying()
        }
    }

    private fun add(id: String, level: Float) {
        val engine = binder?.engine ?: return
        when (id) {
            in NOISE_IDS -> engine.startLayer(id, "audio/noise/$id.ogg", level, warmthEligible = true)
            in AMBIENT_IDS -> engine.startLayer(id, "audio/ambient/$id.ogg", level)
            in BINAURAL_BAND_IDS -> {
                applyBandPreset(id)
                engine.setBinaural(carrierHz, beatHz)
                retuneOrStart(engine, level)
                onBinauralBand(id)
                onBinauralTuning(carrierHz, beatHz)
            }

            BINAURAL_CUSTOM_ID -> {
                carrierHz = customCarrierHz
                beatHz = customBeatHz
                engine.setBinaural(carrierHz, beatHz)
                retuneOrStart(engine, level)
                onBinauralBand(null)
                onBinauralTuning(carrierHz, beatHz)
            }

            else -> return
        }
        levels[id] = level
        ensurePlaying()
    }

    private fun remove(id: String, stopWhenEmpty: Boolean = true) {
        levels.remove(id) ?: return
        binder?.engine?.stopLayer(engineId(id))
        if (stopWhenEmpty && levels.isEmpty()) {
            controller?.stop()
            playing = false
        }
    }

    private fun ensurePlaying() {
        val c = controller ?: return
        binder?.requestAudioFocusNow()
        if (!c.playWhenReady) c.play()
        playing = true
    }

    internal fun attach(bound: PlaybackService.EngineBinder) {
        binder = bound
        val engine = bound.engine
        val ids = engine.activeLayerIds()
        ids.filter { it in NOISE_IDS || it in AMBIENT_IDS }.forEach { id ->
            if (id !in levels) levels[id] = engine.layerVolume(id) ?: DEFAULT_SOUND_LEVEL
        }
        if (BINAURAL_ID in ids) {
            val (liveCarrier, liveBeat) = engine.binauralHz()
            carrierHz = liveCarrier
            beatHz = liveBeat
            if (binauralKey() == null) {
                val key = BINAURAL_BANDS.firstOrNull { abs(it.beatHz - beatHz) <= 0.05f }?.id
                    ?: BINAURAL_CUSTOM_ID
                levels[key] = engine.layerVolume(BINAURAL_ID) ?: binauralDefaultVolume
            }
        } else {
            engine.setBinaural(carrierHz, beatHz)
        }
    }

    internal fun detach() {
        binder = null
    }

    internal fun attachController(c: MediaController?) {
        controller = c
        playing = c != null && isPlaying(c)
    }

    internal fun onPlayerChanged(c: Player) {
        playing = isPlaying(c)
    }

    private fun isPlaying(c: Player): Boolean =
        c.playWhenReady && c.playbackState != Player.STATE_IDLE

    internal fun onPlaybackStateChanged(state: Int) {
        if (
            state == Player.STATE_IDLE &&
            controller?.playWhenReady != true &&
            binder?.engine?.activeLayerIds()?.isEmpty() == true
        ) {
            levels.clear()
        }
    }

    private fun engineId(id: String): String = if (isBinauralKey(id)) BINAURAL_ID else id

    private fun storeCustomFromLive() {
        customCarrierHz = carrierHz
        customBeatHz = beatHz
    }

    /** A highlighted band is the real preset only at the default carrier and that band's beat. */
    private fun isFullPreset(id: String): Boolean {
        val band = BINAURAL_BANDS.firstOrNull { it.id == id } ?: return false
        return abs(carrierHz - BINAURAL_DEFAULT_CARRIER_HZ) < 0.5f &&
            abs(beatHz - band.beatHz) <= BINAURAL_BEAT_SNAP_HZ
    }

    private fun applyBandPreset(id: String) {
        val band = BINAURAL_BANDS.first { it.id == id }
        carrierHz = BINAURAL_DEFAULT_CARRIER_HZ
        beatHz = band.beatHz
    }

    private fun leavePresetIfCustomized() {
        val bandId = binauralKey()
        if (bandId in BINAURAL_BAND_IDS && bandId != null && isFullPreset(bandId)) return
        if (!binauralOn()) return
        moveBinauralKey(BINAURAL_CUSTOM_ID)
        onBinauralBand(null)
    }

    private fun binauralOn(): Boolean = binauralKey() != null

    private fun binauralKey(): String? = levels.keys.firstOrNull { isBinauralKey(it) }

    private fun moveBinauralKey(target: String) {
        val current = binauralKey() ?: return
        if (current == target) return
        val level = levels.remove(current) ?: return
        levels[target] = level
    }

    private fun retuneOrStart(engine: AudioEngine, level: Float) {
        if (binauralKey() != null) {
            levels.keys.filter { isBinauralKey(it) }.forEach { levels.remove(it) }
            engine.setLayerVolume(BINAURAL_ID, level)
        } else {
            engine.startBinaural(level)
        }
    }

    private fun normalizeMix(mix: Map<String, Float>): Map<String, Float> {
        val out = LinkedHashMap<String, Float>()
        var binaural: Pair<String, Float>? = null
        for ((id, level) in mix) {
            if (level <= 0f) continue
            val hz = parseHzLayer(id)
            when {
                hz != null -> {
                    carrierHz = hz.first
                    beatHz = hz.second
                    customCarrierHz = carrierHz
                    customBeatHz = beatHz
                    binaural = BINAURAL_CUSTOM_ID to level.coerceIn(0f, 1f)
                }
                id in BINAURAL_BAND_IDS -> {
                    applyBandPreset(id)
                    binaural = id to level.coerceIn(0f, 1f)
                }
                id in NOISE_IDS || id in AMBIENT_IDS -> out[id] = level.coerceIn(0f, 1f)
            }
        }
        binaural?.let { (id, level) -> out[id] = level }
        return out
    }
}

@Composable
internal fun rememberMixPlayback(
    binauralVolume: Float,
    savedCarrierHz: Float,
    savedBeatHz: Float,
    onBinauralBand: (String?) -> Unit,
    onBinauralVolume: (Float) -> Unit,
    onBinauralTuning: (Float, Float) -> Unit,
): MixPlayback {
    val context = LocalContext.current
    val playback = remember {
        MixPlayback().also { it.seedTuning(savedCarrierHz, savedBeatHz) }
    }
    SideEffect {
        playback.binauralDefaultVolume = binauralVolume
        playback.onBinauralBand = onBinauralBand
        playback.onBinauralVolume = onBinauralVolume
        playback.onBinauralTuning = onBinauralTuning
    }

    DisposableEffect(Unit) {
        var controllerFuture: ListenableFuture<MediaController>? = null
        var connectedController: MediaController? = null
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)) {
                    playback.onPlaybackStateChanged(player.playbackState)
                }
                playback.onPlayerChanged(player)
            }
        }

        fun releaseController() {
            controllerFuture?.let { f ->
                if (connectedController == null) MediaController.releaseFuture(f)
            }
            controllerFuture = null
            connectedController?.removeListener(listener)
            connectedController?.release()
            connectedController = null
            playback.attachController(null)
        }

        fun connectController() {
            releaseController()
            val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
            val future = MediaController.Builder(context, token).buildAsync()
            controllerFuture = future
            future.addListener({
                if (controllerFuture !== future) return@addListener // superseded by a reconnect
                val c = future.get()
                connectedController = c
                playback.attachController(c)
                c.addListener(listener)
            }, ContextCompat.getMainExecutor(context))
        }

        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, b: IBinder?) {
                playback.attach(b as PlaybackService.EngineBinder)
                connectController()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                playback.detach()
            }
        }
        val bindIntent = Intent(context, PlaybackService::class.java)
            .setAction(PlaybackService.ENGINE_BIND_ACTION)
        context.bindService(bindIntent, conn, Context.BIND_AUTO_CREATE)

        onDispose {
            releaseController()
            context.unbindService(conn)
        }
    }
    return playback
}

@Composable
internal fun mixLabel(levels: Map<String, Float>, mixTitle: String?, beatHz: Float): String? {
    if (levels.isEmpty()) return null
    if (mixTitle != null) return mixTitle
    if (levels.size == 1) {
        val id = levels.keys.first()
        NOISE_COLORS.firstOrNull { it.id == id }?.let { return stringResource(it.noiseTitleRes) }
        AMBIENT_SOUNDS.firstOrNull { it.id == id }?.let { return stringResource(it.labelRes) }
        BINAURAL_BANDS.firstOrNull { it.id == id }?.let {
            return stringResource(R.string.binaural_noti_label, stringResource(it.labelRes))
        }
        if (id == BINAURAL_CUSTOM_ID) return stringResource(R.string.binaural_custom_label, beatHz)
    }
    return stringResource(R.string.mix_now_playing)
}

@Composable
internal fun mixSoundNames(levels: Map<String, Float>, beatHz: Float): List<String> = buildList {
    NOISE_COLORS.filter { it.id in levels }.forEach { add(stringResource(it.noiseTitleRes)) }
    AMBIENT_SOUNDS.filter { it.id in levels }.forEach { add(stringResource(it.labelRes)) }
    BINAURAL_BANDS.filter { it.id in levels }.forEach { add(stringResource(R.string.binaural_noti_label, stringResource(it.labelRes))) }
    if (BINAURAL_CUSTOM_ID in levels) add(stringResource(R.string.binaural_custom_label, beatHz))
}
