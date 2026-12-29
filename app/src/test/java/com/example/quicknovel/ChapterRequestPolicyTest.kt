package com.example.quicknovel

import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.adjacentPrefetchIndex
import com.lagradost.quicknovel.edgeSpans
import com.lagradost.quicknovel.preloadOffsets
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Los sitios que banean las ráfagas de capítulos (FuckNovelpia: «IP Address Restricted ·
 * anti-scraping»; NovelUpdates y su límite de peticiones) y el ritmo de las descargas.
 *
 * El lector sólo pide capítulos a partir de líneas de texto visibles, y el título de un capítulo
 * sin cargar no es una de ellas: con `0 to 0` y nada más, al terminar el capítulo N nadie pedía
 * el N+1. El vecino se pide al llegar al borde del actual ([adjacentPrefetchIndex]).
 */
class ChapterRequestPolicyTest {
    @Test
    fun readerOfASiteThatBansBurstsOnlyLoadsTheCurrentChapterOnOpen() {
        // Por defecto (otro proveedor): un capítulo atrás y dos adelante, como siempre
        assertEquals(1 to 2, preloadOffsets(restrictsBulk = false, back = 1, forward = 2))
        assertEquals(1 to 1, preloadOffsets(restrictsBulk = false, back = 1, forward = 1))
        // Con ráfagas baneadas: ni el anterior ni el siguiente; solo el actual
        assertEquals(0 to 0, preloadOffsets(restrictsBulk = true, back = 1, forward = 2))
        assertEquals(0 to 0, preloadOffsets(restrictsBulk = true, back = 1, forward = 1))
    }

    @Test
    fun preloadRangeAroundTheCurrentChapter() {
        // índice 10, por defecto: 9..12; con la restricción: solo 10
        val (back, forward) = preloadOffsets(restrictsBulk = true, back = 1, forward = 2)
        assertEquals(10..10, (10 - back)..(10 + forward))
        val (b, f) = preloadOffsets(restrictsBulk = false, back = 1, forward = 2)
        assertEquals(9..12, (10 - b)..(10 + f))
    }

    /** Un capítulo de 100 párrafos: el borde son los últimos 20 (un quinto). */
    @Test
    fun edgeIsAFifthOfTheChapterWithinLimits() {
        assertEquals(4, edgeSpans(3))     // cortos: mínimo 4 (se piden al verse enteros)
        assertEquals(4, edgeSpans(20))
        assertEquals(20, edgeSpans(100))
        assertEquals(40, edgeSpans(1000)) // largos: máximo 40
    }

    /** Al llegar al final del capítulo actual se pide el siguiente; en medio, nada. */
    @Test
    fun nextChapterIsRequestedWhenTheReaderReachesTheEnd() {
        val spans: (Int) -> Int? = { 100 }
        // Última línea visible en el párrafo 95 (quedan 4): se pide el 11
        assertEquals(11, adjacentPrefetchIndex(10, 10, 95, 10, 95, spans))
        // Última línea en el párrafo 79 (quedan 20): justo en el borde
        assertEquals(11, adjacentPrefetchIndex(10, 10, 60, 10, 79, spans))
        // En el párrafo 50: falta la mitad del capítulo, nada
        assertNull(adjacentPrefetchIndex(10, 10, 50, 10, 50, spans))
    }

    /** Un capítulo corto que cabe entero en pantalla se pide el siguiente en cuanto se ve. */
    @Test
    fun shortChapterFullyVisibleRequestsTheNextOne() {
        assertEquals(11, adjacentPrefetchIndex(10, 10, 0, 10, 2) { 3 })
    }

    /** Subiendo hasta el principio del capítulo actual se pide el anterior; en medio, nada. */
    @Test
    fun previousChapterIsRequestedWhenTheReaderReachesTheStart() {
        val spans: (Int) -> Int? = { 100 }
        assertEquals(9, adjacentPrefetchIndex(10, 10, 0, 10, 10, spans))
        assertEquals(9, adjacentPrefetchIndex(10, 10, 20, 10, 30, spans))
        assertNull(adjacentPrefetchIndex(10, 10, 50, 10, 50, spans))
        // El primer capítulo no tiene anterior
        assertNull(adjacentPrefetchIndex(0, 0, 0, 0, 0, spans))
    }

    /** Como mucho un capítulo por delante: aunque el siguiente ya se vea en pantalla, no se
     *  encadena con el siguiente del siguiente hasta que la persona llegue a él. */
    @Test
    fun neverMoreThanOneChapterAhead() {
        // La persona sigue en el 10 (encabeza la pantalla, por su mitad) y ya se ve el final del 11
        assertNull(adjacentPrefetchIndex(10, 10, 50, 11, 99) { 100 })
        // Cuando el 11 encabeza la pantalla y su final está a la vista, se pide el 12
        assertEquals(12, adjacentPrefetchIndex(11, 11, 80, 11, 99) { 100 })
    }

    /** Un capítulo aún sin cargar no tiene párrafos: no se decide nada sobre él. */
    @Test
    fun nothingIsDecidedAboutAnUnloadedChapter() {
        assertNull(adjacentPrefetchIndex(10, 10, 0, 10, 0) { null })
    }

    /** La pausa de ritmo va ANTES de la petición: el capítulo esperado no tarda rateLimitTime de más. */
    @Test
    fun rateLimitTurnWaitsBeforeTheRequestNotAfter() = runBlocking {
        val api = object : MainAPI() {
            override val rateLimitTime = 200L
        }
        val first = System.currentTimeMillis()
        api.rateLimitTurn(now = first)
        // La primera petición no espera nada
        val afterFirst = System.currentTimeMillis()
        assertTrue("primera: ${afterFirst - first} ms", afterFirst - first < 150L)
        // La segunda respeta el ritmo desde la primera (sin pasar de lo pendiente)
        api.rateLimitTurn(now = afterFirst)
        val expected = (api.rateLimitTime - (afterFirst - first)).coerceAtLeast(0L)
        val waited = System.currentTimeMillis() - afterFirst
        assertTrue("esperó $waited ms, debía $expected ms", waited >= expected && waited < expected + 150L)
    }
}
