package com.example.quicknovel

import com.lagradost.quicknovel.APIRepository
import com.lagradost.quicknovel.BookDownloader2Helper
import com.lagradost.quicknovel.ChapterData
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.SiteRejectedException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger

/**
 * El capítulo que alguien está esperando en el lector (reader = true). Un error con causa —el
 * sitio bloqueó esta red, Cloudflare denegó el acceso, la página cambió— sale en el acto con su
 * mensaje: antes se tragaba y se reintentaba cada 5 s, que eran 30 s de «cargando» y al final un
 * «Error loading chapter» sin decir por qué. Un fallo de red sin causa sí merece un reintento.
 */
class ReaderChapterFailureTest {
    /** Proveedor que contesta cada carga con la siguiente de [replies] (la última se repite). */
    private class Provider(vararg val replies: () -> String?) : MainAPI() {
        val calls = AtomicInteger()

        override suspend fun loadHtml(url: String): String? {
            calls.incrementAndGet()
            return replies[(calls.get() - 1).coerceAtMost(replies.size - 1)].invoke()
        }
    }

    private val chapter = ChapterData(name = "Capítulo 1", url = "https://example.com/uno/c1")

    /** Archivo de capítulo dentro del módulo (build/), distinto en cada test. */
    private fun newChapterFile(): File {
        val dir = File(System.getProperty("user.dir"), "build/chapter-test").apply { mkdirs() }
        return File(dir, "c-${System.nanoTime()}.txt")
    }

    private fun load(file: File, provider: Provider, reader: Boolean): Boolean = runBlocking {
        BookDownloader2Helper.downloadIndividualChapter(
            file.absolutePath, APIRepository(provider), chapter, reader = reader
        )
    }

    @Test
    fun readerGetsTheSitesRejectionAtOnce() {
        val provider = Provider({ throw SiteRejectedException("FuckNovelpia bloqueó esta red") })
        val file = newChapterFile()
        val start = System.currentTimeMillis()
        try {
            load(file, provider, reader = true)
            fail("tenía que lanzar el error del sitio")
        } catch (e: SiteRejectedException) {
            assertEquals("FuckNovelpia bloqueó esta red", e.message)
        }
        val elapsed = System.currentTimeMillis() - start
        // Una sola petición, sin archivo y muy por debajo de los 5 s que había entre reintento
        // y reintento: insistir sobre un bloqueo no lo levanta y puede alargarlo
        assertEquals(1, provider.calls.get())
        assertFalse(file.exists())
        assertTrue("tardó $elapsed ms", elapsed < 2_000L)
        file.delete()
    }

    @Test
    fun readerRetriesANetworkFailureOnceAndThenReportsIt() {
        val provider = Provider({ throw SocketTimeoutException("timeout") })
        val file = newChapterFile()
        val start = System.currentTimeMillis()
        try {
            load(file, provider, reader = true)
            fail("tenía que lanzar el fallo de red")
        } catch (e: SocketTimeoutException) {
            assertEquals("timeout", e.message)
        }
        val elapsed = System.currentTimeMillis() - start
        // Dos intentos separados por una pausa corta; nunca un mensaje genérico sin causa
        assertEquals(2, provider.calls.get())
        assertTrue("tardó $elapsed ms", elapsed >= 1_000L && elapsed < 4_000L)
        assertFalse(file.exists())
        file.delete()
    }

    @Test
    fun readerRecoversAfterATransientFailure() {
        val provider = Provider({ throw IOException("connection reset") }, { "<p>texto del capítulo</p>" })
        val file = newChapterFile()
        try {
            assertTrue(load(file, provider, reader = true))
            assertEquals(2, provider.calls.get())
            // El archivo guarda el título y la página ya limpia de anuncios (Jsoup la reenvuelve)
            val saved = file.readText()
            assertTrue(saved.startsWith("Capítulo 1\n") && saved.contains("<p>texto del capítulo</p>"))
        } finally {
            file.delete()
        }
    }
}
