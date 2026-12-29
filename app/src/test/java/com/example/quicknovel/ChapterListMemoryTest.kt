package com.example.quicknovel

import com.lagradost.quicknovel.ChapterData
import com.lagradost.quicknovel.providers.REMEMBERED_MAX_AGE_MS
import com.lagradost.quicknovel.providers.REMEMBERED_SUSPICIOUS_AGE_MS
import com.lagradost.quicknovel.providers.chaptersToUse
import com.lagradost.quicknovel.providers.tableRowsToUse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * La lista de capítulos que recibe el lector no puede ser más corta que la realidad por un fallo
 * de carga: con la posición de lectura fuera de rango, el lector saltaba al "último" capítulo de
 * la lista corta («Resize 207 -> 99») y perdía el sitio de lectura.
 */
class ChapterListMemoryTest {
    private fun rows(vararg hrefs: String) = hrefs.map { "$it\tc1\tgrupo" }.toList()

    // ------------------------------------------------------------------ NovelUpdates (tabla paginada)

    /** Faltan páginas de la tabla: la lista se completa con la última completa recordada. */
    @Test
    fun incompleteTableIsCompletedWithTheRememberedOne() {
        val remembered = rows("/extnu/1/", "/extnu/2/", "/extnu/3/", "/extnu/4/", "/extnu/5/")
        // Sólo llegó la primera página (dos filas); hay un release nuevo que no estaba
        val fresh = rows("/extnu/9/", "/extnu/1/")
        val merged = tableRowsToUse(fresh, freshComplete = false, remembered = remembered, rememberedAgeMs = 60_000L)
        assertEquals(rows("/extnu/9/", "/extnu/1/", "/extnu/2/", "/extnu/3/", "/extnu/4/", "/extnu/5/"), merged)
    }

    /** Completa y con todo lo recordado (y más): es la lista buena, tal cual. */
    @Test
    fun completeTableWithEverythingIsUsedAsIs() {
        val fresh = rows("/extnu/9/", "/extnu/1/", "/extnu/2/", "/extnu/3/", "/extnu/4/", "/extnu/5/")
        val remembered = rows("/extnu/1/", "/extnu/2/", "/extnu/3/", "/extnu/4/", "/extnu/5/")
        val used = tableRowsToUse(fresh, freshComplete = true, remembered = remembered, rememberedAgeMs = 60_000L)
        assertSame(fresh, used)
    }

    /** Completa pero más corta que lo recordado ayer: la paginación no se vio; se completa. */
    @Test
    fun completeButShorterThanYesterdayIsCompleted() {
        val remembered = rows("/extnu/1/", "/extnu/2/", "/extnu/3/", "/extnu/4/", "/extnu/5/")
        val fresh = rows("/extnu/1/", "/extnu/2/")
        val used = tableRowsToUse(fresh, freshComplete = true, remembered = remembered, rememberedAgeMs = REMEMBERED_SUSPICIOUS_AGE_MS - 1)
        assertEquals(remembered, used)
    }

    /** Lo recordado de hace días ya no manda: la web pudo quitar capítulos de verdad. */
    @Test
    fun anOldMemoryDoesNotOverrideACompleteTable() {
        val remembered = rows("/extnu/1/", "/extnu/2/", "/extnu/3/", "/extnu/4/", "/extnu/5/")
        val fresh = rows("/extnu/1/", "/extnu/2/")
        val used = tableRowsToUse(fresh, freshComplete = true, remembered = remembered, rememberedAgeMs = REMEMBERED_SUSPICIOUS_AGE_MS + 1)
        assertSame(fresh, used)
    }

    /** La página leída es de OTRA novela: no se mezcla con lo recordado. */
    @Test
    fun aDifferentSeriesIsNeverMerged() {
        val remembered = rows("/extnu/1/", "/extnu/2/", "/extnu/3/")
        val fresh = rows("/extnu/7/", "/extnu/8/", "/extnu/9/")
        val used = tableRowsToUse(fresh, freshComplete = false, remembered = remembered, rememberedAgeMs = 60_000L)
        assertSame(fresh, used)
    }

    @Test
    fun anExpiredMemoryIsIgnored() {
        val remembered = rows("/extnu/1/", "/extnu/2/", "/extnu/3/")
        val fresh = rows("/extnu/1/")
        val used = tableRowsToUse(fresh, freshComplete = false, remembered = remembered, rememberedAgeMs = REMEMBERED_MAX_AGE_MS + 1)
        assertSame(fresh, used)
    }

    // ------------------------------------------------------------------ FuckNovelpia (lista recortada por la web)

    private fun chapters(vararg ids: Int) = ids.map { ChapterData("Capítulo $it", "https://fucknovelpia.com/chapter.php?id=$it") }

    /** La ficha mostró sólo sus primeros 100 capítulos: se entrega la última lista completa. */
    @Test
    fun aTruncatedListIsReplacedByTheRememberedCompleteOne() {
        val complete = chapters(*IntRange(1, 207).toList().toIntArray())
        val truncated = complete.take(100)
        assertEquals(complete, chaptersToUse(truncated, complete, rememberedAgeMs = 60_000L))
    }

    /** La lista leída trae capítulos que no estaban: es la buena, con novedades. */
    @Test
    fun aListWithNewChaptersIsUsedAsIs() {
        val remembered = chapters(1, 2, 3)
        val fresh = chapters(1, 2, 3, 4)
        assertSame(fresh, chaptersToUse(fresh, remembered, rememberedAgeMs = 60_000L))
        // Y aunque sea más corta pero con algo nuevo, no es un recorte de la recordada
        val other = chapters(1, 2, 5)
        assertSame(other, chaptersToUse(other, remembered, rememberedAgeMs = 60_000L))
    }

    @Test
    fun aTruncatedListWithoutMemoryIsLeftAsIs() {
        val truncated = chapters(1, 2, 3)
        assertSame(truncated, chaptersToUse(truncated, emptyList(), rememberedAgeMs = 0L))
    }
}
