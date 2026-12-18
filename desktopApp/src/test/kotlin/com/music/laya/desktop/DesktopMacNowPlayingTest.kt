package com.music.laya.desktop

import com.music.laya.data.model.Song
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopMacNowPlayingTest {

    private val pressed = mutableListOf<String>()

    private val controller = DesktopWindowsMedia.Controller(
        onPlay = { pressed += "play" },
        onPause = { pressed += "pause" },
        onNext = { pressed += "next" },
        onPrevious = { pressed += "previous" },
        onStop = { pressed += "stop" },
        onSeek = { pressed += "seek $it" },
    )

    @AfterTest
    fun unbind() = DesktopMacNowPlaying.bindForTest(null, playing = false)

    @Test
    fun `each system command reaches the player`() {
        DesktopMacNowPlaying.bindForTest(controller, playing = false)
        listOf(0 to 0L, 1 to 0L, 2 to 0L, 3 to 0L, 4 to 0L, 6 to 83_500L, 6 to -5L, 99 to 0L)
            .forEach { (button, position) -> DesktopMacNowPlaying.onButton(button, position) }
        assertEquals(listOf("play", "pause", "next", "previous", "stop", "seek 83500", "seek 0"), pressed)
    }

    @Test
    fun `the play-pause toggle follows what was last published`() {
        DesktopMacNowPlaying.bindForTest(controller, playing = true)
        DesktopMacNowPlaying.onButton(5, 0)
        DesktopMacNowPlaying.bindForTest(controller, playing = false)
        DesktopMacNowPlaying.onButton(5, 0)
        assertEquals(listOf("pause", "play"), pressed)
    }

    @Test
    fun `nothing happens before the player is bound`() {
        DesktopMacNowPlaying.onButton(0, 0)
        assertEquals(emptyList(), pressed)
    }

    @Test
    fun `the published position is carried on from its reading, at speed, within the track`() {
        val song = Song(videoId = "v", title = "t", artist = "a", thumbnailUrl = null)
        val sampled = 1_000_000_000L
        val playing = DesktopPlaybackState(
            song = song, isPlaying = true, positionMs = 10_000, positionSampledAtNanos = sampled, durationMs = 200_000,
        )
        assertEquals(12_000, DesktopMacNowPlaying.livePositionMs(playing, 1f, nowNanos = sampled + 2_000_000_000L))
        assertEquals(13_000, DesktopMacNowPlaying.livePositionMs(playing, 1.5f, nowNanos = sampled + 2_000_000_000L))
        assertEquals(200_000, DesktopMacNowPlaying.livePositionMs(playing, 1f, nowNanos = sampled + 500_000_000_000L))
        // Paused, or never read: as it was.
        assertEquals(10_000, DesktopMacNowPlaying.livePositionMs(playing.copy(isPlaying = false), 1f, nowNanos = sampled + 2_000_000_000L))
        assertEquals(10_000, DesktopMacNowPlaying.livePositionMs(playing.copy(positionSampledAtNanos = 0L), 1f))
    }
}
