package com.lagradost.quicknovel.ui.mainpage

import android.content.Intent
import android.net.Uri
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lagradost.quicknovel.APIRepository
import com.lagradost.quicknovel.CommonActivity.activity
import com.lagradost.quicknovel.CommonActivity.showToast
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.mvvm.Resource
import com.lagradost.quicknovel.mvvm.map
import com.lagradost.quicknovel.util.Apis
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class MainPageViewModel : ViewModel() {
    lateinit var repo: MainPageRepository
    val api: APIRepository get() = repo.api

    /** El [MainAPI] activo, para las UI que lo necesitan directo (p. ej. SearchFiltersDialog). */
    val mainApi: MainAPI get() = api.api
    private var hasInit = false

    /** Cargas en curso: al pedir otra cosa se cancelan para que no compitan ni pisen resultados. */
    private var loadJob: Job? = null
    private var searchJob: Job? = null

    /*private val searchCards: MutableLiveData<ArrayList<SearchResponse>> by lazy {
        MutableLiveData<ArrayList<SearchResponse>>()
    }*/

    private val infCards: ArrayList<SearchResponse> = arrayListOf()
    private var oldResponse: Resource<SearchResponseList>? = null
    private var searchResponseListQueries: Int = 0

    data class SearchResponseList(
        val items: List<SearchResponse>,
        val pages: Int,
        val id: Int,
    )

    val currentCards: MutableLiveData<Resource<SearchResponseList>> by lazy {
        MutableLiveData<Resource<SearchResponseList>>()
    }

    private val currentPage: MutableLiveData<Int> by lazy {
        MutableLiveData<Int>()
    }

    val currentMainCategory: MutableLiveData<Int> by lazy {
        MutableLiveData<Int>(null)
    }
    val currentOrderBy: MutableLiveData<Int> by lazy {
        MutableLiveData<Int>(null)
    }
    val currentTag: MutableLiveData<Int> by lazy {
        MutableLiveData<Int>(null)
    }

    /**
     * Valores elegidos en los desplegables del proveedor ([MainAPI.pageFilterGroups]). Se
     * aplican a la carga de la pestaña y a su búsqueda; vacío = la pestaña de siempre.
     */
    val currentFilters: MutableLiveData<Map<String, List<String>>> by lazy {
        MutableLiveData<Map<String, List<String>>>(emptyMap())
    }

    val loadingMoreItems: MutableLiveData<Boolean> by lazy {
        MutableLiveData<Boolean>(false)
    }

    val currentUrl: MutableLiveData<String> by lazy {
        MutableLiveData<String>(null)
    }

    val isInSearch: MutableLiveData<Boolean> by lazy {
        MutableLiveData<Boolean>(false)
    }

    fun openInBrowser() {
        try {
            val url = currentUrl.value
            if (url != null) {
                val i = Intent(Intent.ACTION_VIEW)
                i.data = Uri.parse(url)
                activity?.startActivity(i)
            }
        } catch (_: Throwable) {

        }
    }

    fun search(query: String) {
        if (isInSearch.value == false) {
            oldResponse = currentCards.value
        }

        // searchCards.postValue(ArrayList())
        currentCards.postValue(Resource.Loading())
        currentPage.postValue(0)
        isInSearch.postValue(true)
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            val res = repo.search(query, currentFilters.value.orEmpty())
            currentCards.postValue(res.map { x ->
                SearchResponseList(
                    items = x,
                    pages = 1,
                    id = ++searchResponseListQueries
                )
            })
        }
    }

    fun switchToMain() {
        if (isInSearch.value == false) return
        searchJob?.cancel()

        currentCards.postValue(
            oldResponse ?: Resource.Success(
                // this still gives a bug, works works 90% of the time so idc
                SearchResponseList(
                    infCards,
                    ((currentPage.value ?: 0) + 1) + 1,
                    ++searchResponseListQueries,
                )
            )
        )
        oldResponse = null
        isInSearch.postValue(false)
    }

    fun init(
        apiName: String, mainCategory: Int?,
        orderBy: Int?,
        tag: Int?
    ) {
        if (hasInit) return
        // repo ANTES de hasInit: si la construcción falla (apiName desconocido tras restaurar
        // el back stack), hasInit queda en false y el siguiente init reintenta; al revés,
        // la instancia quedaba rota para siempre (repo lateinit sin asignar ->
        // UninitializedPropertyAccessException en cada recomposición de ExplorarScreen).
        repo = MainPageRepository(Apis.getApiFromName(apiName))
        hasInit = true
        load(
            0,
            mainCategory,
            orderBy,
            tag
        )
    }

    fun setMainCategory(to: Int) {
        currentMainCategory.postValue(to)
        load(0, mainCategory = to, orderBy = currentOrderBy.value, tag = currentOrderBy.value)
    }

    fun setTag(to: Int) {
        currentTag.postValue(to)
        load(0, mainCategory = currentMainCategory.value, orderBy = currentOrderBy.value, tag = to)
    }

    fun setOrderBy(to: Int) {
        currentOrderBy.postValue(to)
        load(0, mainCategory = currentMainCategory.value, orderBy = to, tag = currentTag.value)
    }

    /** Desplegables del proveedor cambiados: se guarda y se recarga la pestaña. */
    fun setPageFilters(values: Map<String, List<String>>) {
        currentFilters.postValue(values)
        // Se pasan también por parámetro: load se ejecuta al instante (Main.immediate) y el
        // postValue aún no habría dejado el valor nuevo en currentFilters.
        load(0, currentMainCategory.value, currentOrderBy.value, currentTag.value, values)
    }

    fun load(
        page: Int?,
        mainCategory: Int?,
        orderBy: Int?,
        tag: Int?,
        filters: Map<String, List<String>>? = null,
    ) {
        currentTag.postValue(tag)
        currentOrderBy.postValue(orderBy)
        currentMainCategory.postValue(mainCategory)

        val cPage = page ?: ((currentPage.value ?: 0) + 1)
        if (cPage == 0) {
            loadJob?.cancel()
            searchJob?.cancel()
            loadingMoreItems.postValue(false)
            infCards.clear()
            currentCards.postValue(Resource.Loading())
        }

        isInSearch.postValue(false)
        if (page != 0) {
            loadingMoreItems.postValue(true)
        }
        val pageFilters = filters ?: currentFilters.value
        loadJob = viewModelScope.launch {
            //val copy = if (cPage == 0) ArrayList() else cards.value
            when (val res =
                if (pageFilters.isNullOrEmpty()) {
                    repo.loadMainPage(cPage + 1, mainCategory, orderBy, tag)
                } else {
                    repo.loadMainPage(cPage + 1, pageFilters)
                }
            ) {
                is Resource.Success -> {
                    val response = res.value
                    currentUrl.postValue(response.url)
                    infCards.addAll(response.list)

                    currentCards.postValue(
                        Resource.Success(
                            SearchResponseList(
                                infCards,
                                cPage + 1,
                                ++searchResponseListQueries
                            )
                        )
                    )
                }

                is Resource.Failure -> {
                    // Falló solo "cargar más": se conserva lo que ya se veía y no se avanza
                    // de página, así al volver a bajar se reintenta esa misma
                    if (cPage > 0) {
                        showToast(res.errorString)
                        // Reemitir libera el `isLoading` del fragmento
                        currentCards.value?.let { currentCards.postValue(it) }
                        loadingMoreItems.postValue(false)
                        return@launch
                    }
                    val result: Resource<SearchResponseList> = Resource.Failure(
                        res.cause,
                        res.errorString
                    )
                    currentCards.postValue(result)
                }

                is Resource.Loading -> {
                    //NOTHING
                }
            }

            loadingMoreItems.postValue(false)

            currentPage.postValue(cPage)
        }
    }
}