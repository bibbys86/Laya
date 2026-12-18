package com.music.laya.ios

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.laya.data.NerdStats
import com.music.laya.data.settings.AppSettings
import com.music.laya.playback.Karaoke
import com.music.laya.sharedui.resources.Res
import com.music.laya.sharedui.resources.audio_pipeline
import com.music.laya.sharedui.resources.ios_speaker_name
import com.music.laya.sharedui.resources.mono
import com.music.laya.sharedui.resources.pipeline_bit_depth
import com.music.laya.sharedui.resources.pipeline_bitrate
import com.music.laya.sharedui.resources.pipeline_channels
import com.music.laya.sharedui.resources.pipeline_decoder
import com.music.laya.sharedui.resources.pipeline_device_name
import com.music.laya.sharedui.resources.pipeline_dsp
import com.music.laya.sharedui.resources.pipeline_eq_preset
import com.music.laya.sharedui.resources.pipeline_format
import com.music.laya.sharedui.resources.pipeline_io_buffer
import com.music.laya.sharedui.resources.pipeline_io_rate
import com.music.laya.sharedui.resources.pipeline_output_device
import com.music.laya.sharedui.resources.pipeline_resampler
import com.music.laya.sharedui.resources.pipeline_route
import com.music.laya.sharedui.resources.pipeline_sample_rate
import com.music.laya.sharedui.resources.pipeline_source
import com.music.laya.sharedui.resources.pipeline_stereo_expand
import com.music.laya.sharedui.resources.pipeline_surround_channels
import com.music.laya.sharedui.resources.pipeline_track_info
import com.music.laya.sharedui.resources.reverb
import com.music.laya.sharedui.resources.stereo
import com.music.laya.ui.player.PlayerDrawer
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.isActive
import org.jetbrains.compose.resources.stringResource
import platform.UIKit.UIAccessibilityIsReduceMotionEnabled
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Audio Pipeline on iOS, drawn the way Android draws it: five stages on a signal bus, with a pulse that travels
 * from the source to the output while something is playing. The rows say only what the engine and the audio
 * session actually know; Android-only telemetry (decoder internals, USB, Bluetooth codec) is left out rather
 * than faked.
 */
@Composable
internal fun IosAudioPipeline(hazeState: HazeState, isPlaying: Boolean = false, onDismiss: () -> Unit) {
    val stats by NerdStats.current.collectAsStateWithLifecycle()
    val eqEnabled by AppSettings.equalizerEnabled.collectAsStateWithLifecycle()
    val eqPreset by AppSettings.equalizerPreset.collectAsStateWithLifecycle()
    val spatial by AppSettings.spatialAudio.collectAsStateWithLifecycle()
    val reverbEnabled by AppSettings.reverbEnabled.collectAsStateWithLifecycle()
    val reverb by AppSettings.reverb.collectAsStateWithLifecycle()
    val loudness by AppSettings.loudnessNormalization.collectAsStateWithLifecycle()
    val karaoke by Karaoke.enabled.collectAsStateWithLifecycle()
    val outputs = rememberCurrentOutputs()
    val route = IosRoute.info()
    val none = "—"
    val off = iosText("꺼짐", "Off")
    val on = iosText("켜짐", "On")

    val reducedMotion = remember { UIAccessibilityIsReduceMotionEnabled() }
    val signalActive = isPlaying && !reducedMotion
    val flowAlpha by animateFloatAsState(
        targetValue = if (signalActive) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (signalActive) 450 else 320,
            easing = if (signalActive) LinearOutSlowInEasing else FastOutLinearInEasing,
        ),
        label = "pipelineFlowAlpha",
    )
    var pulse by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(signalActive) {
        pulse = 0f
        if (!signalActive) return@LaunchedEffect
        val anim = Animatable(0f)
        while (isActive) {
            anim.snapTo(0f)
            anim.animateTo(1f, tween(durationMillis = 2400, easing = LinearEasing)) { pulse = value }
        }
    }

    var column by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val centers = remember { mutableStateMapOf<Int, Offset>() }
    val reachPx = with(LocalDensity.current) { 24.dp.toPx() }
    val activation: (Int) -> Float = { stageActivation(it, pulse, flowAlpha, centers, reachPx) }
    val placed: (Int, Offset) -> Unit = { i, c -> if (centers[i] != c) centers[i] = c }

    val inRate = stats?.sampleRateHz
    val outRate = outputRateHz()
    val lossless = stats?.isLossless == true

    PlayerDrawer(hazeState = hazeState, title = stringResource(Res.string.audio_pipeline), onDismiss = onDismiss) {
        Box(Modifier.fillMaxWidth()) {
            // Redrawn every frame while playing; on its own layer so only these lines re-record.
            Spacer(Modifier.matchParentSize().graphicsLayer {}.drawBehind { drawSignalFlow(centers, flowAlpha, pulse, reachPx) })
            Column(Modifier.fillMaxWidth().onGloballyPositioned { column = it }) {
                val codec = NerdStats.codecLabel(stats?.mimeType) ?: stats?.mimeType ?: none
                Stage(0, Icons.AutoMirrored.Rounded.InsertDriveFile, stringResource(Res.string.pipeline_track_info), column, activation, placed) {
                    Row2(stringResource(Res.string.pipeline_source), stats?.sourceName ?: none)
                    Row2(stringResource(Res.string.pipeline_format), stats?.container?.let { "$codec ($it)" } ?: codec)
                    Row2(stringResource(Res.string.pipeline_bit_depth), if (lossless) stats?.bitDepth?.let { "$it-bit" } ?: none else none)
                    Row2(stringResource(Res.string.pipeline_sample_rate), inRate?.let(::rateText) ?: none)
                    Row2(stringResource(Res.string.pipeline_bitrate), stats?.bitrateKbps?.let { "$it kbps" } ?: none)
                    Row2(stringResource(Res.string.pipeline_channels), when (val c = stats?.channels) {
                        null -> none
                        1 -> stringResource(Res.string.mono)
                        2 -> stringResource(Res.string.stereo)
                        else -> stringResource(Res.string.pipeline_surround_channels, c)
                    })
                }
                Rule()
                Stage(1, Icons.Rounded.Memory, stringResource(Res.string.pipeline_decoder), column, activation, placed) {
                    Row2(iosText("디코더", "Decoder"), "AVFoundation")
                    // The engine's tap hands every DSP stage 32-bit float frames.
                    Row2(iosText("출력", "Output"), "Float32 PCM")
                }
                Rule()
                val passthrough = inRate != null && outRate != null && inRate == outRate
                Stage(2, Icons.Rounded.Tune, stringResource(Res.string.pipeline_resampler), column, activation, placed) {
                    Row2(stringResource(Res.string.pipeline_io_rate), when {
                        inRate != null && outRate != null -> "${rateText(inRate)} → ${rateText(outRate)}"
                        inRate != null -> "${rateText(inRate)} → —"
                        outRate != null -> "— → ${rateText(outRate)}"
                        else -> none
                    })
                    Row2(iosText("방식", "Type"), when {
                        inRate == null || outRate == null -> none
                        passthrough -> iosText("없음 (그대로 통과)", "None (passthrough)")
                        else -> "Core Audio"
                    })
                }
                Rule()
                val reverbText = if (reverbEnabled) {
                    val room = reverb.preset?.name?.lowercase()?.replaceFirstChar { it.uppercase() } ?: "Custom"
                    "$room · ${(reverb.mix * 100).roundToInt()}% wet"
                } else off
                val altering = listOfNotNull(
                    if (loudness) iosText("음량 평준화", "loudness") else null,
                    if (eqEnabled) "EQ" else null,
                    if (spatial) iosText("공간 음향", "spatial") else null,
                    if (reverbEnabled) iosText("리버브", "reverb") else null,
                    if (karaoke) iosText("가라오케", "karaoke") else null,
                )
                Stage(3, Icons.Rounded.GraphicEq, stringResource(Res.string.pipeline_dsp), column, activation, placed) {
                    Row2(iosText("음량 평준화", "Loudness"), if (loudness) on else off)
                    Row2(stringResource(Res.string.pipeline_eq_preset),
                        if (eqEnabled) eqPreset.name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() } else "Flat")
                    Row2(stringResource(Res.string.pipeline_stereo_expand), if (spatial) "250%" else "100%")
                    Row2(stringResource(Res.string.reverb), reverbText)
                    Row2(iosText("가라오케", "Karaoke"), if (karaoke) on else off)
                    Row2(iosText("처리", "Processing"),
                        if (altering.isEmpty()) iosText("없음", "None") else altering.joinToString(", "))
                }
                Rule()
                Stage(4, Icons.AutoMirrored.Rounded.VolumeUp, stringResource(Res.string.pipeline_output_device), column, activation, placed) {
                    Row2(stringResource(Res.string.pipeline_device_name),
                        outputs.firstOrNull { it.isActive }?.let { it.name.ifBlank { stringResource(Res.string.ios_speaker_name) } } ?: none)
                    Row2(stringResource(Res.string.pipeline_route), route?.portType?.ifBlank { null } ?: none)
                    Row2(stringResource(Res.string.pipeline_sample_rate), outRate?.let(::rateText) ?: none)
                    Row2(stringResource(Res.string.pipeline_channels), route?.channels?.takeIf { it > 0 }?.toString() ?: none)
                    Row2(stringResource(Res.string.pipeline_io_buffer), route?.ioBufferMs?.takeIf { it > 0 }?.let { "$it ms" } ?: none)
                }
            }
        }
    }
}

/** The signal bus, the travelling pulse and the node rings behind the five stage icons (Android's drawing). */
private fun DrawScope.drawSignalFlow(centers: Map<Int, Offset>, flowAlpha: Float, progress: Float, reachPx: Float) {
    if (centers.size < 5) return
    val points = (0..4).map { centers[it] ?: return }
    val x = points[0].x
    val y0 = points[0].y
    val total = points[4].y - y0
    if (total <= 0f) return
    val nodeRadius = 11.5.dp.toPx()

    val busAlpha = if (flowAlpha > 0f) 0.22f + 0.06f * flowAlpha else 0.18f
    for (i in 0 until 4) {
        val a = points[i].y + nodeRadius
        val b = points[i + 1].y - nodeRadius
        if (b <= a) continue
        drawLine(Color.White.copy(alpha = busAlpha), Offset(x, a), Offset(x, b), 2.dp.toPx(), StrokeCap.Butt)
        if (flowAlpha > 0f) {
            drawLine(Color.White.copy(alpha = 0.05f * flowAlpha), Offset(x, a), Offset(x, b), 4.5.dp.toPx(), StrokeCap.Butt)
        }
    }

    if (flowAlpha > 0f && progress <= 0.95f) {
        val visibility = (if (progress <= 0.85f) 1f else (1f - (progress - 0.85f) / 0.10f).coerceIn(0f, 1f)) * flowAlpha
        if (visibility > 0.01f) {
            val yPulse = y0 + (progress / 0.85f).coerceIn(0f, 1f) * total
            val tail = 38.dp.toPx()
            val lead = 8.dp.toPx()
            for (i in 0 until 4) {
                val a = points[i].y + nodeRadius
                val b = points[i + 1].y - nodeRadius
                if (b <= a) continue
                val start = max(a, yPulse - tail)
                val end = min(b, yPulse + lead)
                if (end <= start) continue
                drawLine(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.60f to Color.White.copy(alpha = 0.14f * visibility),
                        0.88f to Color.White.copy(alpha = 0.28f * visibility),
                        1f to Color.Transparent,
                        startY = yPulse - tail, endY = yPulse + lead,
                    ),
                    Offset(x, start), Offset(x, end), 6.dp.toPx(), StrokeCap.Butt,
                )
                drawLine(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.50f to Color.White.copy(alpha = 0.45f * visibility),
                        0.86f to Color.White.copy(alpha = 0.98f * visibility),
                        1f to Color.Transparent,
                        startY = yPulse - tail, endY = yPulse + lead,
                    ),
                    Offset(x, start), Offset(x, end), 2.25.dp.toPx(), StrokeCap.Butt,
                )
                if (yPulse in a..b) {
                    val head = Offset(x, yPulse)
                    drawCircle(
                        Brush.radialGradient(listOf(Color.White.copy(alpha = 0.35f * visibility), Color.Transparent), center = head, radius = 7.dp.toPx()),
                        radius = 7.dp.toPx(), center = head,
                    )
                    drawCircle(Color.White.copy(alpha = 0.98f * visibility), radius = 1.75.dp.toPx(), center = head)
                }
            }
        }
    }

    for (i in points.indices) {
        val c = Offset(x, points[i].y)
        val act = stageActivation(i, progress, flowAlpha, centers, reachPx)
        drawCircle(Color(0xFF131315), radius = nodeRadius, center = c)
        val halo = 0.10f + 0.24f * act * flowAlpha
        drawCircle(
            Brush.radialGradient(
                0f to Color.White.copy(alpha = halo * 0.40f),
                0.45f to Color.White.copy(alpha = halo),
                1f to Color.Transparent,
                center = c, radius = nodeRadius + 5.dp.toPx(),
            ),
            radius = nodeRadius + 5.dp.toPx(), center = c,
        )
        if (flowAlpha > 0f && act > 0.02f) {
            drawCircle(Color.White.copy(alpha = 0.20f * act * flowAlpha), nodeRadius + 1.2.dp.toPx(), c, style = Stroke(2.dp.toPx()))
        }
        drawCircle(Color.White.copy(alpha = (0.35f + 0.55f * act * flowAlpha).coerceIn(0f, 1f)), nodeRadius, c, style = Stroke(1.dp.toPx()))
        if (flowAlpha > 0f && act > 0.05f) {
            drawCircle(Color.White.copy(alpha = 0.60f * act * flowAlpha), nodeRadius, c, style = Stroke(1.5.dp.toPx()))
        }
    }
}

/** How lit stage [index] is as the pulse passes it: a cosine falloff within [reachPx], absorbed at the output. */
private fun stageActivation(index: Int, progress: Float, flowAlpha: Float, centers: Map<Int, Offset>, reachPx: Float): Float {
    if (flowAlpha <= 0.001f || centers.size < 5) return 0f
    val p0 = centers[0] ?: return 0f
    val p4 = centers[4] ?: return 0f
    val total = p4.y - p0.y
    if (total <= 0f) return 0f
    val target = centers[index]?.y ?: return 0f
    val yPulse = if (progress <= 0.85f) p0.y + (progress / 0.85f).coerceIn(0f, 1f) * total else p4.y
    val dy = abs(yPulse - target)
    if (dy > reachPx) return 0f
    val raw = (0.5f - 0.5f * cos((1f - dy / reachPx) * PI.toFloat())).coerceIn(0f, 1f)
    val absorption = if (index == 4 && progress > 0.85f) {
        if (progress >= 0.95f) 0f else 1f - (progress - 0.85f) / 0.10f
    } else 1f
    return (raw * absorption * flowAlpha).coerceIn(0f, 1f)
}

/** One stage: its node icon on the bus, its title, and the label/value rows under it. */
@Composable
private fun Stage(
    index: Int,
    icon: ImageVector,
    title: String,
    column: LayoutCoordinates?,
    activation: (Int) -> Float,
    placed: (Int, Offset) -> Unit,
    content: @Composable () -> Unit,
) {
    var iconCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    fun report(child: LayoutCoordinates?, parent: LayoutCoordinates?) {
        if (child == null || parent == null || !child.isAttached || !parent.isAttached) return
        placed(index, parent.localPositionOf(child, Offset(child.size.width / 2f, child.size.height / 2f)))
    }
    LaunchedEffect(iconCoords, column) { report(iconCoords, column) }
    Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 12.dp)) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            Icon(
                icon, contentDescription = null, tint = Color.White,
                modifier = Modifier.size(15.dp)
                    .onGloballyPositioned { iconCoords = it; report(it, column) }
                    .graphicsLayer { alpha = (0.80f + 0.20f * activation(index)).coerceIn(0f, 1f) },
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                iosLabel(title).uppercase(),
                color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.W600, letterSpacing = 0.5.sp,
                modifier = Modifier.padding(top = 3.dp)
                    .graphicsLayer { alpha = (0.65f + 0.32f * activation(index)).coerceIn(0f, 1f) },
            )
            Spacer(Modifier.height(7.dp))
            content()
        }
    }
}

@Composable
private fun Row2(label: String, value: String) {
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = Color.White)) { append(iosLabel(label) + ": ") }
            withStyle(SpanStyle(color = Color.White.copy(alpha = 0.82f))) { append(value) }
        },
        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp, lineHeight = 17.sp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp),
    )
}

/** Hairline between stages, indented past the signal lane. */
@Composable
private fun Rule() {
    Box(Modifier.padding(start = 38.dp).fillMaxWidth().height(0.5.dp).background(Color.White.copy(alpha = 0.14f)))
}
