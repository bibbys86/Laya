package com.music.laya.data.settings

import com.russhwolf.settings.MapSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DockLayoutTest {
    @Test fun restoresCustomOrderVisibilityAndLabels() {
        val storage = MapSettings()
        DockPreferences.install(storage)
        try {
            DockPreferences.reload()
            assertEquals(DockTab.entries, DockPreferences.layout.value.visible(DockTab.entries))
            DockPreferences.move(DockTab.Search, -1)
            DockPreferences.setVisible(DockTab.Home, false)
            DockPreferences.setShowLabels(false)

            DockPreferences.reload()
            val saved = DockPreferences.layout.value
            assertEquals(listOf(DockTab.Explore, DockTab.Radio, DockTab.Search, DockTab.Library), saved.visible(DockTab.entries))
            assertFalse(saved.showLabels)

            DockPreferences.reset()
            assertEquals(DockLayout(), DockPreferences.layout.value)
        } finally {
            DockPreferences.reset()
        }
    }

    @Test fun temporarilyUsesHomeWhenOnlyUnavailableTabsAreEnabled() {
        val layout = DockLayout(hidden = setOf(DockTab.Home, DockTab.Library, DockTab.Search))
        assertEquals(listOf(DockTab.Home), layout.visible(listOf(DockTab.Home, DockTab.Library, DockTab.Search)))
        assertEquals(listOf(DockTab.Explore, DockTab.Radio), layout.visible(DockTab.entries))
    }

    @Test fun aPartialOrderDoesNotDropTabsAndLastEnabledTabCannotBeHidden() {
        val layout = DockLayout(order = listOf(DockTab.Radio, DockTab.Radio), hidden = DockTab.entries.toSet() - DockTab.Radio)
        assertEquals(listOf(DockTab.Radio, DockTab.Home, DockTab.Explore, DockTab.Library, DockTab.Search), layout.orderedTabs)
        assertFalse(layout.canHide(DockTab.Radio))
        assertTrue(layout.canHide(DockTab.Home))
    }
}
