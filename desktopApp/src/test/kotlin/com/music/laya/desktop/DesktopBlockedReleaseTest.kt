package com.music.laya.desktop

import com.music.laya.data.innertube.RegularYouTubeParser
import com.music.laya.data.innertube.RegularYouTubeSearchHit
import com.music.laya.data.model.Song
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopBlockedReleaseTest {

    private fun hit(id: String, title: String, artist: String, length: String, official: Boolean = false) =
        RegularYouTubeSearchHit(
            Song(videoId = id, title = title, artist = artist, thumbnailUrl = null, durationText = length),
            verifiedChannel = official,
        )

    // SORAN's "Drawing an apple": the catalogue's Topic upload hN03rjYRDyA is blocked in Korea (2026-12-18), and
    // these are what a search from Korea turned up for it, with their lengths, in that order.
    private val wanted = DesktopBlockedRelease.Wanted(
        title = "Drawing an apple",
        artists = listOf("SORAN"),
        seconds = 174,
        excluded = setOf("hN03rjYRDyA"),
    )
    private val searched = listOf(
        hit("hN03rjYRDyA", "Drawing an apple", "SORAN - Topic", "2:54"),
        hit("CU3QtuHIpS8", "소란(𝗦𝗢𝗥𝗔𝗡) '사과 하나를 그려(𝗗𝗿𝗮𝘄𝗶𝗻𝗴 𝗮𝗻 𝗮𝗽𝗽𝗹𝗲)' 𝗦𝗽𝗲𝗰𝗶𝗮𝗹 𝗩𝗶𝗱𝗲𝗼", "소란 / SORAN", "3:01"),
        hit("uuATHgB9rMI", "SORAN(소란) _ Drawing an apple(사과 하나를 그려)", "1theK (원더케이)", "2:57"),
        hit("-aBVKubXB18", "[4K] 소란(SORAN) “사과 하나를 그려(Drawing an apple)” Band LIVE | it's Live", "it's Live", "4:05"),
        hit("umt-0NQCG9Q", "[LIVE] 소란(SORAN) - 사과 하나를 그려 | 두시탈출 컬투쇼", "SBS 컬투쇼", "3:02"),
        hit("x3s9DIh8sTM", "Drawing an apple (Cover)", "someone", "2:55"),
        hit("5jAJBQGr6VA", "SORAN 소란 - Drawing an apple [Music Bank] | KBS WORLD TV", "KBS WORLD TV", "2:58"),
        hit("vAfKLGenSAY", "SORAN - Love Affair", "SORAN - Topic", "3:30"),
    )

    @Test
    fun `the same song by the same artist is kept, its own blocked video and other takes are not`() {
        val ids = DesktopBlockedRelease.rank(searched, wanted).map { it.song.videoId }
        assertEquals(setOf("CU3QtuHIpS8", "uuATHgB9rMI"), ids.toSet())
    }

    @Test
    fun `a music video comes before a special clip`() {
        val mv = hit("uuATHgB9rMI", "[MV] SORAN(소란) _ Drawing an apple(사과 하나를 그려)", "1theK (원더케이)", "2:57")
        val ids = DesktopBlockedRelease.rank(listOf(searched[1], mv), wanted).map { it.song.videoId }
        assertEquals(listOf("uuATHgB9rMI", "CU3QtuHIpS8"), ids)
    }

    @Test
    fun `an official upload comes before a fan's lyric copy, however close its length`() {
        val lyrics = hit("x3s9DIh8sTM", "소란(SORAN) - 사과 하나를 그려 Drawing an apple [Lyrics/가사]", "fan", "2:54")
        val mv = hit("uuATHgB9rMI", "SORAN(소란) _ Drawing an apple(사과 하나를 그려)", "1theK (원더케이)", "2:57", official = true)
        assertEquals(listOf("uuATHgB9rMI", "x3s9DIh8sTM"), DesktopBlockedRelease.rank(listOf(lyrics, mv), wanted).map { it.song.videoId })
        val unverifiedMv = mv.copy(verifiedChannel = false)
        assertEquals(listOf("uuATHgB9rMI", "x3s9DIh8sTM"), DesktopBlockedRelease.rank(listOf(lyrics, unverifiedMv), wanted).map { it.song.videoId })
    }

    @Test
    fun `a song that is itself a live take may match live uploads`() {
        val live = wanted.copy(title = "Drawing an apple (Live)")
        val ids = DesktopBlockedRelease.rank(searched, live.copy(seconds = 240)).map { it.song.videoId }
        assertTrue("-aBVKubXB18" in ids)
    }

    @Test
    fun `nothing is guessed without a title or an artist`() {
        assertEquals(emptyList(), DesktopBlockedRelease.rank(searched, wanted.copy(artists = emptyList())))
        assertEquals(emptyList(), DesktopBlockedRelease.rank(searched, wanted.copy(title = " ")))
    }

    @Test
    fun `what is looked for comes from the blocked video's own details first`() {
        val song = Song(videoId = "hN03rjYRDyA", title = "Drawing an apple", artist = "SORAN, Someone", thumbnailUrl = null, durationText = "3:00")
        val recording = RegularYouTubeParser.Recording("Drawing an apple", "SORAN - Topic", "UC4L6WFGEpPmhOPPjZggDy1w", 174)
        val fromVideo = DesktopBlockedRelease.wantedOf(song, recording)
        assertEquals(listOf("SORAN", "Someone", "SORAN, Someone"), fromVideo.artists)
        assertEquals(174, fromVideo.seconds)
        assertEquals(setOf("hN03rjYRDyA"), fromVideo.excluded)
        assertEquals(180, DesktopBlockedRelease.wantedOf(song, null).seconds)
        assertEquals(listOf("Drawing an apple SORAN"), DesktopBlockedRelease.queriesFor(fromVideo))
    }

    @Test
    fun `a probe tells blocked from playable from neither`() {
        fun probe(json: String) = DesktopBlockedRelease.readProbe(Json.parseToJsonElement(json).jsonObject)
        val details = """"videoDetails":{"videoId":"x","title":"Drawing an apple","author":"SORAN - Topic","channelId":"UC1","lengthSeconds":"174"}"""
        val blocked = probe("""{"playabilityStatus":{"status":"UNPLAYABLE","reason":"Video unavailable"},$details}""")
        assertTrue(blocked.blocked)
        assertFalse(blocked.plays)
        assertEquals(174, blocked.recording?.seconds)
        val plays = probe(
            """{"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[
              {"itag":140,"url":"https://r1.googlevideo.com/x","mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","bitrate":130000}]},$details}""",
        )
        assertTrue(plays.plays)
        assertFalse(plays.blocked)
        val ageGated = probe("""{"playabilityStatus":{"status":"LOGIN_REQUIRED"}}""")
        assertFalse(ageGated.blocked)
        assertFalse(ageGated.plays)
        assertNull(ageGated.recording)
    }

    @Test
    fun `lengths read as YouTube writes them`() {
        assertEquals(174, DesktopBlockedRelease.secondsOf("2:54"))
        assertEquals(3_723, DesktopBlockedRelease.secondsOf("1:02:03"))
        assertNull(DesktopBlockedRelease.secondsOf("live"))
        assertNull(DesktopBlockedRelease.secondsOf("1:2:3:4"))
    }
}
