package com.music.laya.data.innertube

import com.metrolist.innertubex.models.YouTubeClient
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * YouTube Studio's iPhone app (yt-dlp's `ios_producer`): the fallback for "made for kids" videos.
 *
 * Ported from BitChord iOS (bibbys86/BitChord-iOS 155c371, `StreamClientProfile.iosProducer`).
 * Kids videos are refused by the identities InnerTubeX walks without a PoToken — visionOS and
 * ANDROID_VR answer UNPLAYABLE ("This video is not available"), the embedded player answers
 * SABR-only — and iOS has no BotGuard minter, so on the phone nothing in the catalog plays them.
 * This client answers OK for them with direct `url` formats (139/140, AAC in MP4): no `n`
 * parameter, no PoToken, no player script, no sign-in.
 *
 * Measured 2026-11-29 on OWPQlTzZa_I / aKhws0joxDA (kids) and dQw4w9WgXcQ: OK with InnerTubeX's
 * request shape, and ranges past the first MiB of itag 140 answer 206 with `audio/mp4`.
 *
 * It sits after InnerTubeX and before NewPipe (see [StreamResolver]): it is asked only when the
 * ordinary walk found nothing, so ordinary tracks keep the path they had.
 */
object IosProducerFallback {
    const val CLIENT_NAME = "IOS_PRODUCER"
    const val CLIENT_VERSION = "0.147.945"
    const val USER_AGENT =
        "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"

    /** The identity InnerTubeX sends the player request as. Signed out: no cookie, no auth header. */
    val client = YouTubeClient(
        clientName = CLIENT_NAME,
        clientVersion = CLIENT_VERSION,
        clientId = "92",
        userAgent = USER_AGENT,
        osName = "iPhone",
        osVersion = "18.3.2.22D82",
        deviceMake = "Apple",
        deviceModel = "iPhone16,2",
        includeUserAgentInContext = true,
        friendlyName = "iOS Producer (made-for-kids fallback)",
    )

    /** What googlevideo must see on the media fetch for a URL this client minted. */
    val mediaHeaders: Map<String, String> = mapOf("User-Agent" to USER_AGENT)

    /** One direct audio format the player response offered. */
    class Format(
        val itag: Int,
        val url: String,
        val mimeType: String,
        val bitrate: Int,
        val contentLength: Long?,
    ) {
        val kbps: Int get() = bitrate / 1000
        val isM4a: Boolean get() = mimeType.startsWith("audio/mp4")
    }

    /** The answer to one player request, reduced to what playback needs. */
    class Answer(val status: String?, val reason: String?, val formats: List<Format>, val loudnessDb: Double?)

    fun read(root: JsonObject): Answer {
        val playability = root["playabilityStatus"] as? JsonObject
        val status = playability?.get("status")?.jsonPrimitive?.contentOrNull
        val reason = playability?.get("reason")?.jsonPrimitive?.contentOrNull
        val streaming = root["streamingData"] as? JsonObject
        val formats = runCatching { streaming?.get("adaptiveFormats")?.jsonArray }.getOrNull().orEmpty()
            .mapNotNull { element ->
                val f = element as? JsonObject ?: return@mapNotNull null
                val mime = f["mimeType"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                if (!mime.startsWith("audio/")) return@mapNotNull null
                // A ciphered format (signatureCipher) needs the player script this fallback exists to avoid.
                val url = f["url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                Format(
                    itag = f["itag"]?.jsonPrimitive?.intOrNull ?: 0,
                    url = url,
                    mimeType = mime,
                    bitrate = f["bitrate"]?.jsonPrimitive?.intOrNull ?: 0,
                    contentLength = f["contentLength"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                        ?: f["contentLength"]?.jsonPrimitive?.longOrNull,
                )
            }
        val loudness = runCatching {
            root["playerConfig"]?.jsonObject?.get("audioConfig")?.jsonObject?.get("loudnessDb")?.jsonPrimitive?.doubleOrNull
        }.getOrNull()
        return Answer(status, reason, formats, loudness)
    }

    /**
     * The format to play: the best one at or under [maxKbps], else the cheapest — the same rule as
     * [StreamResolver]'s own selection. [requireM4a] keeps to AAC in MP4 (iOS's AVPlayer, exported
     * downloads); this client has offered nothing else so far, but the rule must not depend on it.
     */
    fun pick(formats: List<Format>, maxKbps: Int, requireM4a: Boolean): Format? {
        val usable = if (requireM4a) formats.filter { it.isM4a } else formats
        if (usable.isEmpty()) return null
        return usable.filter { it.kbps <= maxKbps }.maxByOrNull { it.bitrate }
            ?: usable.minByOrNull { it.bitrate }
    }
}
