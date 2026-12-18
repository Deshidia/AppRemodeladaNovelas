package com.lagradost.quicknovel.ui.search

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import com.lagradost.quicknovel.APIRepository
import com.lagradost.quicknovel.APIRepository.Companion.providersActive
import com.lagradost.quicknovel.HomePageList
import com.lagradost.quicknovel.MainActivity
import com.lagradost.quicknovel.MainActivity.Companion.loadResult
import com.lagradost.quicknovel.OnGoingSearch
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.mvvm.Resource
import com.lagradost.quicknovel.ui.result.MigrationSource
import com.lagradost.quicknovel.util.Apis.Companion.apis
import com.lagradost.quicknovel.util.Coroutines
import com.lagradost.quicknovel.util.Coroutines.ioSafe
import com.lagradost.quicknovel.util.amap
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive

class SearchViewModel : ViewModel() {
    private val _searchResponse: MutableLiveData<Resource<ArrayList<SearchResponse>>?> =
        MutableLiveData(null)
    val searchResponse: LiveData<Resource<ArrayList<SearchResponse>>?> get() = _searchResponse

    private val _currentSearch: MutableLiveData<ArrayList<OnGoingSearch>?> = MutableLiveData(null)
    val currentSearch: LiveData<ArrayList<OnGoingSearch>?> get() = _currentSearch

    @Volatile
    var searchCounter = 0
    private val repos = apis.map { APIRepository(it) }

    fun clearSearch() {
        searchCounter++
        ongoingSearchJob?.cancel()
        ongoingSearchJob = null
        _searchResponse.postValue(null)
        _currentSearch.postValue(null)
    }

    /**
     * Novela desde la que se lanzó esta búsqueda (pulsación larga en el título de su ficha), o
     * null en una búsqueda normal. Se pasa a las fichas que se abren desde los resultados para
     * que, al guardar una en marcadores, se ofrezca duplicar o migrar.
     */
    var migrationSource: MigrationSource? = null

    /** La búsqueda inicial (la del título original) solo se lanza la primera vez que se abre. */
    var startQueryConsumed = false

    fun load(card: SearchResponse) {
        loadResult(card.url, card.apiName, migrationSource = migrationSource)
    }

    fun showMetadata(card: SearchResponse) {
        MainActivity.loadPreviewPage(card, migrationSource)
        //showToast(card.name)
    }

    var ongoingSearchJob : Job? = null

    fun search(query: String) {
        val activeRepos = repos.filter { a ->
            providersActive.isEmpty() || providersActive.contains(a.name)
        }
        // Consulta vacía o de una sola letra: no hay nada útil que buscar en los proveedores
        if (query.length <= 1) {
            clearSearch()
            return
        }

        ongoingSearchJob?.cancel()
        ongoingSearchJob = ioSafe {
            searchCounter++
            val localSearchCounter = searchCounter
            _searchResponse.postValue(Resource.Loading())

            val currentList = Coroutines.threadSafeListOf<OnGoingSearch>()

            _currentSearch.postValue(ArrayList())

            activeRepos.amap { a ->
                if(!isActive) return@amap
                val res = a.search(query)
                if (res is Resource.Success && res.value.isNotEmpty()) {
                    currentList.add(OnGoingSearch(a.name, res))
                    if (localSearchCounter == searchCounter) {
                        val sorted = synchronized(currentList) {
                            ArrayList(currentList.sortedBy { it.apiName })
                        }
                        _currentSearch.postValue(sorted)
                    }
                }
            }
            if(!isActive) return@ioSafe

            val finalSortedList = synchronized(currentList) {
                ArrayList(currentList.sortedBy { it.apiName })
            }
            _currentSearch.postValue(finalSortedList)

            if (localSearchCounter != searchCounter) return@ioSafe

            val list = ArrayList<SearchResponse>()
            val nestedList =
                finalSortedList.map { it.data }
                    .filterIsInstance<Resource.Success<List<SearchResponse>>>()
                    .map { it.value }

            // I do it this way to move the relevant search results to the top
            var index = 0
            while (true) {
                var added = 0
                for (sublist in nestedList) {
                    if (sublist.size > index) {
                        list.add(sublist[index])
                        added++
                    }
                }
                if (added == 0) break
                index++
            }
            if(!isActive) return@ioSafe

            _searchResponse.postValue(Resource.Success(list))
        }
    }

    fun loadHomepageList(item: HomePageList) {
        SearchFragment.loadHomepageList(this, item)
    }
}