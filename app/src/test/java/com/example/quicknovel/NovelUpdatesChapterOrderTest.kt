package com.example.quicknovel

import com.lagradost.quicknovel.ChapterData
import com.lagradost.quicknovel.providers.chapterCodeKey
import com.lagradost.quicknovel.providers.orderChaptersForReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Orden final de la lista de capítulos de NovelUpdates ([orderChaptersForReading]): por el
 * NÚMERO del código ("v1c5"), no por la fecha de estreno. NovelUpdates publica a veces capítulos
 * fuera de orden (backfills, extras) y por estreno un capítulo anterior quedaba en mitad de los
 * más avanzados — el lector lo enseñaba justo al avanzar.
 */
class NovelUpdatesChapterOrderTest {
    private fun chapters(vararg names: String) = names.map { ChapterData(it, "https://x/$it") }
    private fun sort(vararg names: String) =
        orderChaptersForReading(chapters(*names)) { it.name }.map { it.name }

    @Test
    fun codeKeysParseVolumeChapterAndPart() {
        assertEquals(Triple(1L, 5.0, 0), chapterCodeKey("v1c5"))
        assertEquals(Triple(10L, 123.0, 0), chapterCodeKey("v10c123"))
        assertEquals(Triple(2L, 10.5, 0), chapterCodeKey("v2c10.5"))
        assertEquals(Triple(2L, 10.5, 0), chapterCodeKey("v2c10,5"))
        assertEquals(Triple(0L, 7.0, 0), chapterCodeKey("c7"))
        assertEquals(Triple(0L, 15.0, 0), chapterCodeKey("15"))
        assertEquals(Triple(1L, 5.0, 2), chapterCodeKey("v1c5 part2"))
        assertEquals(Triple(1L, 5.0, 1), chapterCodeKey("v1c5 ss1"))
        assertEquals(Triple(2L, 15.0, 0), chapterCodeKey("Volume 2 Chapter 15"))
    }

    @Test
    fun nonNumericNamesDoNotParse() {
        assertNull(chapterCodeKey("SS"))
        assertNull(chapterCodeKey("Extra"))
        assertNull(chapterCodeKey("Chapter"))
        assertNull(chapterCodeKey(""))
        assertNull(chapterCodeKey("v1"))
    }

    @Test
    fun backfilledChapterGoesToItsNumericPosition() {
        // El grupo se saltó c11 y lo publicó al final: por estreno quedaba entre c100 y c101
        val sorted = sort(
            "v1c1", "v1c2", "v1c10", "v1c12", "v1c13", "v1c11",
        )
        assertEquals(
            listOf("v1c1", "v1c2", "v1c10", "v1c11", "v1c12", "v1c13"),
            sorted
        )
    }

    @Test
    fun halfChaptersSortBetweenTheirNeighbors() {
        assertEquals(
            listOf("v1c5", "v1c5.5", "v1c6"),
            sort("v1c5.5", "v1c6", "v1c5")
        )
    }

    @Test
    fun volumesSortNumericallyNotLexicographically() {
        assertEquals(
            listOf("v1c10", "v2c1", "v10c1", "v11c2"),
            sort("v10c1", "v2c1", "v1c10", "v11c2")
        )
    }

    @Test
    fun partsFollowTheWholeChapter() {
        assertEquals(
            listOf("v1c5", "v1c5 part2", "v1c6"),
            sort("v1c5 part2", "v1c5", "v1c6")
        )
    }

    @Test
    fun unparseableChaptersGoLastInReleaseOrder() {
        assertEquals(
            listOf("v1c1", "v1c2", "SS", "Extra"),
            sort("SS", "v1c1", "Extra", "v1c2")
        )
    }

    @Test
    fun allUnparseableKeepsTheReleaseOrder() {
        val names = arrayOf("Chapter", "SS", "Extra", "Omake")
        assertEquals(names.toList(), sort(*names))
    }

    @Test
    fun tiesOnTheSameCodeKeepTheReleaseOrder() {
        // El mismo código con dos enlaces (dos releases): quedan por estreno, c11 detrás
        assertEquals(
            listOf("v1c10", "v1c11", "v1c11", "v1c12"),
            sort("v1c11", "v1c12", "v1c10", "v1c11")
        )
    }

    @Test
    fun oneOrZeroItemsComeBackUnchanged() {
        val one = chapters("v1c1")
        assertEquals(one, orderChaptersForReading(one) { it.name })
        assertEquals(emptyList<ChapterData>(), orderChaptersForReading(emptyList<ChapterData>()) { it.name })
    }
}+}
