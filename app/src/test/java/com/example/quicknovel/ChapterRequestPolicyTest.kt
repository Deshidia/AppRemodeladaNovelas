package com.example.quicknovel

import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.preloadOffsets
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Los sitios que banean las ráfagas de capítulos (FuckNovelpia: «IP Address Restricted ·
 * anti-scraping») y el ritmo de las descargas.
 */
class ChapterRequestPolicyTest {
    @Test
    fun readerOfASiteThatBansBurstsPreloadsOnlyTheNextChapter() {
        // Por defecto (otro proveedor): un capítulo atrás y dos adelante, como siempre
        assertEquals(1 to 2, preloadOffsets(restrictsBulk = false, back = 1, forward = 2))
        assertEquals(1 to 1, preloadOffsets(restrictsBulk = false, back = 1, forward = 1))
        // Con ráfagas baneadas: ni el anterior ni dos por delante; solo el siguiente
        assertEquals(0 to 1, preloadOffsets(restrictsBulk = true, back = 1, forward = 2))
        assertEquals(0 to 1, preloadOffsets(restrictsBulk = true, back = 1, forward = 1))
    }

    @Test
    fun preloadRangeAroundTheCurrentChapter() {
        // índice 10, por defecto: 9..12; con la restricción: 10..11
        val (back, forward) = preloadOffsets(restrictsBulk = true, back = 1, forward = 2)
        assertEquals(10..11, (10 - back)..(10 + forward))
        val (b, f) = preloadOffsets(restrictsBulk = false, back = 1, forward = 2)
        assertEquals(9..12, (10 - b)..(10 + f))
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
