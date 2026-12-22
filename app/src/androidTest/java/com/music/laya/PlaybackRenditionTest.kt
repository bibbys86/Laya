package com.music.laya

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.music.laya.playback.replaceCurrentRendition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(AndroidJUnit4::class)
class PlaybackRenditionTest {
    @Test
    fun upgradingAndRestoringTheMiddleTrackKeepRepeatOneOnThatTrack() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val audio = File.createTempFile("rendition-", ".wav", context.cacheDir)
        val pcmBytes = 8_000 * 2 * 10
        audio.writeBytes(ByteBuffer.allocate(44 + pcmBytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + pcmBytes)
            put("WAVEfmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(8_000)
            putInt(16_000)
            putShort(2)
            putShort(16)
            put("data".toByteArray())
            putInt(pcmBytes)
        }.array())
        fun item(id: String, version: String) = MediaItem.Builder()
            .setMediaId(id)
            .setUri("file://${audio.absolutePath}?version=$version")
            .build()
        val first = item("first", "original")
        val original = item("current", "original")
        val upgraded = item("current", "upgraded")
        val last = item("last", "original")
        val player = withContext(Dispatchers.Main) { ExoPlayer.Builder(context).build() }
        try {
            withContext(Dispatchers.Main) {
                player.repeatMode = Player.REPEAT_MODE_ONE
                player.setMediaItems(listOf(first, original, last), 1, 3_000)
                player.prepare()
            }
            withTimeout(10_000) {
                while (withContext(Dispatchers.Main) { player.playbackState != Player.STATE_READY }) delay(20)
            }
            withContext(Dispatchers.Main) {
                val transitions = mutableListOf<String?>()
                player.addListener(object : Player.Listener {
                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        transitions += mediaItem?.mediaId
                    }
                })
                for (rendition in listOf(upgraded, original)) {
                    assertTrue(player.replaceCurrentRendition(rendition, 3_000))
                    assertEquals(listOf(first, rendition, last), (0 until player.mediaItemCount).map(player::getMediaItemAt))
                    assertEquals(1, player.currentMediaItemIndex)
                    assertEquals(3_000L, player.currentPosition)
                    assertEquals(Player.REPEAT_MODE_ONE, player.repeatMode)
                }
                assertTrue(transitions.isNotEmpty())
                assertTrue(transitions.all { it == "current" })
            }
        } finally {
            withContext(Dispatchers.Main) { player.release() }
            audio.delete()
        }
    }
}
