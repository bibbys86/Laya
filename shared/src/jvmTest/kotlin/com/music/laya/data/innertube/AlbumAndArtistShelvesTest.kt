package com.music.laya.data.innertube

import com.music.laya.data.model.HomeShelf
import com.music.laya.data.model.ShelfItem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AlbumAndArtistShelvesTest {
    @Test
    fun albumVersionsKeepSeparateIdsAndExplicitBadge() {
        val response = json("""
            {"contents":{"twoColumnBrowseResultsRenderer":{"secondaryContents":{
                "sectionListRenderer":{"contents":[
                    ${carousel("Other versions", "MEDIUM", card("MPRE_current"), card("MPRE_alt"),
                        card("MPRE_explicit", explicit = true), card("MPRE_alt"))},
                    ${carousel("Releases for you", "SMALL", card("MPRE_unrelated"))}
                ]}
            }}}}
        """)

        val versions = InnertubeParser.parseAlbumVersions(response, "MPRE_current")

        assertEquals(listOf("MPRE_alt", "MPRE_explicit"), versions.map { it.browseId })
        assertEquals(listOf(false, true), versions.map { it.isExplicit })
    }

    @Test
    fun artistShelfRetainsEndpointAndOwnContinuation() {
        val response = json("""
            {"contents":{"twoColumnBrowseResultsRenderer":{"secondaryContents":{
                "sectionListRenderer":{"contents":[{"musicCarouselShelfRenderer":{
                    "header":{"musicCarouselShelfBasicHeaderRenderer":{
                        "title":{"runs":[{"text":"Singles & EPs"}]},
                        "moreContentButton":{"buttonRenderer":{"navigationEndpoint":{"browseEndpoint":{
                            "browseId":"MPADUCexample","params":"singles-only"
                        }}}}
                    }},
                    "contents":[${card("MPRE_preview")}],
                    "continuations":[{"nextContinuationData":{"continuation":"preview-next"}}]
                }}]}
            }}}}
        """)

        val shelf = InnertubeParser.parseArtistPage(response).sections.single()

        assertEquals("MPADUCexample", shelf.moreBrowseId)
        assertEquals("singles-only", shelf.moreParams)
        assertEquals("preview-next", shelf.continuation)
    }

    @Test
    fun morePageUsesTheMatchingGridAndKeepsItsCursor() {
        val shelf = HomeShelf("Albums", listOf(ShelfItem("Album", "", null, null, "MPRE_preview")))
        val response = artistLanding("""
            ${grid("Albums", "unrelated-next", card("MPRE_unrelated"))},
            ${grid("Albums", "album-next", card("MPRE_preview"), card("MPRE_more"))},
            ${grid("Related releases", "other-next", card("MPRE_suggested"))}
        """)

        val page = InnertubeParser.parseArtistShelfPage(response, shelf)

        assertEquals(listOf("MPRE_preview", "MPRE_more"), page.items.map { it.browseId })
        assertEquals("album-next", page.continuation)
        assertTrue(InnertubeParser.parseArtistShelfPage(
            artistLanding(grid("Albums", "unrelated-next", card("MPRE_unrelated"))), shelf,
        ).items.isEmpty())
    }

    @Test
    fun artistContinuationAcceptsGridAndAppendShapes() {
        val gridPage = json("""
            {"continuationContents":{"gridContinuation":{
                "items":[${card("MPRE_more")}],
                "continuations":[{"nextContinuationData":{"continuation":"grid-next"}}]
            }}}
        """)
        val appendPage = json("""
            {"onResponseReceivedActions":[{"appendContinuationItemsAction":{"continuationItems":[
                ${card("UC_related")}, {"continuationItemRenderer":{"continuationEndpoint":{
                    "continuationCommand":{"token":"related-next"}
                }}}
            ]}}]}
        """)

        val albums = InnertubeParser.parseArtistShelfContinuation(gridPage)
        val related = InnertubeParser.parseArtistShelfContinuation(appendPage)

        assertEquals("MPRE_more", albums.items.single().browseId)
        assertEquals("grid-next", albums.continuation)
        assertEquals("UC_related", related.items.single().browseId)
        assertEquals("related-next", related.continuation)
    }

    private fun carousel(title: String, size: String, vararg cards: String) = """
        {"musicCarouselShelfRenderer":{
            "itemSize":"COLLECTION_STYLE_ITEM_SIZE_$size",
            "header":{"musicCarouselShelfBasicHeaderRenderer":{"title":{"runs":[{"text":"$title"}]}}},
            "contents":[${cards.joinToString()}]
        }}
    """

    private fun grid(title: String, token: String, vararg cards: String) = """
        {"gridRenderer":{
            "header":{"gridHeaderRenderer":{"title":{"runs":[{"text":"$title"}]}}},
            "items":[${cards.joinToString()}],
            "continuations":[{"nextContinuationData":{"continuation":"$token"}}]
        }}
    """

    private fun card(id: String, explicit: Boolean = false): String {
        val badge = if (explicit) ""","subtitleBadges":[{"musicInlineBadgeRenderer":{"icon":{"iconType":"MUSIC_EXPLICIT_BADGE"}}}]""" else ""
        return """
            {"musicTwoRowItemRenderer":{
                "title":{"runs":[{"text":"Release","navigationEndpoint":{"browseEndpoint":{"browseId":"$id"}}}]}
                $badge
            }}
        """
    }

    private fun artistLanding(sections: String) = json("""
        {"contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{
            "sectionListRenderer":{"contents":[$sections]}
        }}}]}}}
    """)

    private fun json(source: String) = Json.parseToJsonElement(source).jsonObject
}
