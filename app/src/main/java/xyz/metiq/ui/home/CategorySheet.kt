package xyz.metiq.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xyz.metiq.R
import xyz.metiq.ui.theme.Inter
import xyz.metiq.ui.theme.LocalMetiqColors

internal const val DEFAULT_SOUND_LEVEL = 0.5f

@Composable
internal fun CategorySheet(
    category: SoundCategory,
    levels: Map<String, Float>,
    carrierHz: Float,
    beatHz: Float,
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
                SheetNotice(
                    icon = Icons.Outlined.Headphones,
                    text = stringResource(R.string.binaural_headphone_notice),
                )
            },
        ) {
            BinauralTuning(
                carrierHz = carrierHz,
                beatHz = beatHz,
                onCarrier = onCarrier,
                onBeat = onBeat,
                onSettled = onTuningSettled,
            )
            if (BINAURAL_CUSTOM_ID in levels) {
                SoundRow(
                    id = BINAURAL_CUSTOM_ID,
                    level = levels[BINAURAL_CUSTOM_ID],
                    onToggle = onToggle,
                    onLevel = onLevel,
                    onLevelSettled = onLevelSettled,
                    beatHz = beatHz,
                )
            }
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
private fun BinauralTuning(
    carrierHz: Float,
    beatHz: Float,
    onCarrier: (Float) -> Unit,
    onBeat: (Float) -> Unit,
    onSettled: () -> Unit,
) {
    val tokens = LocalMetiqColors.current
    val accent = SoundCategory.BINAURAL.accent()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        HzSliderRow(
            label = stringResource(R.string.binaural_carrier),
            value = stringResource(R.string.binaural_carrier_value, carrierHz),
            fraction = carrierFraction(carrierHz),
            fill = accent,
            onFraction = { onCarrier(carrierFromFraction(it)) },
            onSettled = onSettled,
        )
        HzSliderRow(
            label = stringResource(R.string.binaural_beat),
            value = stringResource(R.string.binaural_beat_value, beatHz),
            fraction = beatFraction(beatHz),
            fill = accent,
            onFraction = { onBeat(beatFromFraction(it)) },
            onSettled = onSettled,
        )
        Text(
            text = stringResource(R.string.binaural_ears, carrierHz, carrierHz + beatHz),
            color = tokens.textSecondary,
            style = TextStyle(fontFamily = Inter, fontSize = 14.sp, lineHeight = 18.sp),
        )
    }
}

@Composable
private fun HzSliderRow(
    label: String,
    value: String,
    fraction: Float,
    fill: Color,
    onFraction: (Float) -> Unit,
    onSettled: () -> Unit,
) {
    val tokens = LocalMetiqColors.current
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                color = tokens.textPrimary,
                style = TextStyle(fontFamily = Inter, fontSize = 17.sp),
                modifier = Modifier.weight(1f),
            )
            Text(
                text = value,
                color = tokens.textSecondary,
                style = TextStyle(fontFamily = Inter, fontSize = 17.sp),
            )
        }
        Spacer(Modifier.height(2.dp))
        FractionSlider(
            label = label,
            value = fraction,
            fillColor = fill,
            thumbColor = fill,
            onValue = onFraction,
            onValueSettled = onSettled,
        )
    }
}

@Composable
private fun countSubtitle(ids: Set<String>, levels: Map<String, Float>): String =
    stringResource(R.string.sheet_count_in_mix, ids.count { it in levels }, ids.size)
