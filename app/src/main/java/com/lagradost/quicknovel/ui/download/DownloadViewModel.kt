package com.lagradost.quicknovel.ui.download

import android.content.DialogInterface
import androidx.annotation.StringRes
import androidx.annotation.WorkerThread
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.asLiveData
import androidx.lifecycle.viewModelScope
import androidx.core.content.edit
import androidx.recyclerview.widget.LinearLayoutManager
import com.lagradost.quicknovel.APIRepository
import com.lagradost.quicknovel.BaseApplication.Companion.context
import com.lagradost.quicknovel.BaseApplication.Companion.getKey
import com.lagradost.quicknovel.BaseApplication.Companion.getKeys
import com.lagradost.quicknovel.BaseApplication.Companion.setKey
import com.lagradost.quicknovel.BookDownloader2
import com.lagradost.quicknovel.BookDownloader2.currentDownloads
import com.lagradost.quicknovel.BookDownloader2.currentDownloadsMutex
import com.lagradost.quicknovel.BookDownloader2.downloadDataRefreshed
import com.lagradost.quicknovel.BookDownloader2.downloadInfoMutex
import com.lagradost.quicknovel.BookDownloader2.downloadProgress
import com.lagradost.quicknovel.BookDownloader2.downloadProgressChanged
import com.lagradost.quicknovel.BookDownloader2.downloadRemoved
import com.lagradost.quicknovel.BookDownloader2Helper.IMPORT_SOURCE
import com.lagradost.quicknovel.BookDownloader2Helper.IMPORT_SOURCE_PDF
import com.lagradost.quicknovel.CURRENT_TAB
import com.lagradost.quicknovel.DataStore.getFolderName
import com.lagradost.quicknovel.DataStore.getSharedPrefs
import com.lagradost.quicknovel.CommonActivity.activity
import com.lagradost.quicknovel.CommonActivity.showToast
import com.lagradost.quicknovel.DOWNLOAD_EPUB_LAST_ACCESS
import com.lagradost.quicknovel.DOWNLOAD_NORMAL_SORTING_METHOD
import com.lagradost.quicknovel.DOWNLOAD_SETTINGS
import com.lagradost.quicknovel.DOWNLOAD_SORTING_METHOD
import com.lagradost.quicknovel.DownloadActionType
import com.lagradost.quicknovel.DownloadFileWorkManager
import com.lagradost.quicknovel.DownloadFileWorkManager.Companion.viewModel
import com.lagradost.quicknovel.DownloadProgressState
import com.lagradost.quicknovel.DownloadState
import com.lagradost.quicknovel.EPUB_CURRENT_POSITION_READ_AT
import com.lagradost.quicknovel.MainActivity
import com.lagradost.quicknovel.MainActivity.Companion.loadResult
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.RESULT_BOOKMARK
import com.lagradost.quicknovel.RESULT_BOOKMARK_STATE
import com.lagradost.quicknovel.StreamResponse
import com.lagradost.quicknovel.mvvm.Resource
import com.lagradost.quicknovel.mvvm.launchSafe
import com.lagradost.quicknovel.mvvm.logError
import com.lagradost.quicknovel.network.CloudflareKiller
import com.lagradost.quicknovel.ui.LibraryList
import com.lagradost.quicknovel.ui.LibraryListManager
import com.lagradost.quicknovel.ui.LibraryLockManager
import com.lagradost.quicknovel.ui.LibraryRepair
import com.lagradost.quicknovel.ui.result.MigrationSource
import com.lagradost.quicknovel.ui.result.NovelMigration
import com.lagradost.quicknovel.util.Apis.Companion.getApiFromNameOrNull
import com.lagradost.quicknovel.util.Coroutines.ioSafe
import com.lagradost.quicknovel.util.ResultCached
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import me.xdrop.fuzzywuzzy.FuzzySearch
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.collections.set
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlin.math.min

const val DEFAULT_SORT = 0
const val ALPHA_SORT = 1
const val REVERSE_ALPHA_SORT = 2
const val DOWNLOADSIZE_SORT = 3
const val REVERSE_DOWNLOADSIZE_SORT = 4
const val DOWNLOADPRECENTAGE_SORT = 5
const val REVERSE_DOWNLOADPRECENTAGE_SORT = 6
const val LAST_ACCES_SORT = 7
const val REVERSE_LAST_ACCES_SORT = 8
const val LAST_UPDATED_SORT = 9
const val REVERSE_LAST_UPDATED_SORT = 10

const val CHAPTER_SORT = 11
const val REVERSE_CHAPTER_SORT = 12

data class SortingMethod(@StringRes val name: Int, val id: Int, val inverse: Int = id)
class DownloadViewModel : ViewModel() {

    companion object {
        /** Tope entre refrescos automáticos del total de capítulos (10 minutos):
         * abrir la biblioteca muchas veces seguidas no debe golpear a los proveedores. */
        private const val SILENT_TOTALS_REFRESH_INTERVAL_MS = 10L * 60 * 1000

        /** Última vez que se lanzó el refresco automático de totales (proceso completo). */
        private var lastSilentTotalsRefreshMs = 0L
        private val companionLock = Any()

        val sortingMethods = arrayOf(
            SortingMethod(R.string.default_sort, DEFAULT_SORT),
            SortingMethod(R.string.recently_sort, LAST_ACCES_SORT, REVERSE_LAST_ACCES_SORT),
            SortingMethod(
                R.string.recently_updated_sort,
                LAST_UPDATED_SORT,
                REVERSE_LAST_UPDATED_SORT
            ),
            SortingMethod(R.string.alpha_sort, ALPHA_SORT, REVERSE_ALPHA_SORT),
            SortingMethod(R.string.download_sort, DOWNLOADSIZE_SORT, REVERSE_DOWNLOADSIZE_SORT),
            SortingMethod(
                R.string.download_perc, DOWNLOADPRECENTAGE_SORT,
                REVERSE_DOWNLOADPRECENTAGE_SORT
            ),
        )

        val normalSortingMethods = arrayOf(
            SortingMethod(R.string.default_sort, DEFAULT_SORT),
            SortingMethod(R.string.recently_sort, LAST_ACCES_SORT, REVERSE_LAST_ACCES_SORT),
            SortingMethod(R.string.alpha_sort, ALPHA_SORT, REVERSE_ALPHA_SORT),
        )
    }

    /** The user-editable library lists (Settings > Library lists), in tab order.
     * Refreshed every time [loadAllData] runs so edits made in Settings are
     * picked up as soon as the library screen is (re)loaded. */
    var readList: List<LibraryList> = LibraryListManager.getLists()
        private set

    var activeQuery: String = ""
    val _pages: MutableLiveData<List<Page>> = MutableLiveData(null)
    val pages: LiveData<List<Page>> = _pages

    var currentTab: MutableLiveData<Int> =
        MutableLiveData<Int>(getKey(DOWNLOAD_SETTINGS, CURRENT_TAB, 0))

    fun switchPage(position: Int) {
        setKey(DOWNLOAD_SETTINGS, CURRENT_TAB, position)
        currentTab.postValue(position)
    }

    // ==== Categorías protegidas con huella (LibraryLockManager) ====

    /** Se incrementa cada vez que cambia el estado de censura (desbloqueo o re-bloqueo).
     * El estado NO forma parte del equals() de los items: sin esta versión, DiffUtil
     * creería las tarjetas idénticas y no se recensurarían al desbloquear. El fragment
     * observa este LiveData y fuerza el repintado de todas las páginas. */
    private val _lockStateVersion = MutableLiveData(0)
    val lockStateVersion: LiveData<Int> = _lockStateVersion

    fun bumpLockState() {
        _lockStateVersion.value = (_lockStateVersion.value ?: 0) + 1
    }

    /** id de la LibraryList de una pestaña; 0 = pestaña Descargas (no se puede bloquear). */
    fun listIdForTab(tab: Int): Int =
        if (tab <= 0) 0 else readList.getOrNull(tab - 1)?.id ?: 0

    /** id de la novela de un item de la biblioteca (ResultCached o DownloadDataLoaded). */
    fun novelIdOf(item: Any): Int? = when (item) {
        is ResultCached -> item.id
        is DownloadFragment.DownloadDataLoaded -> item.id
        else -> null
    }

    /** Primera categoría protegida aún bloqueada a la que pertenece la novela, si la hay:
     * mientras exista, la novela se muestra censurada (portada pixelada y nombre oculto). */
    fun hiddenLockedListFor(item: Any): Int? {
        // Camino rápido: se llama por cada tarjeta que se pinta y getNovelLists lee y
        // deserializa preferencias. Sin categorías bloqueadas no hay nada que consultar.
        if (!LibraryLockManager.hasHiddenCategories()) return null
        val novelId = novelIdOf(item) ?: return null
        return LibraryLockManager.firstLockedCategoryFor(
            LibraryListManager.getNovelLists(novelId)
        )
    }

    fun isItemHidden(item: Any): Boolean = hiddenLockedListFor(item) != null

    /** Nombre de la categoría que hay que desbloquear para ver [item], para el prompt. */
    fun lockedListName(item: Any): CharSequence? {
        val listId = hiddenLockedListFor(item) ?: return null
        return listName(listId)
    }

    fun listName(listId: Int): CharSequence? =
        readList.firstOrNull { it.id == listId }?.name
            ?: LibraryListManager.getLists().firstOrNull { it.id == listId }?.name

    /** Primera categoría protegida aún bloqueada entre las novelas de lista seleccionadas.
     * Cambiar las categorías de una novela censurada la sacaría de la categoría protegida
     * (y la mostraría) sin haber pasado por el desbloqueo, así que antes se exige la huella. */
    fun lockedListForSelection(): Int? {
        if (!LibraryLockManager.hasHiddenCategories()) return null
        val sel = _selectedNovels.value ?: return null
        return sel.asSequence()
            .filter { !it.isDownload }
            .mapNotNull {
                LibraryLockManager.firstLockedCategoryFor(LibraryListManager.getNovelLists(it.id))
            }
            .firstOrNull()
    }

    // ==== Modo selección de la biblioteca (Aniyomi) ====
    //
    // La pulsación larga sobre una novela entra en el modo selección y la marca; mientras haya
    // selecciones, un tap alterna la novela pulsada. El carrusel inferior del fragment muestra
    // la mini ficha sólo cuando hay exactamente una novela seleccionada; al haber más, la ficha
    // desaparece (eso lo pinta DownloadFragment a partir del LiveData de abajo).

    /** Identidad de una novela seleccionada: las descargas y las novelas de las listas pueden
     * compartir id, así que se distinguen por tipo para no mezclarse en la selección. */
    data class LibrarySelectionKey(val isDownload: Boolean, val id: Int)

    private val _selectedNovels = MutableLiveData<Set<LibrarySelectionKey>>(emptySet())
    val selectedNovels: LiveData<Set<LibrarySelectionKey>> = _selectedNovels

    /** Última novela marcada, para la selección por rango con pulsación larga (Aniyomi). */
    private var lastSelectionKey: LibrarySelectionKey? = null

    val hasSelection: Boolean get() = _selectedNovels.value?.isNotEmpty() == true

    fun selectionCount(): Int = _selectedNovels.value?.size ?: 0

    fun selectionKeyOf(item: Any): LibrarySelectionKey? = when (item) {
        is ResultCached -> LibrarySelectionKey(isDownload = false, id = item.id)
        is DownloadFragment.DownloadDataLoaded -> LibrarySelectionKey(isDownload = true, id = item.id)
        else -> null
    }

    fun isSelected(item: Any): Boolean {
        val key = selectionKeyOf(item) ?: return false
        return _selectedNovels.value?.contains(key) == true
    }

    /** Marca o desmarca una novela y la guarda como referencia para el siguiente rango. */
    fun toggleSelection(item: Any) {
        val key = selectionKeyOf(item) ?: return
        val current = _selectedNovels.value ?: emptySet()
        _selectedNovels.value =
            if (key in current) current - key
            else {
                lastSelectionKey = key
                current + key
            }
    }

    /** Aniyomi (onToggleRangeSelection): la pulsación larga marca la novela; si ya había una
     * referencia, marca todo el rango entre ambas dentro de la página actual. */
    fun toggleRangeSelection(item: Any) {
        val key = selectionKeyOf(item) ?: return
        val current = _selectedNovels.value ?: emptySet()
        if (key in current) {
            _selectedNovels.value = current - key
            return
        }
        val anchor = lastSelectionKey
        if (current.isEmpty() || anchor == null || anchor == key) {
            lastSelectionKey = key
            _selectedNovels.value = current + key
            return
        }
        val items = currentPageItems()
        val start = items.indexOfFirst { selectionKeyOf(it) == anchor }
        val end = items.indexOfFirst { selectionKeyOf(it) == key }
        if (start < 0 || end < 0) {
            lastSelectionKey = key
            _selectedNovels.value = current + key
            return
        }
        val range = items.subList(min(start, end), max(start, end) + 1)
            .mapNotNull(::selectionKeyOf)
            .toSet()
        lastSelectionKey = key
        _selectedNovels.value = current + range
    }

    fun clearSelection() {
        lastSelectionKey = null
        _selectedNovels.value = emptySet()
    }

    private fun currentPageItems(): List<Any> =
        _pages.value?.getOrNull(currentTab.value ?: 0)?.items ?: emptyList()

    /** Aniyomi (onClickSelectAll): marca todas las novelas de la página abierta. */
    fun selectAllCurrentPage() {
        val keys = currentPageItems().mapNotNull(::selectionKeyOf).toSet()
        _selectedNovels.value = (_selectedNovels.value ?: emptySet()) + keys
    }

    /** true si alguna novela seleccionada se puede descargar (los epub/pdf importados no:
     * se omiten al descargar, así que con importaciones puras el botón se esconde). */
    fun selectionHasDownloadable(): Boolean {
        val sel = _selectedNovels.value ?: return false
        if (sel.isEmpty()) return false
        val items = allPageItems()
        return sel.any { key ->
            when (val item = items.firstOrNull { selectionKeyOf(it) == key }) {
                is ResultCached -> item.apiName != IMPORT_SOURCE && item.apiName != IMPORT_SOURCE_PDF
                is DownloadFragment.DownloadDataLoaded -> !item.isImported
                else -> false
            }
        }
    }

    /** Todas las tarjetas de todas las páginas (descargas + listas). */
    private fun allPageItems(): List<Any> =
        _pages.value?.flatMap { it.items } ?: emptyList()

    /** Título original (sin traducir) y novela de origen de [item] para la migración con la
     * pulsación larga en el título de la ficha del carrusel; null si no se puede migrar
     * (importaciones epub/pdf). Sin título original guardado se busca por el nombre actual. */
    fun singleSelectionMigration(item: Any): Pair<String, MigrationSource>? {
        val source: MigrationSource
        val original: String?
        when (item) {
            is ResultCached -> {
                if (item.apiName == IMPORT_SOURCE || item.apiName == IMPORT_SOURCE_PDF) return null
                source = MigrationSource(item.id, item.name, item.apiName)
                original = item.originalName
            }

            is DownloadFragment.DownloadDataLoaded -> {
                if (item.isImported) return null
                source = MigrationSource(item.id, item.name, item.apiName)
                original = null
            }

            else -> return null
        }
        return Pair(
            original ?: NovelMigration.savedOriginalName(source.id) ?: source.name,
            source
        )
    }

    /** Aniyomi (EntryBottomActionMenu, marcar como visto / no visto): marca todas las
     * novelas seleccionadas como leídas o no leídas. Las marcas de lectura viven indexadas
     * por el nombre de la novela ("reader_epub_position_read/NOMBRE/ÍNDICE"), así que basta
     * escribir o borrar una clave por capítulo, todo en un único apply. La selección se
     * mantiene, como en la app oficial. */
    fun markSelectionAsRead(read: Boolean) {
        val sel = _selectedNovels.value ?: return
        if (sel.isEmpty()) return
        val items = allPageItems()
        val targets = sel.mapNotNull { key ->
            when (val item = items.firstOrNull { selectionKeyOf(it) == key }) {
                is ResultCached -> Pair(item.name, item.currentTotalChapters)
                is DownloadFragment.DownloadDataLoaded -> Pair(item.name, item.downloadedTotal.toInt())
                else -> null
            }
        }.filter { (name, total) -> total > 0 && name.isNotBlank() }
        if (targets.isEmpty()) return
        val prefs = context?.getSharedPrefs() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            prefs.edit {
                for ((name, total) in targets) {
                    if (read) {
                        val now = System.currentTimeMillis().toString()
                        for (i in 0 until total) {
                            putString(getFolderName(EPUB_CURRENT_POSITION_READ_AT, "$name/$i"), now)
                        }
                    } else {
                        for (i in 0 until total) {
                            remove(getFolderName(EPUB_CURRENT_POSITION_READ_AT, "$name/$i"))
                        }
                    }
                }
            }
            withContext(Dispatchers.Main) {
                showToast(if (read) R.string.library_selection_marked_read else R.string.library_selection_marked_unread)
                loadAllData(false)
            }
        }
    }

    /** Aniyomi (EntryBottomActionMenu, descargar): descarga todas las novelas seleccionadas.
     * Las de la pestaña de descargas se reanudan/actualizan con su descarga habitual; las de
     * las listas se cargan de la web (una detrás de otra: los proveedores tienen límite de
     * peticiones) y se encolan igual que al pulsar "Descargar" en su ficha. */
    fun downloadSelection() {
        val sel = _selectedNovels.value ?: return
        if (sel.isEmpty()) return
        val act = activity ?: return
        val items = allPageItems()
        val library = mutableListOf<ResultCached>()
        for (key in sel) {
            when (val item = items.firstOrNull { selectionKeyOf(it) == key }) {
                is DownloadFragment.DownloadDataLoaded ->
                    if (!item.isImported) refreshCard(item)

                is ResultCached ->
                    if (item.apiName != IMPORT_SOURCE && item.apiName != IMPORT_SOURCE_PDF) library.add(item)
            }
        }
        showToast(act, R.string.library_selection_download_queued)
        if (library.isNotEmpty()) {
            viewModelScope.launchSafe {
                for (card in library) {
                    val repo = getApiFromNameOrNull(card.apiName) ?: continue
                    // Descarga en bloque desde la selección de la biblioteca: nadie está esperando
                    // esta ficha, así que si Cloudflare pide una persona no se le enseña ninguna
                    // ventana ([CloudflareKiller.background])
                    val data = CloudflareKiller.background { repo.load(card.source, awaitChapterTranslation = false) }
                    if (data is Resource.Success) {
                        BookDownloader2.download(data.value, act)
                    } else {
                        showToast(act, R.string.error_loading_novel)
                    }
                }
            }
        }
        clearSelection()
    }

    /** La única novela seleccionada (con su datos reales) o null si hay cero o varias. */
    fun singleSelectedItem(): Any? {
        val sel = _selectedNovels.value ?: return null
        if (sel.size != 1) return null
        val key = sel.first()
        val pages = _pages.value ?: return null
        return pages.asSequence().flatMap { it.items.asSequence() }
            .firstOrNull { selectionKeyOf(it) == key }
    }

    /** true si todas las seleccionadas son novelas de las listas (la acción de categorías
     * no tiene sentido con tarjetas de la pestaña de descargas). */
    fun selectionIsAllLibraryNovels(): Boolean =
        _selectedNovels.value?.all { !it.isDownload } == true

    /** Listas que tienen en común todas las novelas seleccionadas, para premarcar el
     * diálogo de categorías en bloque (Mihon hace lo mismo). */
    fun selectionCommonCategories(): Set<Int> {
        val sel = _selectedNovels.value ?: return emptySet()
        val ids = sel.filter { !it.isDownload }.map { it.id }
        if (ids.isEmpty()) return emptySet()
        var common = LibraryListManager.getNovelLists(ids.first())
        for (id in ids.drop(1)) {
            common = common intersect LibraryListManager.getNovelLists(id)
        }
        return common
    }

    /** Asigna las listas marcadas a todas las novelas seleccionadas de la biblioteca. */
    fun setSelectionCategories(states: Set<Int>) {
        val sel = _selectedNovels.value ?: return
        for (key in sel.filter { !it.isDownload }) {
            LibraryListManager.setNovelLists(key.id, states)
        }
        clearSelection()
        loadAllData(false)
    }

    /** Elimina de la biblioteca las novelas de las listas seleccionadas y borra los datos
     * de las descargas seleccionadas (cada tipo con su borrado habitual). */
    fun deleteSelection() {
        val sel = _selectedNovels.value ?: return
        val pages = _pages.value ?: emptyList()
        val items = pages.asSequence().flatMap { it.items.asSequence() }.toSet()
        for (key in sel) {
            if (!key.isDownload) {
                LibraryListManager.removeNovel(key.id)
            } else {
                (items.firstOrNull { selectionKeyOf(it) == key } as? DownloadFragment.DownloadDataLoaded)
                    ?.let { card ->
                        BookDownloader2.deleteNovel(card.author, card.name, card.apiName)
                    }
            }
        }
        clearSelection()
        loadAllData(false)
    }

    fun refreshCard(card: DownloadFragment.DownloadDataLoaded) {
        DownloadFileWorkManager.download(card, context ?: return)
    }

    fun pause(card: DownloadFragment.DownloadDataLoaded) {
        BookDownloader2.addPendingAction(card.id, DownloadActionType.Pause)
    }

    fun resume(card: DownloadFragment.DownloadDataLoaded) {
        BookDownloader2.addPendingAction(card.id, DownloadActionType.Resume)
    }

    fun load(card: ResultCached) {
        loadResult(card.source, card.apiName)
    }

    fun stream(card: ResultCached) {
        BookDownloader2.stream(card)
    }

    fun search(query: String) {
        activeQuery = query.lowercase()
        resortAllData()
    }

    /**
     * Si la búsqueda es "Proveedor: X" (rellenada al mantener pulsado el proveedor en la ficha,
     * o escrita a mano), devuelve "x": la biblioteca filtra por el proveedor de cada novela en
     * vez de por el título. Null si es una búsqueda normal. Con el prefijo a secas ("Proveedor:")
     * devuelve "": coincide con todas, igual que una búsqueda vacía.
     */
    private fun providerFilterOrNull(): String? {
        if (activeQuery.isBlank()) return null
        val prefix = context?.getString(R.string.provider_filter_prefix)?.lowercase() ?: return null
        if (!activeQuery.startsWith(prefix)) return null
        return activeQuery.substring(prefix.length).trim()
    }

    private fun matchesQuery(name: String, apiName: String): Boolean {
        if (activeQuery.isBlank()) return true

        val provider = providerFilterOrNull()
        if (provider != null) {
            // Empieza por: mientras se escribe "Proveedor: Roya…" ya va apareciendo el proveedor,
            // y escrito entero "Proveedor: RoyalRoad" sólo deja las novelas de RoyalRoad.
            return apiName.lowercase().startsWith(provider)
        }

        return FuzzySearch.partialRatio(name.lowercase(), activeQuery) > 50
    }

    fun readEpub(card: DownloadFragment.DownloadDataLoaded) = ioSafe {
        try {
            cardsDataMutex.withLock {
                cardsData[card.id] = cardsData[card.id]?.copy(generating = true) ?: return@withLock
            }
            postCards()
            BookDownloader2.readEpub(
                card.id,
                card.downloadedCount.toInt(),
                card.author,
                card.name,
                card.apiName,
                card.synopsis
            )
        } finally {
            setKey(DOWNLOAD_EPUB_LAST_ACCESS, card.id.toString(), System.currentTimeMillis())
            cardsDataMutex.withLock {
                cardsData[card.id] = cardsData[card.id]?.copy(generating = false) ?: return@withLock
            }
            postCards()
        }
    }

    @WorkerThread
    suspend fun refreshInternal() {
        val allValues = cardsDataMutex.withLock {
            cardsData.values
        }

        val values = currentDownloadsMutex.withLock {
            allValues.filter { card ->
                val notImported = !card.isImported && card.apiName != IMPORT_SOURCE_PDF
                val canDownload =
                    card.downloadedTotal <= 0 || (card.downloadedCount * 100 / card.downloadedTotal) > 90
                val notDownloading = !currentDownloads.contains(
                    card.id
                )
                notImported && canDownload && notDownloading
            }
        }

        downloadInfoMutex.withLock {
            for (card in values) {
                downloadProgress[card.id]?.apply {
                    state = DownloadState.IsPending
                    lastUpdatedMs = System.currentTimeMillis()
                    downloadProgressChanged.invoke(card.id to this)
                }
            }
        }

        for (card in values) {
            if (card.downloadedTotal <= 0 || (card.downloadedCount * 100 / card.downloadedTotal) > 90) {
                BookDownloader2.downloadWorkThread(card)
            }
        }
    }

    fun refresh() {
        DownloadFileWorkManager.refreshAll(this@DownloadViewModel, context ?: return)
    }

    fun refreshReadingProgress(){
        val tab = currentTab.value ?: 1
        // tab 0 is the "Downloads" page, which has no associated library list.
        val listId = if (tab <= 0) 0 else readList.getOrNull(tab - 1)?.id ?: 0
        DownloadFileWorkManager.refreshAllReadingProgress(this@DownloadViewModel, context ?: return, tab, listId)
    }

    /**
     * Refresca en segundo plano y sin spinner el total de capítulos de todas las novelas de la
     * biblioteca. Antes el total sólo se actualizaba con el refresco manual (deslizar en una
     * pestaña): si la web añadía capítulos, las portadas seguían mostrando el número viejo.
     *
     * Si la web no carga, cada tarjeta conserva su último total detectado (la escritura sólo
     * ocurre con una carga correcta). Al terminar, si algo cambió se recarga la biblioteca y
     * DiffUtil repinta sólo las tarjetas afectadas.
     *
     * Lleva un tope de tiempo en memoria para no machacar los proveedores en cada visita.
     */
    fun refreshChapterTotalsSilently() {
        val now = System.currentTimeMillis()
        synchronized(companionLock) {
            if (now - lastSilentTotalsRefreshMs < SILENT_TOTALS_REFRESH_INTERVAL_MS) return
            lastSilentTotalsRefreshMs = now
        }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val changed = BookDownloader2.getNewTotalChaptersForAllLibrary()
                if (changed > 0) {
                    loadAllData(false)
                }
            } catch (t: Throwable) {
                logError(t)
            }
        }
    }

    /** Reloads [readList] from disk. Call after the user edits the library
     * lists in Settings so the tabs reflect the change. */
    fun reloadLibraryLists() {
        readList = LibraryListManager.getLists()
    }

    fun showMetadata(card: DownloadFragment.DownloadDataLoaded) {
        MainActivity.loadPreviewPage(card)
    }

    fun importEpub() {
        MainActivity.importEpub()
    }

    fun showMetadata(card: ResultCached) {
        MainActivity.loadPreviewPage(card)
    }

    fun load(card: DownloadFragment.DownloadDataLoaded) {
        loadResult(card.source, card.apiName)
    }

    fun deleteAlert(card: ResultCached) {
        val dialogClickListener =
            DialogInterface.OnClickListener { _, which ->
                when (which) {
                    DialogInterface.BUTTON_POSITIVE -> {
                        delete(card)
                    }

                    DialogInterface.BUTTON_NEGATIVE -> {
                    }
                }
            }
        val act = activity ?: return
        val builder: AlertDialog.Builder = AlertDialog.Builder(act)
        builder.setMessage(act.getString(R.string.permanently_delete_format).format(card.name))
            .setTitle(R.string.delete)
            .setPositiveButton(R.string.delete, dialogClickListener)
            .setNegativeButton(R.string.cancel, dialogClickListener)
            .show()
    }

    fun delete(card: ResultCached) {
        LibraryListManager.removeNovel(card.id)
        loadAllData(false)
    }

    fun deleteAlert(card: DownloadFragment.DownloadDataLoaded) {
        val dialogClickListener =
            DialogInterface.OnClickListener { _, which ->
                when (which) {
                    DialogInterface.BUTTON_POSITIVE -> {
                        delete(card)
                    }

                    DialogInterface.BUTTON_NEGATIVE -> {
                    }
                }
            }
        val act = activity ?: return
        val builder: AlertDialog.Builder = AlertDialog.Builder(act)
        builder.setMessage(act.getString(R.string.permanently_delete_format).format(card.name))
            .setTitle(R.string.delete)
            .setPositiveButton(R.string.delete, dialogClickListener)
            .setNegativeButton(R.string.cancel, dialogClickListener)
            .show()
    }

    fun delete(card: DownloadFragment.DownloadDataLoaded) {
        BookDownloader2.deleteNovel(card.author, card.name, card.apiName)
    }

    private fun matchesQuery(x: String): Boolean {
        return activeQuery.isBlank() || FuzzySearch.partialRatio(x.lowercase(), activeQuery) > 50
    }

    private fun sortArray(
        currentArray: ArrayList<DownloadFragment.DownloadDataLoaded>,
    ): List<DownloadFragment.DownloadDataLoaded> {
        val newSortingMethod = getKey(DOWNLOAD_SETTINGS, DOWNLOAD_SORTING_METHOD) ?: DEFAULT_SORT
        setKey(DOWNLOAD_SETTINGS, DOWNLOAD_SORTING_METHOD, newSortingMethod)

        return when (newSortingMethod) {
            ALPHA_SORT -> {
                currentArray.sortBy { t -> t.name }
                currentArray
            }

            REVERSE_ALPHA_SORT -> {
                currentArray.sortByDescending { t -> t.name }
                currentArray
            }

            DOWNLOADSIZE_SORT -> {
                currentArray.sortByDescending { t -> t.downloadedCount }
                currentArray
            }

            REVERSE_DOWNLOADSIZE_SORT -> {
                currentArray.sortBy { t -> t.downloadedCount }
                currentArray
            }

            DOWNLOADPRECENTAGE_SORT -> {
                currentArray.sortByDescending { t -> t.downloadedCount.toFloat() / t.downloadedTotal }
                currentArray
            }

            REVERSE_DOWNLOADPRECENTAGE_SORT -> {
                currentArray.sortBy { t -> t.downloadedCount.toFloat() / t.downloadedTotal }
                currentArray
            }

            REVERSE_LAST_ACCES_SORT -> {
                currentArray.sortBy { t ->
                    (getKey<Long>(
                        DOWNLOAD_EPUB_LAST_ACCESS,
                        t.id.toString(),
                        0
                    )!!)
                }
                currentArray
            }

            LAST_UPDATED_SORT -> {
                if (currentArray.any { it.lastDownloaded == null }) {
                    currentArray.sortByDescending { t ->
                        (getKey<Long>(
                            DOWNLOAD_EPUB_LAST_ACCESS,
                            t.id.toString(),
                            0
                        )!!)
                    }
                }
                currentArray.sortByDescending { it.lastDownloaded ?: 0L }
                currentArray
            }

            REVERSE_LAST_UPDATED_SORT -> {
                if (currentArray.any { it.lastDownloaded == null }) {
                    currentArray.sortByDescending { t ->
                        (getKey<Long>(
                            DOWNLOAD_EPUB_LAST_ACCESS,
                            t.id.toString(),
                            0
                        )!!)
                    }
                }
                currentArray.sortBy { it.lastDownloaded ?: 0L }
                currentArray
            }
            //DEFAULT_SORT, LAST_ACCES_SORT
            else -> {
                currentArray.sortByDescending { t ->
                    (getKey<Long>(
                        DOWNLOAD_EPUB_LAST_ACCESS,
                        t.id.toString(),
                        0
                    )!!)
                }
                currentArray
            }
        }.filter { matchesQuery(it.name, it.apiName) }
    }

    private fun sortNormalArray(
        currentArray: ArrayList<ResultCached>,
    ): List<ResultCached> {
        val newSortingMethod =
            getKey(DOWNLOAD_SETTINGS, DOWNLOAD_NORMAL_SORTING_METHOD) ?: DEFAULT_SORT
        setKey(DOWNLOAD_SETTINGS, DOWNLOAD_NORMAL_SORTING_METHOD, newSortingMethod)

        return when (newSortingMethod) {
            ALPHA_SORT -> {
                currentArray.sortBy { t -> t.name }
                currentArray
            }

            REVERSE_ALPHA_SORT -> {
                currentArray.sortByDescending { t -> t.name }
                currentArray
            }

            REVERSE_LAST_ACCES_SORT -> {
                currentArray.sortBy { t ->
                    (getKey<Long>(
                        DOWNLOAD_EPUB_LAST_ACCESS,
                        t.id.toString(),
                        0
                    )!!)
                }
                currentArray
            }
            // DEFAULT_SORT, LAST_ACCES_SORT
            else -> {
                currentArray.sortByDescending { t ->
                    (getKey<Long>(
                        DOWNLOAD_EPUB_LAST_ACCESS,
                        t.id.toString(),
                        0
                    )!!)
                }
                currentArray
            }
        }.filter { matchesQuery(it.name, it.apiName) }
    }

    // very shitty copy as we need to deep copy to actually update it
    fun resortAllData() {
        val data = _pages.value ?: return
        if (data.isEmpty()) {
            return
        }
        val list = arrayListOf<Page>()
        list.add(
            data[0].copy(
                unsortedItems = data[0].unsortedItems,
                items = sortArray(ArrayList(data[0].unsortedItems.map { (it as DownloadFragment.DownloadDataLoaded).copy() }))
            )
        )
        for (i in 1..data.lastIndex) {
            list.add(
                data[i].copy(
                    unsortedItems = data[i].unsortedItems,
                    items = sortNormalArray(ArrayList(data[i].unsortedItems.map { (it as ResultCached).copy() }))
                )
            )
        }
        _pages.postValue(list)
    }

    fun loadAllData(refreshAll: Boolean): Job {
        // Refresh synchronously so the tab titles (built right after this call
        // returns) already reflect any edits made in Settings.
        readList = LibraryListManager.getLists()
        return viewModelScope.launch {
            if (refreshAll) fetchAllData(false)
            // listId -> (novelId -> novela). El mapa por novelId garantiza que una novela nunca
            // aparezca dos veces en la misma página: dos items con el mismo id estable en una
            // lista es justo lo que provoca el crash
            // "Two different ViewHolders have the same stable ID".
            val mapping: HashMap<Int, LinkedHashMap<Int, ResultCached>> = hashMapOf()
            for (read in readList) {
                mapping[read.id] = linkedMapOf()
            }

            withContext(Dispatchers.IO) {
                // Antes de leer, sanea los datos una vez por proceso (ids desfasados,
                // duplicados entre categorías, entradas huérfanas): así la biblioteca nunca
                // pinta un estado roto heredado de versiones anteriores.
                LibraryRepair.repairOnce()

                val statePrefix = "$RESULT_BOOKMARK_STATE/"
                val keys = getKeys(RESULT_BOOKMARK_STATE)
                for (key in keys ?: emptyList()) {
                    // La barra explícita: getKeys filtra por prefijo y "result_bookmarked" es
                    // prefijo de "result_bookmarked_state".
                    if (!key.startsWith(statePrefix)) continue
                    val novelId = key.removePrefix(statePrefix).toIntOrNull() ?: continue
                    val cached = getKey<ResultCached>(RESULT_BOOKMARK, novelId.toString()) ?: continue
                    // Una novela puede estar en varias listas: aparece en cada una de ellas
                    for (listId in LibraryListManager.getNovelLists(novelId)) {
                        val bucket = mapping.getOrPut(listId) { linkedMapOf() }
                        if (!bucket.containsKey(novelId)) {
                            bucket[novelId] = cached
                        }
                    }
                }
            }

            val pages = mutableListOf(
                getDownloadedCards(),
            )
            for (read in readList) {
                val items = ArrayList(mapping[read.id]?.values ?: emptyList())
                pages.add(
                    Page(
                        read.name,
                        unsortedItems = items,
                        items = sortNormalArray(items)
                    ),
                )
            }
            _pages.postValue(pages)
        }
    }

    private suspend fun getDownloadedCards(): Page = cardsDataMutex.withLock {
        Page(
            "downloaded", unsortedItems = ArrayList(cardsData.values),
            items =
                sortArray(ArrayList(cardsData.values))
        )
    }


    private suspend fun postCards() {
        _pages.value?.let { data ->
            val list = CopyOnWriteArrayList(data)
            if (list.isEmpty()) {
                list.add(getDownloadedCards())
            } else {
                list[0] = getDownloadedCards()
            }
            _pages.postValue(list)
        }
    }

    init {
        BookDownloader2.downloadDataChanged += ::progressDataChanged
        BookDownloader2.downloadProgressChanged += ::progressChanged
        BookDownloader2.downloadDataRefreshed += ::downloadDataRefreshed
        BookDownloader2.downloadRemoved += ::downloadRemoved
    }

    override fun onCleared() {
        super.onCleared()
        BookDownloader2.downloadProgressChanged -= ::progressChanged
        BookDownloader2.downloadDataChanged -= ::progressDataChanged
        BookDownloader2.downloadDataRefreshed -= ::downloadDataRefreshed
        BookDownloader2.downloadRemoved -= ::downloadRemoved
    }

    val activeRefreshTabs = mutableSetOf<Int>()
    val isRefreshing = MutableLiveData(false)
    private val _refresh = MutableSharedFlow<Int>(
        extraBufferCapacity = 32
    )
    val refresh = _refresh.asSharedFlow()
    fun setIsLoading(isActive: Boolean, currentTab: Int){
        isRefreshing.postValue(isActive)
        synchronized(activeRefreshTabs){
            if(isActive && !activeRefreshTabs.contains(currentTab))
                activeRefreshTabs.add(currentTab)
            else{
                _refresh.tryEmit(currentTab)
                activeRefreshTabs.remove(currentTab)
            }
        }
    }

    private val cardsDataMutex = Mutex()
    private val cardsData: HashMap<Int, DownloadFragment.DownloadDataLoaded> = hashMapOf()

    private fun progressChanged(data: Pair<Int, DownloadProgressState>) =
        viewModelScope.launchSafe {
            cardsDataMutex.withLock {
                val (id, state) = data
                val newState = state.eta(context ?: return@launchSafe)
                cardsData[id] = cardsData[id]?.copy(
                    downloadedCount = state.progress,
                    downloadedTotal = state.total,
                    state = state.state,
                    ETA = newState,
                ) ?: return@launchSafe
            }
            postCards()
        }

    private fun downloadRemoved(id: Int) = viewModelScope.launchSafe {
        cardsDataMutex.withLock {
            cardsData -= id
        }
        postCards()
    }

    private fun progressDataChanged(data: Pair<Int, DownloadFragment.DownloadData>) =
        viewModelScope.launchSafe {
            cardsDataMutex.withLock {
                val (id, value) = data
                cardsData[id] = cardsData[id]?.copy(
                    source = value.source,
                    name = value.name,
                    author = value.author,
                    posterUrl = value.posterUrl,
                    rating = value.rating,
                    peopleVoted = value.peopleVoted,
                    views = value.views,
                    synopsis = value.synopsis,
                    tags = value.tags,
                    apiName = value.apiName,
                    lastUpdated = value.lastUpdated,
                    lastDownloaded = value.lastDownloaded
                ) ?: run {
                    DownloadFragment.DownloadDataLoaded(
                        source = value.source,
                        name = value.name,
                        author = value.author,
                        posterUrl = value.posterUrl,
                        rating = value.rating,
                        peopleVoted = value.peopleVoted,
                        views = value.views,
                        synopsis = value.synopsis,
                        tags = value.tags,
                        apiName = value.apiName,
                        downloadedCount = 0,
                        downloadedTotal = 0,
                        ETA = "",
                        state = DownloadState.Nothing,
                        id = id,
                        generating = false,
                        lastUpdated = value.lastUpdated,
                        lastDownloaded = value.lastDownloaded,
                    )
                }
            }
            postCards()
        }

    suspend fun fetchAllData(postCard: Boolean) {
        downloadInfoMutex.withLock {
            cardsDataMutex.withLock {
                BookDownloader2.downloadData.map { (key, value) ->
                    val info = downloadProgress[key] ?: return@map
                    cardsData[key] = DownloadFragment.DownloadDataLoaded(
                        source = value.source,
                        name = value.name,
                        author = value.author,
                        posterUrl = value.posterUrl,
                        rating = value.rating,
                        peopleVoted = value.peopleVoted,
                        views = value.views,
                        synopsis = value.synopsis,
                        tags = value.tags,
                        apiName = value.apiName,
                        downloadedCount = info.progress,
                        downloadedTotal = info.total,
                        ETA = context?.let { ctx -> info.eta(ctx) } ?: "",
                        state = info.state,
                        id = key,
                        generating = false,
                        lastUpdated = value.lastUpdated,
                        lastDownloaded = value.lastDownloaded,
                    )
                }
            }
            if (postCard) postCards()
        }
    }

    @Suppress("UNUSED_PARAMETER")
    private fun downloadDataRefreshed(_id: Int) = viewModelScope.launchSafe {
        fetchAllData(true)
    }
}
