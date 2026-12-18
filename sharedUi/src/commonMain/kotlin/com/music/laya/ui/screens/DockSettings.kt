package com.music.laya.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.music.laya.data.settings.DockLayout
import com.music.laya.data.settings.DockPreferences
import com.music.laya.data.settings.DockTab
import com.music.laya.sharedui.resources.*
import com.music.laya.ui.components.BottomTab
import com.music.laya.ui.components.DragHandle
import com.music.laya.ui.components.rememberReorderState
import com.music.laya.ui.components.reorderableRow
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun DockTab.localizedTab(): BottomTab = when (this) {
    DockTab.Home -> BottomTab(stringResource(Res.string.dock_tab_home), Icons.Filled.Home)
    DockTab.Explore -> BottomTab(stringResource(Res.string.explore), Icons.Filled.Explore)
    DockTab.Radio -> BottomTab(stringResource(Res.string.radio), Icons.Filled.Radio)
    DockTab.Library -> BottomTab(stringResource(Res.string.library), Icons.Filled.LibraryMusic)
    DockTab.Search -> BottomTab(stringResource(Res.string.search), Icons.Filled.Search)
}

@Composable
internal fun DockTabEditor(layout: DockLayout) {
    val reorder = rememberReorderState(layout.orderedTabs, DockPreferences::setOrder)
    reorder.order.forEachIndexed { index, tab ->
        key(tab) {
            val item = tab.localizedTab()
            val moveUp = stringResource(Res.string.home_move_section_up, item.label)
            val moveDown = stringResource(Res.string.home_move_section_down, item.label)
            val visible = tab !in layout.hidden
            if (index > 0) RowDivider()
            Row(
                modifier = Modifier.fillMaxWidth().reorderableRow(reorder, tab)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .heightIn(min = 56.dp).padding(start = 4.dp, end = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DragHandle(
                    reorder, tab, stringResource(Res.string.drag_to_reorder),
                    Modifier.size(44.dp).padding(10.dp).semantics {
                        customActions = buildList {
                            if (index > 0) add(CustomAccessibilityAction(moveUp) { DockPreferences.move(tab, -1) })
                            if (index < reorder.order.lastIndex) {
                                add(CustomAccessibilityAction(moveDown) { DockPreferences.move(tab, 1) })
                            }
                        }
                    },
                )
                Icon(item.icon, contentDescription = null, modifier = Modifier.size(22.dp),
                    tint = MaterialTheme.colorScheme.onBackground)
                Text(item.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Switch(
                    checked = visible,
                    onCheckedChange = { DockPreferences.setVisible(tab, it) },
                    enabled = !visible || layout.canHide(tab),
                    modifier = Modifier.semantics { contentDescription = item.label },
                )
            }
        }
    }
    if (layout != DockLayout()) {
        RowDivider()
        TextButton(onClick = DockPreferences::reset, modifier = Modifier.padding(horizontal = 12.dp)) {
            Text(stringResource(Res.string.dock_reset))
        }
    }
}
