package com.lagradost.quicknovel.widget

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.lagradost.quicknovel.R

/**
 * Carrusel de filtros de un proveedor en la pestaña de inicio (p. ej. NovelUpdates), al estilo
 * del «ranking-filter» de Ranobes: una fila por apartado, con la etiqueta a la izquierda y los
 * chips que se desplazan con el dedo, en vez del botón que abría la ventana de filtros.
 *
 * El widget es tonto: quien lo usa construye las filas y las repinta con [setRows] cada vez
 * que cambian los valores; él solo pinta chips según su estado y avisa de los toques en
 * [onChipTapped]. Reconstruir no devuelve los carruseles al principio: cada fila recuerda
 * su scroll por [Row.id].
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
     * otra opción sustituye a la elegida, no se acumula.
     */
    data class Chip(
        val key: String,
        val value: String?,
        val label: String,
        val state: Int = STATE_OFF,
        val altKey: String? = null,
        val isSingle: Boolean = false,
        val isAction: Boolean = false,
    )

    data class Row(val id: String, val label: String?, val chips: List<Chip>)

    /** Un chip fue tocado; quien lo escucha decide el nuevo estado de los filtros. */
    var onChipTapped: ((Chip) -> Unit)? = null

    // Colores sacados del tema (la app tiene tema claro y oscuro), como en RankingFilterView.
    private val accentColor = attrColor(R.attr.colorPrimary)
    private val textColor = attrColor(R.attr.textColor)
    private val dimTextColor = ColorUtils.setAlphaComponent(textColor, 150)
    private val cardColor = attrColor(R.attr.primaryBlackBackground)

    private val density = resources.displayMetrics.density

    /** Scroll de cada fila: reconstruir las listas no mueve los carruseles. */
    private val savedScrolls = HashMap<String, Int>()
    private val rowScrolls = LinkedHashMap<String, HorizontalScrollView>()

    init {
        orientation = VERTICAL
    }

    fun setRows(rows: List<Row>) {
        for ((id, scroll) in rowScrolls) savedScrolls[id] = scroll.scrollX

        removeAllViews()
        rowScrolls.clear()

        for (row in rows) {
            if (row.chips.isEmpty()) continue

            val rowView = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            if (!row.label.isNullOrBlank()) {
                rowView.addView(TextView(context).apply {
                    text = row.label
                    textSize = 13f
                    setTextColor(dimTextColor)
                    maxLines = 1
                    setPadding(dp(8), dp(6), dp(6), dp(6))
                })
            }

            val chips = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                for (chip in row.chips) addView(chipView(chip))
            }
            val scroll = HorizontalScrollView(context).apply {
                clipToPadding = false
                overScrollMode = OVER_SCROLL_NEVER
                isHorizontalScrollBarEnabled = false
                isVerticalScrollBarEnabled = false
                addView(chips)
            }
            rowScrolls[row.id] = scroll
            rowView.addView(
                scroll,
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            )
            addView(rowView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }

        // Cuando cada fila vuelva a medir lo mismo, el carrusel vuelve a donde estaba.
        for ((id, scroll) in rowScrolls) {
            val target = savedScrolls[id] ?: continue
            if (target > 0) scroll.post { scroll.scrollX = target }
        }
    }

    // ================= Chips =================

    private fun chipView(chip: Chip): TextView = TextView(context).apply {
        text = chip.label
        textSize = 13f
        maxLines = 1
        setTextColor(textColor)
        setPadding(dp(10), dp(6), dp(10), dp(6))
        layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            rightMargin = dp(6)
        }

        background = RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(textColor, 70)),
            when (chip.state) {
                STATE_ON -> GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(accentColor)
                }

                STATE_EXCLUDED -> {
                    paint.flags = paint.flags or Paint.STRIKE_THRU_TEXT_FLAG
                    GradientDrawable().apply {
                        cornerRadius = dp(8).toFloat()
                        setColor(Color.TRANSPARENT)
                        setStroke(dp(1), ColorUtils.setAlphaComponent(accentColor, 200))
                    }
                }

                else -> GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(cardColor)
                }
            },
            null,
        )
        if (chip.state == STATE_ON) setTypeface(typeface, Typeface.BOLD)

        setOnClickListener { onChipTapped?.invoke(chip) }
    }

    // ================= Utilidades =================

    private fun dp(value: Int): Int = (value * density + 0.5f).toInt()

    private fun attrColor(res: Int): Int {
        val typedValue = TypedValue()
        context.theme.resolveAttribute(res, typedValue, true)
        return typedValue.data
    }
}
