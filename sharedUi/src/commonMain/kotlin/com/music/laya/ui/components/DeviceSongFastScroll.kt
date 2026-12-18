package com.music.laya.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.laya.data.deviceSongSections
import com.music.laya.data.model.Song
import com.music.laya.sharedui.resources.Res
import com.music.laya.sharedui.resources.fast_scroll
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

@Composable
internal fun DeviceSongFastScroll(
    songs: List<Song>,
    state: LazyListState,
    firstSongIndex: Int,
    modifier: Modifier = Modifier,
    scrollOffset: Int = 0,
    showSections: Boolean = true,
    songsPerRow: Int = 1,
) {
    val lastRow = songs.lastIndex / songsPerRow
    if (songs.size < 2 || lastRow == 0) return
    val sections = remember(songs, showSections) {
        if (showSections) deviceSongSections(songs.map { it.title }).entries.toList() else emptyList()
    }
    val scope = rememberCoroutineScope()
    fun jumpToRow(row: Int) {
        scope.launch { state.scrollToItem(firstSongIndex + row, scrollOffset) }
    }
    var dragLabel by remember(sections, firstSongIndex) { mutableStateOf<String?>(null) }
    val trackColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)
    BoxWithConstraints(modifier.width(24.dp)) {
        if (sections.size > 1) {
            Column(
                Modifier.height(minOf(maxHeight, 14.dp * sections.size))
                    .clip(RoundedCornerShape(9.dp))
                    .background(trackColor)
                    .pointerInput(sections, firstSongIndex, scrollOffset, state, songsPerRow) {
                        detectTapGestures { location ->
                            if (size.height > 0) {
                                val index = (location.y * sections.size / size.height).toInt().coerceIn(sections.indices)
                                jumpToRow(sections[index].value / songsPerRow)
                            }
                        }
                    }
                    .pointerInput(sections, firstSongIndex, scrollOffset, state, songsPerRow) {
                        fun move(y: Float) {
                            if (size.height == 0) return
                            val target = (y * sections.size / size.height).toInt().coerceIn(sections.indices)
                            val section = sections[target]
                            if (dragLabel == section.key) return
                            dragLabel = section.key
                            jumpToRow(section.value / songsPerRow)
                        }
                        detectVerticalDragGestures(
                            onDragStart = { move(it.y) },
                            onDragEnd = { dragLabel = null },
                            onDragCancel = { dragLabel = null },
                            onVerticalDrag = { change, _ -> move(change.position.y) },
                        )
                    },
            ) {
                for ((label, index) in sections) {
                    Box(
                        Modifier.weight(1f).fillMaxWidth().semantics {
                            contentDescription = label
                            onClick {
                                jumpToRow(index / songsPerRow)
                                true
                            }
                        },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            color = MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 9.sp,
                            lineHeight = 9.sp,
                            maxLines = 1,
                        )
                    }
                }
            }
            dragLabel?.let { label ->
                Box(Modifier.matchParentSize(), contentAlignment = Alignment.CenterEnd) {
                    Text(
                        text = label,
                        modifier = Modifier.offset(x = (-34).dp)
                            .wrapContentSize(Alignment.CenterEnd, unbounded = true)
                            .clip(RoundedCornerShape(12.dp)).background(trackColor)
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                    )
                }
            }
        } else if (state.canScrollForward || state.canScrollBackward) {
            val description = stringResource(Res.string.fast_scroll)
            val trackHeight = maxHeight * 0.55f
            val thumbHeight = minOf(30.dp, trackHeight)
            Box(
                Modifier.fillMaxHeight(0.55f).fillMaxWidth()
                    .semantics { contentDescription = description }
                    .pointerInput(songs.size, firstSongIndex, scrollOffset, state, songsPerRow) {
                        var previous = -1
                        fun move(y: Float) {
                            if (size.height == 0) return
                            val fraction = (y / size.height).coerceIn(0f, 1f)
                            val target = (fraction * lastRow).roundToInt()
                            if (target == previous) return
                            previous = target
                            jumpToRow(target)
                        }
                        detectVerticalDragGestures(
                            onDragStart = { previous = -1; move(it.y) },
                            onVerticalDrag = { change, _ -> move(change.position.y) },
                        )
                    },
            ) {
                Box(Modifier.align(Alignment.Center).fillMaxHeight().width(3.dp)
                    .background(trackColor, RoundedCornerShape(2.dp)))
                Box(
                    Modifier.align(Alignment.TopCenter).offset {
                        val maxIndex = lastRow + 1 - state.layoutInfo.visibleItemsInfo.count { item ->
                            item.index >= firstSongIndex && item.offset >= 0
                        }
                        val fraction = when {
                            !state.canScrollBackward -> 0f
                            !state.canScrollForward -> 1f
                            else -> ((state.firstVisibleItemIndex - firstSongIndex).toFloat() /
                                maxIndex.coerceAtLeast(1)).coerceIn(0f, 1f)
                        }
                        IntOffset(0, ((trackHeight - thumbHeight).toPx() * fraction).roundToInt())
                    }.height(thumbHeight).width(6.dp)
                        .background(MaterialTheme.colorScheme.onSurfaceVariant, RoundedCornerShape(3.dp)),
                )
            }
        }
    }
}
