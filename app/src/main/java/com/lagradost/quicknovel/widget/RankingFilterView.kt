package com.lagradost.quicknovel.widget

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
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
 *  - «rank-range»: el rango temporal del ranking (Monthly, Season, Quarter, Bi-annual,
 *    2 Year 1/2, 2 Year 2/2, 3 Year 1/2, 3 Year 2/2 y All-time) en una lista desplazable
 *    con las flechas izquierda/derecha de la web; cada item lleva su título y los días
 *    debajo («Monthly» / «≤30 Days»).
 *  - «rank-sort»: la etiqueta «Order by» y los criterios Rating, Comments, Views,
 *    Bookmarks y Chapters (en la web los iconos van ocultos: solo el texto).
 *
 * El estado activo es el que marca la web: sin filtros elegidos, Monthly y Views; al tocar
 * un item se avisa por [onRangeSelected]/[onSortSelected] y quien lo escucha recarga la
 * pestaña (los valores viajan tal cual en el mapa de filtros del proveedor).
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
        // La posición de la lista marca qué flecha está viva (solo hay listener desde API 23).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            binding.rankingRangeScroll.setOnScrollChangeListener { _, _, _, _, _ -> updateArrows() }
        }
    }

    /**
     * Pinta las dos listas. [selectedRange]/[selectedSort] son el valor del filtro elegido
     * (null = sin elegir: queda activo el primero, Monthly y Views, como en la web).
     */
    fun setData(
        ranges: List<RankingOption>,
        sorts: List<RankingOption>,
        sortLabel: String,
        selectedRange: String?,
        selectedSort: String?,
    ) {
        currentRange = selectedRange ?: ranges.firstOrNull()?.value
        currentSort = selectedSort ?: sorts.firstOrNull()?.value

        binding.rankingSortLabel.text = sortLabel
        binding.rankingSortLabel.setTextColor(dimTextColor)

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

    /** Fondo del item: activo = acento del tema; normal = tarjeta oscura sutil. */
    private fun itemBackground(isActive: Boolean): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = dp(8).toFloat()
            setColor(if (isActive) accentColor else cardColor)
        }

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
        private val LABEL_WITH_SMALL = Regex("""^([^()]+?)\s*\((.+)\)\s*$""")

        /**
         * Separa «Monthly (≤30 Days)» en título («Monthly») y subtítulo («≤30 Days»);
         * las etiquetas sin paréntesis quedan tal cual con subtítulo null.
         */
        fun splitLabel(label: String): Pair<String, String?> {
            val match = LABEL_WITH_SMALL.find(label) ?: return label to null
            val small = match.groupValues[2].trim()
            return match.groupValues[1].trim() to small.ifEmpty { null }
        }
    }
}
