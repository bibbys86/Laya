package com.music.laya.ios

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.laya.data.NerdStats
import com.music.laya.ui.player.AudioOutputDevice
import com.music.laya.ui.player.AudioOutputKind
import com.music.laya.ui.player.PlayerDrawer
import dev.chrisbanes.haze.HazeState
import platform.AVFAudio.AVAudioSessionPortAirPlay
import platform.AVFAudio.AVAudioSessionPortBluetoothA2DP
import platform.AVFAudio.AVAudioSessionPortBluetoothHFP
import platform.AVFAudio.AVAudioSessionPortBluetoothLE
import platform.AVFAudio.AVAudioSessionPortCarAudio
import platform.AVFAudio.AVAudioSessionPortHDMI
import platform.AVFAudio.AVAudioSessionPortHeadphones
import platform.AVFAudio.AVAudioSessionPortUSBAudio
import platform.AVKit.AVRoutePickerView
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIColor
import com.music.laya.sharedui.resources.Res
import com.music.laya.sharedui.resources.audio_pipeline
import com.music.laya.sharedui.resources.mono
import com.music.laya.sharedui.resources.pipeline_bit_depth
import com.music.laya.sharedui.resources.pipeline_bitrate
import com.music.laya.sharedui.resources.pipeline_channels
import com.music.laya.sharedui.resources.pipeline_device_name
import com.music.laya.sharedui.resources.pipeline_format
import com.music.laya.sharedui.resources.pipeline_io_buffer
import com.music.laya.sharedui.resources.pipeline_io_rate
import com.music.laya.sharedui.resources.pipeline_output_device
import com.music.laya.sharedui.resources.pipeline_resampler
import com.music.laya.sharedui.resources.pipeline_route
import com.music.laya.sharedui.resources.pipeline_source
import com.music.laya.sharedui.resources.pipeline_surround_channels
import com.music.laya.sharedui.resources.pipeline_track_info
import com.music.laya.sharedui.resources.stereo
import org.jetbrains.compose.resources.stringResource
import com.music.laya.sharedui.resources.pipeline_sample_rate
import com.music.laya.sharedui.resources.ios_speaker_name

/** The audio session's current output route, as the Swift engine reports it. */
internal class RouteInfo(val name: String, val portType: String, val rateHz: Int, val channels: Int, val ioBufferMs: Int)

internal object IosRoute {
    var engine: AudioEngine? = null
    fun info(): RouteInfo? = engine?.outputRoute()?.takeIf { it.size >= 5 }?.let {
        RouteInfo(it[0], it[1], it[2].toIntOrNull() ?: 0, it[3].toIntOrNull() ?: 0, it[4].toIntOrNull() ?: 0)
    }
}

/** iOS cannot list idle outputs, so the list is the one route in use (phone speaker, Bluetooth, AirPlay, ...). */
private fun currentOutputs(): List<AudioOutputDevice> {
    val r = IosRoute.info() ?: return emptyList()
    // The session's own constants: the raw values aren't the names (A2DP is "BluetoothA2DPOutput").
    val kind = when (r.portType) {
        AVAudioSessionPortBluetoothA2DP, AVAudioSessionPortBluetoothHFP, AVAudioSessionPortBluetoothLE,
        AVAudioSessionPortAirPlay -> AudioOutputKind.BLUETOOTH
        AVAudioSessionPortHeadphones -> AudioOutputKind.WIRED
        AVAudioSessionPortUSBAudio -> AudioOutputKind.USB
        AVAudioSessionPortHDMI -> AudioOutputKind.HDMI
        AVAudioSessionPortCarAudio -> AudioOutputKind.OTHER
        else -> AudioOutputKind.PHONE
    }
    // The built-in speaker is named "Speaker"; blank lets the drawer say "This phone".
    if (kind == AudioOutputKind.PHONE) return listOf(AudioOutputDevice(0, "", kind, isActive = true))
    // As Android: the phone stays listed, unticked, above the output that is playing.
    return listOf(AudioOutputDevice(1, "", AudioOutputKind.PHONE, isActive = false), AudioOutputDevice(0, r.name, kind, isActive = true))
}

/** The route, kept current while composed. */
@Composable
internal fun rememberCurrentOutputs(): List<AudioOutputDevice> {
    var outputs by remember { mutableStateOf(currentOutputs()) }
    DisposableEffect(Unit) {
        val token = NSNotificationCenter.defaultCenter.addObserverForName("AVAudioSessionRouteChangeNotification", null, NSOperationQueue.mainQueue) {
            outputs = currentOutputs()
        }
        onDispose { NSNotificationCenter.defaultCenter.removeObserver(token) }
    }
    return outputs
}

/**
 * The system route picker (Bluetooth, AirPlay, speaker). iOS has no API to list or switch outputs, and a hidden
 * picker whose button is "pressed" from code never lays out or presents, so the real, transparent control is
 * placed over the output row and receives the tap itself.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun IosRoutePicker(modifier: Modifier) {
    UIKitView(
        factory = {
            AVRoutePickerView().apply {
                tintColor = UIColor.clearColor
                activeTintColor = UIColor.clearColor
                backgroundColor = UIColor.clearColor
                opaque = false
                alpha = 0.02 // invisible but still hit-testable (< 0.01 is not)
            }
        },
        modifier = modifier,
        // Above the Compose canvas: behind it the view punches a hole that shows the window's white.
        properties = UIKitInteropProperties(placedAsOverlay = true),
    )
}

internal fun rateText(hz: Int) = "${((hz / 100.0).toInt() / 10.0).toString().removeSuffix(".0")} kHz"

/** The session's output rate, for the pipeline row and dialog. */
internal fun outputRateHz(): Int? = IosRoute.info()?.rateHz?.takeIf { it > 0 }

internal fun outputSummary(): String = outputRateHz()?.let(::rateText) ?: ""

/** Rasterize SF Symbols once per route and draw them in the SAME Compose layer as the player.
 * A UIImageView behind the transparent/blurred Compose surface was sampled as a corrupt black tile.
 */
@Composable
internal fun IosOutputGlyph(modifier: Modifier) {
    val outputs = rememberCurrentOutputs()
    val symbol = outputs.let { IosNative.host?.outputSymbol() ?: "headphones" }
    val bitmap = remember(symbol) {
        runCatching {
            val png = IosNative.host?.outputSymbolPng() ?: return@runCatching null
            val bytes = kotlin.io.encoding.Base64.decode(png)
            org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap()
        }.getOrNull()
    }
    if (bitmap != null) {
        // Earbud symbols are wider than they are tall: fitting them into the
        // same square as headphones made them optically too small. Enlarge
        // only the earbud glyph, retaining the route picker's 48dp tap target.
        val scale = if (symbol.startsWith("airpods") && symbol != "airpods.max") 1.18f else 1f
        androidx.compose.foundation.Image(bitmap = bitmap, contentDescription = null,
            contentScale = androidx.compose.ui.layout.ContentScale.Fit,
            modifier = modifier.graphicsLayer { scaleX = scale; scaleY = scale })
    } else {
        androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Rounded.Headphones,
            contentDescription = null, tint = Color.White, modifier = modifier)
    }
}
