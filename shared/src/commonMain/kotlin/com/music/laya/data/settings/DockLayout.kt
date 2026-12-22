package com.music.laya.data.settings

import com.russhwolf.settings.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class DockTab { Home, Explore, Radio, Library, Search }

@Serializable
data class DockLayout(
    val order: List<DockTab> = DockTab.entries,
    val hidden: Set<DockTab> = emptySet(),
    val showLabels: Boolean = true,
) {
    val orderedTabs: List<DockTab> get() = (order + DockTab.entries).distinct()

    /** A connection mode can temporarily make every enabled tab unavailable. */
    fun visible(available: List<DockTab>): List<DockTab> =
        orderedTabs.filter { it in available && it !in hidden }.ifEmpty { available.take(1) }

    fun canHide(tab: DockTab): Boolean = DockTab.entries.any { it != tab && it !in hidden }
}

object DockPreferences {
    private const val KEY = "dock_layout_v1"
    private val json = Json { ignoreUnknownKeys = true }
    private var store: Settings? = null
    private val value = MutableStateFlow(DockLayout())
    val layout = value.asStateFlow()

    internal fun install(settings: Settings) { store = settings }

    internal fun reload() {
        value.value = store?.getStringOrNull(KEY)?.let {
            runCatching { json.decodeFromString<DockLayout>(it) }.getOrNull()
        }?.takeIf { it.hidden.size < DockTab.entries.size } ?: DockLayout()
    }

    fun setOrder(order: List<DockTab>) = save(value.value.copy(order = order))

    fun setVisible(tab: DockTab, visible: Boolean) {
        val current = value.value
        if (!visible && !current.canHide(tab)) return
        save(current.copy(hidden = if (visible) current.hidden - tab else current.hidden + tab))
    }

    fun setShowLabels(show: Boolean) = save(value.value.copy(showLabels = show))

    fun move(tab: DockTab, offset: Int): Boolean {
        val order = value.value.orderedTabs.toMutableList()
        val from = order.indexOf(tab)
        val to = from + offset
        if (to !in order.indices) return false
        order.add(to, order.removeAt(from))
        setOrder(order)
        return true
    }

    fun reset() = save(DockLayout())

    private fun save(layout: DockLayout) {
        store?.putString(KEY, json.encodeToString(layout))
        value.value = layout
    }
}
