package com.music.laya.ui.player

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import com.music.laya.data.settings.MixBlend
import com.music.laya.ui.theme.LayaTheme
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The quality badge sits between the seek timestamps. It must get its own height (a taller glyph, as
 * Android's Hangul font draws "고해상도 무손실", was cut off at the row's height), stay centred on the
 * row, and never push the layout below it around.
 */
class ScrubberCenterLabelTest {

    private class Measured(val scrubber: Rect, val label: Rect)

    @OptIn(ExperimentalComposeUiApi::class)
    private fun measure(labelSp: Float): Measured {
        var scrubber = Rect.Zero
        var label = Rect.Zero
        val scene = ImageComposeScene(360, 200, Density(2f)) {
            LayaTheme(darkTheme = true) {
                Box(Modifier.onGloballyPositioned { scrubber = it.boundsInRoot() }) {
                    PlayerScrubber({ 0.4f }, 180_000, false, false, null, {}, {}) {
                        Text(
                            "고해상도 무손실",
                            fontSize = labelSp.sp,
                            maxLines = 1,
                            modifier = Modifier.align(Alignment.Center)
                                .onGloballyPositioned { label = it.boundsInRoot() },
                        )
                    }
                }
            }
        }
        try {
            repeat(3) { scene.render(it * 100_000_000L).close() }
        } finally {
            scene.close()
        }
        return Measured(scrubber, label)
    }

    @Test
    fun aTallLabelKeepsItsHeightStaysCentredAndMovesNothing() {
        val settings = Proxy.newProxyInstance(
            PlayerSettingsSource::class.java.classLoader, arrayOf(PlayerSettingsSource::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getSmartMixBlend" -> MutableStateFlow<MixBlend?>(null)
                "getReduceAnimation" -> MutableStateFlow(true)
                else -> error("Unexpected player setting ${method.name}")
            }
        } as PlayerSettingsSource
        val host = Proxy.newProxyInstance(PlayerHost::class.java.classLoader, arrayOf(PlayerHost::class.java)) { _, method, _ ->
            when (method.name) {
                "getSettings" -> settings
                else -> error("Unexpected player host call ${method.name}")
            }
        } as PlayerHost
        PlayerPlatform.install(host)

        val small = measure(10f)
        val tall = measure(28f)

        // Nothing around it moves: the scrubber is the same size with either label.
        assertEquals(small.scrubber.height, tall.scrubber.height, "the label must not change the row's height")
        // The tall label is laid out at its own height, past the row's, rather than squeezed to it.
        assertTrue(tall.label.height > small.label.height * 2, "tall label measured ${tall.label.height}px, small ${small.label.height}px")
        // And both are centred on the same line.
        assertTrue(abs(small.label.center.y - tall.label.center.y) <= 1f, "centres ${small.label.center.y} vs ${tall.label.center.y}")
    }
}
