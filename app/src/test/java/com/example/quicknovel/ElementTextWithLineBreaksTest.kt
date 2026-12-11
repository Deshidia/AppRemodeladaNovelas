package com.example.quicknovel

import com.lagradost.quicknovel.providers.elementTextWithLineBreaks
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Texto de un bloque HTML conservando los saltos de párrafo originales: cada `<br>` y
 * cada etiqueta de bloque es un salto de línea; la indentación del fuente no añade saltos.
 */
class ElementTextWithLineBreaksTest {
    private fun text(html: String): String =
        elementTextWithLineBreaks(Jsoup.parseBodyFragment(html).body().selectFirst("div")!!)

    @Test
    fun keepsOneLinePerBr() {
        assertEquals("Línea 1\nLínea 2\nLínea 3", text("<div>Línea 1<br>Línea 2<br>Línea 3</div>"))
    }

    @Test
    fun keepsOneLinePerParagraph() {
        assertEquals(
            "Párrafo 1\nPárrafo 2\nPárrafo 3",
            text("<div><p>Párrafo 1</p><p>Párrafo 2</p><p>Párrafo 3</p></div>")
        )
    }

    @Test
    fun keepsTheParagraphGapOfADoubleBreak() {
        assertEquals("A\n\nB", text("<div>A<br><br>B</div>"))
    }

    @Test
    fun collapsesRunsOfBlankLinesIntoOneParagraphGap() {
        assertEquals("A\n\nB", text("<div>A<br><br><br><br>B</div>"))
    }

    @Test
    fun sourceIndentationDoesNotAddBreaks() {
        val html = """
            <div>
                <p>Primer párrafo.</p>
                <p>Segundo párrafo.</p>
            </div>
        """.trimIndent()

        assertEquals("Primer párrafo.\nSegundo párrafo.", text(html))
    }

    @Test
    fun keepsTheSpacesBetweenInlineTags() {
        assertEquals(
            "Texto con negrita y cursiva juntos",
            text("<div>Texto con <b>negrita</b> <i>y</i> <span>cursiva</span> juntos</div>")
        )
    }

    @Test
    fun keepsTheNotesAttachedToTheText() {
        assertEquals(
            "一念永恒 (Novela web)",
            text("<div>一念永恒 (Novela web)</div>")
        )
    }

    @Test
    fun trimsTheEdgesOfTheWholeBlock() {
        assertEquals("A\nB", text("<div>  <br>   A   <br>  B <br>  </div>"))
    }

    @Test
    fun collapsesInternalWhitespaceLikeTheBrowser() {
        assertEquals("una dos tres", text("<div>\n   una    dos\t\ntres\n</div>"))
    }
}
