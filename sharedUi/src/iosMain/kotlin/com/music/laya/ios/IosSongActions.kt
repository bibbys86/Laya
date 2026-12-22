@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package com.music.laya.ios

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.music.laya.data.NerdStats
import com.music.laya.data.SongInfo
import com.music.laya.data.SongInfoRepository
import com.music.laya.data.TrackLog
import com.music.laya.data.YtMusicRepository
import com.music.laya.data.compactCount
import com.music.laya.data.model.Song
import com.music.laya.data.model.PlaylistPrivacy
import com.music.laya.data.model.UserPlaylist
import com.music.laya.platform.currentTimeMillis
import kotlinx.coroutines.launch
import platform.Foundation.NSFileManager
import platform.Foundation.NSData
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.create
import platform.Foundation.writeToFile
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.UIKit.UIPasteboard
import com.music.laya.sharedui.resources.Res
import com.music.laya.sharedui.resources.add_to_playlist
import com.music.laya.sharedui.resources.add_to_playlist_failed
import com.music.laya.sharedui.resources.added_to_named_playlist
import com.music.laya.sharedui.resources.after_this_song
import com.music.laya.sharedui.resources.cancel
import com.music.laya.sharedui.resources.done
import com.music.laya.sharedui.resources.loading
import com.music.laya.sharedui.resources.minute_count
import com.music.laya.sharedui.resources.new_playlist
import com.music.laya.sharedui.resources.no_playlists
import com.music.laya.sharedui.resources.sleep_timer
import com.music.laya.sharedui.resources.song_info
import com.music.laya.sharedui.resources.song_info_album
import com.music.laya.sharedui.resources.song_info_comments
import com.music.laya.sharedui.resources.song_info_likes
import com.music.laya.sharedui.resources.song_info_release_date
import com.music.laya.sharedui.resources.song_info_views
import com.music.laya.sharedui.resources.turn_off_timer
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.CancellationException

@Composable
private fun playlistPrivacyLabel(privacy: PlaylistPrivacy) = when (privacy) {
    PlaylistPrivacy.PRIVATE -> iosText("비공개", "Private")
    PlaylistPrivacy.UNLISTED -> iosText("일부 공개", "Unlisted")
    PlaylistPrivacy.PUBLIC -> iosText("공개", "Public")
}

@Composable
internal fun IosCreatePlaylistDialog(
    onDismiss: () -> Unit,
    onCreate: suspend (String, PlaylistPrivacy) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var privacy by remember { mutableStateOf(PlaylistPrivacy.PRIVATE) }
    var choosingPrivacy by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!creating) onDismiss() },
        title = { Text(stringResource(Res.string.new_playlist)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(iosText("재생목록 이름", "Playlist name")) },
                    singleLine = true,
                    enabled = !creating,
                )
                Box {
                    OutlinedButton(onClick = { choosingPrivacy = true }, enabled = !creating) {
                        Text(playlistPrivacyLabel(privacy))
                    }
                    DropdownMenu(expanded = choosingPrivacy, onDismissRequest = { choosingPrivacy = false }) {
                        PlaylistPrivacy.entries.forEach { choice ->
                            DropdownMenuItem(text = { Text(playlistPrivacyLabel(choice)) }, onClick = {
                                privacy = choice
                                choosingPrivacy = false
                            })
                        }
                    }
                }
                if (failed) Text(
                    iosText("재생목록을 만들지 못했어요. 잠시 후 다시 시도해 주세요.", "Couldn’t create the playlist. Try again shortly."),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && !creating,
                onClick = {
                    creating = true
                    failed = false
                    scope.launch {
                        try {
                            onCreate(name.trim(), privacy)
                            onDismiss()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            TrackLog.w("Laya", "Playlist creation failed (${failure::class.simpleName})")
                            failed = true
                        } finally {
                            creating = false
                        }
                    }
                },
            ) {
                Text(if (creating) stringResource(Res.string.loading) else iosText("만들기", "Create"))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !creating) { Text(stringResource(Res.string.cancel)) } },
    )
}

@Composable
internal fun IosDeletePlaylistDialog(title: String, onDismiss: () -> Unit, onDelete: suspend () -> Unit) {
    val scope = rememberCoroutineScope()
    var deleting by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!deleting) onDismiss() },
        title = { Text(iosText("재생목록 삭제", "Delete playlist")) },
        text = { Text(if (failed) iosText("재생목록을 삭제하지 못했어요. 다시 시도해 주세요.", "Couldn’t delete the playlist. Try again.")
            else iosText("‘$title’을 YouTube 계정에서 삭제할까요?", "Delete ‘$title’ from your YouTube account?")) },
        confirmButton = {
            TextButton(
                enabled = !deleting,
                onClick = {
                    if (deleting) return@TextButton
                    deleting = true
                    failed = false
                    scope.launch {
                        try {
                            onDelete()
                            onDismiss()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            TrackLog.w("Laya", "Playlist deletion failed (${failure::class.simpleName})")
                            failed = true
                        } finally {
                            deleting = false
                        }
                    }
                },
            ) {
                Text(if (deleting) stringResource(Res.string.loading) else iosText("삭제", "Delete"),
                    color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !deleting) { Text(stringResource(Res.string.cancel)) } },
    )
}

/** Android's "Copy log": the same TrackLog export (header, NerdStats, the track's resolver/source/player lines) on the pasteboard. Returns the line count. */
internal suspend fun copyTrackLog(song: Song): Int {
    // The Dynamic Island / lock screen association goes along: why tapping it may not open Laya (#27).
    val text = TrackLog.forTrack(song, NerdStats.current.value) +
        (IosNative.host?.let { "\n${it.proxyRoutingDiagnostics()}\n\n${it.nowPlayingDiagnostics()}\n" } ?: "")
    UIPasteboard.generalPasteboard.string = text
    return text.lines().count()
}

internal fun sharePlaybackLog(text: String): Boolean {
    val path = NSTemporaryDirectory() + "Laya-playback-${currentTimeMillis()}.txt"
    val bytes = text.encodeToByteArray()
    if (bytes.isEmpty()) return false
    val data = bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.toULong()) }
    if (!data.writeToFile(path, true)) return false
    val cleanup: () -> Unit = { NSFileManager.defaultManager.removeItemAtPath(path, null) }
    return presentShare(listOf(NSURL.fileURLWithPath(path)), onComplete = cleanup).also {
        if (!it) cleanup()
    }
}

@Composable
private fun PickRow(label: String, onClick: () -> Unit) = ListItem(
    headlineContent = { Text(label) },
    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    modifier = Modifier.clickable(onClick = onClick),
)

/** Sleep timer picker with Android's presets (15/30/45/60) plus "end of track" and off. */
@Composable
internal fun IosSleepTimerDialog(player: IosPlayer, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(iosText("취침 타이머", "Sleep timer")) },
        text = {
            Column {
                listOf(15, 30, 45, 60).forEach { m ->
                    PickRow(iosText("${m}분", "$m minutes") + if (player.sleepMinutes == m) "  ✓" else "") { player.startSleep(m); onDismiss() }
                }
                PickRow(iosText("이 곡이 끝나면", "End of track") + if (player.sleepAfterTrack) "  ✓" else "") { player.startSleepAfterTrack(); onDismiss() }
                if (player.sleepMinutes != null || player.sleepAfterTrack) PickRow(iosText("끄기", "Turn off")) { player.cancelSleep(); onDismiss() }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(iosText("완료", "Done")) } },
    )
}

/** Same lookup as Android's SongInfoDialog (SongInfoRepository), same five rows. */
@Composable
internal fun IosSongInfoDialog(song: Song, onDismiss: () -> Unit) {
    val info by produceState<SongInfo?>(null, song) { value = SongInfoRepository.load(song) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(iosText("곡 정보", "Song info")) },
        text = {
            Column {
                Text(song.title)
                Text(song.artist)
                if (info == null) Text(iosText("불러오는 중…", "Loading…"))
                else listOf(
                    stringResource(Res.string.song_info_album) to (info?.album ?: song.albumName),
                    stringResource(Res.string.song_info_release_date) to (info?.releaseDate ?: info?.releaseYear),
                    stringResource(Res.string.song_info_views) to info?.views?.let(::compactCount),
                    stringResource(Res.string.song_info_likes) to info?.likes,
                    stringResource(Res.string.song_info_comments) to info?.comments,
                ).forEach { (k, v) ->
                    ListItem(
                        headlineContent = { Text(iosLabel(k)) },
                        trailingContent = { Text(v ?: "—") },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(iosText("완료", "Done")) } },
    )
}

/** Lists the account's playlists (the call Android's picker makes) and adds [song] to the tapped one. */
@Composable
internal fun IosPlaylistPicker(song: Song, onDismiss: () -> Unit, notify: (String) -> Unit) =
    IosPlaylistPicker(listOf(song), onDismiss, notify)

/** The same picker for many tracks — the queue's selection. */
@Composable
internal fun IosPlaylistPicker(songs: List<Song>, onDismiss: () -> Unit, notify: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var query by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
    // Regular YouTube rows go through www.youtube.com, where the account's playlists are the same ones: the YouTube
    // Music API may be closed to it (no proxy in a blocked region).
    val regular = songs.isNotEmpty() && songs.all { it.isRegularYouTube }
    val playlists by produceState<List<UserPlaylist>?>(null) {
        value = if (regular) {
            runCatching { IosRegularYouTube.playlistsForAdding() }.getOrDefault(emptyList())
                .map { (title, id) -> UserPlaylist(playlistId = id, title = title, subtitle = "", thumbnailUrl = null) }
        } else YtMusicRepository.userPlaylists().getOrDefault(emptyList())
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(iosText("플레이리스트에 추가", "Add to playlist")) },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                androidx.compose.material3.OutlinedTextField(query, { query = it }, label = { Text(iosText("플레이리스트 검색", "Search playlists")) }, singleLine = true)
                val list = playlists?.filter { query.isBlank() || it.title.contains(query.trim(), ignoreCase = true) }
                if (list == null) Text(iosText("불러오는 중…", "Loading…")) else if (list.isEmpty()) Text(iosText("검색 결과 없음", "No playlists"))
                list?.forEach { p ->
                    PickRow(p.title) {
                        onDismiss()
                        scope.launch {
                            val ids = songs.map { it.videoId }.distinct()
                            (if (regular) runCatching { IosRegularYouTube.addToPlaylist(p.playlistId, ids) }
                                else YtMusicRepository.addToPlaylist(p.playlistId, ids))
                                .onSuccess { notify(if (com.music.laya.data.settings.IosCustomization.language.value == "ko") "${p.title}에 추가했습니다" else "Added to ${p.title}") }
                                .onFailure { notify(if (com.music.laya.data.settings.IosCustomization.language.value == "ko") "${p.title}에 추가하지 못했습니다" else "Couldn't add to ${p.title}") }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onDismiss) { Text(iosText("취소", "Cancel")) } },
    )
}
