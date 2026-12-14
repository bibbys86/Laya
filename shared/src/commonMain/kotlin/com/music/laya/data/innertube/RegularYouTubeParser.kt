package com.music.laya.data.innertube

import com.metrolist.innertubex.models.YouTubeClient
import com.music.laya.data.model.BrowseItem
import com.music.laya.data.model.BrowseType
import com.music.laya.data.model.ShelfItem
import com.music.laya.data.model.Song
import com.music.laya.data.model.durationMillis
import com.music.laya.platform.normalizeNfkc
import io.ktor.http.HttpHeaders
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.math.abs

/** Shared parsing, format selection, and release matching for public/regular YouTube responses. */
object RegularYouTubeParser {
    const val NEAR_MATCH_SECONDS = 25
    const val ORIGIN = "https://www.youtube.com"
    const val ARTIST_PREFIX = "youtube:artist:"
    const val LIBRARY_PLAYLISTS = "youtube:playlists"
    const val LIKED_MUSIC = "youtube:likes"
    const val PLAYLIST_PREFIX = "youtube:playlist:"
    const val ALBUM_PREFIX = "ytalbum:"
    const val MAX_ALBUMS = 6
    const val MAX_RESULTS = 30

    val videoIdPattern = Regex("[A-Za-z0-9_-]{11}")
    val playlistIdPattern = Regex("[A-Za-z0-9_-]{2,128}")

    data class Audio(
        val url: String,
        val length: Long,
        val kbps: Int,
        val mime: String,
        val profile: YouTubeClient,
        val channelId: String? = null,
        val channelName: String? = null,
    ) {
        val headers: Map<String, String> get() = mapOf(HttpHeaders.UserAgent to profile.userAgent)
    }

    data class Recording(
        val title: String,
        val author: String,
        val channel: String,
        val seconds: Int,
    ) {
        fun isSameRelease(other: Recording, expectedTitle: Set<String>): Boolean =
            channel == other.channel && author == other.author && seconds == other.seconds &&
                titleAliases(other.title) == expectedTitle

        fun isNearMatch(other: Recording, expectedTitle: Set<String>, artist: String): Boolean {
            val by = other.author.removeSuffix(" - Topic").trim()
            val sameArtist = channel == other.channel || by.equals(artist, ignoreCase = true) ||
                normalizeNfkc(by).lowercase().replace(" ", "") == normalizeNfkc(artist).lowercase().replace(" ", "")
            val sameSong = expectedTitle.all { part -> normalizeNfkc(other.title).lowercase().contains(part) }
            return sameArtist && sameSong && abs(other.seconds - seconds) <= NEAR_MATCH_SECONDS
        }
    }

    fun artistKey(name: String): String =
        normalizeNfkc(name).lowercase().trim().removeSuffix(" - topic").filter(Char::isLetterOrDigit)

    fun titleParts(title: String): List<String> =
        normalizeNfkc(title).split('(', ')', '[', ']').map { it.trim() }.filter { it.isNotEmpty() }

    fun titleAliases(title: String): Set<String> =
        titleParts(title).map { it.lowercase() }.toSet()

    fun isLibraryPlaylist(id: String): Boolean = id == LIKED_MUSIC || id.startsWith(PLAYLIST_PREFIX)

    fun isAlbumPlaylist(id: String): Boolean = id.startsWith(ALBUM_PREFIX)

    fun directPlaylistId(browseId: String): String? {
        if (!browseId.startsWith("VL")) return null
        val id = browseId.removePrefix("VL")
        return when {
            id == "LM" || id == "LL" -> LIKED_MUSIC
            id == "WL" || id.startsWith("RD") || id.startsWith("OLAK") -> null
            playlistIdPattern.matches(id) -> PLAYLIST_PREFIX + id
            else -> null
        }
    }

    fun channelVideos(page: JsonObject, id: String, name: String): List<Song> {
        val contents = page["contents"] ?: return emptyList()
        return objects(contents).mapNotNull(InnertubeParser::parseWebVideoRow)
            .filter { it.durationMillis() > 0 && (it.artistId == null || it.artistId == id) }
            .distinctBy { it.videoId }.take(MAX_RESULTS)
            .map {
                val (title, artist) = InnertubeParser.cleanVideoTitle(it.title, name)
                it.copy(title = title, artist = artist, artistId = id)
            }.toList()
    }

    fun autoplaySongs(response: JsonObject, currentId: String, seedId: String): List<Song> {
        val playlist = response.obj("contents")?.obj("twoColumnWatchNextResults")?.obj("playlist") ?: return emptyList()
        return objects(playlist).filter { it.obj("playlistPanelVideoRenderer") != null }
            .mapNotNull(InnertubeParser::parseWebVideoRow)
            .filter { it.videoId != currentId && it.videoId != seedId && it.durationMillis() in 30_000L..900_000L }
            .distinctBy { it.videoId }.take(MAX_RESULTS).toList()
    }

    fun albumsIn(response: JsonObject): List<BrowseItem> {
        val albums = linkedMapOf<String, BrowseItem>()
        fun add(id: String?, rawTitle: String?, byline: String?, art: JsonElement?) {
            if (id == null || !id.startsWith("OLAK5uy_") || id in albums || rawTitle.isNullOrBlank()) return
            val artist = byline.orEmpty().removeSuffix(" - Topic").split(" • ").map { it.trim() }
                .lastOrNull { it.isNotEmpty() && it != "앨범" && !it.equals("Album", ignoreCase = true) }.orEmpty()
            val title = rawTitle.removePrefix("Album - ").removePrefix("앨범 - ")
            albums[id] = BrowseItem(
                browseId = ALBUM_PREFIX + id,
                title = InnertubeParser.cleanVideoTitle(title, artist).first,
                subtitle = artist,
                thumbnailUrl = thumbnail(art),
                type = BrowseType.ALBUM,
            )
        }
        fun visit(node: JsonElement, depth: Int) {
            if (depth > 40 || albums.size >= MAX_ALBUMS) return
            when (node) {
                is JsonObject -> {
                    val watchCard = node.obj("universalWatchCardRenderer")
                    val legacy = node.obj("playlistRenderer")
                    val card = node.obj("lockupViewModel")
                    when {
                        watchCard != null -> {
                            val header = watchCard.obj("header")?.obj("watchCardRichHeaderRenderer")
                            val hero = watchCard.obj("callToAction")?.obj("watchCardHeroVideoRenderer")
                            add(
                                id = hero?.obj("navigationEndpoint")?.obj("watchPlaylistEndpoint")?.text("playlistId"),
                                rawTitle = header?.label("title"),
                                byline = header?.label("subtitle"),
                                art = hero?.obj("heroImage")?.obj("singleHeroImageRenderer")?.get("thumbnail"),
                            )
                            watchCard.values.forEach { visit(it, depth + 1) }
                        }
                        legacy != null -> add(
                            id = legacy.text("playlistId"),
                            rawTitle = legacy.label("title"),
                            byline = legacy.label("shortBylineText") ?: legacy.label("longBylineText"),
                            art = legacy["thumbnails"] ?: legacy["thumbnail"],
                        )
                        card != null && card.text("contentId")?.startsWith("OLAK5uy_") == true -> {
                            val metadata = card.obj("metadata")?.obj("lockupMetadataViewModel")
                            add(
                                id = card.text("contentId"),
                                rawTitle = metadata?.obj("title")?.text("content"),
                                byline = metadata?.obj("metadata")?.obj("contentMetadataViewModel")?.array("metadataRows")
                                    ?.firstOrNull()?.let { it as? JsonObject }?.array("metadataParts")
                                    ?.firstOrNull()?.let { it as? JsonObject }?.obj("text")?.text("content"),
                                art = card["contentImage"],
                            )
                        }
                        else -> node.values.forEach { visit(it, depth + 1) }
                    }
                }
                is JsonArray -> node.forEach { visit(it, depth + 1) }
                else -> Unit
            }
        }
        visit(response, 0)
        return albums.values.toList()
    }

    fun playlistCards(content: JsonElement): Sequence<ShelfItem> = objects(content).mapNotNull { row ->
        val legacy = row.obj("gridPlaylistRenderer") ?: row.obj("playlistRenderer") ?: row.obj("compactPlaylistRenderer")
        val card = row.obj("lockupViewModel")
            ?.takeIf { it.text("contentType") == "LOCKUP_CONTENT_TYPE_PLAYLIST" }
        val endpoint = legacy?.obj("navigationEndpoint")
        val id = legacy?.text("playlistId") ?: card?.text("contentId")
            ?: endpoint?.obj("watchEndpoint")?.text("playlistId")
            ?: endpoint?.obj("watchPlaylistEndpoint")?.text("playlistId")
            ?: endpoint?.obj("browseEndpoint")?.text("browseId")?.takeIf { it.startsWith("VL") }?.removePrefix("VL")
        val browseId = id?.let { directPlaylistId("VL$it") }?.takeUnless { it == LIKED_MUSIC }
            ?: return@mapNotNull null
        val metadata = card?.obj("metadata")?.obj("lockupMetadataViewModel")
        val title = legacy?.label("title") ?: metadata?.obj("title")?.text("content") ?: return@mapNotNull null
        ShelfItem(
            title = title,
            subtitle = legacy?.label("videoCountText") ?: legacy?.label("shortBylineText").orEmpty(),
            thumbnailUrl = thumbnail(legacy?.get("thumbnail") ?: legacy?.get("thumbnails") ?: card?.get("contentImage")),
            videoId = null,
            browseId = browseId,
        )
    }

    fun musicMetadata(response: JsonObject): Boolean? {
        val details = response.obj("videoDetails")
        val category = response.obj("microformat")?.obj("playerMicroformatRenderer")?.text("category")
        val type = details?.text("musicVideoType")
        return when {
            type == "MUSIC_VIDEO_TYPE_ATV" || type == "MUSIC_VIDEO_TYPE_OMV" -> true
            details?.text("author")?.endsWith(" - Topic", ignoreCase = true) == true -> true
            category != null -> category.equals("Music", ignoreCase = true)
            else -> null
        }
    }

    fun searchHits(response: JsonObject): List<RegularYouTubeSearchHit> {
        val contents = response["contents"] ?: error("YouTube search did not return results")
        val tracks = linkedMapOf<String, RegularYouTubeSearchHit>()
        fun collect(element: JsonElement, depth: Int) {
            if (depth > 32 || tracks.size >= MAX_RESULTS) return
            when (element) {
                is JsonObject -> {
                    val video = element.obj("videoRenderer")
                    if (video == null) {
                        element.values.forEach { collect(it, depth + 1) }
                    } else {
                        val id = video.text("videoId")?.takeIf(videoIdPattern::matches) ?: return
                        val title = video.label("title") ?: return
                        val duration = video.label("lengthText") ?: return
                        val byline = video.obj("ownerText") ?: video.obj("shortBylineText")
                        val thumb = video.obj("thumbnail")?.array("thumbnails")?.lastOrNull() as? JsonObject
                        val (cleanTitle, cleanArtist) = InnertubeParser.cleanVideoTitle(
                            title, video.label("ownerText") ?: video.label("shortBylineText").orEmpty(),
                        )
                        val song = Song(
                            videoId = id,
                            title = cleanTitle,
                            artist = cleanArtist,
                            artistId = byline?.array("runs").orEmpty().firstNotNullOfOrNull {
                                (it as? JsonObject)?.obj("navigationEndpoint")?.obj("browseEndpoint")
                                    ?.text("browseId")?.takeIf(InnertubeParser::isYouTubeChannelId)
                            },
                            thumbnailUrl = thumb?.text("url")?.takeIf { it.startsWith("https://") },
                            durationText = duration,
                            isRegularYouTube = true,
                        )
                        val badges = video["ownerBadges"]?.let { objects(it) }.orEmpty()
                            .mapNotNull { it.obj("metadataBadgeRenderer") }.toList()
                        val officialArtist = badges.any {
                            it.text("style") == "BADGE_STYLE_TYPE_VERIFIED_ARTIST" ||
                                it.obj("icon")?.text("iconType") == "OFFICIAL_ARTIST_BADGE"
                        }
                        tracks[id] = RegularYouTubeSearchHit(
                            song = song,
                            officialArtist = officialArtist,
                            verifiedChannel = badges.any { it.text("style") == "BADGE_STYLE_TYPE_VERIFIED" },
                            musicVideoType = video.text("musicVideoType")?.removePrefix("MUSIC_VIDEO_TYPE_"),
                        )
                    }
                }
                is JsonArray -> element.forEach { collect(it, depth + 1) }
                else -> Unit
            }
        }
        collect(contents, 0)
        return tracks.values.toList()
    }

    fun readAudio(format: JsonObject, mime: String, profile: YouTubeClient): Audio? {
        val declared = format.text("mimeType") ?: return null
        if (declared.substringBefore(';') != mime || "mp4a" !in declared) return null
        val raw = format.text("url") ?: return null
        val url = runCatching { Url(raw) }.getOrNull() ?: return null
        if (url.protocol != URLProtocol.HTTPS || !url.host.endsWith(".googlevideo.com")) return null
        val bitrate = if (mime == "audio/mp4") {
            format.text("averageBitrate")?.toIntOrNull() ?: format.text("bitrate")?.toIntOrNull() ?: 0
        } else 0
        val length = format.text("contentLength")?.toLongOrNull() ?: url.parameters["clen"]?.toLongOrNull() ?: -1L
        return Audio(raw, length, bitrate / 1_000, mime, profile)
    }

    fun pickAdaptiveAudio(response: JsonObject, lowQuality: Boolean, profile: YouTubeClient): Audio? {
        val formats = response.obj("streamingData")?.array("adaptiveFormats").orEmpty()
            .mapNotNull { it as? JsonObject }
            .mapNotNull { readAudio(it, "audio/mp4", profile) }
        val audio = if (lowQuality) formats.minByOrNull { it.kbps } else formats.maxByOrNull { it.kbps }
        return audio?.withChannel(response)
    }

    fun pickProgressiveAudio(response: JsonObject, videoId: String, profile: YouTubeClient): Audio? {
        if (playabilityOf(response) != "OK" || response.obj("videoDetails")?.text("videoId") != videoId) return null
        return response.obj("streamingData")?.array("formats").orEmpty()
            .mapNotNull { it as? JsonObject }
            .firstOrNull { it.text("itag") == "18" }
            ?.let { readAudio(it, "video/mp4", profile) }
            ?.withChannel(response)
    }

    fun youtubeReleasePreviews(
        node: JsonElement,
        titles: Set<Set<String>>,
        depth: Int = 0,
    ): Sequence<String> = sequence {
        if (depth > 32) return@sequence
        when (node) {
            is JsonObject -> {
                val card = node.obj("lockupViewModel")
                if (card == null) {
                    for (child in node.values) yieldAll(youtubeReleasePreviews(child, titles, depth + 1))
                } else if (card.text("contentType") == "LOCKUP_CONTENT_TYPE_ALBUM") {
                    val title = card.obj("metadata")?.obj("lockupMetadataViewModel")?.obj("title")?.text("content")
                    if (title != null && titleAliases(title) in titles) {
                        val inline = card.obj("itemPlayback")?.obj("inlinePlayerData")
                        for (action in listOf("onVisible", "onSelect")) {
                            val id = inline?.obj(action)?.obj("innertubeCommand")?.obj("watchEndpoint")?.text("videoId")
                            if (id != null && videoIdPattern.matches(id)) yield(id)
                        }
                    }
                }
            }
            is JsonArray -> for (child in node) yieldAll(youtubeReleasePreviews(child, titles, depth + 1))
            else -> Unit
        }
    }

    fun recordingOf(response: JsonObject): Recording? {
        val details = response.obj("videoDetails") ?: return null
        val title = details.text("title") ?: return null
        val author = details.text("author") ?: return null
        val channel = details.text("channelId") ?: return null
        val seconds = details.text("lengthSeconds")?.toIntOrNull()?.takeIf { it > 0 } ?: return null
        return Recording(title, author, channel, seconds)
    }

    fun playabilityOf(response: JsonObject): String? = response.obj("playabilityStatus")?.text("status")

    fun browseContentOf(response: JsonObject): JsonElement =
        response["contents"] ?: response["onResponseReceivedActions"] ?: response["onResponseReceivedEndpoints"]
            ?: response["continuationContents"] ?: error("YouTube did not return a playlist")

    fun objects(node: JsonElement, depth: Int = 0): Sequence<JsonObject> = sequence {
        if (depth > 32) return@sequence
        when (node) {
            is JsonObject -> {
                yield(node)
                for (value in node.values) yieldAll(objects(value, depth + 1))
            }
            is JsonArray -> for (value in node) yieldAll(objects(value, depth + 1))
            else -> Unit
        }
    }

    fun thumbnail(node: JsonElement?): String? = node?.let {
        objects(it).mapNotNull { picture -> picture.text("url")?.takeIf { url -> url.startsWith("https://") } }
            .lastOrNull()
    }

    private fun Audio.withChannel(response: JsonObject): Audio {
        val details = response.obj("videoDetails") ?: return this
        val id = details.text("channelId")?.takeIf(InnertubeParser::isYouTubeChannelId) ?: return this
        return copy(channelId = id, channelName = details.text("author"))
    }

    private fun JsonObject.obj(key: String) = this[key] as? JsonObject
    private fun JsonObject.array(key: String) = this[key] as? JsonArray
    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.label(key: String): String? {
        val value = obj(key) ?: return null
        return (value.text("simpleText") ?: value.array("runs").orEmpty().joinToString("") {
            (it as? JsonObject)?.text("text").orEmpty()
        }).trim().takeIf { it.isNotEmpty() }
    }
}
