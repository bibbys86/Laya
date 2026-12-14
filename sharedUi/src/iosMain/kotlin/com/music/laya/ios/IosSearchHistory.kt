package com.music.laya.ios

import com.music.laya.data.model.SearchHistoryEntity
import com.russhwolf.settings.NSUserDefaultsSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import platform.Foundation.NSUserDefaults

/** Recent searches, same shape and 20-entry cap as Android's SearchHistory; stored as JSON in NSUserDefaults. */
internal object IosSearchHistory {
    private const val KEY = "search_history"
    private const val ADDON_KEY = "addon_search_history"
    private const val YOUTUBE_KEY = "regular_youtube_search_history"
    private const val MAX_ENTRIES = 20
    private val prefs = NSUserDefaultsSettings(NSUserDefaults.standardUserDefaults)
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(SearchHistoryEntity.serializer())
    private val querySerializer = ListSerializer(String.serializer())

    private val _recent = MutableStateFlow(
        runCatching { json.decodeFromString(serializer, prefs.getString(KEY, "[]")) }.getOrDefault(emptyList()),
    )
    val recent: StateFlow<List<SearchHistoryEntity>> = _recent

    fun record(entity: SearchHistoryEntity) =
        save((listOf(entity) + _recent.value.filterNot { it.id.equals(entity.id, ignoreCase = true) }).take(MAX_ENTRIES))

    fun remove(id: String) = save(_recent.value.filterNot { it.id.equals(id, ignoreCase = true) })

    fun clear() = save(emptyList())

    private val _youtubeRecent = MutableStateFlow(loadQueries(YOUTUBE_KEY))
    val youtubeRecent: StateFlow<List<String>> = _youtubeRecent
    private val _addonRecent = MutableStateFlow(loadQueries(ADDON_KEY))
    val addonRecent: StateFlow<List<String>> = _addonRecent

    fun recordYouTube(query: String) = recordQuery(YOUTUBE_KEY, _youtubeRecent, query)
    fun removeYouTube(query: String) = saveQueries(YOUTUBE_KEY, _youtubeRecent, _youtubeRecent.value - query)
    fun clearYouTube() = saveQueries(YOUTUBE_KEY, _youtubeRecent, emptyList())

    fun recordAddon(query: String) = recordQuery(ADDON_KEY, _addonRecent, query)
    fun removeAddon(query: String) = saveQueries(ADDON_KEY, _addonRecent, _addonRecent.value - query)
    fun clearAddons() = saveQueries(ADDON_KEY, _addonRecent, emptyList())

    private fun loadQueries(key: String): List<String> =
        runCatching { json.decodeFromString(querySerializer, prefs.getString(key, "[]")) }.getOrDefault(emptyList())

    private fun recordQuery(key: String, history: MutableStateFlow<List<String>>, query: String) {
        val term = query.trim().takeIf(String::isNotEmpty) ?: return
        val entries = listOf(term) + history.value.filterNot { it.equals(term, ignoreCase = true) }
        saveQueries(key, history, entries.take(MAX_ENTRIES))
    }

    private fun saveQueries(key: String, history: MutableStateFlow<List<String>>, entries: List<String>) {
        history.value = entries
        prefs.putString(key, json.encodeToString(querySerializer, entries))
    }

    private fun save(value: List<SearchHistoryEntity>) {
        _recent.value = value
        prefs.putString(KEY, json.encodeToString(serializer, value))
    }
}
