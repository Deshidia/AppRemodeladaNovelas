package com.lagradost.quicknovel.widget

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.lagradost.quicknovel.R

/**
 * Carrusel de filtros de un proveedor en la pestaña de inicio (p. ej. NovelUpdates): UNA fila
 * horizontal con todos los apartados dentro —el nombre de cada uno como chip de título no
 * tocable ([Chip.isHeader])— que se desplaza con el dedo, en vez del botón que abría la
 * ventana de filtros. Cada opción se elige tocándola, como se hacía dentro de la ventana.
 *
 * El widget es tinto: quien lo usa construye las filas y las repinta con [setRows] cada vez
 * que cambian los valores; él solo pinta chips según su estado y avisa de los toques en
 * [onChipTapped]. Dos detalles que se notan con listas largas (las etiquetas de NovelUpdates
 * son cientos):
 *
 *  - Si lo único que cambia es el estado de los chips (tocar una opción), se repinta EN
 *    SITIO, sin reconstruir la fila: el toque responde al momento y el carrusel ni salta
 *    ni pierde su posición.
 *  - Solo se reconstruye la fila cuyo contenido cambió (una opción nueva, un chip que pasa
 *    de editor a opciones): su carrusel vuelve al scroll que el usuario había dejado.
 */
class FilterCarouselView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {

    companion object {
        /** Estado de un chip: libre, elegido (relleno del acento) o excluido (borde y tachado). */
        const val STATE_OFF = 0
        const val STATE_ON = 1
        const val STATE_EXCLUDED = 2

        /** Clave reservada del chip de acción «Restablecer filtros». */
        const val ACTION_RESET = "reset"
    }

    /**
     * Un chip. Con [altKey] es tri-estado: elegir la opción en [key] (incluir) o en [altKey]
     * (excluir). Las [isAction] no cambian valores: su toque lo resuelve quien puso las filas
     * (abrir un diálogo, restablecer). [isSingle] marca elección única (p. ej. Y/O): tocar
     * otra opción sustituye a la elegida, no se acumula. Las [isHeader] son los títulos de
     * cada apartado dentro de la fila: no se tocan ni llevan fondo.
     */
    data class Chip(
        val key: String,
        val value: String?,
        val label: String,
        val state: Int = STATE_OFF,
        val altKey: String? = null,
        val isSingle: Boolean = false,
        val isAction: Boolean = false,
        val isHeader: Boolean = false,
    )

    data class Row(val id: String, val label: String?, val chips: List<Chip>)

    /** Un chip fue tocado; quien lo escucha decide el nuevo estado de los filtros. */
    var onChipTapped: ((Chip) -> Unit)? = null

    /** Una fila ya construida. [chips] es la lista viva que leen los toques de sus chips. */
    private class RenderedRow(
        val view: LinearLayout,
        val scroll: HorizontalScrollView,
        val chipViews: List<TextView>,
        val chips: MutableList<Chip>,
    )

    // Colores sacados del tema (la app tiene tema claro y oscuro), como en RankingFilterView.
    private val accentColor = attrColor(R.attr.colorPrimary)
    private val textColor = attrColor(R.attr.textColor)
    private val dimTextColor = ColorUtils.setAlphaComponent(textColor, 150)
    private val cardColor = attrColor(R.attr.primaryBlackBackground)

    private val density = resources.displayMetrics.density

    /** Filas ya construidas, por id de fila. */
    private val renderedRows = LinkedHashMap<String, RenderedRow>()

    /** Scroll que el usuario había dejado en cada carrusel (para las filas reconstruidas). */
    private val savedScrolls = HashMap<String, Int>()

    init {
        orientation = VERTICAL
    }

    fun setRows(rows: List<Row>) {
        // Guarda el scroll de cada carrusel antes de tocar nada.
        for ((id, rendered) in renderedRows) savedScrolls[id] = rendered.scroll.scrollX

        // Fuera las filas que ya no van, o cuyo contenido cambió (nuevas opciones, otro chip,
        // otra etiqueta): esas se reconstruyen desde cero.
        for (id in renderedRows.keys.toList()) {
            val rendered = renderedRows.getValue(id)
            val wanted = rows.firstOrNull { it.id == id }
            if (wanted == null || !sameChips(rendered.chips, wanted.chips)) {
                removeView(rendered.view)
                renderedRows.remove(id)
            }
        }

        // Las filas que quedan solo cambiaron de estado: repintado en sitio. Las nuevas van
        // en su posición con el scroll que el usuario había dejado en ellas.
        for ((index, row) in rows.withIndex()) {
            val rendered = renderedRows[row.id]
            if (rendered == null) {
                val new = buildRow(row)
                renderedRows[row.id] = new
                addView(new.view, index.coerceAtMost(childCount))
                val saved = savedScrolls[row.id] ?: 0
                if (saved > 0) new.scroll.post { new.scroll.scrollX = saved }
            } else {
                if (indexOfChild(rendered.view) != index) {
                    removeView(rendered.view)
                    addView(rendered.view, index.coerceAtMost(childCount))
                }
                for (i in row.chips.indices) {
                    val chip = row.chips[i]
                    rendered.chips[i] = chip
                    style(rendered.chipViews[i], chip)
                }
            }
        }
    }

    /** Igualdad de contenido de dos listas de chips, IGNORANDO el estado (el que se repinta). */
    private fun sameChips(a: List<Chip>, b: List<Chip>): Boolean {
        if (a.size != b.size) return false
        for (i in a.indices) {
            if (a[i].copy(state = 0) != b[i].copy(state = 0)) return false
        }
        return true
    }

    // ================= Construcción de una fila =================

    private fun buildRow(row: Row): RenderedRow {
        val rowView = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            tag = row.id
        }
        if (!row.label.isNullOrBlank()) {
            rowView.addView(TextView(context).apply {
                text = row.label
                textSize = 13f
                setTextColor(dimTextColor)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(8), dp(6), dp(6), dp(6))
            })
        }

        // La lista viva que el toque de cada chip consulta: al repintar en sitio solo se
        // sustituyen sus elementos, así el chip siempre avisa el estado ACTUAL.
        val chips = row.chips.toMutableList()
        val chipViews = ArrayList<TextView>(row.chips.size)
        val chipsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            for ((position, chip) in row.chips.withIndex()) {
                val view = TextView(context).apply {
                    textSize = 13f
                    maxLines = 1
                    setPadding(dp(10), dp(6), dp(10), dp(6))
                    layoutParams = LayoutParams(
                        LayoutParams.WRAP_CONTENT,
                        LayoutParams.WRAP_CONTENT
                    ).apply { rightMargin = dp(6) }
                    tag = position
                    if (!chip.isHeader) {
                        setOnClickListener {
                            onChipTapped?.invoke(chips[it.tag as Int])
                        }
                    }
                }
                style(view, chip)
                chipViews += view
                addView(view)
            }
        }
        val scroll = HorizontalScrollView(context).apply {
            clipToPadding = false
            overScrollMode = OVER_SCROLL_NEVER
            isHorizontalScrollBarEnabled = false
            isVerticalScrollBarEnabled = false
            addView(chipsRow)
        }
        rowView.addView(scroll, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        return RenderedRow(rowView, scroll, chipViews, chips)
    }

    // ================= Chips =================

    /**
     * Pinta [view] según el estado de [chip]: texto, tachado, negrita y fondo. Se llama al
     * construir la fila y en cada repintado en sitio (por eso LIMPIA el tachado y la negrita:
     * las flags de un TextView reutilizado no se quitan solas).
     */
    private fun style(view: TextView, chip: Chip) {
        view.text = chip.label
        if (chip.isHeader) {
            // Título de apartado dentro de la fila: texto tenue y en negrita, sin fondo ni
            // sombra de toque. No se elige: solo ordena el carrusel.
            view.setTextColor(dimTextColor)
            view.paintFlags = view.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
            view.setTypeface(view.typeface, Typeface.BOLD)
            view.background = null
            return
        }
        view.setTextColor(if (chip.state == STATE_EXCLUDED) dimTextColor else textColor)
        view.paintFlags = if (chip.state == STATE_EXCLUDED) {
            view.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
        } else {
            view.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
        }
        view.setTypeface(view.typeface, if (chip.state == STATE_ON) Typeface.BOLD else Typeface.NORMAL)

        view.background = RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(textColor, 70)),
            when (chip.state) {
                STATE_ON -> GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(accentColor)
                }

                STATE_EXCLUDED -> GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(Color.TRANSPARENT)
                    setStroke(dp(1), ColorUtils.setAlphaComponent(accentColor, 200))
                }

                else -> GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(cardColor)
                }
            },
            null,
        )
    }

    // ================= Utilidades =================

    private fun dp(value: Int): Int = (value * density + 0.5f).toInt()

    private fun attrColor(res: Int): Int {
        val typedValue = TypedValue()
        context.theme.resolveAttribute(res, typedValue, true)
        return typedValue.data
    }
}
