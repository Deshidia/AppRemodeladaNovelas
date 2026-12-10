package com.example.quicknovel

import com.lagradost.quicknovel.providers.novelUpdatesAssociatedNames
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Parser de los "Associated Names" (nombres alternativos) del widget `#editassociated`
 * de la ficha de NovelUpdates: un nombre por `<br>`, sin separador entre ellos.
 */
class NovelUpdatesAssociatedNamesTest {
    private fun parse(html: String) = novelUpdatesAssociatedNames(Jsoup.parse(html))

    @Test
    fun parsesOneNamePerBr() {
        val names = parse(
            """<div id="editassociated">一念永恒<br>A Will Eternal<br>A Will Eternal (Web Novel)</div>"""
        )

        assertEquals(
            listOf("一念永恒", "A Will Eternal", "A Will Eternal (Web Novel)"),
            names
        )
    }

    @Test
    fun parsesTheWidgetLayoutOfTheSeriesPage() {
        val html = """
            <div class="seriesedit">
              <div class="panel-heading"><h2 class="h4">Associated Names</h2></div>
              <div class="panel-body" id="editassociated">Solo Leveling<br>나 혼자만 레벨업<br>Solo Leveling (Novel)</div>
            </div>
        """.trimIndent()

        assertEquals(
            listOf("Solo Leveling", "나 혼자만 레벨업", "Solo Leveling (Novel)"),
            parse(html)
        )
    }

    @Test
    fun trimsEachNameAndDropsTheEmptyOnes() {
        val names = parse(
            """<div id="editassociated">
                   Name A<br>
                   <br>
                      Name B
               </div>"""
        )

        assertEquals(listOf("Name A", "Name B"), names)
    }

    @Test
    fun keepsTheTextOfNestedElementsInsideAName() {
        val names = parse("""<div id="editassociated">Name <span>A</span><br>Name B</div>""")

        assertEquals(listOf("Name A", "Name B"), names)
    }

    @Test
    fun repeatedNamesAppearOnlyOnce() {
        val names = parse(
            """<div id="editassociated">Solo Leveling<br>Solo Leveling<br>Omniscient Reader's Viewpoint</div>"""
        )

        assertEquals(listOf("Solo Leveling", "Omniscient Reader's Viewpoint"), names)
    }

    @Test
    fun withoutWidgetReturnsAnEmptyList() {
        val names = parse("""<html><body><div class="other">Not the widget</div></body></html>""")

        assertEquals(emptyList<String>(), names)
    }

    @Test
    fun emptyWidgetReturnsAnEmptyList() {
        val names = parse("""<div id="editassociated">   <br>  </div>""")

        assertEquals(emptyList<String>(), names)
    }
}
