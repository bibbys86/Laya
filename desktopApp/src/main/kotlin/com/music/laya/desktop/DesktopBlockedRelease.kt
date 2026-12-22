package com.music.laya.desktop

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.models.YouTubeClient
import com.metrolist.innertubex.models.YouTubeLocale
import com.music.laya.data.innertube.Innertube
import com.music.laya.data.innertube.IosProducerFallback
import com.music.laya.data.innertube.RegularYouTubeParser
import com.music.laya.data.innertube.RegularYouTubeSearchHit
import com.music.laya.data.model.Song
import com.music.laya.platform.ktorClient
import com.music.laya.platform.normalizeNfkc
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.statement.bodyAsText
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.util.prefs.Preferences
import kotlin.math.abs

/**
 * A song whose catalogue video is blocked where Laya plays from, played from another upload of it.
 *
 * YouTube Music lists a song under one video: for many Korean releases an auto-generated
 * "Artist - Topic" upload that every country but Korea may play. With WireGuard on for lists only
 * the lists come from abroad and the audio is fetched here, so that video answers UNPLAYABLE and
 * the track never starts, while the same song's music video (1theK's, the artist's own) plays.
 * The phones look for that upload (IosRegularYouTube / RegularYouTube `findCurrentRecording`); the
 * desktop had nothing, and spent 35-80 s walking every client before giving up.
 *
 * [replacementFor] asks the signed-out iOS Producer client — one request, a fifth of a second —
 * whether the catalogue video plays here. Only when it says UNPLAYABLE does it search YouTube (on
 * the same route as playback), keep uploads by the same artist of the same song within
 * [RegularYouTubeParser.NEAR_MATCH_SECONDS] of its length that are not a live take, cover or the
 * like, and return the first that plays here. What played is remembered, so the next play goes
 * straight to it.
 */
internal object DesktopBlockedRelease {

    /** One video's answer to "does it play here", with what it is. */
    data class Probe(
        val status: String?,
        val reason: String?,
        val recording: RegularYouTubeParser.Recording?,
        val audioFormats: Int,
    ) {
        /** Region or rights: the video exists and will not play here. Age gates and sign-in are not this. */
        val blocked: Boolean get() = status == "UNPLAYABLE"
        val plays: Boolean get() = status == "OK" && audioFormats > 0
    }

    /** What is known of the song being looked for. */
    data class Wanted(val title: String, val artists: List<String>, val seconds: Int?, val excluded: Set<String>)

    private const val MAX_VERIFIED = 3
    private const val PROBE_TIMEOUT_MS = 5_000L
    private const val LOOKUP_TIMEOUT_MS = 12_000L
    private const val ALIAS_LIMIT = 500

    private val http = ktorClient {
        install(ContentNegotiation) {
            json(Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true })
        }
        install(HttpTimeout) {
            requestTimeoutMillis = 8_000
            connectTimeoutMillis = 5_000
            socketTimeoutMillis = 8_000
        }
        expectSuccess = false
    }

    // Signed out, on the playback route: the question is whether the audio plays from here.
    private val innerTube = InnerTube(http)

    private fun syncLocale() {
        innerTube.locale = YouTubeLocale(gl = Innertube.currentRegion, hl = Innertube.currentLanguage)
    }

    suspend fun probe(videoId: String): Probe? = attempt {
        syncLocale()
        withTimeoutOrNull(PROBE_TIMEOUT_MS) {
            val body = innerTube.player(IosProducerFallback.client, videoId).bodyAsText()
            readProbe(Json.parseToJsonElement(body).jsonObject)
        }
    }

    internal fun readProbe(root: JsonObject): Probe {
        val answer = IosProducerFallback.read(root)
        return Probe(answer.status, answer.reason, RegularYouTubeParser.recordingOf(root), answer.formats.size)
    }

    /**
     * Another upload of [song] that plays here, when its own video does not; null when its own
     * video plays (or the question could not be answered), or nothing suitable was found.
     */
    suspend fun replacementFor(song: Song): String? {
        val own = probe(song.videoId) ?: return null
        if (!own.blocked) return null
        DesktopTrackLog.log("  youtube: '${song.title}' (${song.videoId}) is blocked here: ${own.reason.orEmpty()} — looking for another upload")
        val wanted = wantedOf(song, own.recording)
        val found = attempt { withTimeoutOrNull(LOOKUP_TIMEOUT_MS) { lookUp(wanted) } }
        if (found == null) DesktopTrackLog.log("  youtube: no other upload of '${song.title}' plays here")
        return found
    }

    private suspend fun lookUp(wanted: Wanted): String? {
        syncLocale()
        val checked = wanted.excluded.toMutableSet()
        for (query in queriesFor(wanted)) {
            val response = Json.parseToJsonElement(
                innerTube.search(YouTubeClient.WEB, query = query, setLogin = false).bodyAsText(),
            ).jsonObject
            val hits = attempt { RegularYouTubeParser.searchHits(response) }.orEmpty()
            val ranked = rank(hits, wanted.copy(excluded = checked))
            for (candidate in ranked.take(MAX_VERIFIED)) {
                checked += candidate.song.videoId
                val answer = probe(candidate.song.videoId) ?: continue
                val seconds = answer.recording?.seconds
                val lengthOk = wanted.seconds == null || seconds == null ||
                    abs(seconds - wanted.seconds) <= RegularYouTubeParser.NEAR_MATCH_SECONDS
                if (answer.plays && lengthOk) {
                    DesktopTrackLog.log(
                        "  youtube: playing '${answer.recording?.title ?: candidate.song.title}' " +
                            "(${candidate.song.videoId}, ${answer.recording?.author.orEmpty()}) in its place",
                    )
                    return candidate.song.videoId
                }
                DesktopTrackLog.log("  youtube: passed over ${candidate.song.videoId}: ${answer.status} ${answer.reason.orEmpty()}")
            }
        }
        return null
    }

    internal fun wantedOf(song: Song, recording: RegularYouTubeParser.Recording?): Wanted {
        val artists = buildList {
            recording?.author?.takeIf { it.endsWith(" - Topic") }?.removeSuffix(" - Topic")?.let(::add)
            addAll(song.artist.split(',', '&', '·', '/').map { it.trim() })
            if (song.artist.isNotBlank()) add(song.artist)
        }.filter { key(it).length >= 2 }.distinctBy(::key)
        return Wanted(
            title = recording?.title?.takeIf { it.isNotBlank() } ?: song.title,
            artists = artists,
            seconds = recording?.seconds ?: song.durationText?.let(::secondsOf),
            excluded = setOf(song.videoId),
        )
    }

    internal fun queriesFor(wanted: Wanted): List<String> {
        val artist = wanted.artists.firstOrNull().orEmpty()
        return (listOf("${wanted.title} $artist") + RegularYouTubeParser.titleParts(wanted.title).map { "$it $artist" })
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(3)
    }

    /**
     * The search results that could be [wanted]: the same song by the same artist, about as long,
     * not another take of it. A release (MV, official audio) first, then the closest in length.
     */
    internal fun rank(hits: List<RegularYouTubeSearchHit>, wanted: Wanted): List<RegularYouTubeSearchHit> {
        val parts = RegularYouTubeParser.titleParts(wanted.title).map(::key).filter { it.length >= 2 }
        if (parts.isEmpty() || wanted.artists.isEmpty()) return emptyList()
        val artistKeys = wanted.artists.map(::key)
        val wantedText = normalizeNfkc(wanted.title).lowercase()
        // A variant the song itself is not: a song called "... (Live)" may still match live uploads.
        val variants = VARIANT_MARKERS.filterNot { it.containsMatchIn(wantedText) }
        return hits.withIndex().filter { (_, hit) ->
            val song = hit.song
            val text = normalizeNfkc(song.title).lowercase()
            val titleKey = key(song.title)
            val byKey = key(song.title + " " + song.artist)
            val seconds = song.durationText?.let(::secondsOf)
            song.videoId !in wanted.excluded &&
                parts.any { it in titleKey } &&
                artistKeys.any { it in byKey } &&
                variants.none { it.containsMatchIn(text) } &&
                (wanted.seconds == null || seconds == null ||
                    abs(seconds - wanted.seconds) <= RegularYouTubeParser.NEAR_MATCH_SECONDS)
        }.sortedWith(
            // An official upload first (the artist's channel, a verified label's, a Topic), then a release (MV,
            // official audio) over a fan's lyric or subtitled copy, then the closest in length.
            compareByDescending<IndexedValue<RegularYouTubeSearchHit>> { (_, hit) ->
                hit.officialArtist || hit.verifiedChannel || hit.song.artist.endsWith(" - Topic")
            }
                .thenByDescending { (_, hit) ->
                    RELEASE_MARKER.containsMatchIn(normalizeNfkc(hit.song.title + " " + hit.song.artist).lowercase())
                }
                .thenBy { (_, hit) -> COPY_MARKER.containsMatchIn(normalizeNfkc(hit.song.title).lowercase()) }
                .thenByDescending { (_, hit) -> parts.all { it in key(hit.song.title) } }
                .thenBy { (_, hit) ->
                    val seconds = hit.song.durationText?.let(::secondsOf)
                    if (seconds == null || wanted.seconds == null) Int.MAX_VALUE else abs(seconds - wanted.seconds)
                }
                .thenBy { it.index },
        ).map { it.value }
    }

    private fun key(value: String): String = normalizeNfkc(value).lowercase().filter(Char::isLetterOrDigit)

    internal fun secondsOf(text: String): Int? {
        val fields = text.trim().split(':').map { it.trim().toIntOrNull() ?: return null }
        if (fields.isEmpty() || fields.size > 3) return null
        return fields.fold(0) { total, field -> total * 60 + field }
    }

    private val RELEASE_MARKER = Regex("\\b(official audio|official music video|official mv|m/v|mv)\\b|뮤직비디오")

    /** A fan's copy: the song under lyrics or subtitles, often re-encoded. Kept, but after a release. */
    private val COPY_MARKER = Regex("\\b(lyrics?|sub|subs|subbed|eng sub|indo sub)\\b|가사|자막|歌詞|中字|中字幕")

    private val VARIANT_MARKERS = listOf(
        Regex("\\b(karaoke|tj|instrumental|inst|mr)\\b|노래방|반주"),
        Regex("\\b(cover|remix|sped up|slowed|nightcore)\\b|커버|리믹스"),
        Regex("\\b(live|liveclip|acoustic|concert|performance)\\b|라이브|직캠|공연"),
        Regex("\\b(reaction|teaser|preview|highlight|medley)\\b|리액션|티저|하이라이트"),
        // A broadcast stage is sung live too.
        Regex("\\b(music bank|inkigayo|m ?countdown|show ?champion|music core|the show|stage|fancam)\\b|뮤직뱅크|인기가요|음악중심|엠카|무대"),
        Regex("\\b(1 hour|one hour|loop)\\b|한\\s*시간|1\\s*시간|반복"),
    )

    // Song ID → the upload that played it, kept across launches.
    private val aliases: Preferences by lazy { Preferences.userRoot().node("com.music.laya.desktop.youtube-aliases") }

    fun savedAlias(songId: String): String? =
        runCatching { aliases.get(songId, null) }.getOrNull()?.takeIf(RegularYouTubeParser.videoIdPattern::matches)

    fun saveAlias(songId: String, playedId: String) {
        runCatching {
            val keys = aliases.keys()
            if (keys.size >= ALIAS_LIMIT) keys.take(keys.size - ALIAS_LIMIT + 1).forEach(aliases::remove)
            aliases.put(songId, playedId)
            aliases.flush()
        }
    }

    fun forgetAlias(songId: String) {
        runCatching {
            aliases.remove(songId)
            aliases.flush()
        }
    }

    /** [block], with a failure as null; cancellation still cancels. */
    private inline fun <T> attempt(block: () -> T?): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        DesktopTrackLog.log("  youtube: blocked-release lookup failed: ${failure::class.simpleName}: ${failure.message?.take(160)}")
        null
    }
}
