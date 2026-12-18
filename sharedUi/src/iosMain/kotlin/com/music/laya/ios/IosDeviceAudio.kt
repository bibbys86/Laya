package com.music.laya.ios

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.music.laya.data.model.Song
import com.music.laya.data.model.playingRowMatcher
import com.music.laya.data.sortedForLibrary
import com.music.laya.data.settings.LocalMusicSort
import com.music.laya.platform.ioDispatcher
import com.music.laya.sharedui.resources.*
import com.music.laya.ui.components.DeviceSongFastScroll
import com.music.laya.ui.components.SongRow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jetbrains.compose.resources.stringResource

internal const val DEVICE_AUDIO_BROWSE_ID = "local:device-audio"
internal const val DEVICE_AUDIO_TRACK_PREFIX = "device-audio:"

internal object IosDeviceAudio {
    @Serializable
    private data class ImportedFile(
        val id: String,
        val title: String,
        val artist: String,
        val durationMs: Long,
        val url: String? = null,
    )

    fun isImported(videoId: String) = videoId.startsWith(DEVICE_AUDIO_TRACK_PREFIX)

    suspend fun songs(): List<Song> = withContext(ioDispatcher) {
        val encoded = IosNative.host?.deviceAudioFilesJson() ?: return@withContext emptyList()
        runCatching { Json.decodeFromString<List<ImportedFile>>(encoded) }.getOrDefault(emptyList())
            .mapNotNull { file ->
                val url = file.url ?: return@mapNotNull null
                val seconds = file.durationMs / 1000
                Song(
                    videoId = DEVICE_AUDIO_TRACK_PREFIX + file.id,
                    title = file.title,
                    artist = file.artist,
                    thumbnailUrl = null,
                    durationText = if (seconds > 0) "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}" else null,
                    localUri = url,
                )
            }.sortedForLibrary(LocalMusicSort.TITLE_ASC)
    }

    suspend fun remove(song: Song): Boolean = withContext(ioDispatcher) {
        IosNative.host?.removeDeviceAudioFile(song.videoId.removePrefix(DEVICE_AUDIO_TRACK_PREFIX)) == true
    }
}

@Composable
internal fun IosDeviceAudioPage(
    currentSong: Song?,
    isPlaying: Boolean,
    padding: PaddingValues,
    onPlay: (List<Song>, Int) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    var songs by remember { mutableStateOf<List<Song>?>(null) }
    var removing by remember { mutableStateOf<Song?>(null) }
    val importError = stringResource(Res.string.device_audio_import_failed)
    LaunchedEffect(Unit) { songs = IosDeviceAudio.songs() }
    val shown = songs.orEmpty()
    val current = playingRowMatcher(shown, currentSong)

    Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
        Text(
            text = stringResource(Res.string.device_audio_files),
            style = MaterialTheme.typography.displayLarge,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
        TextButton(
            onClick = {
                IosNative.host?.pickDeviceAudioFiles { error ->
                    if (error != null) IosPlayerHost.showMessage(importError)
                    scope.launch { songs = IosDeviceAudio.songs() }
                }
            },
            modifier = Modifier.padding(horizontal = 12.dp),
        ) {
            Text(stringResource(Res.string.import_device_audio))
        }
        Box(Modifier.weight(1f)) {
            LazyColumn(state = list, contentPadding = PaddingValues(bottom = padding.calculateBottomPadding())) {
                if (songs?.isEmpty() == true) {
                    item {
                        Text(
                            stringResource(Res.string.device_audio_empty),
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                itemsIndexed(shown, key = { _, song -> song.videoId }) { index, song ->
                    SongRow(
                        song = song,
                        onClick = { onPlay(shown, index) },
                        modifier = if (shown.size > 1) Modifier.padding(end = 24.dp) else Modifier,
                        onLongPress = { removing = song },
                        isCurrent = current(song),
                        isPlaying = current(song) && isPlaying,
                    )
                }
            }
            DeviceSongFastScroll(
                songs = shown,
                state = list,
                firstSongIndex = 0,
                modifier = Modifier.align(Alignment.CenterEnd).padding(bottom = padding.calculateBottomPadding()),
            )
        }
    }

    removing?.let { track ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(iosText("가져온 파일 삭제", "Remove imported file")) },
            text = { Text(track.title) },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    scope.launch {
                        if (IosDeviceAudio.remove(track)) songs = IosDeviceAudio.songs()
                    }
                }) { Text(iosText("삭제", "Remove")) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(iosText("취소", "Cancel")) } },
        )
    }
}
