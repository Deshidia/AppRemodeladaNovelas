package com.lagradost.quicknovel.ui.search

import android.content.Context
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.PageFilterGroup
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.SearchFilter
import com.lagradost.quicknovel.SearchFilterOption
import com.lagradost.quicknovel.SearchFilterType
import com.lagradost.quicknovel.util.Coroutines.ioSafe
import com.lagradost.quicknovel.util.Coroutines.main
import com.lagradost.quicknovel.util.SingleSelectionHelper.showDialog
import com.lagradost.quicknovel.util.SingleSelectionHelper.showMultiDialog
import java.util.concurrent.ConcurrentHashMap

/**
 * Diálogo de los filtros de un proveedor.
 *
 * La pantalla de búsqueda ya no ofrece filtros por proveedor (no están estandarizados entre
 * ellos): esto solo sirve a los desplegables de la pestaña de inicio ([MainAPI.pageFilterGroups]).
 * Un grupo con varios filtros abre un menú con cada uno y su valor actual más una entrada para
 * restablecerlos; cualquier cambio se aplica al momento por [onApply], y cancelar sin cambiar
 * nada no recarga nada.
 */
object SearchFiltersDialog {
    private const val OP_MIN = "min"
    private const val OP_MAX = "max"
    private val DATE_REGEX = Regex("^\\d{1,2}/\\d{1,2}/\\d{4}$")

    /** Opciones ya descargadas (listas largas como las etiquetas), por proveedor y filtro. */
    private val optionsCache = ConcurrentHashMap<String, List<SearchFilterOption>>()

    /**
     * Botón único de la pestaña de inicio ("Filtros de NovelUpdates"): abre directamente el menú
     * "Filtros de <proveedor>" con todos los apartados y su valor actual (tipo, idioma, géneros,
     * etiquetas, orden...), de donde se elige UNO cada vez, más "Restablecer filtros" y "Buscar
     * con estos filtros". Es el mismo menú al que se llegaba antes tras tocar uno de los
     * desplegables sueltos, pero sin el bloque de desplegables sobre la lista. Aplicar sin haber
     * cambiado nada no recarga la pestaña.
     */
    fun showAll(
        context: Context,
        api: MainAPI,
        current: Map<String, List<String>>,
        onApply: (Map<String, List<String>>) -> Unit
    ) {
        val working = LinkedHashMap<String, List<String>>()
        working.putAll(current)
        showMain(context, api, working) { values ->
            if (values != current) onApply(values)
        }
    }

    /** Cuántos apartados ([PageFilterGroup]) tienen algún valor elegido. */
    fun activeGroups(groups: List<PageFilterGroup>, values: Map<String, List<String>>): Int =
        groups.count { group -> group.filters.any { !values[it.key].isNullOrEmpty() } }

    /**
     * Desplegable de la pestaña de inicio de un proveedor ([MainAPI.pageFilterGroups]). Con
     * un solo filtro abre directamente su selector; con varios (p. ej. Géneros: incluir +
     * excluir + combinación), un pequeño menú con cada uno y su valor actual más una entrada
     * para restablecerlos. Cualquier cambio se aplica al momento por [onApply], como en los
     * desplegables de otros proveedores; cancelar sin cambiar nada no recarga nada.
     */
    fun showGroup(
        context: Context,
        api: MainAPI,
        group: PageFilterGroup,
        current: Map<String, List<String>>,
        onApply: (Map<String, List<String>>) -> Unit
    ) {
        val working = LinkedHashMap<String, List<String>>()
        working.putAll(current)

        // Aplica solo si la edición cambió algo (abrir y cancelar no recarga la pestaña)
        val applyIfChanged = { snapshot: Map<String, List<String>> ->
            if (working != snapshot) onApply(LinkedHashMap(working))
        }

        if (group.filters.size == 1) {
            val filter = group.filters.first()
            val snapshot = LinkedHashMap(working)
            edit(context, api, filter, working) { applyIfChanged(snapshot) }
            return
        }

        val items = ArrayList<String>()
        for (filter in group.filters) {
            items.add("${filter.label}: ${summary(context, filter, working)}")
        }
        items.add(context.getString(R.string.search_filters_reset))

        context.showDialog(
            items = items,
            selectedIndex = -1,
            name = group.label,
            showApply = false,
            dismissCallback = {},
            callback = { index ->
                val snapshot = LinkedHashMap(working)
                val filter = group.filters.getOrNull(index)
                if (filter == null) {
                    // Restablecer: quita todos los valores del grupo
                    for (f in group.filters) {
                        working.remove(f.key)
                        f.operatorKey?.let { working.remove(it) }
                    }
                    applyIfChanged(snapshot)
                } else {
                    edit(context, api, filter, working) { applyIfChanged(snapshot) }
                }
            }
        )
    }

    /**
     * Editor de UN filtro suelto, sin menú intermedio ni vuelta a la ventana principal:
     * lo usa el carrusel de filtros para los valores que no caben en chips (p. ej. las
     * etiquetas de NovelUpdates, cientos de opciones que se descargan de la web). Aplica
     * solo si la edición cambió algo; cancelar sin cambiar no recarga nada.
     */
    fun showFilterEditor(
        context: Context,
        api: MainAPI,
        filter: SearchFilter,
        current: Map<String, List<String>>,
        onApply: (Map<String, List<String>>) -> Unit
    ) {
        val working = LinkedHashMap<String, List<String>>()
        working.putAll(current)
        val snapshot = LinkedHashMap(working)
        val applyIfChanged = {
            if (working != snapshot) onApply(LinkedHashMap(working))
        }
        when (filter.type) {
            SearchFilterType.SINGLE -> editSingle(context, filter, working, applyIfChanged)
            SearchFilterType.MULTI -> editMulti(context, api, filter, working, applyIfChanged)
            SearchFilterType.NUMBER, SearchFilterType.DATE ->
                editValue(context, filter, working, applyIfChanged)
        }
    }

    /**
     * Descarga (una sola vez, con [optionsCache]) las opciones de un filtro «lazy» y las
     * entrega en el hilo principal; si falla NO avisa: quien llama decide qué enseñar
     * mientras tanto. Lo usa el carrusel de filtros para meter en su fila las etiquetas de
     * NovelUpdates (cientos de opciones de la web) en cuanto llegan.
     */
    fun loadOptions(
        api: MainAPI,
        filter: SearchFilter,
        onLoaded: (List<SearchFilterOption>) -> Unit
    ) {
        val cacheKey = "${api.name}/${filter.key}"
        optionsCache[cacheKey]?.let {
            onLoaded(it)
            return
        }
        ioSafe {
            val loaded = try {
                api.loadSearchFilterOptions(filter)
            } catch (e: Exception) {
                emptyList()
            }
            main {
                if (loaded.isNotEmpty()) {
                    optionsCache[cacheKey] = loaded
                    onLoaded(loaded)
                }
            }
        }
    }

    /** Texto corto del desplegable de un grupo: "Cualquiera" o cuántos valores hay elegidos
     *  (se cuentan las listas incluir/excluir y también los filtros de valor único con algo
     *  elegido, como el orden; el Y/O es cómo se combinan, no una elección). */
    fun groupSummary(
        context: Context,
        group: PageFilterGroup,
        values: Map<String, List<String>>
    ): String {
        val multi = group.filters
            .filter { it.type == SearchFilterType.MULTI }
            .sumOf { values[it.key].orEmpty().size }
        val single = group.filters
            .count { it.type != SearchFilterType.MULTI && !values[it.key].isNullOrEmpty() }
        val selected = multi + single
        return if (selected == 0) {
            context.getString(R.string.search_filters_any)
        } else {
            context.getString(R.string.search_filters_n_selected, selected)
        }
    }

    // ---------------------------------------------------------------------------------------------

    private fun showMain(
        context: Context,
        api: MainAPI,
        working: MutableMap<String, List<String>>,
        onApply: (Map<String, List<String>>) -> Unit
    ) {
        val filters = api.searchFilters
        val items = ArrayList<String>()
        for (filter in filters) {
            items.add("${filter.label}: ${summary(context, filter, working)}")
        }
        items.add(context.getString(R.string.search_filters_reset))
        items.add(context.getString(R.string.search_filters_apply))

        context.showDialog(
            items = items,
            selectedIndex = -1,
            name = context.getString(R.string.search_filters_for, api.name),
            showApply = false,
            dismissCallback = {},
            callback = { index ->
                when {
                    index < filters.size ->
                        edit(context, api, filters[index], working, onApply)

                    index == filters.size -> {
                        working.clear()
                        showMain(context, api, working, onApply)
                    }

                    else -> onApply(LinkedHashMap(working))
                }
            }
        )
    }

    private fun summary(
        context: Context,
        filter: SearchFilter,
        working: Map<String, List<String>>
    ): String {
        val empty = filter.emptyLabel ?: context.getString(R.string.search_filters_any)
        val values = working[filter.key].orEmpty()
        if (values.isEmpty()) return empty

        return when (filter.type) {
            SearchFilterType.SINGLE ->
                filter.options.firstOrNull { it.value == values.first() }?.label ?: values.first()

            SearchFilterType.MULTI -> {
                val labels = values.map { v -> filter.options.firstOrNull { it.value == v }?.label }
                // Las listas "lazy" no tienen etiquetas a mano: solo se muestra cuántas hay
                if (filter.lazyOptions || labels.any { it == null }) {
                    context.getString(R.string.search_filters_n_selected, values.size)
                } else if (labels.size <= 2) {
                    labels.joinToString(", ")
                } else {
                    context.getString(R.string.search_filters_n_selected, values.size)
                }
            }

            SearchFilterType.NUMBER, SearchFilterType.DATE -> {
                val op = filter.operatorKey?.let { working[it]?.firstOrNull() ?: filter.defaultOperator }
                when (op) {
                    OP_MIN -> "≥ ${values.first()}"
                    OP_MAX -> "≤ ${values.first()}"
                    else -> values.first()
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------------

    private fun edit(
        context: Context,
        api: MainAPI,
        filter: SearchFilter,
        working: MutableMap<String, List<String>>,
        onApply: (Map<String, List<String>>) -> Unit
    ) {
        val back = { showMain(context, api, working, onApply) }
        when (filter.type) {
            SearchFilterType.SINGLE -> editSingle(context, filter, working, back)
            SearchFilterType.MULTI -> editMulti(context, api, filter, working, back)
            SearchFilterType.NUMBER, SearchFilterType.DATE -> editValue(context, filter, working, back)
        }
    }

    private fun editSingle(
        context: Context,
        filter: SearchFilter,
        working: MutableMap<String, List<String>>,
        back: () -> Unit
    ) {
        val options = filter.options
        val labels = listOf(filter.emptyLabel ?: context.getString(R.string.search_filters_any)) +
                options.map { it.label }
        val current = working[filter.key]?.firstOrNull()
        val selected = options.indexOfFirst { it.value == current } + 1 // 0 = sin elegir

        context.showDialog(
            items = labels,
            selectedIndex = selected,
            name = filter.label,
            showApply = false,
            dismissCallback = { back() },
            callback = { index ->
                if (index == 0) working.remove(filter.key)
                else working[filter.key] = listOf(options[index - 1].value)
            }
        )
    }

    private fun editMulti(
        context: Context,
        api: MainAPI,
        filter: SearchFilter,
        working: MutableMap<String, List<String>>,
        back: () -> Unit
    ) {
        withOptions(context, api, filter, back) { options ->
            val selectedValues = working[filter.key].orEmpty().toSet()
            val selectedIndexes = options.mapIndexedNotNull { i, option ->
                if (option.value in selectedValues) i else null
            }
            context.showMultiDialog(
                items = options.map { it.label },
                selectedIndex = selectedIndexes,
                name = filter.label,
                dismissCallback = { back() },
                callback = { chosen ->
                    if (chosen.isEmpty()) working.remove(filter.key)
                    else working[filter.key] = chosen.map { options[it].value }
                }
            )
        }
    }

    /** Entrega las opciones del filtro; si hay que descargarlas, lo hace en segundo plano. */
    private fun withOptions(
        context: Context,
        api: MainAPI,
        filter: SearchFilter,
        onFailure: () -> Unit,
        block: (List<SearchFilterOption>) -> Unit
    ) {
        if (!filter.lazyOptions) {
            block(filter.options)
            return
        }
        val cacheKey = "${api.name}/${filter.key}"
        optionsCache[cacheKey]?.let {
            block(it)
            return
        }
        Toast.makeText(context, R.string.search_filters_loading, Toast.LENGTH_SHORT).show()
        ioSafe {
            val loaded = try {
                api.loadSearchFilterOptions(filter)
            } catch (e: Exception) {
                emptyList()
            }
            main {
                if (loaded.isEmpty()) {
                    Toast.makeText(context, R.string.search_filters_load_failed, Toast.LENGTH_LONG)
                        .show()
                    onFailure()
                } else {
                    optionsCache[cacheKey] = loaded
                    block(loaded)
                }
            }
        }
    }

    /**
     * Número o fecha. Primero se elige el operador (mín./máx.) si el filtro lo tiene y después se
     * escribe el valor. "Cualquiera" borra el filtro.
     */
    private fun editValue(
        context: Context,
        filter: SearchFilter,
        working: MutableMap<String, List<String>>,
        back: () -> Unit
    ) {
        val operatorKey = filter.operatorKey
        if (operatorKey == null) {
            askValue(context, filter, working, back)
            return
        }

        val labels = listOf(
            context.getString(R.string.search_filters_any),
            context.getString(R.string.search_filters_min),
            context.getString(R.string.search_filters_max),
        )
        val currentOp = working[operatorKey]?.firstOrNull()
            ?: if (working[filter.key].isNullOrEmpty()) null else filter.defaultOperator
        val selected = when (currentOp) {
            OP_MIN -> 1
            OP_MAX -> 2
            else -> 0
        }

        var handled = false
        context.showDialog(
            items = labels,
            selectedIndex = selected,
            name = filter.label,
            showApply = false,
            dismissCallback = { if (!handled) back() },
            callback = { index ->
                handled = true
                if (index == 0) {
                    working.remove(filter.key)
                    working.remove(operatorKey)
                    back()
                } else {
                    working[operatorKey] = listOf(if (index == 1) OP_MIN else OP_MAX)
                    askValue(context, filter, working, back)
                }
            }
        )
    }

    private fun askValue(
        context: Context,
        filter: SearchFilter,
        working: MutableMap<String, List<String>>,
        back: () -> Unit
    ) {
        val input = EditText(context).apply {
            inputType = if (filter.type == SearchFilterType.DATE) {
                InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_DATE
            } else {
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            }
            hint = if (filter.type == SearchFilterType.DATE) "mm/dd/yyyy"
            else context.getString(R.string.search_filters_value_hint)
            setText(working[filter.key]?.firstOrNull().orEmpty())
            setSelection(text.length)
        }
        val padding = (20 * context.resources.displayMetrics.density).toInt()
        val container = FrameLayout(context).apply {
            setPadding(padding, padding / 2, padding, 0)
            addView(input)
        }

        AlertDialog.Builder(context)
            .setTitle(filter.label)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val value = input.text.toString().trim()
                when {
                    value.isEmpty() -> {
                        working.remove(filter.key)
                        filter.operatorKey?.let { working.remove(it) }
                    }

                    filter.type == SearchFilterType.DATE && !DATE_REGEX.matches(value) ->
                        Toast.makeText(context, R.string.search_filters_bad_date, Toast.LENGTH_LONG)
                            .show()

                    else -> working[filter.key] = listOf(value)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { back() }
            .show()
    }
}
