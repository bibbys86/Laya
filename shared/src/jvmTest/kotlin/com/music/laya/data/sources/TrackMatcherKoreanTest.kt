package com.music.laya.data.sources

import com.music.laya.data.model.Song
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Korean titles against a lossless catalogue, as the addon search actually answers them. */
class TrackMatcherKoreanTest {

    private fun song(id: String, title: String, artist: String, duration: String? = null) =
        Song(videoId = id, title = title, artist = artist, thumbnailUrl = null, durationText = duration)

    private fun best(candidate: Song, target: Song) =
        TrackMatcher.best(listOf(candidate), TrackMatcher.targetOf(target))

    @Test
    fun aKoreanOnlyTitleIsSearchedForAndMatched() {
        val target = song("yt", "웃으며", "임재현, 문성욱", "5:10")
        val queries = TrackMatcher.queries(TrackMatcher.targetOf(target))
        assertTrue(queries.contains("웃으며"), "queries=$queries")
        // The catalogue romanises the credit; title and runtime carry it.
        val row = song("addon:1", "웃으며 (With a smile)", "Lim Jae Hyun, Moon Seong Wook", "5:10")
        assertNotNull(best(row, target))
    }

    @Test
    fun aTitleInBothLanguagesMeetsEitherFiling() {
        val target = song("yt", "Good day (좋은 날)", "IU", "3:54")
        assertNotNull(best(song("a", "좋은 날 (Good day)", "IU", "3:54"), target))
        assertNotNull(best(song("b", "좋은 날", "IU", "3:54"), target))
        assertNotNull(best(song("c", "Good Day", "IU", "3:55"), target))
        // And the other way round: the Korean title asked for, the catalogue carrying both.
        assertNotNull(best(song("d", "Through the Night (밤편지)", "IU", "4:13"), song("yt2", "밤편지", "IU", "4:13")))
    }

    @Test
    fun theKoreanBracketIsAskedForToo() {
        val queries = TrackMatcher.queries(TrackMatcher.targetOf(song("yt", "Through the Night (밤편지)", "IU")))
        assertEquals(listOf("through the night iu", "through the night", "밤편지"), queries)
    }

    @Test
    fun aDifferentSongOrTakeIsStillRefused() {
        val target = song("yt", "좋은 날", "IU", "3:54")
        assertNull(best(song("a", "좋은 사람", "Toy", "4:29"), target))
        assertNull(best(song("b", "좋은 날 (Live)", "IU", "3:58"), target))
        // A credit in brackets is not another name for the title.
        assertNull(best(song("c", "Palette", "IU", "3:37"), song("yt", "Square (feat. Palette)", "IU", "3:37")))
    }

    /** A Korean album's backing track carries the title, the credit and the runtime: only its mark tells it apart. */
    @Test
    fun aKoreanBackingTrackIsNotTheSong() {
        val target = song("yt", "좋은 날", "아이유", "3:54")
        for (title in listOf("좋은 날 (Inst.)", "좋은 날 (MR)", "좋은 날 (MR Ver.)", "좋은 날 (반주)", "좋은 날 (Instrumental)",
            "좋은 날 Inst.", "좋은 날 - Inst.")) {
            assertNull(best(song("mr", title, "아이유", "3:54"), target), title)
        }
        // Through the bracketed translation (the fork's alias) too.
        assertNull(best(song("mr", "좋은 날 (Inst.)", "IU", "3:54"), song("yt", "Good day (좋은 날)", "IU", "3:54")))
        // The vocal one still wins over its twin, whichever the catalogue lists first.
        val ranked = TrackMatcher.ranked(
            listOf(song("mr", "좋은 날 (Inst.)", "아이유", "3:54"), song("vocal", "좋은 날", "아이유", "3:54")),
            TrackMatcher.targetOf(target),
        )
        assertEquals(listOf("vocal"), ranked.map { it.videoId })
    }

    @Test
    fun anInstrumentalAskedForMeetsItsOtherSpellings() {
        val target = song("yt", "좋은 날 (Inst.)", "아이유", "3:54")
        assertNotNull(best(song("a", "좋은 날 (Instrumental)", "IU", "3:54"), target))
        assertNotNull(best(song("b", "좋은 날 (MR)", "아이유", "3:54"), target))
        assertNull(best(song("c", "좋은 날", "아이유", "3:54"), target))
    }

    @Test
    fun aTitleThatStartsWithMrIsStillTheSong() {
        assertNotNull(best(song("a", "Mr. Chu (On Stage)", "Apink", "3:24"), song("yt", "Mr. Chu (On Stage)", "에이핑크", "3:24")))
        assertNotNull(best(song("b", "Mr. Simple", "SUPER JUNIOR", "3:58"), song("yt", "미스터 심플 (Mr. Simple)", "SUPER JUNIOR", "3:58")))
        assertNotNull(best(song("c", "MR. CHU", "Apink", "3:24"), song("yt", "MR. CHU", "Apink", "3:24")))
    }

    @Test
    fun aHangulCreditMeetsItsRomanisation() {
        assertTrue(TrackMatcher.sharesArtist("임재현", "Lim Jae Hyun"))
        assertTrue(TrackMatcher.sharesArtist("임재현, 문성욱", "Lim Jae Hyun, Moon Seong Wook"))
        assertTrue(TrackMatcher.sharesArtist("문성욱", "Moon Seong Wook"))
        assertTrue(TrackMatcher.sharesArtist("박효신", "Park Hyo Shin"))
        assertTrue(TrackMatcher.sharesArtist("양희은", "Yang Hee Eun"))
        assertTrue(TrackMatcher.sharesArtist("장윤정", "Jang Yoon-Jeong"))
        assertTrue(TrackMatcher.sharesArtist("임재현", "Jaehyun Lim"))
        assertTrue(!TrackMatcher.sharesArtist("임재현", "Park Hyo Shin"))
        assertTrue(!TrackMatcher.sharesArtist("임재현", "Hickee"))
        // Without a runtime to vouch, the romanised credit now carries the match.
        val target = song("yt", "사랑에 연습이 있었다면", "임재현")
        assertNotNull(best(song("a", "사랑에 연습이 있었다면 (If there was practice in love)", "Lim Jae Hyun", "4:16"), target))
    }
}
