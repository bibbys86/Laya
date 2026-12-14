package com.music.laya.data.sources

import com.music.laya.data.model.Song
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/**
 * A skip to a track whose patient lookup is still running joins that lookup instead of searching again,
 * and gets the first lossless answer without waiting on a source that never replies.
 */
class SourceResolverWarmUpTest {

    private class FakeSource(
        override val configId: String,
        private val answerAfterMs: Long,
        private val song: Song,
    ) : MusicSource {
        override val kind = SourceKind.ADDON
        override val displayName = configId
        var searches = 0
        override suspend fun health(): SourceHealth = error("unused")
        override suspend fun search(query: String, limit: Int, waitForAll: Boolean, request: StreamRequest?): List<Song> {
            searches++
            delay(answerAfterMs)
            return listOf(song)
        }
        override suspend fun stream(trackId: String, request: StreamRequest): SourceStream =
            SourceStream(url = "https://$configId.example/$trackId.flac", format = StreamFormat(codec = "flac", bitDepth = 16))
    }

    private fun song(id: String) = Song(videoId = id, title = "Good Day", artist = "IU", thumbnailUrl = null, durationText = "3:53")

    @Test
    fun skipJoinsTheRunningLookupAndTakesTheFirstLosslessAnswer() = runBlocking {
        val target = TrackMatcher.Target(title = "Good Day", artist = "IU", durationSec = 233)
        val fast = FakeSource("fast-${System.nanoTime()}", answerAfterMs = 300, song = song("a1"))
        val hung = FakeSource("hung-${System.nanoTime()}", answerAfterMs = 60_000, song = song("b1"))
        val ranked = listOf(hung, fast)

        // Read-ahead starts the patient lookup, then the listener skips to the track: its caller is cancelled.
        val readAhead = launch { SourceResolver.warmUpFor(ranked, target, StreamRequest.Lossless).result.await() }
        delay(50)
        readAhead.cancel()

        val warm = assertNotNull(SourceResolver.joinableWarmUp(ranked, target, StreamRequest.Lossless), "the lookup outlives its caller")
        val started = TimeSource.Monotonic.markNow()
        val joined = withTimeout(5_000) { SourceResolver.awaitWarmUp(warm) }
        val waited = started.elapsedNow().inWholeMilliseconds

        assertNotNull(joined)
        assertEquals(fast.configId, joined.first.configId)
        assertEquals("flac", joined.second.format.codec)
        assertTrue(waited < 2_000, "joined in ${waited}ms; must not wait for the source that never answers")
        // Asking again for the same track reuses the same search rather than starting one.
        SourceResolver.warmUpFor(ranked, target, StreamRequest.Lossless)
        assertEquals(1, fast.searches, "one search for the track, not one per caller")
        assertEquals(1, hung.searches)
    }

    @Test
    fun aFinishedLookupIsReusedAtOnce() = runBlocking {
        val target = TrackMatcher.Target(title = "Good Day", artist = "IU", durationSec = 233)
        val fast = FakeSource("done-${System.nanoTime()}", answerAfterMs = 100, song = song("c1"))
        val ranked = listOf(fast)
        SourceResolver.warmUpFor(ranked, target, StreamRequest.Lossless).result.await()

        val warm = assertNotNull(SourceResolver.joinableWarmUp(ranked, target, StreamRequest.Lossless))
        val started = TimeSource.Monotonic.markNow()
        assertNotNull(SourceResolver.awaitWarmUp(warm))
        assertTrue(started.elapsedNow().inWholeMilliseconds < 50)
        assertEquals(1, fast.searches)
    }

    @Test
    fun underSourcePriorityAJoinerWaitsTheGraceForTheHigherRankedSource() = runBlocking {
        val target = TrackMatcher.Target(title = "Good Day", artist = "IU", durationSec = 233)
        // The top source lands 80ms after the lower one, well inside SOURCE_ORDER_GRACE_MS (250ms):
        // a tighter gap failed under a loaded full-suite run.
        val top = FakeSource("top-${System.nanoTime()}", answerAfterMs = 180, song = song("d1"))
        val low = FakeSource("low-${System.nanoTime()}", answerAfterMs = 100, song = song("d2"))
        val ranked = listOf(top, low)
        SourceResolver.warmUpFor(ranked, target, StreamRequest.Lossless, respectSourceOrder = true)

        val warm = assertNotNull(SourceResolver.joinableWarmUp(ranked, target, StreamRequest.Lossless, respectSourceOrder = true))
        val joined = withTimeout(5_000) { SourceResolver.awaitWarmUp(warm) }

        assertNotNull(joined)
        assertEquals(top.configId, joined.first.configId, "the higher-ranked lossless answer, within the grace")
    }

    @Test
    fun underSourcePriorityAHungHigherSourceCostsOnlyTheGrace() = runBlocking {
        val target = TrackMatcher.Target(title = "Good Day", artist = "IU", durationSec = 233)
        val hung = FakeSource("hung-top-${System.nanoTime()}", answerAfterMs = 60_000, song = song("e1"))
        val low = FakeSource("low2-${System.nanoTime()}", answerAfterMs = 150, song = song("e2"))
        val ranked = listOf(hung, low)
        SourceResolver.warmUpFor(ranked, target, StreamRequest.Lossless, respectSourceOrder = true)

        val warm = assertNotNull(SourceResolver.joinableWarmUp(ranked, target, StreamRequest.Lossless, respectSourceOrder = true))
        val started = TimeSource.Monotonic.markNow()
        val joined = withTimeout(5_000) { SourceResolver.awaitWarmUp(warm) }
        val waited = started.elapsedNow().inWholeMilliseconds

        assertEquals(low.configId, assertNotNull(joined).first.configId)
        assertTrue(waited < 2_000, "joined in ${waited}ms; must not wait for the source that never answers")
    }

    @Test
    fun aLookupWithoutSourcePriorityIsNotJoinedByOneWithIt(): Unit = runBlocking {
        val target = TrackMatcher.Target(title = "Good Day", artist = "IU", durationSec = 233)
        val fast = FakeSource("plain-${System.nanoTime()}", answerAfterMs = 100, song = song("f1"))
        val ranked = listOf(fast)
        SourceResolver.warmUpFor(ranked, target, StreamRequest.Lossless).result.await()

        kotlin.test.assertNull(SourceResolver.joinableWarmUp(ranked, target, StreamRequest.Lossless, respectSourceOrder = true))
        assertNotNull(SourceResolver.joinableWarmUp(ranked, target, StreamRequest.Lossless))
    }
}
