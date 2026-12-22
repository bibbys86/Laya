package com.music.laya.ui.navigation

import com.music.laya.data.AppProxyScope
import com.music.laya.data.settings.DockTab

/** Logical tab identities stay fixed when the proxy changes the visible set. */
internal object PhoneTabs {
    const val HOME = 0
    const val EXPLORE = 1
    const val RADIO = 2
    const val LIBRARY = 3
    const val SEARCH = 4

    private val dockTabs = mapOf(
        HOME to DockTab.Home,
        EXPLORE to DockTab.Explore,
        RADIO to DockTab.Radio,
        LIBRARY to DockTab.Library,
        SEARCH to DockTab.Search,
    )
    private val tabIds = dockTabs.entries.associate { (id, tab) -> tab to id }

    fun dockTab(id: Int): DockTab = dockTabs.getValue(id)
    fun id(tab: DockTab): Int = tabIds.getValue(tab)

    fun visible(scope: AppProxyScope): List<Int> = when (scope) {
        AppProxyScope.OFF -> listOf(HOME, LIBRARY, SEARCH)
        AppProxyScope.LISTS_ONLY, AppProxyScope.ALL -> listOf(HOME, EXPLORE, RADIO, LIBRARY, SEARCH)
    }
}
