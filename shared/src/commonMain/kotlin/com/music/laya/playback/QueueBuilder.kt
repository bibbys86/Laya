package com.music.laya.playback

import com.music.laya.data.model.Song
import com.music.laya.data.sources.TrackMatcher
import com.music.laya.data.settings.AppSettings
import com.music.laya.platform.normalizeNfkc
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Builds the station that plays on after a one-off song.
 *
 * Shared: Android and the desktop assemble the same station from the same
 * watch queue, so the de-duplication and the per-artist caps are one
 * implementation rather than two that drift.
 *
 * Two problems this exists to solve:
 *
 *  - YouTube's watch queues routinely carry the same recording twice — the
 *    official audio and the music video are separate videoIds with near
 *    identical titles — so de-duping on id alone lets a track play, then play
 *    again as its video. Songs are matched on a normalised title plus lead
 *    artist instead.
 *
 *  - A radio mix leans hard on the seed's own artist. Capping how many tracks
 *    any one artist contributes keeps a station from turning into a single
 *    artist's discography.
 */
object QueueBuilder {

    /** No more than this many tracks by one artist in a single batch. */
    const val PER_ARTIST_LIMIT = 2

    /** The artist the station was seeded on gets more room, but not the run of it. */
    const val SEED_ARTIST_LIMIT = 4

    /** Fewer videos than this in a mix and a video station plays on with its songs too. */
    const val MIN_VIDEO_STATION = 3

    /**
     * The subset of [candidates] worth appending after [existing]: nothing
     * already queued, nothing repeated, at most [limit] tracks.
     */
    fun extend(
        existing: List<Song>,
        candidates: List<Song>,
        limit: Int,
        preferVideos: Boolean = false,
        matchAlternateCredits: Boolean = false,
    ): List<Song> {
        if (limit <= 0 || candidates.isEmpty()) return emptyList()
        val seenIds = existing.mapTo(mutableSetOf()) { it.videoId }
        val byTitle = existing.map { Recording(it, matchAlternateCredits) }.groupByTo(mutableMapOf(), Recording::title)
        val perArtist = mutableMapOf<String, Int>()
        val seedArtists = existing.lastOrNull()?.artist?.let { artistSet(it, matchAlternateCredits) }.orEmpty()
        val out = mutableListOf<Song>()

        // A mix pairs all but every track with its own music-video upload —
        // the same recording under a different id, titled far enough apart
        // ("Dildaara (Stand By Me)" against "Lyrical Video: Dildara Song")
        // that no title match will catch it. The catalogue cut is the one a
        // music app wants; videos only stand in when there is nothing else.
        // [preferVideos] turns that round for a station playing on from a music
        // video: its videos, where the mix has enough of them to be one.
        val songsOnly = candidates.filterNot { it.isVideo }
        val videosOnly = candidates.filter { it.isVideo }
        val ordered = when {
            preferVideos && videosOnly.size >= MIN_VIDEO_STATION -> videosOnly
            preferVideos -> candidates
            matchAlternateCredits && songsOnly.isNotEmpty() ->
                songsOnly + videosOnly.filter { recordingVersion(it.title).isNotEmpty() }
            else -> songsOnly.ifEmpty { candidates }
        }

        for (candidate in ordered) {
            if (out.size >= limit) break
            if (candidate.videoId in seenIds) continue
            val recording = Recording(candidate, matchAlternateCredits)
            if (byTitle[recording.title]?.any { it.matches(recording) } == true) continue

            val artists = recording.artists
            val key = artists.minOrNull()
            if (key != null) {
                val cap = if (artists.any { it in seedArtists }) {
                    SEED_ARTIST_LIMIT
                } else {
                    PER_ARTIST_LIMIT
                }
                val played = perArtist[key] ?: 0
                if (played >= cap) continue
                perArtist[key] = played + 1
            }

            seenIds += candidate.videoId
            byTitle.getOrPut(recording.title) { mutableListOf() } += recording
            out += candidate
        }
        return out
    }

    /** A larger queue may need a second batch after deduplication and the per-artist cap. */
    suspend fun extendAutoplay(
        existing: List<Song>,
        candidates: List<Song>,
        limit: Int,
        preferVideos: Boolean = false,
        more: suspend (Song) -> List<Song>,
    ): List<Song> {
        val first = extend(existing, candidates, limit, preferVideos, matchAlternateCredits = true)
        if (limit <= AppSettings.DEFAULT_AUTOPLAY_QUEUE_SIZE || first.size >= limit) return first
        val seed = first.lastOrNull() ?: return first
        val extra = withTimeoutOrNull(4_000) {
            try {
                more(seed)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
        }.orEmpty()
        return if (extra.isEmpty()) first else extend(existing, candidates + extra, limit, preferVideos, matchAlternateCredits = true)
    }

    /**
     * Whether two entries are the same recording. Ids differ between the audio
     * and video cuts of a track, which is exactly the case id equality misses.
     */
    fun isSameRecording(a: Song, b: Song, matchAlternateCredits: Boolean = false): Boolean =
        a.videoId == b.videoId || Recording(a, matchAlternateCredits).matches(Recording(b, matchAlternateCredits))

    private class Recording(song: Song, private val matchAlternateCredits: Boolean) {
        val artists = artistSet(song.artist, matchAlternateCredits) +
            if (matchAlternateCredits) song.artists.flatMap { artistSet(it.name, true) } else emptyList()
        val title = if (!matchAlternateCredits) normalisedTitle(song.title) else {
            val separator = UPLOAD_CREDIT_SEPARATOR.find(song.title)
            val uncredited = if (separator != null &&
                artistSet(song.title.substring(0, separator.range.first), true).any { it in artists }
            ) song.title.substring(separator.range.last + 1) else song.title
            normalisedTitle(uncredited, true)
        }
        private val artistIds = if (matchAlternateCredits) {
            (song.artists.mapNotNull { it.browseId } + listOfNotNull(song.artistId)).toSet()
        } else emptySet()
        private val version = if (matchAlternateCredits) recordingVersion(song.title) else emptyList()
        private val seconds = if (matchAlternateCredits) TrackMatcher.secondsOf(song.durationText) else null
        private val video = song.isVideo

        fun matches(other: Recording): Boolean {
            if (title.isEmpty() || title != other.title || version != other.version) return false
            if (!matchAlternateCredits) return artists.isEmpty() || other.artists.isEmpty() || artists.any { it in other.artists }
            val drift = seconds?.let { a -> other.seconds?.let { b -> abs(a - b) } }
            // An MV can include a short intro or outro. A longer difference can be a different take.
            if (drift != null && drift > (if (video || other.video) 12 else 5)) return false
            if (artistIds.any { it in other.artistIds } || artists.any { it in other.artists }) return true
            return drift != null && drift <= 4 &&
                artists.any { name -> other.artists.any { sameHangulCredit(name, it) } }
        }
    }

    /** Preserve edition markers before the general title cleanup removes brackets. */
    private fun recordingVersion(title: String): List<String> =
        VERSION.findAll(normalizeNfkc(title).lowercase())
            .map { it.value.trim().replace(SPACES, " ") }
            .toList()

    private fun sameHangulCredit(left: String, right: String): Boolean {
        val leftHangul = left.any { it in '가'..'힣' }
        val rightHangul = right.any { it in '가'..'힣' }
        if (leftHangul == rightHangul) return false
        val hangul = if (leftHangul) left else right
        val latin = (if (leftHangul) right else left).replace(" ", "")
        if (latin.length < 3 || latin.any { it !in 'a'..'z' }) return false
        return romanisedHangul(hangul) == latin
    }

    private fun romanisedHangul(text: String): String = buildString {
        for (letter in text) {
            if (letter == ' ') continue
            if (letter !in '가'..'힣') {
                append(letter)
                continue
            }
            val syllable = letter - '가'
            append(HANGUL_INITIALS[syllable / 588])
            append(HANGUL_VOWELS[syllable / 28 % 21])
            append(HANGUL_FINALS[syllable % 28])
        }
    }

    /**
     * `Kesariya (From "Brahmastra") | Official Video` and `Kesariya` are one
     * recording as far as a queue is concerned. Remix and cover markers are
     * deliberately left in — those really are different tracks.
     */
    fun normalisedTitle(raw: String, matchAlternateCredits: Boolean = false): String =
        (if (matchAlternateCredits) normalizeNfkc(raw).lowercase().replace(REMASTER_LABEL, " ").replace(APOSTROPHE, "") else raw)
        .lowercase()
        .substringBefore(" | ")
        .replace(NOISE, " ")
        .replace(PUNCTUATION, " ")
        .replace(SPACES, " ")
        .trim()

    /** The cast behind a credit, split out so billing order stops mattering. */
    fun artistSet(raw: String, matchAlternateCredits: Boolean = false): Set<String> =
        (if (matchAlternateCredits) normalizeNfkc(raw).lowercase().replace(CREDIT_SEPARATOR, ",").replace(APOSTROPHE, "")
        else raw.lowercase())
        .replace(TOPIC, " ")
        .split(",", "&", "·", "•", ";", " feat", " ft.", " ft ", " x ", " with ")
        .map { it.replace(PUNCTUATION, " ").replace(SPACES, " ").trim() }
        .filter { it.isNotEmpty() }
        .toSet()

    private val NOISE = Regex(
        """\((?:official|lyric|lyrics|lyrical|audio|video|visuali[sz]er|full song|hd|4k)[^)]*\)""" +
            """|\(from[^)]*\)""" +
            """|\[[^]]*]""" +
            """|\b(?:official (?:video|audio|music video)|lyrical video|full video|4k video)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val HANGUL_INITIALS = "g kk n d tt r m b pp s ss _ j jj ch k t p h".split(' ').map { it.removePrefix("_") }
    private val HANGUL_VOWELS = "a ae ya yae eo e yeo ye o wa wae oe yo u wo we wi yu eu ui i".split(' ')
    private val HANGUL_FINALS = "_ k k k n n n t l k m l l l p l m p p t t ng t t k t p t".split(' ').map { it.removePrefix("_") }
    private val CREDIT_SEPARATOR = Regex("""\s+(?:및|그리고)\s+|\s+\(?(?:feat(?:uring)?|ft)\.?\s+""")
    private val UPLOAD_CREDIT_SEPARATOR = Regex("""\s+[-–—]\s+""")
    private val APOSTROPHE = Regex("['’ʼ]")
    private val REMASTER_LABEL = Regex("""(?:\(|\[|\s[-–—]\s)\s*(?:\d{4}\s+)?remaster(?:ed)?(?:\s+\d{4})?\s*[)\]]?$""")
    private val VERSION = Regex(
        """(?:\(|\[)[^\])]*(?:\b(?:live|cover|remix|acoustic|instrumental|demo|karaoke|sped up|slowed|nightcore|performance|rehearsal)\b|라이브|커버|리믹스|어쿠스틱|직캠|무대)[^\])]*(?:\)|\])""" +
            """|(?:\s[-–—]\s|\s+)(?:live(?: at .+)?|cover|remix|acoustic|instrumental|demo|karaoke|sped up|slowed|nightcore|performance|rehearsal|라이브|커버|리믹스|어쿠스틱|직캠|무대)$""",
    )
    private val TOPIC = Regex("""\s*-\s*topic\b""", RegexOption.IGNORE_CASE)
    private val PUNCTUATION = Regex("""[^\p{L}\p{N}]+""")
    private val SPACES = Regex("""\s+""")
}
