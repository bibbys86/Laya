package com.music.laya.playback

import com.music.laya.data.model.Song
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutoplayDeduplicationTest {
    private fun song(id: String, title: String, artist: String, length: String = "3:12") =
        Song(id, title, artist, null, durationText = length)

    private fun same(a: Song, b: Song) = QueueBuilder.isSameRecording(a, b, matchAlternateCredits = true)

    @Test
    fun matchesHangulAndLatinCreditsWhenTitlesAndLengthsAgree() {
        val audio = song("audio", "지금부터", "Hebi")
        val upload = song("upload", "헤비 - 지금부터 (Official Video)", "헤비")
        assertEquals(listOf(audio), QueueBuilder.extend(emptyList(), listOf(audio, upload), 30, matchAlternateCredits = true))
        assertFalse(same(audio, upload.copy(durationText = "4:05")))
    }

    @Test
    fun usesChannelMetadataToConfirmAlternateCredits() {
        val audio = song("audio", "지금부터", "Hebi").copy(artistId = "same-channel")
        val upload = song("upload", "지금부터 [Official Video]", "Another spelling").copy(artistId = "same-channel")
        assertTrue(same(audio, upload))
    }

    @Test
    fun preservesLiveCoverAndRemixEditionsEvenForTheSameArtist() {
        val audio = song("audio", "Track", "Artist")
        val alternatives = listOf("[Live]", "(Cover)", " - Remix", "(Acoustic)", "[라이브]")
        for (version in alternatives) {
            assertFalse(same(audio, audio.copy(videoId = version, title = "Track $version")))
        }
    }

    @Test
    fun deduplicatesPersonaCreditsAcrossBatchesWithoutDroppingAnActualCover() = runBlocking {
        val audio = song("persona-audio", "It’s Going Down Now", "Azumi Takahashi, Lotus Juice 및 ATLUS Sound Team")
        val video = song("persona-video", "Its Going Down Now (Official Video)", "Lotus Juice & ATLUS Sound Team", "3:16")
            .copy(albumName = "Persona 3 Reload", thumbnailUrl = "other-art", isVideo = true)
        val remaster = audio.copy(videoId = "new-album", title = "It’s Going Down Now (2025 Remaster)")
        val cover = audio.copy(videoId = "cover", title = "It’s Going Down Now [Cover]", isVideo = true)
        val seed = song("seed", "Different song", "Different artist")
        assertTrue(same(audio, video))
        assertTrue(same(audio, remaster))
        assertFalse(same(audio, cover))
        assertEquals(listOf(seed, cover), QueueBuilder.extendAutoplay(listOf(audio), listOf(seed, video), 30) {
            listOf(audio, remaster, cover)
        })
    }

    @Test
    fun matchingTitlesWithoutAConfirmedArtistKeepBothTracks() {
        val track = song("first", "Intro", "")
        assertFalse(same(track, track.copy(videoId = "second", artist = "A different artist")))
    }

    @Test
    fun keepsThirtyDistinctRecommendationsWhenAvailable() {
        val candidates = (1..35).map { song("a$it", "Song $it", "Artist $it") }
        assertEquals(30, QueueBuilder.extend(emptyList(), candidates, 30).size)
    }

    @Test
    fun onlyLargerQueuesFetchAnAdditionalBatchWhenTheFirstIsShort() = runBlocking {
        val candidates = (1..35).map { song("a$it", "Song $it", "Artist $it") }
        val first = candidates.take(10)
        var fetchedMore = false
        assertEquals(first, QueueBuilder.extendAutoplay(emptyList(), first, 10) {
            fetchedMore = true
            emptyList()
        })
        assertFalse(fetchedMore)
        val extended = QueueBuilder.extendAutoplay(emptyList(), first, 30) { seed ->
            assertEquals(first.last(), seed)
            candidates.drop(8)
        }
        assertEquals(candidates.take(30), extended)
    }
}
