package com.music.laya.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player

/** Selects the replacement before removing the old source, keeping its place in the queue. */
internal fun Player.replaceCurrentRendition(replacement: MediaItem, positionMs: Long): Boolean {
    if (currentMediaItem?.mediaId != replacement.mediaId || isPlayingAd) return false
    val originalIndex = currentMediaItemIndex
    val replacementIndex = originalIndex + 1
    addMediaItem(replacementIndex, replacement)
    seekTo(replacementIndex, positionMs)
    if (currentMediaItemIndex != replacementIndex) {
        removeMediaItem(replacementIndex)
        return false
    }
    removeMediaItem(originalIndex)
    return true
}
