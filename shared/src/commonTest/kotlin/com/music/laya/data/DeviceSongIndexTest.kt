package com.music.laya.data

import kotlin.test.Test
import kotlin.test.assertEquals

class DeviceSongIndexTest {
    @Test
    fun groupsTitlesWithoutReorderingTheList() {
        val titles = listOf("#Love", "200%", "Attention", "moon palace", "Étoile", "夜に駆ける", "가을 아침", "기억을 걷는 시간", "사랑했지만")
        assertEquals(
            listOf("#" to 0, "0–9" to 1, "A" to 2, "M" to 3, "E" to 4, "ㄱ" to 6, "ㅅ" to 8),
            deviceSongSections(titles).toList(),
        )
    }

    @Test
    fun followsDescendingOrderAndCombinesDoubleConsonants() {
        val descending = listOf("쏘다", "사랑", "꿈", "가을", "moon palace", "Ditto", "200%")
        assertEquals(
            listOf("ㅅ" to 0, "ㄱ" to 2, "M" to 4, "D" to 5, "0–9" to 6),
            deviceSongSections(descending).toList(),
        )
    }
}
