package com.music.laya.data.innertube

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UploadStreamRecoveryTest {
    private val videoId = "privateUpload"
    private val rejected = "https://rr4---sn-test.c.youtube.com/videoplayback?example=old"
    private val fresh = "https://rr4---sn-test.c.youtube.com/videoplayback?example=new"

    @AfterTest
    fun clear() = StreamResolver.forgetResolved()

    @Test
    fun cdnRefusalEvictsTheCachedUploadStream() {
        cache(rejected)
        StreamResolver.onPlaybackRefused(rejected, 403)
        assertFalse(isCached())
    }

    @Test
    fun failureOfAnOldAddressKeepsTheFreshOne() {
        cache(rejected)
        cache(fresh)
        StreamResolver.onPlaybackRefused(rejected, 403)
        assertTrue(isCached())
    }

    @Test
    fun aTransientResponseKeepsTheCachedUploadStream() {
        cache(fresh)
        StreamResolver.onPlaybackRefused(fresh, 503)
        assertTrue(isCached())
    }

    private fun cache(url: String) {
        // Seed the resolver's cache without making a signed-in network request.
        StreamResolver::class.java.getDeclaredMethod("remember", String::class.java, String::class.java)
            .apply { isAccessible = true }
            .invoke(StreamResolver, videoId, url)
    }

    private fun isCached(): Boolean {
        val cache = StreamResolver::class.java.getDeclaredField("recent")
            .apply { isAccessible = true }
            .get(StreamResolver) as Map<*, *>
        return cache.containsKey(videoId)
    }
}
