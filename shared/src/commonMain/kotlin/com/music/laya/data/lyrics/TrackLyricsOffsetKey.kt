package com.music.laya.data.lyrics

import com.music.laya.data.model.Song
import okio.ByteString.Companion.encodeUtf8

/** Identifies the recording and the provider's original timeline, independently of translations. */
fun trackLyricsOffsetKey(song: Song, source: LyricsSource?, lines: List<LyricLine>?): String? {
    if (source == null || lines.isNullOrEmpty() || lines.none { it.timeMs > 0 && !it.isGap }) return null
    return buildString {
        append(song.videoId.length).append(':').append(song.videoId)
        append(':').append(song.isVideo).append(':').append(source.name)
        for (line in lines) {
            append(':').append(line.timeMs).append(':').append(line.text.length).append(':').append(line.text)
            for (word in line.words) append(':').append(word.startMs).append(':').append(word.endMs)
        }
    }.encodeUtf8().sha256().hex()
}
