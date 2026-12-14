package com.music.laya.data.innertube

import com.metrolist.innertubex.models.YouTubeClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RegularYouTubeParserTest {
    private fun obj(raw: String) = Json.parseToJsonElement(raw).jsonObject

    @Test fun directPlaylistIdClassifiesSpecialAndUserLists() {
        assertEquals(RegularYouTubeParser.LIKED_MUSIC, RegularYouTubeParser.directPlaylistId("VLLM"))
        assertEquals(RegularYouTubeParser.LIKED_MUSIC, RegularYouTubeParser.directPlaylistId("VLLL"))
        assertNull(RegularYouTubeParser.directPlaylistId("VLWL"))
        assertNull(RegularYouTubeParser.directPlaylistId("VLRD12345"))
        assertNull(RegularYouTubeParser.directPlaylistId("VLOLAK5uy_abc"))
        assertEquals(
            "${RegularYouTubeParser.PLAYLIST_PREFIX}PLabc123",
            RegularYouTubeParser.directPlaylistId("VLPLabc123"),
        )
    }

    @Test fun recordingMatchesSameReleaseAndNearMatchWithinWindow() {
        val original = RegularYouTubeParser.Recording("밤편지 (Through the Night)", "IU - Topic", "UC123", 253)
        val aliases = RegularYouTubeParser.titleAliases(original.title)
        val reupload = RegularYouTubeParser.Recording("Through the Night (밤편지)", "IU - Topic", "UC123", 253)
        val officialMv = RegularYouTubeParser.Recording("[MV] IU - 밤편지 (Through the Night)", "IU", "UC999", 268)
        val tooLong = RegularYouTubeParser.Recording("[MV] IU - 밤편지 (Through the Night)", "IU", "UC999", 320)

        assertTrue(original.isSameRelease(reupload, aliases))
        assertTrue(original.isNearMatch(officialMv, aliases, "IU"))
        assertFalse(original.isNearMatch(tooLong, aliases, "IU"))
    }

    @Test fun pickAdaptiveAudioRespectsQualityAndRejectsNonGoogleVideoHosts() {
        val response = obj(
            """
            {
              "videoDetails": {
                "videoId": "abcdefghijk",
                "channelId": "UC1234567890123456789012",
                "author": "IU - Topic"
              },
              "streamingData": {
                "adaptiveFormats": [
                  {
                    "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                    "averageBitrate": "64000",
                    "contentLength": "1000",
                    "url": "https://rr1---sn.googlevideo.com/videoplayback?itag=139"
                  },
                  {
                    "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                    "averageBitrate": "128000",
                    "contentLength": "2000",
                    "url": "https://rr1---sn.googlevideo.com/videoplayback?itag=140"
                  },
                  {
                    "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                    "averageBitrate": "256000",
                    "contentLength": "3000",
                    "url": "https://evil.example.com/videoplayback?itag=141"
                  }
                ]
              }
            }
            """.trimIndent(),
        )

        val high = RegularYouTubeParser.pickAdaptiveAudio(response, lowQuality = false, YouTubeClient.VISIONOS_0_1)
        val low = RegularYouTubeParser.pickAdaptiveAudio(response, lowQuality = true, YouTubeClient.VISIONOS_0_1)

        assertEquals(128, high?.kbps)
        assertEquals("UC1234567890123456789012", high?.channelId)
        assertEquals(64, low?.kbps)
    }

    @Test fun searchHitsAndAlbumsInExtractTracksBadgesAndReleasePlaylists() {
        val response = obj(
            """
            {
              "contents": [
                {
                  "videoRenderer": {
                    "videoId": "dQw4w9WgXcQ",
                    "title": { "simpleText": "Never Gonna Give You Up" },
                    "lengthText": { "simpleText": "3:33" },
                    "ownerText": {
                      "runs": [
                        {
                          "text": "Rick Astley",
                          "navigationEndpoint": {
                            "browseEndpoint": { "browseId": "UCuAXFkgsw1L7xaCfnd5JJOw" }
                          }
                        }
                      ]
                    },
                    "ownerBadges": [
                      { "metadataBadgeRenderer": { "style": "BADGE_STYLE_TYPE_VERIFIED_ARTIST" } }
                    ],
                    "thumbnail": { "thumbnails": [{ "url": "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg" }] },
                    "musicVideoType": "MUSIC_VIDEO_TYPE_OMV"
                  }
                },
                {
                  "playlistRenderer": {
                    "playlistId": "OLAK5uy_example123",
                    "title": { "simpleText": "Album - Whenever You Need Somebody" },
                    "shortBylineText": { "simpleText": "Album • Rick Astley" },
                    "thumbnails": [{ "url": "https://lh3.googleusercontent.com/art" }]
                  }
                }
              ]
            }
            """.trimIndent(),
        )

        val hits = RegularYouTubeParser.searchHits(response)
        assertEquals(1, hits.size)
        assertTrue(hits[0].officialArtist)
        assertEquals("OMV", hits[0].musicVideoType)
        assertEquals("dQw4w9WgXcQ", hits[0].song.videoId)

        val albums = RegularYouTubeParser.albumsIn(response)
        assertEquals(1, albums.size)
        assertEquals("${RegularYouTubeParser.ALBUM_PREFIX}OLAK5uy_example123", albums[0].browseId)
        assertEquals("Rick Astley", albums[0].subtitle)
    }
}
