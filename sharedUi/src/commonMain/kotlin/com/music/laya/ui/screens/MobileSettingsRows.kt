package com.music.laya.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cached
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.laya.data.settings.IosCustomization
import com.music.laya.sharedui.resources.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

@Composable
internal fun SettingsPreferenceToggle(title: String, key: String, preference: MutableStateFlow<Boolean>) {
    val checked by preference.collectAsStateWithLifecycle()
    SettingsPreferenceToggle(title, checked, { IosCustomization.set(key, preference, it) })
}

@Composable
internal fun SettingsPreferenceToggle(
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    subtitle: String? = null,
) {
    SettingsRow(
        title = title,
        subtitle = subtitle,
        onClick = { onChange(!checked) },
        trailing = {
            Switch(
                checked = checked,
                onCheckedChange = onChange,
                colors = SwitchDefaults.colors(
                    checkedTrackColor = MaterialTheme.colorScheme.primary,
                    checkedBorderColor = MaterialTheme.colorScheme.primary,
                ),
            )
        },
    )
}

@Composable
internal fun cacheClearOptions(): Map<Int, String> = IosCustomization.CACHE_AUTO_CLEAR_DAYS.associateWith { days ->
    stringResource(when (days) {
        IosCustomization.CACHE_CLEAR_ON_LAUNCH -> Res.string.settings_cache_every_launch
        1 -> Res.string.settings_cache_daily
        7 -> Res.string.settings_cache_weekly
        30 -> Res.string.settings_cache_monthly
        else -> Res.string.settings_cache_off
    })
}

@Composable
internal fun AutoClearCacheSetting(title: String, intervals: Map<Int, String>) {
    val days by IosCustomization.cacheAutoClearDays.collectAsStateWithLifecycle()
    var picking by remember { mutableStateOf(false) }
    Box {
        SettingsRow(
            icon = Icons.Rounded.Cached,
            title = title,
            subtitle = stringResource(Res.string.settings_auto_clear_cache_subtitle),
            value = intervals[days],
            onClick = { picking = true },
        )
        DropdownMenu(
            expanded = picking,
            onDismissRequest = { picking = false },
            modifier = Modifier.align(Alignment.TopEnd),
        ) {
            for ((interval, label) in intervals) {
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = {
                        IosCustomization.setCacheAutoClearDays(interval)
                        picking = false
                    },
                )
            }
        }
    }
}

@Composable
internal fun LyricsFontSettings() {
    val pending = remember { mutableStateMapOf<String, Int>() }
    val separate by IosCustomization.separateFonts.collectAsStateWithLifecycle()
    val textColor = MaterialTheme.colorScheme.onSurfaceVariant

    @Composable
    fun value(key: String, preference: MutableStateFlow<Int>): Int {
        val saved by preference.collectAsStateWithLifecycle()
        return pending[key] ?: saved
    }

    @Composable
    fun fontSlider(label: String, key: String, preference: MutableStateFlow<Int>, range: IntRange, step: Int) {
        val shownValue = value(key, preference)
        Text("$label · $shownValue", color = textColor, style = MaterialTheme.typography.bodyLarge)
        Slider(
            value = shownValue.toFloat(),
            onValueChange = { pending[key] = (it / step).roundToInt() * step },
            onValueChangeFinished = { pending.remove(key)?.let { IosCustomization.set(key, preference, it) } },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = (range.last - range.first) / step - 1,
        )
    }

    @Composable
    fun font(label: String, sizeKey: String, size: MutableStateFlow<Int>, weightKey: String, weight: MutableStateFlow<Int>) {
        Text(label, color = textColor, style = MaterialTheme.typography.titleSmall)
        fontSlider(stringResource(Res.string.settings_lyrics_font_size), sizeKey, size, 18..52, step = 1)
        fontSlider(stringResource(Res.string.settings_lyrics_font_weight), weightKey, weight, 100..900, step = 100)
    }

    Column(Modifier.padding(horizontal = 24.dp, vertical = 16.dp)) {
        if (separate) {
            font(stringResource(Res.string.settings_lyrics_font_korean), "korean_size", IosCustomization.koreanSize, "korean_weight", IosCustomization.koreanWeight)
            font(stringResource(Res.string.settings_lyrics_font_latin), "latin_size", IosCustomization.latinSize, "latin_weight", IosCustomization.latinWeight)
        } else {
            font(stringResource(Res.string.settings_lyrics_font), "font_size", IosCustomization.fontSize, "font_weight", IosCustomization.fontWeight)
        }

        val koSize = if (separate) value("korean_size", IosCustomization.koreanSize) else value("font_size", IosCustomization.fontSize)
        val koWeight = if (separate) value("korean_weight", IosCustomization.koreanWeight) else value("font_weight", IosCustomization.fontWeight)
        val latinSize = if (separate) value("latin_size", IosCustomization.latinSize) else koSize
        val latinWeight = if (separate) value("latin_weight", IosCustomization.latinWeight) else koWeight
        Text(
            stringResource(Res.string.settings_lyrics_font_preview),
            color = textColor,
            style = MaterialTheme.typography.titleSmall,
        )
        Text(
            "지금 이 순간을 기억해",
            color = textColor,
            fontSize = koSize.sp,
            fontWeight = FontWeight(koWeight),
            lineHeight = (koSize * 1.24f).sp,
        )
        Text(
            "Remember this moment",
            color = textColor,
            fontSize = latinSize.sp,
            fontWeight = FontWeight(latinWeight),
            lineHeight = (latinSize * 1.24f).sp,
        )
    }
}
