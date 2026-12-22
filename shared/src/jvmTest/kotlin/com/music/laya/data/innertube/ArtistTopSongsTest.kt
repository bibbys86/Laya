package com.music.laya.data.innertube

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

class ArtistTopSongsTest {
    @Test
    fun usesBottomEndpointFromSongShelf() {
        val artist = InnertubeParser.parseArtistPage(landingPage("""
            {"musicShelfRenderer":{
                "contents":[],
                "bottomEndpoint":{"browseEndpoint":{"browseId":"unrelated"}}
            }},
            {"musicShelfRenderer":{
                "contents":[$songRow],
                "title":{"runs":[{"navigationEndpoint":{"browseEndpoint":{"browseId":"old"}}}]},
                "bottomEndpoint":{"browseEndpoint":{"browseId":"top-songs","params":"tracks-only"}}
            }}
        """))

        assertEquals(listOf("first-song"), artist.songs.map { it.videoId })
        assertEquals("top-songs", artist.moreSongsBrowseId)
        assertEquals("tracks-only", artist.moreSongsParams)
    }

    @Test
    fun findsLinkedTitleRunWhenShelfHasNoBottomEndpoint() {
        val artist = InnertubeParser.parseArtistPage(landingPage("""
            {"musicShelfRenderer":{
                "contents":[$songRow],
                "title":{"runs":[{"text":"Songs"},
                    {"text":"More","navigationEndpoint":{"browseEndpoint":{"browseId":"title-songs"}}}
                ]}
            }}
        """))

        assertEquals("title-songs", artist.moreSongsBrowseId)
    }

    private val songRow = """
        {"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"first-song"},"flexColumns":[
            {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Song"}]}}}
        ]}}
    """

    private fun landingPage(sections: String) = Json.parseToJsonElement("""
        {"contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{
            "sectionListRenderer":{"contents":[$sections]}
        }}}]}}}
    """).jsonObject
}
