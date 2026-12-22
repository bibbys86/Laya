@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.music.laya.ios

import com.music.laya.data.model.BrowseType

import com.music.laya.data.model.BrowseItem

import com.music.laya.data.innertube.InnertubeParser
import com.music.laya.data.innertube.RegularYouTubeParser
import com.music.laya.data.innertube.RegularYouTubeSearchHit
import com.music.laya.data.innertube.RegularYouTubeSearchRanking
import com.music.laya.data.innertube.StreamResolver
import com.music.laya.data.TrackLog
import com.music.laya.data.model.SearchResult
import com.music.laya.data.model.ShelfItem
import com.music.laya.data.model.Song
import com.music.laya.data.model.PlaylistPrivacy
import com.music.laya.data.model.durationMillis
import com.music.laya.data.sources.TrackMatcher
import com.music.laya.platform.currentTimeMillis
import com.music.laya.platform.normalizeNfkc
import com.music.laya.platform.observedIosHttpClient
import com.music.laya.platform.sha1
import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.models.YouTubeClient
import com.metrolist.innertubex.models.YouTubeLocale
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.parameter
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.concurrent.Volatile
import platform.Foundation.NSLocale
import platform.Foundation.countryCode
import platform.Foundation.currentLocale
import platform.Foundation.languageCode

/** Ordinary YouTube search and public audio playback, independent of the YouTube Music account. */
internal object IosRegularYouTube {
    private const val MAX_ALBUMS = RegularYouTubeParser.MAX_ALBUMS
    private const val ORIGIN = RegularYouTubeParser.ORIGIN
    private const val MAX_RESULTS = RegularYouTubeParser.MAX_RESULTS
    private const val MAX_RECORDING_CANDIDATES = 3
    private const val MAX_PREPARED_AUDIO = 32
    private const val PREPARED_AUDIO_SECONDS = 5 * 60L
    private const val UNKNOWN_EXPIRY_SECONDS = 60L
    private const val EXPIRY_MARGIN_SECONDS = 30L
    private val videoIdPattern get() = RegularYouTubeParser.videoIdPattern

    @Volatile private var lastSearchRoute: String? = null
    private val catalogHttp = observedIosHttpClient(catalog = true, onRoute = { path, route ->
        if (path == "/youtubei/v1/search") {
            lastSearchRoute = route
            TrackLog.d("Laya", "Regular YouTube route: catalog search network=$route")
        }
    }) {
        install(HttpTimeout) { requestTimeoutMillis = 12_000 }
    }
    const val LIBRARY_PLAYLISTS = RegularYouTubeParser.LIBRARY_PLAYLISTS
    const val LIKED_MUSIC = RegularYouTubeParser.LIKED_MUSIC
    const val ARTIST_PREFIX = RegularYouTubeParser.ARTIST_PREFIX
    private const val PLAYLIST_PREFIX = RegularYouTubeParser.PLAYLIST_PREFIX
    private val playlistIdPattern get() = RegularYouTubeParser.playlistIdPattern
    private val libraryHttp = observedIosHttpClient(catalog = false, onRoute = { path, route ->
        val operation = when {
            path == "/youtubei/v1/browse" -> "library list"
            path == "/youtubei/v1/playlist/create" -> "playlist creation"
            path == "/youtubei/v1/playlist/delete" -> "playlist deletion"
            path.startsWith("/youtubei/v1/like/") -> "rating"
            else -> "liked video metadata"
        }
        TrackLog.d("Laya", "Regular YouTube route: $operation network=$route")
    }) {
        followRedirects = false
        install(HttpTimeout) { requestTimeoutMillis = 12_000 }
    }

    private val playerProfile = YouTubeClient.VISIONOS_0_1.copy(useMusicPlayerEndpoint = false)
    private val visitorLock = Mutex()
    private val playback = InnerTube(observedIosHttpClient(catalog = false, onRoute = { path, route ->
        val operation = when (path) {
            "/youtubei/v1/player" -> "player URL"
            "/youtubei/v1/search" -> "current video lookup"
            "/youtubei/v1/browse" -> "official channel lookup"
            "/youtubei/v1/next" -> "autoplay mix"
            "/sw.js_data" -> "guest session"
            else -> null
        }
        if (operation != null) TrackLog.d("Laya", "Regular YouTube route: $operation network=$route")
    }) {
        install(HttpTimeout) { requestTimeoutMillis = 12_000 }
        install(ContentNegotiation) {
            json(Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true })
        }
    }).apply {
        val deviceLocale = NSLocale.currentLocale
        locale = YouTubeLocale(gl = deviceLocale.countryCode.orEmpty(), hl = deviceLocale.languageCode)
    }

    private data class Resolved(val videoId: String, val audio: RegularYouTubeParser.Audio)

    private data class Prepared(
        val resolved: Resolved,
        val lowQuality: Boolean,
        val reusableUntil: Long,
    )

    // Queue preloads and manual starts use the same cache. Update atomically so a failure on an
    // older URL does not invalidate a replacement already prepared for the same song.
    private val prepared = MutableStateFlow<Map<String, Prepared>>(emptyMap())

    // Song ID → the ID that actually played it (a blocked release's current upload or near match), kept across
    // launches. Capped: the oldest entries go once it grows past ALIAS_LIMIT.
    private const val ALIAS_KEY = "laya_regular_youtube_aliases"
    private const val ALIAS_LIMIT = 500

    private fun aliases(): Map<String, String> =
        (platform.Foundation.NSUserDefaults.standardUserDefaults.dictionaryForKey(ALIAS_KEY) as? Map<*, *>)
            ?.entries?.mapNotNull { (k, v) -> (k as? String)?.let { key -> (v as? String)?.let { key to it } } }?.toMap()
            .orEmpty()

    private fun savedAlias(songId: String): String? = aliases()[songId]?.takeIf(videoIdPattern::matches)

    private fun saveAlias(songId: String, playedId: String) {
        val next = (aliases() - songId).entries.toList().takeLast(ALIAS_LIMIT - 1).associate { it.key to it.value } + (songId to playedId)
        platform.Foundation.NSUserDefaults.standardUserDefaults.setObject(next, ALIAS_KEY)
    }

    private fun forgetAlias(songId: String) {
        platform.Foundation.NSUserDefaults.standardUserDefaults.setObject(aliases() - songId, ALIAS_KEY)
    }

    private fun artistKey(name: String): String = RegularYouTubeParser.artistKey(name)

    private suspend fun channelForArtist(song: Song, browseId: String?, name: String): String? {
        browseId?.takeIf(InnertubeParser::isYouTubeChannelId)?.let { return it }
        val key = artistKey(name).takeIf(String::isNotEmpty) ?: return null
        fun matches(author: String?) = author?.let(::artistKey) == key
        val cached = prepared.value[song.videoId]?.resolved
        cached?.audio?.takeIf { matches(it.channelName) }?.channelId?.let { return it }
        val id = (cached?.videoId ?: song.videoId).takeIf(videoIdPattern::matches)
        val channel = if (id == null) null else withTimeoutOrNull(3_000) {
            val visitor = visitorLock.withLock { playback.visitorData ?: playback.fetchFreshVisitorData() }
                ?: return@withTimeoutOrNull null
            val details = playerResponse(id, visitor).obj("videoDetails")
            details?.text("channelId")?.takeIf {
                InnertubeParser.isYouTubeChannelId(it) && details.text("videoId") == id && matches(details.text("author"))
            }
        }
        if (channel != null) return channel
        return searchHits(parseResponse(playback.search(YouTubeClient.WEB, query = name, setLogin = false)))
            .firstNotNullOfOrNull { hit ->
                hit.song.artistId?.takeIf { matches(hit.song.artist) && (hit.officialArtist || hit.musicVideoType == "ATV") }
            }
    }

    data class Artist(val id: String, val artwork: String?, val description: String?, val songs: List<Song>)

    suspend fun artist(song: Song, browseId: String?, name: String): Artist? {
        val id = channelForArtist(song, browseId, name) ?: return null
        val home = parseResponse(playback.browse(YouTubeClient.WEB, browseId = id, setLogin = false))
        val metadata = home.obj("metadata")?.obj("channelMetadataRenderer")
        val tabs = home["contents"]?.let(::objects).orEmpty().mapNotNull { it.obj("tabRenderer") }
        val videos = tabs.firstNotNullOfOrNull { tab ->
            val endpoint = tab.obj("endpoint")
            val path = endpoint?.obj("commandMetadata")?.obj("webCommandMetadata")?.text("url")
            endpoint?.obj("browseEndpoint")?.text("params")?.takeIf {
                path?.substringBefore('?')?.trimEnd('/')?.endsWith("/videos") == true && tab["content"] == null
            }
        }
        val uploads = if (videos == null) emptyList() else withTimeoutOrNull(4_000) {
            try {
                val page = parseResponse(playback.browse(YouTubeClient.WEB, browseId = id, params = videos, setLogin = false))
                channelVideos(page, id, name)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
        }.orEmpty()
        val songs = uploads.ifEmpty { channelVideos(home, id, name) }
        return Artist(id, thumbnail(metadata?.get("avatar")), metadata?.text("description"), songs)
    }

    private fun channelVideos(page: JsonObject, id: String, name: String): List<Song> =
        RegularYouTubeParser.channelVideos(page, id, name)

    private fun playableVideoId(id: String): String =
        prepared.value[id]?.resolved?.videoId ?: savedAlias(id) ?: id

    suspend fun autoplay(seed: Song): List<Song> {
        val currentId = playableVideoId(seed.videoId)
        if (!videoIdPattern.matches(currentId)) return emptyList()
        val response = parseResponse(playback.next(YouTubeClient.WEB, videoId = currentId, playlistId = "RD$currentId"))
        return RegularYouTubeParser.autoplaySongs(response, currentId, seed.videoId)
    }

    fun discardAudio(songId: String, url: String) {
        prepared.update { entries ->
            val entry = entries[songId]?.takeIf { it.resolved.audio.url == url }
            if (entry == null) entries else entries + (songId to entry.copy(reusableUntil = 0))
        }
    }

    private fun rememberAudio(songId: String, resolved: Resolved, lowQuality: Boolean) {
        val now = currentTimeMillis() / 1_000
        val expiry = Url(resolved.audio.url).parameters["expire"]?.toLongOrNull()
            ?.takeIf { it > EXPIRY_MARGIN_SECONDS }
        val reusableUntil = if (expiry == null) now + UNKNOWN_EXPIRY_SECONDS
            else minOf(now + PREPARED_AUDIO_SECONDS, expiry - EXPIRY_MARGIN_SECONDS)
        val entry = Prepared(resolved, lowQuality, reusableUntil)
        prepared.update { entries ->
            val updated = (entries - songId) + (songId to entry)
            if (updated.size > MAX_PREPARED_AUDIO) updated - updated.keys.first() else updated
        }
    }

    private fun titleParts(title: String): List<String> = RegularYouTubeParser.titleParts(title)

    private fun titleAliases(title: String): Set<String> = RegularYouTubeParser.titleAliases(title)

    suspend fun search(query: String): List<SearchResult> = coroutineScope {
        // Albums come from the songs' own results plus a second "<query> album" search asked alongside, listed under
        // the songs; a slow or failed one leaves the songs as they are.
        val albums = async {
            try {
                withTimeoutOrNull(2_500L) { searchAlbums(query) }.orEmpty()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
        }
        val originalResponse = searchResponse(query)
        val original = searchHits(originalResponse)
        val followup = RegularYouTubeSearchRanking.followupQuery(query, original)
        val extra = if (followup == null) emptyList() else try {
            withTimeoutOrNull(1_500L) { searchHits(searchResponse(followup)) }.orEmpty()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
        val tracks = RegularYouTubeSearchRanking.rank(query, original, extra).take(MAX_RESULTS)
            .map { SearchResult.Track(it.song) }
        val allAlbums = (albumsIn(originalResponse) + albums.await()).distinctBy { it.browseId }.take(MAX_ALBUMS)
        tracks + allAlbums.map { SearchResult.Browse(it) }
    }

    internal fun isLibraryPlaylist(id: String) = RegularYouTubeParser.isLibraryPlaylist(id)

    /** An album as YouTube itself keeps one: the release's auto-generated playlist (OLAK5uy_…), read without sign-in. */
    internal const val ALBUM_PREFIX = RegularYouTubeParser.ALBUM_PREFIX
    internal fun isAlbumPlaylist(id: String) = RegularYouTubeParser.isAlbumPlaylist(id)

    /**
     * Albums for [query]: YouTube Music's album pages are blocked where its lists are, but every release also has a
     * public playlist on youtube.com (OLAK5uy_…), which plays and lists without a proxy or an account. youtube.com's
     * playlist filter leaves those out, so they come from a plain search for "<query> album": the album card at the
     * top and the album lockups in the results.
     */
    suspend fun searchAlbums(query: String): List<BrowseItem> = albumsIn(searchResponse("$query album"))

    private fun albumsIn(response: JsonObject): List<BrowseItem> = RegularYouTubeParser.albumsIn(response)

    /** An album's tracks from its youtube.com playlist, a page at a time; no account. */
    internal suspend fun albumTracks(id: String, next: String?): LibraryTracks {
        val playlistId = id.removePrefix(ALBUM_PREFIX)
        require(playlistIdPattern.matches(playlistId))
        val response = guestBrowse(browseId = if (next == null) "VL$playlistId" else null, continuation = next)
        val page = InnertubeParser.parseWebPlaylist(response)
        return LibraryTracks(page.songs, page.continuation, received = page.songs.size)
    }

    internal fun directPlaylistId(browseId: String): String? = RegularYouTubeParser.directPlaylistId(browseId)

    internal suspend fun libraryAccount(): IosAccount {
        check(IosNative.host?.regularYouTubeLibraryDirect() == true) {
            if (com.music.laya.data.settings.IosCustomization.language.value == "ko")
                "프록시를 끄거나 목록 전용으로 바꾼 뒤 Laya를 다시 열어 주세요."
            else "Turn off the app proxy or use lists-only mode, then reopen Laya."
        }
        return signedInAccount()
    }

    private suspend fun signedInAccount(): IosAccount {
        val activeId = IosAuth.activeAccountId.value
        val account = IosAuth.accounts.value.firstOrNull { it.id == activeId }
            ?: error("Sign in to YouTube first")
        return account.copy(youTubeCookie = IosAuth.regularYouTubeCookie(account))
    }

    private suspend fun accountRequest(
        account: IosAccount,
        endpoint: String,
        field: String?,
        value: String?,
        language: String? = null,
        params: String? = null,
        extra: (kotlinx.serialization.json.JsonObjectBuilder.() -> Unit)? = null,
    ): JsonObject {
        val profile = YouTubeClient.WEB
        val channel = account.activeProfile
        val cookie = account.youTubeCookie ?: error("Sign in to YouTube again")
        val sid = IosAuth.apiSid(cookie) ?: error("Sign in to YouTube again")
        val now = currentTimeMillis() / 1_000
        val hash = sha1("$now $sid $ORIGIN".encodeToByteArray())
            .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        val locale = NSLocale.currentLocale
        val body = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", profile.clientName)
                    put("clientVersion", profile.clientVersion)
                    put("hl", language ?: locale.languageCode)
                    locale.countryCode?.let { put("gl", it) }
                }
                putJsonObject("user") {
                    channel?.dataSyncId?.let { put("onBehalfOfUser", it) }
                }
            }
            if (field != null) put(field, value)
            params?.let { put("params", it) }
            extra?.invoke(this)
        }
        val response = parseResponse(libraryHttp.post("$ORIGIN/youtubei/v1/$endpoint") {
            contentType(ContentType.Application.Json)
            parameter("prettyPrint", "false")
            header(HttpHeaders.UserAgent, profile.userAgent)
            header("Origin", ORIGIN)
            header("X-Origin", ORIGIN)
            header("Referer", "$ORIGIN/")
            header("X-YouTube-Client-Name", "1")
            header("X-YouTube-Client-Version", profile.clientVersion)
            header("X-Goog-AuthUser", channel?.authUser ?: "0")
            channel?.pageId?.let { header("X-Goog-PageId", it) }
            header("X-Youtube-Bootstrap-Logged-In", "true")
            header(HttpHeaders.Cookie, cookie)
            header(HttpHeaders.Authorization, "SAPISIDHASH ${now}_$hash")
            setBody(body.toString())
        })
        check(response.obj("responseContext")?.obj("mainAppWebResponseContext")?.text("loggedOut") != "true") {
            "Sign in to YouTube again"
        }
        return response
    }

    private fun JsonObject.browseContent(): JsonElement = RegularYouTubeParser.browseContentOf(this)

    private fun objects(node: JsonElement, depth: Int = 0): Sequence<JsonObject> =
        RegularYouTubeParser.objects(node, depth)

    private fun thumbnail(node: JsonElement?): String? = RegularYouTubeParser.thumbnail(node)

    private fun playlistCards(content: JsonElement): Sequence<ShelfItem> =
        RegularYouTubeParser.playlistCards(content)

    /**
     * Like, dislike or clear a rating on www.youtube.com, as the signed-in account. YouTube and YouTube Music share
     * one rating per video, so this is the same like YouTube Music shows; it is sent here because a regular
     * YouTube row is used where the YouTube Music API may be closed to the account (no proxy in a blocked region).
     */
    suspend fun rate(videoId: String, status: com.music.laya.data.model.LikeStatus) {
        val endpoint = when (status) {
            com.music.laya.data.model.LikeStatus.LIKE -> "like/like"
            com.music.laya.data.model.LikeStatus.DISLIKE -> "like/dislike"
            else -> "like/removelike"
        }
        val targetId = playableVideoId(videoId)
        val result = accountRequest(signedInAccount(), endpoint, null, null, extra = {
            putJsonObject("target") { put("videoId", targetId) }
        })
        result.obj("error")?.let { failure ->
            error(failure.text("message") ?: "YouTube refused the rating")
        }
    }

    /** The youtube.com playlist ID behind a regular YouTube page: one of the account's playlists, or an album's. */
    internal fun pagePlaylistId(id: String): String? = when {
        id.startsWith(PLAYLIST_PREFIX) -> id.removePrefix(PLAYLIST_PREFIX)
        id.startsWith(ALBUM_PREFIX) -> id.removePrefix(ALBUM_PREFIX)
        else -> null
    }?.takeIf(playlistIdPattern::matches)

    /** The editable collection's raw ID, whether it is opened from Music or YouTube. */
    internal fun editablePlaylistId(browseId: String): String? {
        val id = if (browseId.startsWith("VL")) directPlaylistId(browseId) else browseId
        return id?.takeIf { it.startsWith(PLAYLIST_PREFIX) }?.let(::pagePlaylistId)
            ?.takeUnless { it.startsWith("SE") || it.startsWith("MPRE") }
    }

    suspend fun ownsPlaylist(playlistId: String): Boolean {
        val response = accountRequest(libraryAccount(), "browse", "browseId", "VL$playlistId")
        val header = response["header"] ?: return false
        return objects(header).any { node ->
            val action = node.obj("deletePlaylistEndpoint") ?: node.obj("deletePlaylistCommand")
            action?.text("playlistId") == playlistId
        }
    }

    suspend fun deletePlaylist(playlistId: String) {
        val response = accountRequest(libraryAccount(), "playlist/delete", null, null, extra = {
            put("playlistId", playlistId)
        })
        val status = response.text("status")
        check(response.obj("error") == null && (status == null || status == "STATUS_SUCCEEDED")) {
            "YouTube refused the playlist deletion"
        }
    }

    /**
     * Whether the account has saved the playlist behind a regular YouTube page, read from the page's own Save button
     * as the account sees it. Null where YouTube offers no Save button: the account's own playlists, which are in the
     * library already.
     */
    suspend fun savedState(id: String): com.music.laya.data.model.LibraryState? {
        val playlistId = pagePlaylistId(id) ?: return null
        val response = accountRequest(libraryAccount(), "browse", "browseId", "VL$playlistId")
        val header = response["header"] ?: return null
        val legacy = objects(header).mapNotNull { it.obj("toggleButtonRenderer") }
            .firstOrNull { it.obj("defaultIcon")?.text("iconType") == "PLAYLIST_ADD" }
        val toggled = legacy?.text("isToggled") ?: objects(header).mapNotNull { it.obj("toggleButtonViewModel") }
            .firstOrNull { "PLAYLIST_ADD" in it.toString() }?.text("isToggled")
            ?: return null
        return com.music.laya.data.model.LibraryState(playlistId, toggled == "true")
    }

    /** Saves the playlist to the account's library, or takes it out, as youtube.com's Save button does. */
    suspend fun setSaved(playlistId: String, saved: Boolean) {
        accountRequest(libraryAccount(), if (saved) "like/like" else "like/removelike", null, null, extra = {
            putJsonObject("target") { put("playlistId", playlistId) }
        })
    }

    /** The account's playlists it can add to, as (title, playlist ID): the regular YouTube picker's list. */
    suspend fun playlistsForAdding(): List<Pair<String, String>> =
        accountPlaylists {}.mapNotNull { item ->
            val id = item.browseId?.takeIf { it.startsWith(PLAYLIST_PREFIX) }?.removePrefix(PLAYLIST_PREFIX)
            id?.let { item.title to it }
        }

    suspend fun createPlaylist(title: String, privacy: PlaylistPrivacy): String {
        val response = accountRequest(libraryAccount(), "playlist/create", null, null, extra = {
            put("title", title)
            put("description", "")
            put("privacyStatus", privacy.apiValue)
        })
        response.obj("error")?.let { failure ->
            error(failure.text("message") ?: "YouTube refused the playlist")
        }
        val id = response.text("playlistId")
            ?: objects(response).firstNotNullOfOrNull { it.text("playlistId") }
            ?: objects(response).firstNotNullOfOrNull {
                it.obj("browseEndpoint")?.text("browseId")?.takeIf { id -> id.startsWith("VL") }?.removePrefix("VL")
            }
        return id?.takeIf(playlistIdPattern::matches) ?: error("YouTube did not return the new playlist ID")
    }

    /** Adds [videoIds] to the account's playlist [playlistId] on www.youtube.com (shared with YouTube Music). */
    suspend fun addToPlaylist(playlistId: String, videoIds: List<String>) {
        val response = accountRequest(libraryAccount(), "browse/edit_playlist", null, null, extra = {
            put("playlistId", playlistId)
            put("actions", JsonArray(videoIds.map { id ->
                buildJsonObject { put("action", "ACTION_ADD_VIDEO"); put("addedVideoId", id) }
            }))
        })
        val status = response.text("status")
        check(status == null || status == "STATUS_SUCCEEDED") { "YouTube did not add the video ($status)" }
    }

    internal suspend fun accountPlaylists(onPage: (List<ShelfItem>) -> Unit): List<ShelfItem> {
        val account = libraryAccount()
        val first = accountRequest(account, "browse", "browseId", "FEplaylist_aggregation", language = "en").browseContent()
        val cards = linkedMapOf<String?, ShelfItem>()

        suspend fun readPages(firstPage: JsonElement) {
            var page = firstPage
            val visited = mutableSetOf<String>()
            while (true) {
                val before = cards.size
                playlistCards(page).forEach { cards.getOrPut(it.browseId) { it } }
                if (cards.size != before) onPage(cards.values.toList())
                val next = InnertubeParser.continuationToken(page)?.takeIf(visited::add) ?: break
                page = accountRequest(account, "browse", "continuation", next, language = "en").browseContent()
            }
        }

        try {
            readPages(first)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (cards.isEmpty()) throw failure
            TrackLog.w("Laya", "Regular YouTube: playlist continuation could not be loaded (${failure::class.simpleName})")
        }
        // When YouTube offers a Saved filter, follow its own endpoint as some versions of
        // the default collection only include the playlists the account created.
        val saved = objects(first).mapNotNull { it.obj("chipCloudChipRenderer") }
            .firstOrNull { it.label("text").equals("Saved", ignoreCase = true) && it.text("isSelected") != "true" }
        val token = saved?.let { objects(it).firstNotNullOfOrNull { entry -> entry.obj("continuationCommand")?.text("token") } }
        val browse = saved?.let { objects(it).firstNotNullOfOrNull { entry -> entry.obj("browseEndpoint") } }
        val savedBrowseId = browse?.text("browseId")?.takeIf { it == "FEplaylist_aggregation" }
        try {
            when {
                token != null -> readPages(accountRequest(account, "browse", "continuation", token, language = "en").browseContent())
                savedBrowseId != null && browse.text("params") != null -> {
                    readPages(accountRequest(
                        account, "browse", "browseId", savedBrowseId, language = "en", params = browse.text("params"),
                    ).browseContent())
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (cards.isEmpty()) throw failure
            TrackLog.w("Laya", "Regular YouTube: saved playlists could not be loaded (${failure::class.simpleName})")
        }
        return cards.values.toList()
    }

    internal data class LibraryTracks(
        val songs: List<Song>,
        val next: String?,
        val received: Int = songs.size,
    )

    /** youtube.com's "Show unavailable videos" view of a playlist (`wgYCCAA=`). */
    private const val SHOW_UNAVAILABLE = "wgYCCAA="

    internal suspend fun accountMusicLikes(account: IosAccount, next: String?): LibraryTracks {
        // youtube.com hides a playlist's unavailable videos unless asked ("Show unavailable videos"): the liked
        // songs YouTube itself won't play here (I DONT CARE, 연애소설, Orbit Pop…) were left out, though Tidal or
        // Qobuz can play them. The continuation keeps the same view.
        val response = if (next == null) accountRequest(account, "browse", "browseId", "VLLM", params = SHOW_UNAVAILABLE)
            else accountRequest(account, "browse", "continuation", next)
        InnertubeParser.parsePlaylistShelf(response)?.let { shelf ->
            return LibraryTracks(shelf.songs.map { it.copy(isRegularYouTube = true) }, shelf.continuation)
        }
        val page = InnertubeParser.parseWebPlaylist(response)
        return LibraryTracks(page.songs, page.continuation)
    }

    internal suspend fun accountPlaylistTracks(
        account: IosAccount,
        id: String,
        next: String?,
        knownMusic: Set<String>,
    ): LibraryTracks {
        val likes = id == LIKED_MUSIC
        val playlistId = if (likes) "LL" else id.removePrefix(PLAYLIST_PREFIX)
        require(playlistIdPattern.matches(playlistId))
        val response = if (next == null) accountRequest(account, "browse", "browseId", "VL$playlistId")
            else accountRequest(account, "browse", "continuation", next)
        val page = InnertubeParser.parseWebPlaylist(response)
        val songs = page.songs
        if (likes) TrackLog.d(
            "Laya", "Regular YouTube likes page: rows=${page.videoRows} parsed=${songs.size} more=${page.continuation != null}",
        )
        val music = if (likes) coroutineScope {
            val limit = kotlinx.coroutines.sync.Semaphore(6)
            songs.filterNot { it.videoId in knownMusic }.map { song ->
                async {
                    if (song.artist.endsWith(" - Topic", ignoreCase = true)) return@async song
                    limit.acquire()
                    try {
                        song.takeIf { checkMusicMetadata(account, song.videoId) }
                    } finally {
                        limit.release()
                    }
                }
            }.awaitAll().filterNotNull()
        } else songs
        if (likes) TrackLog.d("Laya", "Regular YouTube likes: received=${songs.size} music=${music.size} more=${page.continuation != null}")
        return LibraryTracks(music, page.continuation, received = songs.size)
    }

    private fun musicMetadata(response: JsonObject): Boolean? = RegularYouTubeParser.musicMetadata(response)

    private suspend fun checkMusicMetadata(account: IosAccount, videoId: String): Boolean {
        try {
            val result = withTimeoutOrNull(2_500) { accountRequest(account, "player", "videoId", videoId, language = "en") }
            result?.let(::musicMetadata)?.let { return it }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Some public media metadata is only present when using the playback client.
        }
        return try {
            withTimeoutOrNull(2_000) {
                val visitor = visitorLock.withLock { playback.visitorData ?: playback.fetchFreshVisitorData() }
                visitor?.let { musicMetadata(playerResponse(videoId, it)) }
            } == true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    private fun searchHits(response: JsonObject): List<RegularYouTubeSearchHit> =
        RegularYouTubeParser.searchHits(response)

    suspend fun resolve(song: Song, lowQuality: Boolean): RegularYouTubeParser.Audio {
        if (song.isRegularYouTube) {
            lastSearchRoute?.let { TrackLog.d("Laya", "Regular YouTube route: last catalog search network=$it", about = song.videoId) }
        }
        val previous = prepared.value[song.videoId]
        if (previous != null && previous.lowQuality == lowQuality &&
            currentTimeMillis() / 1_000 < previous.reusableUntil
        ) {
            TrackLog.d("Laya", "Regular YouTube: reused prepared audio for ${previous.resolved.videoId}", about = song.videoId)
            return previous.resolved.audio
        }

        val visitor = visitorLock.withLock {
            playback.visitorData ?: playback.fetchFreshVisitorData()
        } ?: error("YouTube did not start a guest playback session")
        val resolved = resolveFresh(song, lowQuality, visitor, previous)
        rememberAudio(song.videoId, resolved, lowQuality)
        return resolved.audio
    }

    data class Picture(val url: String, val userAgent: String, val hls: Boolean)

    /** Resolves the picture only when the public upload has a visible video surface. */
    suspend fun picture(videoId: String): Picture? {
        val cached = prepared.value[videoId]
        val id = cached?.resolved?.videoId ?: savedAlias(videoId) ?: videoId
        if (!videoIdPattern.matches(id)) return null
        val visitor = visitorLock.withLock {
            playback.visitorData ?: playback.fetchFreshVisitorData()
        } ?: return null
        for (profile in listOf(playerProfile, YouTubeClient.IOS_PRODUCER).distinct()) {
            val response = playerResponse(id, visitor, profile)
            if (response.playability() != "OK" || response.obj("videoDetails")?.text("videoId") != id) continue
            val data = response.obj("streamingData") ?: continue
            val hls = data.text("hlsManifestUrl")?.takeIf { raw ->
                val url = runCatching { Url(raw) }.getOrNull()
                url?.protocol == URLProtocol.HTTPS && url.host.endsWith(".googlevideo.com")
            }
            if (hls != null) return Picture(hls, profile.userAgent, hls = true)
            val mp4 = data.array("formats").orEmpty().filterIsInstance<JsonObject>()
                .firstOrNull { it.text("itag") == "18" }?.let { RegularYouTubeParser.readAudio(it, "video/mp4", profile) }
            if (mp4 != null) return Picture(mp4.url, profile.userAgent, hls = false)
        }
        return null
    }

    private suspend fun resolveFresh(song: Song, lowQuality: Boolean, visitor: String, previous: Prepared?): Resolved {
        // An ordinary ID already goes straight to its player. Only the previously matched ID or
        // progressive format needs a shortcut here to avoid running the discovery path again.
        val remembered = previous?.resolved
        val rememberedProgressiveId = remembered?.takeIf { it.audio.mime == "video/mp4" }?.videoId
        if (remembered != null && (remembered.videoId != song.videoId || rememberedProgressiveId != null)) {
            val id = remembered.videoId
            val audio = if (rememberedProgressiveId != null) {
                progressiveAudio(id, visitor)
            } else {
                val response = playerResponse(id, visitor)
                if (response.playability() == "OK" && response.obj("videoDetails")?.text("videoId") == id) {
                    pickAdaptiveAudio(response, lowQuality)
                } else null
            }
            if (audio != null && probeAudio(audio, song.videoId)) {
                TrackLog.d("Laya", "Regular YouTube: refreshed audio for saved video ID $id", about = song.videoId)
                return Resolved(id, audio)
            }
            TrackLog.d("Laya", "Regular YouTube: saved video ID $id could not be refreshed", about = song.videoId)
            prepared.update { entries -> if (entries[song.videoId] === previous) entries - song.videoId else entries }
        }

        // A song whose own video is blocked here was found playing under another ID once: try that first, so only the
        // first play pays for the search (the in-memory cache above is lost when the app closes).
        if (remembered == null) savedAlias(song.videoId)?.let { alias ->
            val response = playerResponse(alias, visitor)
            val audio = if (response.playability() == "OK" && response.obj("videoDetails")?.text("videoId") == alias) {
                pickAdaptiveAudio(response, lowQuality)
            } else null
            if (audio != null && probeAudio(audio, song.videoId)) {
                TrackLog.d("Laya", "Regular YouTube: playing saved replacement $alias", about = song.videoId)
                return Resolved(alias, audio)
            }
            TrackLog.d("Laya", "Regular YouTube: saved replacement $alias no longer plays", about = song.videoId)
            forgetAlias(song.videoId)
        }
        val videoId = song.videoId.takeIf(videoIdPattern::matches) ?: matchVideo(song)
            ?: throw StreamResolver.PermanentlyUnplayableException("This track has no verified match on YouTube")
        val initial = playerResponse(videoId, visitor)
        val state = initial.playability()
        if (state != "OK") TrackLog.d("Laya", "Regular YouTube: player status=${state ?: "missing"}", about = videoId)
        val response = if (state == "UNPLAYABLE") {
            try {
                val replacement = withTimeoutOrNull(4_000) { findCurrentRecording(initial, videoId, visitor, song.albumName) }
                if (replacement == null) TrackLog.d("Laya", "Regular YouTube: no verified current video", about = videoId)
                replacement ?: initial
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                TrackLog.w("Laya", "Regular YouTube: current video lookup failed (${failure::class.simpleName})", about = videoId)
                initial
            }
        } else initial
        val selectedId = if (response === initial) videoId
            else response.obj("videoDetails")?.text("videoId") ?: videoId
        val picked = if (response.playability() == "OK") {
            pickAdaptiveAudio(response, lowQuality)
                ?: throw StreamResolver.PermanentlyUnplayableException("This video has no available AAC audio stream")
        } else {
            val progressive = if (state == "UNPLAYABLE" && videoId != rememberedProgressiveId &&
                initial.recording()?.author?.endsWith(" - Topic") == true
            ) {
                withTimeoutOrNull(4_000) { progressiveAudio(videoId, visitor) }
            } else null
            progressive ?: throw StreamResolver.PermanentlyUnplayableException(
                response.obj("playabilityStatus")?.text("reason")?.take(160)
                    ?: "This video is unavailable on YouTube",
            )
        }
        if (!probeAudio(picked, song.videoId)) {
            throw StreamResolver.PermanentlyUnplayableException("YouTube did not serve a playable audio range")
        }
        if (selectedId != song.videoId) saveAlias(song.videoId, selectedId)
        return Resolved(selectedId, picked)
    }

    private fun pickAdaptiveAudio(response: JsonObject, lowQuality: Boolean): RegularYouTubeParser.Audio? =
        RegularYouTubeParser.pickAdaptiveAudio(response, lowQuality, playerProfile)

    private suspend fun probeAudio(audio: RegularYouTubeParser.Audio, songId: String): Boolean =
        StreamResolver.probePlaybackUrl(audio.url, songId, audio.headers, allowProgressiveMp4 = audio.mime == "video/mp4")

    private suspend fun matchVideo(song: Song): String? {
        val target = TrackMatcher.targetOf(song)
        if (target.artist.isBlank()) return null
        val query = TrackMatcher.queries(target).firstOrNull() ?: return null
        val candidates = searchHits(searchResponse(query)).map { it.song }
        val match = TrackMatcher.best(candidates, target) ?: return null
        TrackLog.d("Laya", "Regular YouTube: matched catalog track to ${match.videoId}", about = song.videoId)
        return match.videoId
    }

    private suspend fun progressiveAudio(videoId: String, visitor: String): RegularYouTubeParser.Audio? {
        val profile = YouTubeClient.IOS_PRODUCER
        TrackLog.d("Laya", "Regular YouTube: trying the same video as progressive MP4", about = videoId)
        return RegularYouTubeParser.pickProgressiveAudio(playerResponse(videoId, visitor, profile), videoId, profile)
    }

    private suspend fun playerResponse(
        videoId: String, visitor: String, profile: YouTubeClient = playerProfile,
    ): JsonObject = parseResponse(playback.player(profile, videoId, requestVisitorData = visitor))

    /** A catalogued recording may have a new public video ID on the same official channel. */
    private suspend fun findCurrentRecording(
        original: JsonObject, id: String, visitor: String, albumName: String?,
    ): JsonObject? {
        val recording = original.recording()?.takeIf { it.author.endsWith(" - Topic") }
        if (recording == null) {
            TrackLog.d("Laya", "Regular YouTube: missing official recording metadata for current video lookup", about = id)
            return null
        }
        val artist = recording.author.removeSuffix(" - Topic")
        val title = normalizeNfkc(recording.title)
        val aliases = titleAliases(title)
        if (aliases.isEmpty()) return null
        val checked = mutableSetOf(id)
        // A playable upload of the same song that isn't the identical release (the official video on the artist's own
        // channel, a few seconds longer): kept as a last resort, so a song YouTube blocks in its catalogue form still
        // plays when no lossless source has it, instead of failing outright.
        var nearMatch: Pair<String, JsonObject>? = null
        suspend fun verify(candidates: Sequence<String>): JsonObject? {
            for (candidate in candidates.filter { checked.add(it) }.take(MAX_RECORDING_CANDIDATES)) {
                val latest = playerResponse(candidate, visitor)
                val details = latest.recording()
                val playable = latest.playability() == "OK" && latest.obj("videoDetails")?.text("videoId") == candidate
                if (playable && details != null && recording.isSameRelease(details, aliases)) {
                    TrackLog.d("Laya", "Regular YouTube: current public video ID $candidate", about = id)
                    return latest
                }
                if (playable && details != null && nearMatch == null && recording.isNearMatch(details, aliases, artist)) {
                    nearMatch = candidate to latest
                }
                TrackLog.d(
                    "Laya",
                    "Regular YouTube: rejected current video candidate status=${latest.playability() ?: "missing"}" +
                        (details?.let { " author=${it.author} length=${it.seconds}s (release ${recording.seconds}s)" } ?: ""),
                    about = id,
                )
            }
            return null
        }
        fun nearMatchOrNull(): JsonObject? = nearMatch?.let { (candidate, response) ->
            TrackLog.d("Laya", "Regular YouTube: no identical release; playing near match $candidate", about = id)
            response
        }
        // Use the same guest session that will play the resulting ID.
        val queries = (listOf("$title $artist") + titleParts(title).map { "$it $artist" } +
            "$title ${recording.author}").distinct().take(4)
        for (query in queries) {
            val results = parseResponse(playback.search(YouTubeClient.WEB, query = query, setLogin = false))
            val candidates = searchHits(results).map { it.song }
                .filter { it.videoId !in checked && titleAliases(it.title) == aliases }
                .sortedByDescending { it.artist.removeSuffix(" - Topic").equals(artist, ignoreCase = true) }
            TrackLog.d("Laya", "Regular YouTube: direct current video lookup, ${candidates.size} title matches", about = id)
            verify(candidates.asSequence().map { it.videoId })?.let { return it }
        }
        // Some Topic audio uploads are listed in an artist's official release card only.
        val channel = parseResponse(playback.browse(YouTubeClient.WEB, browseId = recording.channel))
        val releaseTitles = setOf(aliases) + listOfNotNull(albumName?.let(::titleAliases)?.takeIf { it.isNotEmpty() })
        val previews = channel["contents"]?.let { youtubeReleasePreviews(it, releaseTitles) } ?: return nearMatchOrNull()
        return verify(previews) ?: nearMatchOrNull()
    }

    private fun youtubeReleasePreviews(
        node: JsonElement, titles: Set<Set<String>>, depth: Int = 0,
    ): Sequence<String> = RegularYouTubeParser.youtubeReleasePreviews(node, titles, depth)

    private fun JsonObject.recording(): RegularYouTubeParser.Recording? = RegularYouTubeParser.recordingOf(this)

    private fun JsonObject.playability() = RegularYouTubeParser.playabilityOf(this)

    private suspend fun guestBrowse(browseId: String?, continuation: String?): JsonObject {
        val profile = YouTubeClient.WEB
        val deviceLocale = NSLocale.currentLocale
        val body = buildJsonObject {
            put("context", buildJsonObject {
                put("client", buildJsonObject {
                    put("clientName", profile.clientName)
                    put("clientVersion", profile.clientVersion)
                    put("hl", deviceLocale.languageCode)
                    deviceLocale.countryCode?.let { put("gl", it) }
                })
            })
            browseId?.let { put("browseId", it) }
            continuation?.let { put("continuation", it) }
        }
        return parseResponse(catalogHttp.post("$ORIGIN/youtubei/v1/browse?prettyPrint=false") {
            contentType(ContentType.Application.Json)
            header("Origin", ORIGIN)
            header("X-YouTube-Client-Name", profile.clientId)
            header("X-YouTube-Client-Version", profile.clientVersion)
            setBody(body.toString())
        })
    }

    private suspend fun searchResponse(query: String, params: String? = null): JsonObject {
        val profile = YouTubeClient.WEB
        val deviceLocale = NSLocale.currentLocale
        val body = buildJsonObject {
            put("context", buildJsonObject {
                put("client", buildJsonObject {
                    put("clientName", profile.clientName)
                    put("clientVersion", profile.clientVersion)
                    put("hl", deviceLocale.languageCode)
                    deviceLocale.countryCode?.let { put("gl", it) }
                })
            })
            put("query", query)
            params?.let { put("params", it) }
        }
        return parseResponse(catalogHttp.post("$ORIGIN/youtubei/v1/search?prettyPrint=false") {
            contentType(ContentType.Application.Json)
            header("Origin", ORIGIN)
            header("X-YouTube-Client-Name", profile.clientId)
            header("X-YouTube-Client-Version", profile.clientVersion)
            setBody(body.toString())
        })
    }

    private suspend fun parseResponse(response: HttpResponse): JsonObject {
        if (!response.status.isSuccess()) error("YouTube request failed (HTTP ${response.status.value})")
        return Json.parseToJsonElement(response.bodyAsText()) as? JsonObject ?: error("Invalid YouTube response")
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
