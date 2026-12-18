package com.music.laya.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.laya.data.lyrics.LyricLine
import com.music.laya.data.lyrics.LyricsSource
import com.music.laya.data.lyrics.trackLyricsOffsetKey
import com.music.laya.data.model.Song
import com.music.laya.data.settings.AppSettings
import com.music.laya.data.settings.IosCustomization

@Composable
internal fun rememberTrackLyricsOffsetKey(song: Song, source: LyricsSource?, lines: List<LyricLine>?): String? =
    remember(song.videoId, song.isVideo, source, lines) {
        if (IosCustomization.installed) trackLyricsOffsetKey(song, source, lines) else null
    }

@Composable
internal fun trackLyricsOffset(key: String?): Int? {
    if (key == null) return null
    val revision by AppSettings.trackLyricsOffsetRevision.collectAsStateWithLifecycle()
    return remember(key, revision) { AppSettings.trackLyricsOffsetMs(key) }
}

@Composable
internal fun effectiveLyricsOffset(key: String?): State<Int> {
    val global by PlayerSettings.lyricsOffsetMs.collectAsStateWithLifecycle()
    return rememberUpdatedState(trackLyricsOffset(key) ?: global)
}
