package com.music.laya.data

import com.music.laya.platform.normalizeNfd
import com.music.laya.platform.normalizeNfkc

/** The first row for each label, in the order they are encountered in the displayed list. */
fun deviceSongSections(titles: List<String>): Map<String, Int> = buildMap<String, Int> {
    titles.forEachIndexed { index, title ->
        getOrPut(deviceSongSection(title)) { index }
    }
}

private fun deviceSongSection(title: String): String {
    val first = normalizeNfd(normalizeNfkc(title.trimStart())).firstOrNull() ?: return "#"
    return when (first) {
        in '\u1100'..'\u1112' -> HANGUL_INITIALS[first - '\u1100'].toString()
        in 'A'..'Z', in 'a'..'z' -> first.uppercaseChar().toString()
        in '0'..'9' -> "0–9"
        else -> "#"
    }
}

// Double consonants share the section of their single form.
private const val HANGUL_INITIALS = "ㄱㄱㄴㄷㄷㄹㅁㅂㅂㅅㅅㅇㅈㅈㅊㅋㅌㅍㅎ"
