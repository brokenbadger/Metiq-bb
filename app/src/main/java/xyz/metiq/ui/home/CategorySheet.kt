package xyz.metiq.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import java.util.Locale
import xyz.metiq.R
import xyz.metiq.audio.BINAURAL_BEAT_MAX_HZ
import xyz.metiq.audio.BINAURAL_BEAT_MIN_HZ
import xyz.metiq.audio.BINAURAL_CARRIER_MAX_HZ
import xyz.metiq.audio.BINAURAL_CARRIER_MIN_HZ
import xyz.metiq.ui.theme.Inter
import xyz.metiq.ui.theme.LocalMetiqColors

internal const val DEFAULT_SOUND_LEVEL = 0.5f

@Composable
internal fun CategorySheet(
    category: SoundCategory,
    levels: Map<String, Float>,
    carrierHz: Float,
    beatHz: Float,
    customBeatHz: Float,
    onCarrier: (Float) -> Unit,
    onBeat: (Float) -> Unit,
    onTuningSettled: () -> Unit,
    onToggle: (String) -> Unit,
    onLevel: (String, Float) -> Unit,
    onLevelSettled: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val ids = category.soundIds()
    val rows: @Composable ColumnScope.() -> Unit = {
        val selectedBand = levels.keys.firstOrNull { it in BINAURAL_BAND_IDS }
        orderedSoundIds().filter { it in ids }.forEach { id ->
            SoundRow(
                id = id,
                level = levels[id],
                onToggle = onToggle,
                onLevel = onLevel,
                onLevelSettled = onLevelSettled,
                dimmed = category == SoundCategory.BINAURAL && selectedBand != null && selectedBand != id,
            )
        }
    }
    when (category) {
        SoundCategory.NOISE -> SoundSheet(
            title = stringResource(R.string.category_noise),
            subtitle = countSubtitle(ids, levels),
            onDismiss = onDismiss,
            content = rows,
        )
        SoundCategory.AMBIENT -> SoundSheet(
            title = stringResource(R.string.sheet_title_ambient),
            subtitle = countSubtitle(ids, levels),
            onDismiss = onDismiss,
            content = rows,
        )
        SoundCategory.BINAURAL -> SoundSheet(
            title = stringResource(R.string.category_binaural),
            subtitle = stringResource(R.string.sheet_binaural_single),
            onDismiss = onDismiss,
            notice = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SheetNotice(
                        icon = Icons.Outlined.Headphones,
                        text = stringResource(R.string.binaural_headphone_notice),
                    )
                    EarLine(carrierHz = carrierHz, beatHz = beatHz)
                }
            },
        ) {
            BinauralTuning(
                carrierHz = carrierHz,
                beatHz = beatHz,
                onCarrier = onCarrier,
                onBeat = onBeat,
                onSettled = onTuningSettled,
            )
            SoundRow(
                id = BINAURAL_CUSTOM_ID,
                level = levels[BINAURAL_CUSTOM_ID],
                onToggle = onToggle,
                onLevel = onLevel,
                onLevelSettled = onLevelSettled,
                beatHz = customBeatHz,
            )
            rows()
        }
    }
}

@Composable
internal fun MixSheet(
    title: String?,
    levels: Map<String, Float>,
    beatHz: Float,
    saveEnabled: Boolean,
    onSave: () -> Unit,
    onToggle: (String) -> Unit,
    onLevel: (String, Float) -> Unit,
    onLevelSettled: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    SoundSheet(
        title = title ?: stringResource(R.string.mix_now_playing),
        subtitle = pluralStringResource(R.plurals.mix_sheet_count, levels.size, levels.size),
        onDismiss = onDismiss,
        footer = {
            SaveMixSheetButton(
                enabled = saveEnabled,
                onClick = onSave,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 16.dp),
            )
        },
    ) {
        SoundCategory.entries.forEach { category ->
            val ids = orderedSoundIds().filter { it in category.soundIds() && it in levels }
            if (ids.isEmpty()) return@forEach
            MixSectionHeader(category = category, count = ids.size)
            ids.forEach { id ->
                SoundRow(
                    id = id,
                    level = levels[id],
                    onToggle = onToggle,
                    onLevel = onLevel,
                    onLevelSettled = onLevelSettled,
                    showBadge = false,
                    beatHz = beatHz,
                )
            }
        }
        if (BINAURAL_CUSTOM_ID in levels) {
            MixSectionHeader(category = SoundCategory.BINAURAL, count = 1)
            SoundRow(
                id = BINAURAL_CUSTOM_ID,
                level = levels[BINAURAL_CUSTOM_ID],
                onToggle = onToggle,
                onLevel = onLevel,
                onLevelSettled = onLevelSettled,
                showBadge = false,
                beatHz = beatHz,
            )
        }
    }
}

@Composable
private fun MixSectionHeader(category: SoundCategory, count: Int) {
    val tokens = LocalMetiqColors.current
    val locale = LocalConfiguration.current.locales[0]
    Row(
        modifier = Modifier.padding(start = 4.dp, top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(
            Modifier
                .size(4.dp)
                .background(category.accent(), CircleShape),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = stringResource(category.labelRes).uppercase(locale),
            color = tokens.textPrimary,
            style = TextStyle(
                fontFamily = Inter,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.6.sp,
            ),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = count.toString(),
            color = tokens.textSecondary,
            style = TextStyle(fontFamily = Inter, fontSize = 12.sp),
        )
    }
}

@Composable
private fun SaveMixSheetButton(enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val tokens = LocalMetiqColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .alpha(if (enabled) 1f else tokens.disabledAlpha)
            .clip(RoundedCornerShape(100.dp))
            .background(if (enabled) tokens.textPrimary else tokens.subtleFill)
            .clickable(enabled = enabled, onClick = onClick),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.mix_save_chip),
            color = if (enabled) tokens.foreground else tokens.textPrimary,
            style = TextStyle(fontFamily = Inter, fontSize = 16.sp, fontWeight = FontWeight.Medium),
        )
        Spacer(Modifier.width(8.dp))
        Icon(
            imageVector = Icons.Outlined.BookmarkAdd,
            contentDescription = null,
            tint = if (enabled) tokens.foreground else tokens.textPrimary,
            modifier = Modifier.size(20.dp),
        )
    }
}

private fun orderedSoundIds(): List<String> =
    NOISE_COLORS.map { it.id } + AMBIENT_SOUNDS.map { it.id } + BINAURAL_BANDS.map { it.id }

@Composable
private fun SoundRow(
    id: String,
    level: Float?,
    onToggle: (String) -> Unit,
    onLevel: (String, Float) -> Unit,
    onLevelSettled: (String) -> Unit,
    dimmed: Boolean = false,
    showBadge: Boolean = true,
    beatHz: Float = 0f,
) {
    val tokens = LocalMetiqColors.current

    NOISE_COLORS.firstOrNull { it.id == id }?.let { noise ->
        val fill = noiseColorFor(noise.id)
        SoundLevelRow(
            label = stringResource(noise.labelRes),
            orbColor = fill,
            trackColor = lerp(fill, tokens.foreground, 0.45f),
            level = level,
            onToggle = { onToggle(id) },
            onLevel = { onLevel(id, it) },
            onLevelSettled = { onLevelSettled(id) },
            dimmed = dimmed,
            showBadge = showBadge,
            orbBorder = if (noise.id == "white") tokens.subtleFill else null,
        )
        return
    }
    AMBIENT_SOUNDS.firstOrNull { it.id == id }?.let { sound ->
        val accent = ambientAccentFor(sound.id)
        SoundLevelRow(
            label = stringResource(sound.labelRes),
            orbColor = lerp(accent, tokens.accentHighlight, 0.40f),
            trackColor = accent,
            level = level,
            onToggle = { onToggle(id) },
            onLevel = { onLevel(id, it) },
            onLevelSettled = { onLevelSettled(id) },
            dimmed = dimmed,
            showBadge = showBadge,
            icon = { tint ->
                val iconModifier = Modifier.size(26.dp)
                when {
                    sound.iconVector != null ->
                        Icon(sound.iconVector, contentDescription = null, tint = tint, modifier = iconModifier)

                    sound.iconResId != null ->
                        Icon(painterResource(sound.iconResId), contentDescription = null, tint = tint, modifier = iconModifier)
                }
            },
        )
        return
    }
    if (id == BINAURAL_CUSTOM_ID) {
        val accent = binauralAccentFor("alpha")
        SoundLevelRow(
            label = stringResource(R.string.binaural_custom),
            detail = stringResource(R.string.binaural_beat_value, beatHz),
            orbColor = lerp(accent, tokens.accentHighlight, 0.40f),
            trackColor = accent,
            level = level,
            onToggle = { onToggle(id) },
            onLevel = { onLevel(id, it) },
            onLevelSettled = { onLevelSettled(id) },
            dimmed = dimmed,
            showBadge = showBadge,
            icon = { tint ->
                Text(
                    text = "~",
                    color = tint,
                    style = TextStyle(fontFamily = Inter, fontSize = 24.sp, fontWeight = FontWeight.SemiBold),
                )
            },
        )
        return
    }
    BINAURAL_BANDS.firstOrNull { it.id == id }?.let { band ->
        val accent = binauralAccentFor(band.id)
        SoundLevelRow(
            label = stringResource(band.labelRes),
            detail = stringResource(band.feelRes),
            orbColor = lerp(accent, tokens.accentHighlight, 0.40f),
            trackColor = accent,
            level = level,
            onToggle = { onToggle(id) },
            onLevel = { onLevel(id, it) },
            onLevelSettled = { onLevelSettled(id) },
            dimmed = dimmed,
            showBadge = showBadge,
            icon = { tint ->
                Text(
                    text = band.glyph,
                    color = tint,
                    style = TextStyle(fontFamily = Inter, fontSize = 24.sp, fontWeight = FontWeight.SemiBold),
                )
            },
        )
    }
}

@Composable
private fun EarLine(carrierHz: Float, beatHz: Float) {
    val shownCarrier = clampCarrierHz(carrierHz)
    val shownBeat = clampBeatHz(beatHz)
    Text(
        text = stringResource(R.string.binaural_ears, shownCarrier, shownCarrier + shownBeat),
        color = LocalMetiqColors.current.textSecondary,
        style = TextStyle(fontFamily = Inter, fontSize = 14.sp, lineHeight = 18.sp),
    )
}

@Composable
private fun BinauralTuning(
    carrierHz: Float,
    beatHz: Float,
    onCarrier: (Float) -> Unit,
    onBeat: (Float) -> Unit,
    onSettled: () -> Unit,
) {
    var editing by remember { mutableStateOf<HzField?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        HzReadout(
            label = stringResource(R.string.binaural_carrier),
            value = stringResource(R.string.binaural_carrier_value, carrierHz),
            onClick = { editing = HzField.CARRIER },
        )
        HzReadout(
            label = stringResource(R.string.binaural_beat),
            value = stringResource(R.string.binaural_beat_value, beatHz),
            onClick = { editing = HzField.BEAT },
        )
    }
    when (editing) {
        HzField.CARRIER -> HzKeypadDialog(
            title = stringResource(R.string.binaural_carrier),
            rangeLabel = stringResource(R.string.binaural_carrier_range),
            initial = carrierHz.roundToInt().toString(),
            allowDecimal = false,
            maxIntDigits = 3,
            onDismiss = { editing = null },
            onApply = { hz ->
                onCarrier(hz)
                onSettled()
                editing = null
            },
            parse = ::parseCarrierEntry,
        )
        HzField.BEAT -> HzKeypadDialog(
            title = stringResource(R.string.binaural_beat),
            rangeLabel = stringResource(R.string.binaural_beat_range),
            initial = String.format(Locale.US, "%.1f", clampBeatHz(beatHz)),
            allowDecimal = true,
            maxIntDigits = 2,
            onDismiss = { editing = null },
            onApply = { hz ->
                onBeat(hz)
                onSettled()
                editing = null
            },
            parse = ::parseBeatEntry,
        )
        null -> Unit
    }
}

private enum class HzField { CARRIER, BEAT }

@Composable
private fun HzReadout(
    label: String,
    value: String,
    onClick: () -> Unit,
) {
    val tokens = LocalMetiqColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(tokens.subtleFill)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = tokens.textPrimary,
            style = TextStyle(fontFamily = Inter, fontSize = 17.sp),
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            color = tokens.textPrimary,
            style = TextStyle(fontFamily = Inter, fontSize = 17.sp, fontWeight = FontWeight.Medium),
        )
    }
}

@Composable
private fun countSubtitle(ids: Set<String>, levels: Map<String, Float>): String =
    stringResource(R.string.sheet_count_in_mix, ids.count { it in levels }, ids.size)

@Composable
private fun HzKeypadDialog(
    title: String,
    rangeLabel: String,
    initial: String,
    allowDecimal: Boolean,
    maxIntDigits: Int,
    onDismiss: () -> Unit,
    onApply: (Float) -> Unit,
    parse: (String) -> Float?,
) {
    val tokens = LocalMetiqColors.current
    var entry by remember { mutableStateOf(initial) }
    var replaceOnNext by remember { mutableStateOf(true) }
    val parsed = parse(entry)
    val keyHeight = if (isTinyScreen()) 52.dp else 48.dp
    val keys = listOf(
        listOf("1", "2", "3"),
        listOf("4", "5", "6"),
        listOf("7", "8", "9"),
        if (allowDecimal) listOf(".", "0", "⌫") else listOf("⌫", "0"),
    )

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = tokens.foreground,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = title,
                    color = tokens.textPrimary,
                    style = TextStyle(fontFamily = Inter, fontSize = 16.sp, fontWeight = FontWeight.Medium),
                )
                Text(
                    text = if (entry.isEmpty()) rangeLabel else "$entry Hz",
                    color = tokens.textPrimary,
                    textAlign = TextAlign.Center,
                    style = TextStyle(fontFamily = Inter, fontSize = 28.sp, fontWeight = FontWeight.SemiBold),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = rangeLabel,
                    color = tokens.textSecondary,
                    textAlign = TextAlign.Center,
                    style = TextStyle(fontFamily = Inter, fontSize = 13.sp),
                    modifier = Modifier.fillMaxWidth(),
                )
                keys.forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { key ->
                            val weight = if (!allowDecimal && key == "0") 2f else 1f
                            Box(
                                modifier = Modifier
                                    .weight(weight)
                                    .height(keyHeight)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(tokens.subtleFill)
                                    .clickable {
                                        val next = pushHzKey(entry, key, replaceOnNext, allowDecimal, maxIntDigits)
                                        entry = next
                                        replaceOnNext = false
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = key,
                                    color = tokens.textPrimary,
                                    style = TextStyle(fontFamily = Inter, fontSize = 20.sp),
                                )
                            }
                        }
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.dialog_cancel), fontFamily = Inter, color = tokens.textSecondary)
                    }
                    TextButton(
                        enabled = parsed != null,
                        onClick = { parsed?.let(onApply) },
                    ) {
                        Text(stringResource(R.string.dialog_ok), fontFamily = Inter, color = tokens.textPrimary)
                    }
                }
            }
        }
    }
}

private fun pushHzKey(
    current: String,
    key: String,
    replace: Boolean,
    allowDecimal: Boolean,
    maxIntDigits: Int,
): String {
    if (key == "⌫") return if (replace) "" else current.dropLast(1)
    val base = if (replace) "" else current
    if (key == ".") {
        if (!allowDecimal || base.contains('.')) return base
        return if (base.isEmpty()) "0." else "$base."
    }
    val next = base + key
    val parts = next.split('.')
    if (parts[0].length > maxIntDigits) return base
    if (parts.size == 2 && parts[1].length > 1) return base
    return next
}

private fun parseCarrierEntry(text: String): Float? {
    val value = text.toIntOrNull()?.toFloat() ?: return null
    if (value < BINAURAL_CARRIER_MIN_HZ || value > BINAURAL_CARRIER_MAX_HZ) return null
    return clampCarrierHz(value)
}

private fun parseBeatEntry(text: String): Float? {
    val cleaned = text.removeSuffix(".")
    val value = cleaned.toFloatOrNull() ?: return null
    if (value < BINAURAL_BEAT_MIN_HZ || value > BINAURAL_BEAT_MAX_HZ) return null
    return clampBeatHz(value)
}
