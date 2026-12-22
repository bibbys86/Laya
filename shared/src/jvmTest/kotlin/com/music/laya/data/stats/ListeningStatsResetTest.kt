package com.music.laya.data.stats

import com.music.laya.data.model.Song
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ListeningStatsResetTest {
    @Test
    fun clearsDiskAndPendingWritesThenRecordsNewListening() = runBlocking {
        val directory = Files.createTempDirectory("listening-reset")
        ListeningStats.init(directory.toString().toPath())
        try {
            val old = Song("before-reset", "Before", "Artist", null)
            ListeningStats.record(old, 60_000, countsAsPlay = true)
            assertEquals(listOf(old.videoId), ListeningStats.summary(ReplayPeriod.ALL_TIME).songs.map { it.song.videoId })
            ListeningStats.record(old, 30_000, countsAsPlay = true)
            ListeningStats.flush()

            ListeningStats.reset()

            assertTrue(ListeningStats.months().isEmpty())
            assertTrue(ListeningStats.summary(ReplayPeriod.ALL_TIME).isEmpty)
            val fresh = Song("after-reset", "After", "Artist", null)
            ListeningStats.record(fresh, 60_000, countsAsPlay = true)
            assertEquals(listOf(fresh.videoId), ListeningStats.summary(ReplayPeriod.ALL_TIME).songs.map { it.song.videoId })
            assertEquals(listOf(fresh.videoId), ListeningStats.exportAll().flatMap { it.tracks }.map { it.id })
        } finally {
            ListeningStats.reset()
            Files.deleteIfExists(directory)
        }
    }
}
