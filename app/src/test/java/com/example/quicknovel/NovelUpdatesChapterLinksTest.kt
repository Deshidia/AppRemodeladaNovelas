package com.example.quicknovel

import com.lagradost.quicknovel.providers.NovelUpdatesProvider
import com.lagradost.quicknovel.providers.absolutizeNuUrl
import com.lagradost.quicknovel.providers.novelUpdatesChaptersFromAjax
import com.lagradost.quicknovel.providers.novelUpdatesChaptersFromRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parseo de la lista de capítulos de NovelUpdates:
 *
 *  - [novelUpdatesChaptersFromAjax]: filas `li.sp_li_chp` que devuelve `nd_getchapters` (y el
 *    formato antiguo de enlaces `/extnu/` sueltos).
 *  - [novelUpdatesChaptersFromRows]: la lista que entrega el script del WebView con la tabla
 *    `table#myTable` (`href<TAB>nombre<TAB>grupo<TAB>directo`).
 *
 * En ambos formatos, cuando la fila trae el enlace directo a la web del traductor se prefiere a
 * `/extnu/`: la redirección de NovelUpdates la manipula su anti-bot y manda a capítulos al azar
 * (LNReader #1754). El orden llega del más nuevo al más antiguo y se invierte.
 */
class NovelUpdatesChapterLinksTest {
    private val mainUrl = "https://www.novelupdates.com"

    // ------------------------------------------------------------------ AJAX (li.sp_li_chp)

    @Test
    fun ajaxPrefersTheDirectLinkOverExtnu() {
        val html = """
            <ul>
              <li class="sp_li_chp">
                <a title="c123" href="//www.novelupdates.com/extnu/111/">c123</a>
                <a href="https://translator.example.com/novel/chapter-123/">Grupo A</a>
              </li>
            </ul>
        """.trimIndent()

        val chapters = novelUpdatesChaptersFromAjax(html, mainUrl)

        assertEquals(1, chapters.size)
        assertEquals("https://translator.example.com/novel/chapter-123/", chapters[0].url)
        assertEquals("c123", chapters[0].name)
    }

    @Test
    fun ajaxFallsBackToExtnuWhenTheDirectLinkIsInternalToNovelUpdates() {
        val html = """
            <ul>
              <li class="sp_li_chp">
                <a title="v1c2" href="https://www.novelupdates.com/extnu/222/">v1c2</a>
                <a href="https://www.novelupdates.com/group/grupo-a/">Grupo A</a>
              </li>
            </ul>
        """.trimIndent()

        val chapters = novelUpdatesChaptersFromAjax(html, mainUrl)

        assertEquals(1, chapters.size)
        assertEquals("https://www.novelupdates.com/extnu/222/", chapters[0].url)
        assertEquals("v1c2", chapters[0].name)
    }

    @Test
    fun ajaxWorksWithDirectOnlyRowsWithoutExtnu() {
        val html = """
            <ul>
              <li class="sp_li_chp"><a href="https://translator.example.com/c9/">c9</a></li>
            </ul>
        """.trimIndent()

        val chapters = novelUpdatesChaptersFromAjax(html, mainUrl)

        assertEquals(1, chapters.size)
        assertEquals("https://translator.example.com/c9/", chapters[0].url)
        assertEquals("c9", chapters[0].name)
    }

    @Test
    fun ajaxNameComesFromTheTitleAttributeAndReversesToOldestFirst() {
        val html = """
            <ul>
              <li class="sp_li_chp">
                <a title="Volume 1 Chapter 3" href="//www.novelupdates.com/extnu/3/">v1c3</a>
                <a href="https://t.example.com/c3/">G</a>
              </li>
              <li class="sp_li_chp">
                <a title="Volume 1 Chapter 2" href="//www.novelupdates.com/extnu/2/">v1c2</a>
                <a href="https://t.example.com/c2/">G</a>
              </li>
              <li class="sp_li_chp">
                <a title="Volume 1 Chapter 1" href="//www.novelupdates.com/extnu/1/">v1c1</a>
                <a href="https://t.example.com/c1/">G</a>
              </li>
            </ul>
        """.trimIndent()

        val chapters = novelUpdatesChaptersFromAjax(html, mainUrl)

        assertEquals(
            listOf("Volume 1 Chapter 1", "Volume 1 Chapter 2", "Volume 1 Chapter 3"),
            chapters.map { it.name }
        )
        assertEquals(
            listOf("https://t.example.com/c1/", "https://t.example.com/c2/", "https://t.example.com/c3/"),
            chapters.map { it.url }
        )
    }

    @Test
    fun ajaxDeduplicatesRepeatedUrls() {
        val html = """
            <ul>
              <li class="sp_li_chp">
                <a title="c5" href="//www.novelupdates.com/extnu/5/">c5</a>
                <a href="https://t.example.com/c5/">G</a>
              </li>
              <li class="sp_li_chp">
                <a title="c5 (otro)" href="//www.novelupdates.com/extnu/5/">c5</a>
                <a href="https://t.example.com/c5/">G</a>
              </li>
            </ul>
        """.trimIndent()

        val chapters = novelUpdatesChaptersFromAjax(html, mainUrl)

        assertEquals(1, chapters.size)
    }

    @Test
    fun ajaxOldFormatWithBareExtnuAnchorsStillWorks() {
        val html = """
            <div>
              <a data-id="7" title="c7" href="//www.novelupdates.com/extnu/7/">c7</a>
              <a data-id="6" href="https://www.novelupdates.com/extnu/6/">c6</a>
            </div>
        """.trimIndent()

        val chapters = novelUpdatesChaptersFromAjax(html, mainUrl)

        assertEquals(listOf("https://www.novelupdates.com/extnu/6/", "https://www.novelupdates.com/extnu/7/"), chapters.map { it.url })
        assertEquals(listOf("c6", "c7"), chapters.map { it.name })
    }

    @Test
    fun ajaxNameWithoutTitleUsesTheVisibleText() {
        val html = """
            <ul>
              <li class="sp_li_chp"><a href="//www.novelupdates.com/extnu/9/">v2c9</a></li>
            </ul>
        """.trimIndent()

        val chapters = novelUpdatesChaptersFromAjax(html, mainUrl)

        assertEquals("v2c9", chapters.single().name)
        assertEquals("https://www.novelupdates.com/extnu/9/", chapters.single().url)
    }

    @Test
    fun ajaxWithoutChaptersReturnsEmptyList() {
        assertTrue(novelUpdatesChaptersFromAjax("0", mainUrl).isEmpty())
        assertTrue(novelUpdatesChaptersFromAjax("", mainUrl).isEmpty())
        assertTrue(novelUpdatesChaptersFromAjax("<html><body>blocked</body></html>", mainUrl).isEmpty())
    }

    // ------------------------------------------------------ Tabla del WebView (#ROWS ... #DIAG)

    @Test
    fun rowsPrefersTheFourthColumnWhenItHasTheDirectLink() {
        val raw = listOf(
            NovelUpdatesProvider.NU_ROWS_HEADER,
            "//www.novelupdates.com/extnu/111/\tc123\t\thttps://t.example.com/c123/",
            "//www.novelupdates.com/extnu/110/\tc122\t\thttps://t.example.com/c122/",
        ).joinToString("\n")

        val rows = novelUpdatesChaptersFromRows(raw, mainUrl)!!

        assertEquals(
            listOf("https://t.example.com/c122/", "https://t.example.com/c123/"),
            rows.chapters.map { it.url }
        )
        assertEquals(listOf("c122", "c123"), rows.chapters.map { it.name })
        assertNull(rows.rowCount)
        assertNull(rows.sample)
    }

    @Test
    fun rowsKeepExtnuWhenThereIsNoDirectLink() {
        val raw = listOf(
            NovelUpdatesProvider.NU_ROWS_HEADER,
            "/extnu/111/\tc123\t\t",
        ).joinToString("\n")

        val rows = novelUpdatesChaptersFromRows(raw, mainUrl)!!

        assertEquals(1, rows.chapters.size)
        assertEquals("$mainUrl/extnu/111/", rows.chapters[0].url)
    }

    @Test
    fun rowsKeepTheThreeColumnFormatOfOlderVersions() {
        val raw = listOf(
            NovelUpdatesProvider.NU_ROWS_HEADER,
            "/extnu/111/\tc123\tGrupo A",
        ).joinToString("\n")

        val rows = novelUpdatesChaptersFromRows(raw, mainUrl)!!

        assertEquals(1, rows.chapters.size)
        assertEquals("c123 [Grupo A]", rows.chapters[0].name)
        assertEquals("$mainUrl/extnu/111/", rows.chapters[0].url)
    }

    @Test
    fun rowsReadTheDiagLineWhenTheTableHasNoUsableLinks() {
        val raw = listOf(
            NovelUpdatesProvider.NU_ROWS_HEADER,
            "#DIAG\t42\t<tr><td>...</td></tr>",
        ).joinToString("\n")

        val rows = novelUpdatesChaptersFromRows(raw, mainUrl)!!

        assertTrue(rows.chapters.isEmpty())
        assertEquals(42, rows.rowCount)
        assertEquals("<tr><td>...</td></tr>", rows.sample)
    }

    @Test
    fun rowsWithAnotherHeaderReturnNull() {
        assertNull(novelUpdatesChaptersFromRows("0", mainUrl))
        assertNull(novelUpdatesChaptersFromRows("<ul><li>...</li></ul>", mainUrl))
    }

    // ---------------------------------------------------------------------------- absolutizeNuUrl

    @Test
    fun absolutizesProtocolRelativeAndRootRelativeUrls() {
        assertEquals("https://t.example.com/x", absolutizeNuUrl("//t.example.com/x", mainUrl))
        assertEquals("$mainUrl/extnu/1/", absolutizeNuUrl("/extnu/1/", mainUrl))
        assertEquals("https://t.example.com/x", absolutizeNuUrl("https://t.example.com/x", mainUrl))
    }
}
