package com.lagradost.quicknovel.widget

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.databinding.ViewRankingFilterBinding

/**
 * El bloque «ranking-filter» de ranobes.net (https://ranobes.net/ranking/), recreado en
 * nativo para la pestaña del proveedor (MainPageFragment):
 *
 *  - «rank-range»: el rango temporal del ranking (Mensual, Temporada, Trimestre, Semestral,
 *    2 años 1/2, 2 años 2/2, 3 años 1/2, 3 años 2/2 e Histórico) en una lista desplazable
 *    con las flechas izquierda/derecha de la web; cada item lleva su título y los días
 *    debajo («Mensual» / «≤30 días»).
 *  - «rank-sort»: la etiqueta «Ordenar por» y los criterios Valoración, Comentarios, Vistas,
 *    Favoritos y Capítulos (en la web los iconos van ocultos: solo el texto).
 *
 * El estado activo es el de la web: sin filtros elegidos, Mensual y Vistas (los valores por
 * defecto que le pasa el proveedor); al tocar un item se avisa por [onRangeSelected]/
 * [onSortSelected] y quien lo escucha recarga la pestaña. Reconstruir las listas no mueve el
 * scroll: si el usuario lo había dejado a medias, se queda donde estaba.
 */
class RankingFilterView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {

    /** Una entrada de la lista: [value] es la clave del filtro del proveedor. */
    data class RankingOption(val value: String, val title: String, val small: String? = null)

    /** Un rango del «rank-range» fue tocado (p. ej. "month"). */
    var onRangeSelected: ((String) -> Unit)? = null

    /** Un criterio del «rank-sort» fue tocado (p. ej. "rated"). */
    var onSortSelected: ((String) -> Unit)? = null

    private val binding = ViewRankingFilterBinding.inflate(LayoutInflater.from(context), this, true)

    // Colores sacados del tema (la app tiene tema claro y oscuro; nada fijo).
    private val accentColor = attrColor(R.attr.colorPrimary)
    private val textColor = attrColor(R.attr.textColor)
    private val dimTextColor = ColorUtils.setAlphaComponent(textColor, 150)
    private val cardColor = attrColor(R.attr.primaryBlackBackground)

    private val density = resources.displayMetrics.density

    /** Elección actual, para ignorar toques sobre el item ya activo (no recarga nada). */
    private var currentRange: String? = null
    private var currentSort: String? = null

    init {
        orientation = VERTICAL

        binding.rankingLeftArrow.setOnClickListener {
            binding.rankingRangeScroll.smoothScrollBy(-scrollStep(), 0)
        }
        binding.rankingRightArrow.setOnClickListener {
            binding.rankingRangeScroll.smoothScrollBy(scrollStep(), 0)
        }
        // La posición de la lista marca qué flecha está viva. OnScrollChangeListener del
        // HorizontalScrollView es API 23+ y la app baja hasta la 21: el observer del árbol
        // avisa en cada scroll en todas las versiones.
        binding.rankingRangeScroll.viewTreeObserver.addOnScrollChangedListener { updateArrows() }
    }

    /**
     * Pinta las dos listas. [selectedRange]/[selectedSort] son el valor elegido y
     * [defaultRange]/[defaultSort] el que el proveedor aplica cuando no hay elección
     * (null = el primero de la lista); el item activo es el elegido o, si no, el por
     * defecto — así lo marcado coincide siempre con lo que se está cargando.
     */
    fun setData(
        ranges: List<RankingOption>,
        sorts: List<RankingOption>,
        sortLabel: String,
        selectedRange: String?,
        selectedSort: String?,
        defaultRange: String? = null,
        defaultSort: String? = null,
    ) {
        currentRange = selectedRange ?: defaultRange ?: ranges.firstOrNull()?.value
        currentSort = selectedSort ?: defaultSort ?: sorts.firstOrNull()?.value

        binding.rankingSortLabel.text = sortLabel
        binding.rankingSortLabel.setTextColor(dimTextColor)

        // El usuario pudo haber desplazado la lista de rangos: reconstruir los items no
        // debe devolverla al principio (scrollX se restaura cuando la vista ya mide lo mismo).
        val rangeScrollX = binding.rankingRangeScroll.scrollX

        binding.rankingRangeList.removeAllViews()
        for (option in ranges) {
            binding.rankingRangeList.addView(
                rangeItem(option, isActive = option.value == currentRange)
            )
        }

        binding.rankingSortList.removeAllViews()
        for (option in sorts) {
            binding.rankingSortList.addView(
                sortItem(option, isActive = option.value == currentSort)
            )
        }

        if (rangeScrollX > 0) {
            binding.rankingRangeScroll.post { binding.rankingRangeScroll.scrollX = rangeScrollX }
        }

        // Tras medir la lista (p. ej. 9 rangos caben sin desplazar en pantallas anchas).
        binding.rankingRangeScroll.post { updateArrows() }
    }

    // ================= Items =================

    /** Un item del «rank-range»: título + días debajo, fondo redondeado si está activo. */
    private fun rangeItem(option: RankingOption, isActive: Boolean): LinearLayout =
        LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = itemBackground(isActive)
            contentDescription = option.title

            val title = TextView(context).apply {
                text = option.title
                textSize = 13f
                setTextColor(textColor)
                if (isActive) setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
            }
            addView(title)

            if (!option.small.isNullOrBlank()) {
                addView(TextView(context).apply {
                    text = option.small
                    textSize = 10f
                    setTextColor(dimTextColor)
                    maxLines = 1
                })
            }

            setOnClickListener {
                if (option.value == currentRange) return@setOnClickListener
                onRangeSelected?.invoke(option.value)
            }
        }.also { view ->
            view.layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT).apply {
                rightMargin = dp(6)
            }
        }

    /** Un item del «rank-sort»: solo texto, como se ve en la web (iconos ocultos). */
    private fun sortItem(option: RankingOption, isActive: Boolean): TextView =
        TextView(context).apply {
            text = option.title
            textSize = 13f
            setTextColor(textColor)
            if (isActive) setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            contentDescription = option.title
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = itemBackground(isActive)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(6)
            }
            setOnClickListener {
                if (option.value == currentSort) return@setOnClickListener
                onSortSelected?.invoke(option.value)
            }
        }

    /**
     * Fondo del item: activo = acento del tema; normal = tarjeta sutil. Encima, un ripple
     * tibio del color del texto: sin él un toque que no cambia nada (recarga en curso,
     * item ya activo) se siente «roto» porque no hay respuesta visual alguna.
     */
    private fun itemBackground(isActive: Boolean): RippleDrawable =
        RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(textColor, 70)),
            GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(if (isActive) accentColor else cardColor)
            },
            null,
        )

    // ================= Flechas del rank-range =================

    private fun scrollStep(): Int =
        (binding.rankingRangeScroll.width * 0.7f).toInt().coerceAtLeast(dp(60))

    /** Flechas apagadas cuando no hay lista que desplazar en esa dirección. */
    private fun updateArrows() {
        val scroll = binding.rankingRangeScroll
        val canLeft = scroll.canScrollHorizontally(-1)
        val canRight = scroll.canScrollHorizontally(1)
        binding.rankingLeftArrow.alpha = if (canLeft) 1f else 0.25f
        binding.rankingRightArrow.alpha = if (canRight) 1f else 0.25f
        binding.rankingLeftArrow.isEnabled = canLeft
        binding.rankingRightArrow.isEnabled = canRight
    }

    // ================= Utilidades =================

    private fun dp(value: Int): Int = (value * density + 0.5f).toInt()

    private fun attrColor(res: Int): Int {
        val typedValue = TypedValue()
        context.theme.resolveAttribute(res, typedValue, true)
        return typedValue.data
    }

    companion object {
        /** Título y subtítulo: el paréntesis que cierra la etiqueta. «2 años 1/2 (366-548 días)»
         *  lleva paréntesis también en el título, así que manda el ÚLTIMO paréntesis. */
        private val LABEL_WITH_SMALL = Regex("""^(.+)\s*\(([^()]+)\)\s*$""")

        /**
         * Separa «Mensual (≤30 días)» en título («Mensual») y subtítulo («≤30 días»);
         * las etiquetas sin paréntesis quedan tal cual con subtítulo null.
         */
        fun splitLabel(label: String): Pair<String, String?> {
            val match = LABEL_WITH_SMALL.find(label) ?: return label to null
            val small = match.groupValues[2].trim()
            return match.groupValues[1].trim() to small.ifEmpty { null }
        }
    }
}
