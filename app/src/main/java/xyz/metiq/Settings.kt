package xyz.metiq

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import xyz.metiq.audio.BINAURAL_BEAT_MAX_HZ
import xyz.metiq.audio.BINAURAL_BEAT_MIN_HZ
import xyz.metiq.audio.BINAURAL_CARRIER_MAX_HZ
import xyz.metiq.audio.BINAURAL_CARRIER_MIN_HZ
import xyz.metiq.audio.BINAURAL_DEFAULT_BEAT_HZ
import xyz.metiq.audio.BINAURAL_DEFAULT_CARRIER_HZ
import java.io.IOException

data class CustomMix(
    val name: String,
    val layers: Map<String, Float>,
)

enum class ThemePreference { SYSTEM, LIGHT, DARK }

enum class StartupScreen { HOME, NOISE, AMBIENT, BINAURAL }

data class Settings(
    val particlesEnabled: Boolean,
    val dynamicColorsEnabled: Boolean,
    val timerPresetsSeconds: List<Long>,
    val languageTag: String?,
    val customMixes: List<CustomMix>,
    val warmth: Float,
    val fadeSeconds: Float,
    val timerFadeSeconds: Float,
    val requestAudioFocus: Boolean,
    val themePreference: ThemePreference,
    val binauralVolume: Float,
    val binauralBand: String?,
    val binauralCarrierHz: Float,
    val binauralBeatHz: Float,
    val startupScreen: StartupScreen,
)

val DEFAULT_SETTINGS = Settings(
    particlesEnabled = true,
    dynamicColorsEnabled = false,
    timerPresetsSeconds = listOf(
        15L * 60, 30L * 60, 45L * 60, 60L * 60
    ),
    languageTag = null,
    customMixes = emptyList(),
    warmth = 0f,
    fadeSeconds = 0.5f,
    timerFadeSeconds = 2f,
    requestAudioFocus = false,
    themePreference = ThemePreference.SYSTEM,
    binauralVolume = 0.5f,
    binauralBand = null,
    binauralCarrierHz = BINAURAL_DEFAULT_CARRIER_HZ,
    binauralBeatHz = BINAURAL_DEFAULT_BEAT_HZ,
    startupScreen = StartupScreen.HOME,
)

const val MAX_TIMER_PRESETS = 4
const val MAX_CUSTOM_MIXES = 6
const val MAX_CUSTOM_MIX_NAME_LENGTH = 24
const val MAX_FADE_SECONDS = 30f

fun clampFadeSeconds(value: Float): Float {
    val rounded = Math.round(value.coerceIn(0f, MAX_FADE_SECONDS) * 10f) / 10f
    return rounded.coerceIn(0f, MAX_FADE_SECONDS)
}

// One mix per line as "name|id:volume,id:volume". The name is sanitized of the
// separator characters on save, so a plain split round-trips safely.
private fun encodeCustomMixes(mixes: List<CustomMix>): String =
    mixes.take(MAX_CUSTOM_MIXES).joinToString("\n") { mix ->
        val name = mix.name.replace('\n', ' ').replace('|', ' ')
            .trim().take(MAX_CUSTOM_MIX_NAME_LENGTH)
        val layers = mix.layers.entries.joinToString(",") { (id, vol) ->
            "$id:${vol.coerceIn(0f, 1f)}"
        }
        "$name|$layers"
    }

// Maps sound ids that once shipped but were later removed to their closest
// current replacement, so old saved mixes keep playing something sensible.
private val LEGACY_LAYER_IDS = mapOf("thunderstorm" to "rain")

// Beats the five bands used before the carrier and beat sliders existed.
private val LEGACY_BINAURAL_BEATS = mapOf(
    "delta" to 2f,
    "theta" to 6f,
    "alpha" to 10f,
    "beta" to 18f,
    "gamma" to 40f,
)

private fun decodeCustomMixes(encoded: String): List<CustomMix> =
    encoded.lineSequence().mapNotNull { line ->
        val sep = line.indexOf('|')
        if (sep <= 0) return@mapNotNull null
        val name = line.substring(0, sep).trim()
        val layers = line.substring(sep + 1).split(',').mapNotNull { entry ->
            // Volume is the field after the last colon. A custom binaural is stored as
            // hz:carrier:beat, so the id itself contains colons.
            val colon = entry.lastIndexOf(':')
            if (colon <= 0) return@mapNotNull null
            val id = entry.substring(0, colon).takeIf { it.isNotBlank() }
                ?.let { LEGACY_LAYER_IDS[it] ?: it }
            val vol = entry.substring(colon + 1).toFloatOrNull()
            if (id != null && vol != null && vol > 0f) id to vol.coerceIn(0f, 1f) else null
        }.toMap()
        if (name.isNotEmpty() && layers.isNotEmpty()) CustomMix(name, layers) else null
    }.take(MAX_CUSTOM_MIXES).toList()

val SUPPORTED_LANGUAGE_TAGS: List<String> = listOf("en", "it", "es", "fr", "pt", "pl", "zh", "ar")

private val Context.dataStore by preferencesDataStore(name = "metiq_settings")

private object Keys {
    val PARTICLES_ENABLED = booleanPreferencesKey("particles_enabled")
    val DYNAMIC_COLORS_ENABLED = booleanPreferencesKey("dynamic_colors_enabled")
    val WARMTH = floatPreferencesKey("warmth")
    val FADE_SECONDS = floatPreferencesKey("fade_seconds")
    val TIMER_FADE_SECONDS = floatPreferencesKey("timer_fade_seconds")
    val REQUEST_AUDIO_FOCUS = booleanPreferencesKey("request_audio_focus")
    val THEME_PREFERENCE = stringPreferencesKey("theme_preference")
    val STARTUP_SCREEN = stringPreferencesKey("startup_screen")
    val BINAURAL_VOLUME = floatPreferencesKey("binaural_volume")
    val BINAURAL_BAND = stringPreferencesKey("binaural_band")
    val BINAURAL_CARRIER = floatPreferencesKey("binaural_carrier_hz")
    val BINAURAL_BEAT = floatPreferencesKey("binaural_beat_hz")
    val TIMER_PRESETS = stringPreferencesKey("timer_presets")
    val CUSTOM_MIXES = stringPreferencesKey("custom_mixes")
    val LANGUAGE_TAG = stringPreferencesKey("language_tag")
}

class SettingsRepository(context: Context) {
    private val store = context.applicationContext.dataStore

    val flow: Flow<Settings> = store.data.catch { e ->
        if (e is IOException) emit(emptyPreferences()) else throw e
    }.map { prefs -> prefs.toSettings() }

    suspend fun setParticlesEnabled(enabled: Boolean) {
        store.edit { it[Keys.PARTICLES_ENABLED] = enabled }
    }

    suspend fun setDynamicColorsEnabled(enabled: Boolean) {
        store.edit { it[Keys.DYNAMIC_COLORS_ENABLED] = enabled }
    }

    suspend fun setWarmth(warmth: Float) {
        store.edit { it[Keys.WARMTH] = warmth.coerceIn(0f, 1f) }
    }

    suspend fun setFadeSeconds(seconds: Float) {
        store.edit { it[Keys.FADE_SECONDS] = clampFadeSeconds(seconds) }
    }

    suspend fun setTimerFadeSeconds(seconds: Float) {
        store.edit { it[Keys.TIMER_FADE_SECONDS] = clampFadeSeconds(seconds) }
    }

    suspend fun setRequestAudioFocus(enabled: Boolean) {
        store.edit { it[Keys.REQUEST_AUDIO_FOCUS] = enabled }
    }

    suspend fun setThemePreference(preference: ThemePreference) {
        store.edit { it[Keys.THEME_PREFERENCE] = preference.name }
    }

    suspend fun setStartupScreen(screen: StartupScreen) {
        store.edit { it[Keys.STARTUP_SCREEN] = screen.name }
    }

    suspend fun setBinauralVolume(volume: Float) {
        store.edit { it[Keys.BINAURAL_VOLUME] = volume.coerceIn(0f, 1f) }
    }

    suspend fun setBinauralBand(band: String?) {
        store.edit {
            if (band == null) it.remove(Keys.BINAURAL_BAND)
            else it[Keys.BINAURAL_BAND] = band
        }
    }

    suspend fun setBinauralTuning(carrierHz: Float, beatHz: Float) {
        store.edit {
            it[Keys.BINAURAL_CARRIER] = carrierHz.coerceIn(BINAURAL_CARRIER_MIN_HZ, BINAURAL_CARRIER_MAX_HZ)
            it[Keys.BINAURAL_BEAT] = beatHz.coerceIn(BINAURAL_BEAT_MIN_HZ, BINAURAL_BEAT_MAX_HZ)
        }
    }

    suspend fun setTimerPresetsSeconds(presets: List<Long>) {
        val capped = presets.take(MAX_TIMER_PRESETS).filter { it > 0L }
        store.edit { it[Keys.TIMER_PRESETS] = capped.joinToString(",") }
    }

    suspend fun setCustomMixes(mixes: List<CustomMix>) {
        store.edit { it[Keys.CUSTOM_MIXES] = encodeCustomMixes(mixes) }
    }

    suspend fun setLanguageTag(tag: String?) {
        store.edit {
            if (tag == null) it.remove(Keys.LANGUAGE_TAG)
            else it[Keys.LANGUAGE_TAG] = tag
        }
        applyLanguageTag(tag)
    }

    private fun Preferences.toSettings(): Settings {
        val particles = this[Keys.PARTICLES_ENABLED] ?: DEFAULT_SETTINGS.particlesEnabled
        val dynamicColors = this[Keys.DYNAMIC_COLORS_ENABLED]
            ?: DEFAULT_SETTINGS.dynamicColorsEnabled
        val warmth = (this[Keys.WARMTH] ?: DEFAULT_SETTINGS.warmth).coerceIn(0f, 1f)
        val presets = this[Keys.TIMER_PRESETS]?.split(',')?.mapNotNull { it.toLongOrNull() }
            ?.filter { it > 0L }?.take(MAX_TIMER_PRESETS)?.ifEmpty { null }
            ?: DEFAULT_SETTINGS.timerPresetsSeconds
        val languageTag = this[Keys.LANGUAGE_TAG]?.takeIf { it in SUPPORTED_LANGUAGE_TAGS }
        val customMixes = this[Keys.CUSTOM_MIXES]?.let(::decodeCustomMixes).orEmpty()
        val fadeSeconds = this[Keys.FADE_SECONDS]?.let(::clampFadeSeconds)
            ?: DEFAULT_SETTINGS.fadeSeconds
        val timerFadeSeconds = this[Keys.TIMER_FADE_SECONDS]?.let(::clampFadeSeconds)
            ?: DEFAULT_SETTINGS.timerFadeSeconds
        val requestAudioFocus = this[Keys.REQUEST_AUDIO_FOCUS]
            ?: DEFAULT_SETTINGS.requestAudioFocus
        val themePreference = this[Keys.THEME_PREFERENCE]
            ?.let { runCatching { ThemePreference.valueOf(it) }.getOrNull() }
            ?: DEFAULT_SETTINGS.themePreference
        val binauralVolume = (this[Keys.BINAURAL_VOLUME] ?: DEFAULT_SETTINGS.binauralVolume)
            .coerceIn(0f, 1f)
        val binauralBand = this[Keys.BINAURAL_BAND]
        val binauralCarrierHz = (this[Keys.BINAURAL_CARRIER] ?: DEFAULT_SETTINGS.binauralCarrierHz)
            .coerceIn(BINAURAL_CARRIER_MIN_HZ, BINAURAL_CARRIER_MAX_HZ)
        val binauralBeatHz = (
            this[Keys.BINAURAL_BEAT]
                ?: LEGACY_BINAURAL_BEATS[binauralBand]
                ?: DEFAULT_SETTINGS.binauralBeatHz
            ).coerceIn(BINAURAL_BEAT_MIN_HZ, BINAURAL_BEAT_MAX_HZ)
        val startupScreen = this[Keys.STARTUP_SCREEN]
            ?.let { runCatching { StartupScreen.valueOf(it) }.getOrNull() }
            ?: DEFAULT_SETTINGS.startupScreen
        return Settings(
            particlesEnabled = particles,
            dynamicColorsEnabled = dynamicColors,
            timerPresetsSeconds = presets,
            languageTag = languageTag,
            customMixes = customMixes,
            warmth = warmth,
            fadeSeconds = fadeSeconds,
            timerFadeSeconds = timerFadeSeconds,
            requestAudioFocus = requestAudioFocus,
            themePreference = themePreference,
            binauralVolume = binauralVolume,
            binauralBand = binauralBand,
            binauralCarrierHz = binauralCarrierHz,
            binauralBeatHz = binauralBeatHz,
            startupScreen = startupScreen,
        )
    }
}

fun applyLanguageTag(tag: String?) {
    val locales = if (tag.isNullOrBlank()) {
        LocaleListCompat.getEmptyLocaleList()
    } else {
        LocaleListCompat.forLanguageTags(tag)
    }
    AppCompatDelegate.setApplicationLocales(locales)
}
