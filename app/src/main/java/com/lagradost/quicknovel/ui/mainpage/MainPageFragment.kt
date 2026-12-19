package com.lagradost.quicknovel.ui.mainpage

import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.SearchView
import androidx.core.view.isGone
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.fragment.app.viewModels
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.lagradost.quicknovel.PageFilterGroup
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.SearchFilter
import com.lagradost.quicknovel.SearchFilterOption
import com.lagradost.quicknovel.SearchFilterType
import com.lagradost.quicknovel.databinding.FragmentMainpageBinding
import com.lagradost.quicknovel.mvvm.Resource
import com.lagradost.quicknovel.mvvm.observe
import com.lagradost.quicknovel.mvvm.observeNullable
import com.lagradost.quicknovel.ui.BaseFragment
import com.lagradost.quicknovel.ui.search.SearchFiltersDialog
import com.lagradost.quicknovel.ui.setRecycledViewPool
import com.lagradost.quicknovel.util.SingleSelectionHelper.showDialog
import com.lagradost.quicknovel.util.UIHelper.fixPaddingStatusbar
import com.lagradost.quicknovel.widget.FilterCarouselView
import com.lagradost.quicknovel.widget.RankingFilterView


class MainPageFragment : BaseFragment<FragmentMainpageBinding>(
    BindingCreator.Inflate(FragmentMainpageBinding::inflate)
) {
    private val viewModel: MainPageViewModel by viewModels()

    companion object {
        fun newInstance(
            apiName: String,
            mainCategory: Int? = null,
            orderBy: Int? = null,
            tag: Int? = null
        ): Bundle =
            Bundle().apply {
                putString("apiName", apiName)

                if (mainCategory != null)
                    putInt("mainCategory", mainCategory)
                if (orderBy != null)
                    putInt("orderBy", orderBy)
                if (tag != null)
                    putInt("tag", tag)
            }
    }

    var isLoading = false
    var pastVisiblesItems = 0
    var visibleItemCount = 0
    var totalItemCount = 0

    var defMainCategory: Int? = null
    var defOrderBy: Int? = null
    var defTag: Int? = null

    var isInSearch = false

    /** Convierte dp a px para los márgenes que se ponen por código (p. ej. el chip de género). */
    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()

    override fun fixLayout(view: View) {
        val compactView = false //activity?.getGridIsCompact() ?: return
        val spanCountLandscape = if (compactView) 2 else 6
        val spanCountPortrait = if (compactView) 1 else 3
        val orientation = resources.configuration.orientation
        if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
            binding?.mainpageList?.spanCount = spanCountLandscape
        } else {
            binding?.mainpageList?.spanCount = spanCountPortrait
        }
    }

    lateinit var searchExitIcon: ImageView
    lateinit var searchMagIcon: ImageView
    private var lastId: Int = -1 // dirty fix
    override fun onBindingCreated(binding: FragmentMainpageBinding, savedInstanceState: Bundle?) {

        val apiName = requireArguments().getString("apiName")!!

        defMainCategory = arguments?.getInt("mainCategory", 0)
        defOrderBy = arguments?.getInt("orderBy", 0)
        defTag = arguments?.getInt("tag", 0)

        /*
        if (defTag == -1) defTag = null
        if (defOrderBy == -1) defOrderBy = null
        if (defMainCategory == -1) defMainCategory = null*/

        activity?.fixPaddingStatusbar(binding.mainpageToolbar)

        viewModel.init(
            apiName, defMainCategory,
            defOrderBy,
            defTag
        )

        searchExitIcon = binding.mainSearch.findViewById(androidx.appcompat.R.id.search_close_btn)
        searchMagIcon = binding.mainSearch.findViewById(androidx.appcompat.R.id.search_mag_icon)
        searchMagIcon.scaleX = 0.65f
        searchMagIcon.scaleY = 0.65f
        binding.mainSearch.queryHint = "${getString(R.string.search)} $apiName…"
        binding.searchBrowse.setOnClickListener {
            viewModel.openInBrowser()
        }
        binding.searchBack.setOnClickListener {
            if (viewModel.isInSearch.value == true) {
                viewModel.switchToMain()
            } else {
                activity?.onBackPressed()
            }
        }

        binding.mainSearch.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String): Boolean {
                viewModel.search(query)
                return true
            }

            override fun onQueryTextChange(newText: String): Boolean {
                return true
            }
        })


        /*binding.mainpageToolbar.apply {
            title = apiName
            setNavigationIcon(R.drawable.ic_baseline_arrow_back_24)
            setNavigationOnClickListener {
                //val navController = requireActivity().findNavController(R.id.nav_host_fragment)
                //navController.navigate(R.id.navigation_homepage, Bundle(), MainActivity.navOptions)
                // activity?.popCurrentPage()
                activity?.onBackPressed()
            }
            setOnMenuItemClickListener {
                when (it.itemId) {
                    R.id.action_open_in_browser -> {
                        viewModel.openInBrowser()
                    }

                    else -> {
                    }
                }
                return@setOnMenuItemClickListener true
            }
            val myActionMenuItem =
                menu.findItem(R.id.action_search)
            val searchView = myActionMenuItem.actionView as SearchView
            myActionMenuItem.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
                override fun onMenuItemActionExpand(p0: MenuItem): Boolean {
                    return true
                }

                override fun onMenuItemActionCollapse(p0: MenuItem): Boolean {
                    viewModel.switchToMain()
                    return true
                }
            })

            searchView.queryHint = getString(R.string.search_hint)

            searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(query: String): Boolean {
                    viewModel.search(query)//MainActivity.activeAPI.search(query)
                    return true
                }

                override fun onQueryTextChange(newText: String): Boolean {
                    return true
                }
            })
        }*/


        binding.mainpageList.apply {
            setRecycledViewPool(MainAdapter.sharedPool)
            val mainPageAdapter = MainAdapter(this, 1)
            adapter = mainPageAdapter
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    if (dy <= 0) { //check for scroll down
                        return
                    }
                    val layoutManager =
                        recyclerView.layoutManager as? GridLayoutManager ?: return
                    visibleItemCount = layoutManager.childCount
                    totalItemCount = layoutManager.itemCount
                    pastVisiblesItems = layoutManager.findFirstVisibleItemPosition()
                    if (!isLoading && !isInSearch) {
                        if (visibleItemCount + pastVisiblesItems >= totalItemCount) {
                            isLoading = true
                            viewModel.load(
                                null,
                                viewModel.currentMainCategory.value,
                                viewModel.currentOrderBy.value,
                                viewModel.currentTag.value
                            )
                        }
                    }
                }
            })

            observe(viewModel.loadingMoreItems) {
                mainPageAdapter.setLoading(it)
            }

            observe(viewModel.currentCards) { data ->
                when (data) {
                    is Resource.Success -> {
                        val value = data.value
                        binding.mainpageLoadingError.isVisible = false
                        mainPageAdapter.submitList(value.items)

                        // this is needed to fix the scroll issue when value.size % 3 == 0
                        if (value.pages == 1 && lastId != value.id) {
                            lastId = value.id
                            binding.mainpageList.post {
                                binding.mainpageList.scrollToPosition(0)
                            }
                        }
                        binding.mainpageList.isInvisible = false
                        //binding.mainpageList.isVisible = true
                        // mainPageAdapter.setLoading(false)


                        searchExitIcon.alpha = 1f
                        binding.searchLoadingBar.alpha = 0f
                    }

                    is Resource.Loading -> {
                        mainPageAdapter.submitList(listOf())
                        binding.mainpageList.isInvisible = true
                        binding.mainpageLoadingError.isVisible = false


                        searchExitIcon.alpha = 0f
                        binding.searchLoadingBar.alpha = 1f
                        // mainPageAdapter.setLoading(true)
                    }

                    is Resource.Failure -> {
                        mainPageAdapter.submitList(listOf())
                        binding.mainpageList.isInvisible = false
                        binding.mainpageErrorText.text = data.errorString
                        binding.mainpageLoadingError.isVisible = true

                        searchExitIcon.alpha = 1f
                        binding.searchLoadingBar.alpha = 0f

                        // mainPageAdapter.setLoading(false)
                    }
                }

                isLoading = false
            }
        }


        observeNullable(viewModel.currentOrderBy) { orderBy ->
            val spinner = binding.filterOrderSpinner
            val orderPair = orderBy?.let { viewModel.api.orderBys.getOrNull(it) }
            spinner.isVisible = orderPair != null
            spinner.text = orderPair?.first
        }

        observeNullable(viewModel.currentTag) { tagBy ->
            val spinner = binding.filterTagSpinner
            val tagPair = tagBy?.let { viewModel.api.tags.getOrNull(it) }
            spinner.isVisible = tagPair != null
            spinner.text = tagPair?.first
        }

        observeNullable(viewModel.currentMainCategory) { generalBy ->
            val spinner = binding.filterGeneralSpinner
            val generalPair = generalBy?.let { viewModel.api.mainCategories.getOrNull(it) }
            spinner.isVisible = generalPair != null
            spinner.text = generalPair?.first
        }

        binding.filterGeneralSpinner.setOnClickListener { view ->
            val context = view.context ?: return@setOnClickListener
            context.showDialog(
                viewModel.api.mainCategories.map { it.first },
                viewModel.currentMainCategory.value ?: -1,
                context.getString(R.string.filter_dialog_general),
                true,
                {}) { selection ->
                viewModel.setMainCategory(selection)
            }
        }

        binding.filterTagSpinner.setOnClickListener { view ->
            val context = view.context ?: return@setOnClickListener
            context.showDialog(
                viewModel.api.tags.map { it.first },
                viewModel.currentTag.value ?: -1,
                context.getString(R.string.filter_dialog_genre),
                true,
                {}) { selection ->
                viewModel.setTag(selection)
            }
        }

        binding.filterOrderSpinner.setOnClickListener { view ->
            val context = view.context ?: return@setOnClickListener
            context.showDialog(
                viewModel.api.orderBys.map { it.first },
                viewModel.currentOrderBy.value ?: -1,
                context.getString(R.string.filter_dialog_order_by),
                true,
                {}) { selection ->
                viewModel.setOrderBy(selection)
            }
        }

        // Filtros propios del proveedor (p. ej. Ranobes: el ranking de la web;
        // NovelUpdates: los del series-finder). En el resto de proveedores la lista está
        // vacía y la fila no se ve: no cambia nada.
        val pageFilterGroups = viewModel.api.pageFilterGroups
        if (pageFilterGroups.isNotEmpty()) {
            val mainApi = viewModel.mainApi

            // El holder es un FlowLayout (chips en fila que salta de línea). El salto de línea
            // del FlowLayout suma mal la altura cuando los hijos miden distinto y solapa el
            // segundo con el primero: el ranking (dos filas altas) y el chip de género van
            // dentro de UNA columna vertical, único hijo del FlowLayout, y ese caso ya no existe.
            val filterColumn = LinearLayout(binding.mainpageFilterHolder.context).apply {
                orientation = LinearLayout.VERTICAL
                binding.mainpageFilterHolder.addView(
                    this,
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
            }

            // Ranobes declara los apartados «range» y «sort» de una sola elección: en vez
            // del botón genérico «Filtros de <proveedor>», la pestaña lleva el bloque
            // «ranking-filter» de la web (rank-range + rank-sort) en nativo.
            val rangeFilter =
                mainApi.searchFilters.firstOrNull { it.key == "range" && it.type == SearchFilterType.SINGLE }
            val sortFilter =
                mainApi.searchFilters.firstOrNull { it.key == "sort" && it.type == SearchFilterType.SINGLE }

            val rankingFilter = if (rangeFilter != null && sortFilter != null) {
                RankingFilterView(filterColumn.context).apply {
                    filterColumn.addView(
                        this,
                        ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        )
                    )
                }
            } else {
                null
            }

            // El género convive con el ranking en el proveedor (la web no los combina en
            // una misma lista): queda como un desplegable aparte, debajo del ranking y con
            // su contador de opciones elegidas.
            val genreGroup = pageFilterGroups.firstOrNull { group ->
                group.filters.any { it.key == "genre" }
            }
            val genreChip = if (genreGroup != null) {
                (layoutInflater.inflate(
                    R.layout.view_page_filter_spinner,
                    filterColumn,
                    false
                ) as TextView).apply {
                    val lp = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                    if (rankingFilter != null) lp.topMargin = dp(4)
                    filterColumn.addView(this, lp)
                    setOnClickListener { view ->
                        SearchFiltersDialog.showGroup(
                            view.context,
                            mainApi,
                            genreGroup,
                            viewModel.currentFilters.value.orEmpty()
                        ) { values -> viewModel.setPageFilters(values) }
                    }
                }
            } else {
                null
            }

            if (rankingFilter != null && rangeFilter != null && sortFilter != null) {
                rankingFilter.onRangeSelected = { value ->
                    viewModel.setPageFilters(
                        viewModel.currentFilters.value.orEmpty() +
                                ("range" to listOf(value))
                    )
                }
                rankingFilter.onSortSelected = { value ->
                    viewModel.setPageFilters(
                        viewModel.currentFilters.value.orEmpty() +
                                ("sort" to listOf(value))
                    )
                }

                val refreshRanking = { values: Map<String, List<String>> ->
                    rankingFilter.setData(
                        ranges = rangeFilter.options.map { option ->
                            val (title, small) = RankingFilterView.splitLabel(option.label)
                            RankingFilterView.RankingOption(option.value, title, small)
                        },
                        sorts = sortFilter.options.map { option ->
                            RankingFilterView.RankingOption(option.value, option.label)
                        },
                        sortLabel = sortFilter.label,
                        selectedRange = values["range"]?.firstOrNull { it.isNotBlank() },
                        selectedSort = values["sort"]?.firstOrNull { it.isNotBlank() },
                        defaultRange = rangeFilter.defaultValue,
                        defaultSort = sortFilter.defaultValue,
                    )
                }
                observe(viewModel.currentFilters) { values -> refreshRanking(values.orEmpty()) }
                refreshRanking(emptyMap())
            } else if (genreChip == null) {
                // Proveedor con apartados propios pero sin el ranking (p. ej. NovelUpdates):
                // sus opciones van en UNA única fila (carrusel) que se desplaza con el dedo,
                // con el nombre de cada apartado como título dentro de la propia fila; cada
                // opción se elige tocándola, sin pasar por la ventana de filtros.
                val carousel = FilterCarouselView(filterColumn.context)
                filterColumn.addView(
                    carousel,
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
                carousel.onChipTapped = { chip ->
                    if (chip.isAction && chip.key == FilterCarouselView.ACTION_RESET) {
                        viewModel.setPageFilters(emptyMap())
                    } else if (chip.isAction) {
                        // Chips de acción que no cambian valores: abrir el editor de ese
                        // filtro (queda como respaldo de los que aún no tienen opciones).
                        val filter = viewModel.mainApi.searchFilters
                            .firstOrNull { it.key == chip.key }
                        if (filter != null) {
                            SearchFiltersDialog.showFilterEditor(
                                carousel.context,
                                viewModel.mainApi,
                                filter,
                                viewModel.currentFilters.value.orEmpty(),
                            ) { values -> viewModel.setPageFilters(values) }
                        }
                    } else {
                        viewModel.setPageFilters(
                            applyChipTap(viewModel.currentFilters.value.orEmpty(), chip)
                        )
                    }
                }

                // Las etiquetas de NovelUpdates son cientos de opciones que se descargan de
                // la web: en cuanto llegan, sus chips entran en la fila como los demás
                // (incluir/excluir con toque). Mientras tanto —o si la descarga falla— la
                // fila enseña el chip que abre su editor de siempre.
                val loadedOptions = HashMap<String, List<SearchFilterOption>>()
                val refreshCarousel = { values: Map<String, List<String>> ->
                    carousel.setRows(
                        carouselRows(pageFilterGroups, carousel.context, values, loadedOptions)
                    )
                }
                observe(viewModel.currentFilters) { values -> refreshCarousel(values.orEmpty()) }
                refreshCarousel(emptyMap())
                for (group in pageFilterGroups) {
                    for (filter in group.filters) {
                        if (!filter.lazyOptions) continue
                        SearchFiltersDialog.loadOptions(viewModel.mainApi, filter) { options ->
                            loadedOptions[filter.key] = options
                            refreshCarousel(viewModel.currentFilters.value.orEmpty())
                        }
                    }
                }
            }

            genreChip?.let { chip ->
                requireNotNull(genreGroup)
                observe(viewModel.currentFilters) { values ->
                    val count = genreGroup.filters.sumOf { values[it.key].orEmpty().size }
                    chip.text = if (count == 0) {
                        genreGroup.label
                    } else {
                        "${genreGroup.label} ($count)"
                    }
                }
            }
        }

        // La fila General/Tag/Order solo tiene sentido si el proveedor trae listas que la llenen;
        // si no, se oculta la barra vacía (la del proveedor la sustituyen los desplegables de arriba).
        val hasLegacySpinners = viewModel.api.mainCategories.isNotEmpty() ||
                viewModel.api.orderBys.isNotEmpty() ||
                viewModel.api.tags.isNotEmpty()

        observe(viewModel.isInSearch) {
            isInSearch = it
            // CANT USE FILTER ON A SEARCHERS: ni la fila de orden ni los desplegables del proveedor
            binding.mainpageSortbyHolder.isGone = it || !hasLegacySpinners
            binding.mainpageFilterHolder.isGone = it || pageFilterGroups.isEmpty()
        }
    }

    /**
     * La ÚNICA fila del carrusel, con todos los apartados del proveedor seguidos y el valor
     * actual de cada filtro pintado en el estado de sus chips. Cada apartado empieza con un
     * chip de título no tocable (el nombre del apartado), para que la fila se entienda al
     * desplazarla:
     *
     *  - Pareja incluir/excluir con las mismas opciones (Género y Etiquetas de
     *    NovelUpdates): un chip por opción que recorre libre → incluir → excluir → libre,
     *    más el Y/O de combinar tras el título.
     *  - Multi sencillo (Tipo de novela, Idioma): un chip por opción, se acumulan.
     *  - Elección única: chips que se sustituyen entre sí (tocar el activo la suelta).
     *  - Las opciones «lazy» (Etiquetas: cientos, se descargan de la web) entran como
     *    chips en cuanto están en [loaded]; mientras no lleguen, un chip que abre su
     *    editor. Números y fechas (valores escritos) siempre abren su editor.
     *
     * Cierra con un chip «Restablecer filtros» al final de la fila.
     */
    private fun carouselRows(
        groups: List<PageFilterGroup>,
        context: android.content.Context,
        values: Map<String, List<String>>,
        loaded: Map<String, List<SearchFilterOption>>,
    ): List<FilterCarouselView.Row> {
        val chips = ArrayList<FilterCarouselView.Chip>()
        for (group in groups) {
            val multi = group.filters.filter { it.type == SearchFilterType.MULTI }
            val singles = group.filters.filter { it.type == SearchFilterType.SINGLE }

            // Título del apartado dentro de la propia fila (no se toca).
            chips += FilterCarouselView.Chip(
                key = group.filters.first().key,
                value = null,
                label = group.label,
                isHeader = true,
            )

            // Multis con opciones a mano: las suyas o, si son «lazy» (Etiquetas), las
            // descargadas; mientras no lleguen van a [pending] como chips de editor.
            val pending = ArrayList<SearchFilter>()
            val ready = ArrayList<Pair<SearchFilter, List<SearchFilterOption>>>()
            for (filter in multi) {
                val options = if (filter.lazyOptions) loaded[filter.key] else filter.options
                if (options == null) pending += filter else ready += filter to options
            }

            // «Combinar con» (Y/O): tras el título del apartado.
            for (single in singles) {
                for (option in single.options) {
                    chips += FilterCarouselView.Chip(
                        key = single.key,
                        value = option.value,
                        label = option.label,
                        state = if (values[single.key]?.firstOrNull() == option.value) {
                            FilterCarouselView.STATE_ON
                        } else {
                            FilterCarouselView.STATE_OFF
                        },
                        isSingle = true,
                    )
                }
            }

            // Pareja incluir/excluir con las mismas opciones → chips tri-estado.
            val pair = ready.size == 2 && ready[0].second == ready[1].second
            if (pair) {
                for (option in ready[0].second) {
                    chips += FilterCarouselView.Chip(
                        key = ready[0].first.key,
                        value = option.value,
                        label = option.label,
                        state = when {
                            option.value in values[ready[0].first.key].orEmpty() ->
                                FilterCarouselView.STATE_ON
                            option.value in values[ready[1].first.key].orEmpty() ->
                                FilterCarouselView.STATE_EXCLUDED
                            else -> FilterCarouselView.STATE_OFF
                        },
                        altKey = ready[1].first.key,
                    )
                }
            } else {
                for ((filter, options) in ready) {
                    for (option in options) {
                        chips += FilterCarouselView.Chip(
                            key = filter.key,
                            value = option.value,
                            label = option.label,
                            state = if (option.value in values[filter.key].orEmpty()) {
                                FilterCarouselView.STATE_ON
                            } else {
                                FilterCarouselView.STATE_OFF
                            },
                        )
                    }
                }
            }

            // Sin opciones todavía (Etiquetas mientras se descargan, o si falló): chip que
            // abre su editor de siempre, con cuántas hay elegidas.
            for (filter in pending) {
                val count = values[filter.key].orEmpty().size
                chips += FilterCarouselView.Chip(
                    key = filter.key,
                    value = null,
                    label = if (count == 0) filter.label else "${filter.label} ($count)",
                    isAction = true,
                )
            }
            for (filter in group.filters.filter {
                it.type == SearchFilterType.NUMBER || it.type == SearchFilterType.DATE
            }) {
                chips += FilterCarouselView.Chip(
                    key = filter.key,
                    value = null,
                    label = filter.label,
                    isAction = true,
                )
            }
        }

        // «Restablecer filtros» cierra la fila, al final del carrusel.
        chips += FilterCarouselView.Chip(
            key = FilterCarouselView.ACTION_RESET,
            value = null,
            label = context.getString(R.string.search_filters_reset),
            isAction = true,
        )
        return listOf(FilterCarouselView.Row(id = "carrusel", label = null, chips = chips))
    }

    /** Nuevo valor de los filtros tras tocar un chip del carrusel (no acción). */
    private fun applyChipTap(
        values: Map<String, List<String>>,
        chip: FilterCarouselView.Chip,
    ): Map<String, List<String>> {
        val out = LinkedHashMap(values)
        fun put(key: String, list: List<String>) {
            if (list.isEmpty()) out.remove(key) else out[key] = list
        }

        if (chip.altKey != null) {
            // Tri-estado: libre → incluir → excluir → libre.
            val value = chip.value ?: return values
            val include = out[chip.key].orEmpty().toMutableList()
            val exclude = out[chip.altKey].orEmpty().toMutableList()
            when (chip.state) {
                FilterCarouselView.STATE_ON -> {
                    include.remove(value)
                    exclude.add(value)
                }

                FilterCarouselView.STATE_EXCLUDED -> exclude.remove(value)

                else -> include.add(value)
            }
            put(chip.key, include)
            put(chip.altKey, exclude)
        } else if (chip.isSingle) {
            // Elección única: tocar la activa la suelta; tocar otra la sustituye.
            out[chip.key] = if (chip.state == FilterCarouselView.STATE_ON || chip.value == null) {
                emptyList()
            } else {
                listOf(chip.value)
            }
            put(chip.key, out[chip.key].orEmpty())
        } else {
            // Multi: se acumulan opciones.
            val list = out[chip.key].orEmpty().toMutableList()
            if (chip.state == FilterCarouselView.STATE_ON) list.remove(chip.value)
            else chip.value?.let { list.add(it) }
            put(chip.key, list)
        }
        return out
    }
}