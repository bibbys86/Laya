package com.music.laya.data.lyrics

import com.music.laya.data.model.Song
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class TrackLyricsOffsetKeyTest {
    private val track = Song("song", "Track", "Artist", null)
    private val timeline = listOf(LyricLine(1200, "첫 줄"), LyricLine(4500, "다음 줄"))

    @Test
    fun scopesAnOffsetToTheTrackVersionProviderAndTimeline() {
        val original = assertNotNull(trackLyricsOffsetKey(track, LyricsSource.LRC_RED, timeline))
        assertEquals(original, trackLyricsOffsetKey(track.copy(albumName = "Other album"), LyricsSource.LRC_RED, timeline))
        assertNotEquals(original, trackLyricsOffsetKey(track.copy(videoId = "alt"), LyricsSource.LRC_RED, timeline))
        assertNotEquals(original, trackLyricsOffsetKey(track.copy(isVideo = true), LyricsSource.LRC_RED, timeline))
        assertNotEquals(original, trackLyricsOffsetKey(track, LyricsSource.BINI_LYRICS, timeline))
        assertNotEquals(original, trackLyricsOffsetKey(track, LyricsSource.LRC_RED, timeline.map { it.copy(timeMs = it.timeMs + 500) }))
    }

    @Test
    fun anUnsyncedOrUnknownTimelineHasNoTrackOffset() {
        assertNull(trackLyricsOffsetKey(track, null, timeline))
        assertNull(trackLyricsOffsetKey(track, LyricsSource.LRC_RED, listOf(LyricLine(0, "Unsynced"))))
    }
}
