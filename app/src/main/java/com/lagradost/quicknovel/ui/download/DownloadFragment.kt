package com.lagradost.quicknovel.ui.download

import android.annotation.SuppressLint
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ImageSpan
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.ImageView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.SearchView
import androidx.core.view.doOnLayout
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.fasterxml.jackson.annotation.JsonProperty
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator
import com.lagradost.quicknovel.BaseApplication.Companion.getKey
import com.lagradost.quicknovel.BaseApplication.Companion.setKey
import com.lagradost.quicknovel.BookDownloader2Helper
import com.lagradost.quicknovel.BookDownloader2Helper.IMPORT_SOURCE
import com.lagradost.quicknovel.BookDownloader2Helper.IMPORT_SOURCE_PDF
import com.lagradost.quicknovel.CommonActivity.activity
import com.lagradost.quicknovel.DOWNLOAD_NORMAL_SORTING_METHOD
import com.lagradost.quicknovel.DOWNLOAD_SETTINGS
import com.lagradost.quicknovel.DOWNLOAD_SORTING_METHOD
import com.lagradost.quicknovel.DownloadState
import com.lagradost.quicknovel.MainActivity
import com.lagradost.quicknovel.MainActivity.Companion.loadResult
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.databinding.FragmentDownloadsBinding
import com.lagradost.quicknovel.databinding.LibrarySelectionBarBinding
import com.lagradost.quicknovel.databinding.SortBottomSheetBinding
import com.lagradost.quicknovel.mvvm.observe
import com.lagradost.quicknovel.TTSGlobalState
import com.lagradost.quicknovel.ui.BaseFragment
import com.lagradost.quicknovel.ui.LibraryCategoriesDialog
import com.lagradost.quicknovel.ui.LibraryLockManager
import com.lagradost.quicknovel.ui.SortingMethodAdapter
import com.lagradost.quicknovel.ui.UiImage
import com.lagradost.quicknovel.ui.img
import com.lagradost.quicknovel.ui.result.NovelMigration
import com.lagradost.quicknovel.util.PosterUrlRepair
import com.lagradost.quicknovel.util.ResultCached
import com.lagradost.quicknovel.util.SettingsHelper.getRating
import com.lagradost.quicknovel.util.UIHelper.colorFromAttribute
import com.lagradost.quicknovel.ui.TTSMiniPlayerBinder
import com.lagradost.quicknovel.util.UIHelper.fixPaddingStatusbar
import com.lagradost.quicknovel.util.UIHelper.html
import com.lagradost.quicknovel.util.UIHelper.setImage
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class DownloadFragment : BaseFragment<FragmentDownloadsBinding>(
    BindingCreator.Inflate(FragmentDownloadsBinding::inflate)
) {
    companion object {
        /** Texto "Proveedor: X" prellenado en el buscador de la biblioteca al llegar desde la
         * pulsación larga sobre el proveedor de la ficha (filtra las novelas de ese proveedor). */
        const val ARG_PROVIDER_QUERY = "providerQuery"
    }

    private val viewModel: DownloadViewModel by viewModels()

    data class DownloadData(
        @JsonProperty("source")
        val source: String,
        @JsonProperty("name")
        val name: String,
        @JsonProperty("author")
        val author: String?,
        @JsonProperty("posterUrl")
        val posterUrl: String?,
        //RATING IS FROM 0-100
        @JsonProperty("rating")
        val rating: Int?,
        @JsonProperty("peopleVoted")
        val peopleVoted: Int?,
        @JsonProperty("views")
        val views: Int?,
        @JsonProperty("synopsis")
        val synopsis: String?,
        @JsonProperty("tags")
        val tags: List<String>?,
        @JsonProperty("apiName")
        val apiName: String,
        /** Unix time ms */
        @JsonProperty("lastUpdated")
        val lastUpdated: Long?,
        /** Unix time ms */
        @JsonProperty("lastDownloaded")
        val lastDownloaded: Long?,
    )

    data class DownloadDataLoaded(
        val source: String,
        val name: String,
        val author: String?,
        val posterUrl: String?,
        //RATING IS FROM 0-100
        val rating: Int?,
        val peopleVoted: Int?,
        val views: Int?,
        val synopsis: String?,
        val tags: List<String>?,
        val apiName: String,
        val downloadedCount: Long,
        val downloadedTotal: Long,
        val ETA: String,
        val state: DownloadState,
        val id: Int,
        val generating: Boolean,
        val lastUpdated: Long?,
        val lastDownloaded: Long?,
    ) {
        val image by lazy {
            if (isImported) {
                val bitmap = BookDownloader2Helper.getCachedBitmap(activity, apiName, author, name)
                if (bitmap != null) {
                    return@lazy UiImage.Bitmap(bitmap)
                }
            }
            // La biblioteca pinta la URL GUARDADA en el registro de descarga: las
            // guardadas durante la migración de la CDN de FuckNovelpia apuntaban
            // al cover.webp muerto (PosterUrlRepair las reescribe al thumb vivo).
            img(PosterUrlRepair.repair(posterUrl))
        }

        override fun hashCode(): Int {
            return id
        }

        val isImported: Boolean get() = (apiName == IMPORT_SOURCE || apiName == IMPORT_SOURCE_PDF)
    }


    @SuppressLint("NotifyDataSetChanged")
    override fun fixLayout(view: View) {
        (binding?.viewpager?.adapter as? ViewpagerAdapter)?.notifyDataSetChanged()
    }

    // https://stackoverflow.com/a/67441735/13746422
    fun ViewPager2.reduceDragSensitivity(f: Int = 4) {
        val recyclerViewField = ViewPager2::class.java.getDeclaredField("mRecyclerView")
        recyclerViewField.isAccessible = true
        val recyclerView = recyclerViewField.get(this) as RecyclerView

        val touchSlopField = RecyclerView::class.java.getDeclaredField("mTouchSlop")
        touchSlopField.isAccessible = true
        val touchSlop = touchSlopField.get(recyclerView) as Int
        touchSlopField.set(recyclerView, touchSlop * f)       // "8" was obtained experimentally
    }

    val isOnDownloads get() = viewModel.currentTab.value == 0

    lateinit var searchExitIcon: ImageView
    lateinit var searchMagIcon: ImageView
    private var tabLayoutMediator: TabLayoutMediator? = null

    /** "Atrás" sale del modo selección antes que de la pantalla (Aniyomi: action mode). */
    private var selectionBackCallback: OnBackPressedCallback? = null

    /** Sinopsis de la única novela seleccionada, para el diálogo al tocar la descripción. */
    private var selectionSynopsis: String? = null

    /** La única novela seleccionada, para abrirla al tocar la ficha del carrusel. */
    private var selectionSingleItem: Any? = null

    /** Firma (listas + candados) de las pestañas reconstruidas por última vez: así se
     * repintan los candados de las pestañas al volver de Ajustes aunque las listas
     * (id + nombre) no hayan cambiado. */
    private var lastTabSignature: Pair<List<Pair<Int, String>>, Set<Int>>? = null

    // ==== Categorías protegidas con huella ====

    private fun tabSignature(): Pair<List<Pair<Int, String>>, Set<Int>> =
        viewModel.readList.map { it.id to it.name } to LibraryLockManager.getLockedIds()

    /** Construye las pestañas del TabLayout (Descargas + listas). Las categorías protegidas
     * se ven igual que las demás: nada delata que lo están. */
    private fun buildTabs(binding: FragmentDownloadsBinding) {
        binding.bookmarkTabs.apply {
            val tabs = mutableListOf<CharSequence>(getString(R.string.tab_downloads))
            for (read in viewModel.readList) {
                tabs.add(read.name)
            }
            tabLayoutMediator?.detach()
            removeAllTabs()
            tabLayoutMediator = TabLayoutMediator(this, binding.viewpager) { tab, position ->
                tab.text = tabs.getOrNull(position) ?: ""
            }.also { it.attach() }
        }
    }

    /** id de la categoría de la pestaña actual; 0 = Descargas (nunca se bloquea). */
    private fun currentTabListId(): Int =
        viewModel.listIdForTab(viewModel.currentTab.value ?: 0)

    /** Pide la huella para desbloquear la categoría de la pestaña actual en esta sesión. */
    private fun requestUnlockForCurrentTab() {
        val listId = currentTabListId()
        if (listId == 0) return
        LibraryLockManager.requestUnlock(
            activity,
            listId,
            viewModel.readList.firstOrNull { it.id == listId }?.name,
        ) {
            viewModel.bumpLockState()
        }
    }

    /** Categoría de la última página seleccionada; null hasta que se selecciona la primera. */
    private var lastSelectedListId: Int? = null

    /** Pinta el chip de desbloqueo de la pestaña [listId] (por defecto la actual). Sólo se
     * muestra en una categoría protegida que siga bloqueada. El desbloqueo es manual: la
     * huella sólo se pide al tocar el chip o una tarjeta censurada, nunca al entrar. */
    private fun updateUnlockUi(listId: Int = currentTabListId()) {
        val binding = binding ?: return
        val protected = listId != 0 && LibraryLockManager.isLocked(listId)
        val stillLocked = protected && !LibraryLockManager.isUnlocked(listId)
        binding.libraryUnlockChip.isVisible = stillLocked
        // Con todo censurado ordenar no sirve de nada: se oculta mientras dura el bloqueo.
        tabLocked = stillLocked
        updateFabVisibility()
    }

    /** La pestaña actual es una categoría protegida que sigue bloqueada. */
    private var tabLocked = false

    /** Hay novelas seleccionadas (el botón ya se ocultaba en ese caso). */
    private var selectionActive = false

    /** "Ordenar" sólo se ve fuera del modo selección y con la categoría desbloqueada. */
    private fun updateFabVisibility() {
        binding?.downloadFab?.isGone = tabLocked || selectionActive
    }

    /** Pide la huella para la única novela seleccionada censurada (tap en la ficha del
     * carrusel o búsqueda de migración): no se revela nada hasta desbloquear. */
    private fun unlockSelectedItem(item: Any) {
        LibraryLockManager.requestUnlock(
            activity,
            viewModel.hiddenLockedListFor(item),
            viewModel.lockedListName(item),
        ) {
            viewModel.bumpLockState()
        }
    }

    override fun onResume() {
        super.onResume()
        // Picks up any list added/renamed/removed/reordered in Settings while
        // this fragment was in the background.
        val previousIds = viewModel.readList.map { it.id to it.name }
        viewModel.reloadLibraryLists()
        // Los candados pudieron cambiar fuera (restaurar copia de seguridad) y, si el bloqueo
        // automático tiene plazo, puede que ya haya vencido mientras se estaba fuera.
        LibraryLockManager.reloadFromStorage()
        if (LibraryLockManager.onLibraryEntered()) viewModel.bumpLockState()
        val binding = binding ?: return
        // También cuando cambiaron los candados de las categorías (editados en Ajustes)
        val signature = tabSignature()
        if (previousIds != viewModel.readList.map { it.id to it.name } ||
            lastTabSignature != signature
        ) {
            // Si sólo cambiaron los candados (las novelas son las mismas), DiffUtil no vería
            // diferencia en los items: hay que forzar el repintado para censurar o mostrar.
            if (lastTabSignature != null && lastTabSignature?.second != signature.second) {
                viewModel.bumpLockState()
            }
            buildTabs(binding)
            lastTabSignature = signature
        }
        // Recargar siempre, no solo cuando cambian las listas: la pertenencia de una novela a
        // sus categorías pudo cambiar mientras el fragmento seguía en memoria (diálogos de
        // categorías, migraciones de id, etc.) y antes la pantalla se quedaba obsoleta.
        viewModel.loadAllData(false)
        // Comprobar en la web (en silencio y con tope de tiempo) si alguna novela tiene más
        // capítulos: así el total de las portadas se actualiza solo, sin depender del swipe.
        // Si la web no está accesible, cada tarjeta conserva el último total detectado.
        viewModel.refreshChapterTotalsSilently()
        // Si la categoría de la pestaña actual sigue bloqueada (se bloqueó al salir o venció
        // el plazo del bloqueo automático) se muestra el chip; el usuario la desbloquea a mano.
        updateUnlockUi()
    }

    override fun onPause() {
        super.onPause()
        // Igual que un móvil al apagarse: al salir de la biblioteca (abrir una novela, ir a
        // Ajustes, pasar a otra pestaña o cerrar la pantalla) lo desbloqueado se vuelve a
        // bloquear, al instante o pasado el plazo elegido en Ajustes. Girar la pantalla no
        // cuenta como salir. El bump repinta las tarjetas censuradas al volver (el LiveData
        // entrega el último valor al reactivarse los observadores).
        if (LibraryLockManager.onLibraryLeft(activity?.isChangingConfigurations == true)) {
            viewModel.bumpLockState()
        }
    }

    override fun onBindingCreated(binding: FragmentDownloadsBinding) {
        viewModel.loadAllData(true)
        // Reproductor TTS entre el contenido y las categorías (en esta pantalla la tarjeta de la
        // actividad principal está oculta)
        TTSMiniPlayerBinder.bind(viewLifecycleOwner, TTSGlobalState.info, binding.ttsMiniPlayer)
        // activity?.fixPaddingStatusbar(binding.downloadToolbar)
        activity?.fixPaddingStatusbar(binding.downloadRoot)
        // Carrusel inferior del modo selección (Aniyomi)
        setupLibrarySelection(binding.librarySelectBar)
        //viewModel = ViewModelProviders.of(activity!!).get(DownloadViewModel::class.java)


        searchExitIcon =
            binding.downloadSearch.findViewById(androidx.appcompat.R.id.search_close_btn)
        searchMagIcon = binding.downloadSearch.findViewById(androidx.appcompat.R.id.search_mag_icon)
        searchMagIcon.scaleX = 0.65f
        searchMagIcon.scaleY = 0.65f

        // El "+" del buscador (como en la app original): añade un libro a la biblioteca
        // (epub o pdf), la misma acción que la tarjeta de importación de la lista.
        binding.downloadAddButton.setOnClickListener {
            viewModel.importEpub()
        }

        binding.downloadSearch.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String): Boolean {
                viewModel.search(query)
                return true
            }

            override fun onQueryTextChange(newText: String): Boolean {
                viewModel.search(newText)
                return true
            }
        })

        // Llegada desde la pulsación larga sobre el proveedor en la ficha: el buscador queda
        // relleno con "Proveedor: X" y la biblioteca muestra sólo las novelas de ese proveedor.
        // Borrar el texto del buscador dispara onQueryTextChange y restaura el estado normal.
        arguments?.getString(ARG_PROVIDER_QUERY)?.takeIf { it.isNotBlank() }?.let { query ->
            // aplica el filtro explícitamente: si la restauración del estado de la vista ya
            // dejara el mismo texto en el SearchView, setQuery no dispararía el listener
            viewModel.search(query)
            binding.downloadSearch.setQuery(query, false)
            // consumido: la recreación (rotación, muerte del proceso) no debe reactivar el
            // filtro si el usuario ya lo borró del buscador
            arguments?.remove(ARG_PROVIDER_QUERY)
        }


        val adapter = ViewpagerAdapter(viewModel, this) { isScrollingDown ->
            if (isScrollingDown)
                binding.downloadFab.shrink()
            else
                binding.downloadFab.extend()
        }

        // Al cambiar el estado de censura (desbloqueo por huella o re-bloqueo al salir de
        // la biblioteca) los items no cambian de contenido: hay que forzar el repintado.
        observe(viewModel.lockStateVersion) {
            (binding.viewpager.adapter as? ViewpagerAdapter)?.notifyCensorshipChanged()
            updateUnlockUi()
        }

        // Chip de desbloqueo: mismo gesto que tocar una tarjeta censurada
        binding.libraryUnlockChip.setOnClickListener {
            requestUnlockForCurrentTab()
        }

        observe(viewModel.pages) { pages ->
            adapter.submitList(pages)
            viewModel.currentTab.value?.let {
                if (it != binding.viewpager.currentItem) {
                    binding.viewpager.setCurrentItem(it, false)
                }
            }
        }

        binding.viewpager.adapter = adapter
        //binding.viewpager.reduceDragSensitivity()

        buildTabs(binding)
        lastTabSignature = tabSignature()

        binding.bookmarkTabs.apply {
            addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: TabLayout.Tab?) {
                    //binding.swipeContainer.isEnabled = binding.bookmarkTabs.selectedTabPosition == 0
                    viewModel.switchPage(binding.bookmarkTabs.selectedTabPosition)
                }

                override fun onTabUnselected(tab: TabLayout.Tab?) {
                }

                override fun onTabReselected(tab: TabLayout.Tab?) {
                }

            })
        }

        binding.downloadFab.setOnClickListener { view ->
            val binding = SortBottomSheetBinding.inflate(layoutInflater, null, false)
            val bottomSheetDialog = BottomSheetDialog(view.context)
            bottomSheetDialog.setContentView(binding.root)

            val (sorting, key) = if (isOnDownloads) {
                DownloadViewModel.sortingMethods to DOWNLOAD_SORTING_METHOD
            } else {
                DownloadViewModel.normalSortingMethods to DOWNLOAD_NORMAL_SORTING_METHOD
            }
            val current = (getKey<Int>(DOWNLOAD_SETTINGS, key) ?: DEFAULT_SORT)

            val adapter = SortingMethodAdapter(current) { item, position, newId ->
                setKey(DOWNLOAD_SETTINGS, key, newId)
                viewModel.resortAllData()
                bottomSheetDialog.dismiss()
            }.apply {
                submitList(sorting.toList())
            }
            binding.sortClick.adapter = adapter
            bottomSheetDialog.show()
        }
        /*
        download_filter.setOnClickListener {
            val builder: AlertDialog.Builder = AlertDialog.Builder(this.context!!)
            lateinit var dialog: AlertDialog
            builder.setSingleChoiceItems(sotringMethods.map { t -> t.name }.toTypedArray(),
                sotringMethods.indexOfFirst { t -> t.id ==  viewModel.currentSortingMethod.value }
            ) { _, which ->
                val id = sotringMethods[which].id
                viewModel.currentSortingMethod.postValue(id)
                DataStore.setKey(DOWNLOAD_SETTINGS, DOWNLOAD_SORTING_METHOD, id)

                dialog.dismiss()
            }
            builder.setTitle("Sorting order")
            builder.setNegativeButton("Cancel") { _, _ -> }

            dialog = builder.create()
            dialog.show()
        }*/

        //swipe_container.setProgressBackgroundColorSchemeColor(requireContext().colorFromAttribute(R.attr.darkBackground))


        binding.swipeContainer.apply {
            setColorSchemeColors(context.colorFromAttribute(R.attr.colorPrimary))
            setProgressBackgroundColorSchemeColor(context.colorFromAttribute(R.attr.primaryGrayBackground))
            setOnRefreshListener {
                if (isOnDownloads) {
                    viewModel.refresh()
                    isRefreshing = false

                } else {
                    viewModel.refreshReadingProgress()
                }
            }
        }

        observe(viewModel.isRefreshing) { refreshing ->
            if (refreshing != binding.swipeContainer.isRefreshing) {
                binding.swipeContainer.isRefreshing = refreshing
            }
        }


        lifecycleScope.launch {
            viewModel.refresh.collect { tab ->
                (binding.viewpager.adapter as? ViewpagerAdapter)?.updateProgressOfPage(tab)
            }
        }

        var canSwip = true
        binding.viewpager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                super.onPageSelected(position)
                // position es la página realmente seleccionada (swipe incluido). La clave
                // almacenada (CURRENT_TAB) aún apunta a la pestaña anterior al llegar aquí por
                // swipe: TabLayoutMediator todavía no sincronizó el tab y switchPage aún no
                // escribió la clave, así que el spinner de refresh se pintaba en la pestaña equivocada.
                binding.swipeContainer.isRefreshing =
                    viewModel.activeRefreshTabs.contains(position)
                // La selección se mantiene al cambiar de categoría (Aniyomi): repinta las
                // tarjetas visibles de la página nueva con su estado de selección.
                (binding.viewpager.adapter as? ViewpagerAdapter)?.refreshSelectionOfPage(position)
                // Se usa la categoría de la página que se acaba de seleccionar: currentTab
                // todavía apunta a la anterior (ver arriba), por eso el chip de la categoría
                // protegida se quedaba también en la pestaña siguiente.
                val listId = viewModel.listIdForTab(position)
                // Salir de una categoría la vuelve a bloquear al instante: al cambiar de
                // pestaña no queda nada desbloqueado. La primera selección y las repetidas
                // (recrear la vista, repintar las pestañas) no cuentan como salir.
                val previous = lastSelectedListId
                lastSelectedListId = listId
                if (previous != null && previous != listId && LibraryLockManager.relockAll()) {
                    viewModel.bumpLockState()
                }
                updateUnlockUi(listId)
            }

            override fun onPageScrollStateChanged(state: Int) {
                super.onPageScrollStateChanged(state)
                canSwip = state == ViewPager2.SCROLL_STATE_IDLE
            }
        })
        binding.swipeContainer.setOnChildScrollUpCallback { parent, child ->
            return@setOnChildScrollUpCallback !canSwip// true = can't Swip, false = can swip
        }

        /*binding.downloadCardSpace.apply {
            itemAnimator?.changeDuration = 0
            val downloadAdapter = DownloadAdapter2(viewModel, this)
            downloadAdapter.setHasStableIds(true)
            adapter = downloadAdapter
            observe(viewModel.downloadCards) { cards ->
                // we need to copy here because otherwise diff wont work
                downloadAdapter.submitList(cards.map { it.copy() })
            }
        }

        binding.bookmarkCardSpace.apply {
            val bookmarkAdapter = CachedAdapter2(viewModel, this)
            adapter = bookmarkAdapter
            observe(viewModel.normalCards) { cards ->
                bookmarkAdapter.submitList(cards.map { it.copy() })
            }
        }*/

    }

    // ==== Carrusel inferior del modo selección (Aniyomi) ====

    /** Conecta el carrusel de selección: acciones y observación de la selección actual.
     *
     * Aniyomi: la pulsación larga sobre una novela entra en el modo selección y el tap
     * alterna tarjetas; aquí se pinta la barra que responde a esa selección — con UNA novela
     * la mini ficha forma parte del carrusel, y al seleccionar más la ficha desaparece. */
    private fun setupLibrarySelection(bar: LibrarySelectionBarBinding) {
        bar.librarySelectClose.setOnClickListener {
            viewModel.clearSelection()
        }
        bar.librarySelectSelectAll.setOnClickListener {
            viewModel.selectAllCurrentPage()
        }
        bar.librarySelectCategories.setOnClickListener {
            showSelectionCategoriesDialog()
        }
        bar.librarySelectMarkRead.setOnClickListener {
            viewModel.markSelectionAsRead(true)
        }
        bar.librarySelectMarkUnread.setOnClickListener {
            viewModel.markSelectionAsRead(false)
        }
        bar.librarySelectDownload.setOnClickListener {
            viewModel.downloadSelection()
        }
        bar.librarySelectDelete.setOnClickListener {
            confirmDeleteSelection()
        }
        // Tocar la ficha abre la novela (igual que "Más información" de la ficha antigua);
        // tocar la descripción la muestra completa, como en la ventana emergente.
        bar.librarySelectPreview.setOnClickListener {
            openSingleSelected()
        }
        bar.librarySelectPreviewDescription.setOnClickListener { view ->
            val synopsis = selectionSynopsis ?: return@setOnClickListener
            val ctx = view.context
            AlertDialog.Builder(ctx, R.style.AlertDialogCustom)
                .setMessage(synopsis.html())
                .setTitle(bar.librarySelectPreviewTitle.text)
                .show()
        }

        // Mantener pulsado el título de la ficha: busca esta novela en los demás proveedores
        // con su título original y permite migrar (la misma entrada que tenía la ventana
        // emergente antigua). El toque corto sigue abriendo la ficha de la novela.
        // Si la novela está censurada por una categoría bloqueada, se pide la huella antes:
        // la pantalla de búsqueda revelaría el título original.
        bar.librarySelectPreviewTitle.setOnLongClickListener { titleView ->
            val act = activity ?: return@setOnLongClickListener false
            val item = selectionSingleItem ?: return@setOnLongClickListener false
            if (viewModel.isItemHidden(item)) {
                unlockSelectedItem(item)
                return@setOnLongClickListener true
            }
            val (originalTitle, source) = viewModel.singleSelectionMigration(item)
                ?: return@setOnLongClickListener false
            titleView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            if (NovelMigration.searchByOriginalTitle(act, originalTitle, source)) {
                viewModel.clearSelection()
            }
            true
        }

        // "Atrás" sólo limpia la selección mientras haya selección; si no, no captura nada.
        selectionBackCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                viewModel.clearSelection()
            }
        }.also { callback ->
            requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, callback)
        }

        observe(viewModel.selectedNovels) { selection ->
            updateSelectionUi(bar, selection)
        }
    }

    /** Pinta el carrusel según la selección: ficha con una sola novela, contador con más. */
    private fun updateSelectionUi(
        bar: LibrarySelectionBarBinding,
        selection: Set<DownloadViewModel.LibrarySelectionKey>
    ) {
        val root = bar.librarySelectBarRoot
        val selecting = selection.isNotEmpty()
        val wasHidden = !root.isVisible
        root.isVisible = selecting
        if (selecting && wasHidden) {
            // Entra deslizándose desde abajo, igual que el reproductor TTS
            root.alpha = 0f
            root.translationY = 16 * resources.displayMetrics.density
            root.animate().alpha(1f).translationY(0f).setDuration(220L).start()
        }

        selectionActive = selecting
        updateFabVisibility()
        selectionBackCallback?.isEnabled = selecting

        // Aniyomi: la mini ficha sólo es parte del carrusel con UNA novela seleccionada;
        // al haber más, desaparece y en su lugar queda el contador.
        val single = if (selection.size == 1) viewModel.singleSelectedItem() else null
        selectionSingleItem = single
        bar.librarySelectPreview.isVisible = single != null
        bar.librarySelectCount.isVisible = single == null
        if (single == null) {
            bar.librarySelectCount.text = getString(R.string.selected_format, selection.size)
        } else {
            bindSelectionPreview(bar, single)
        }

        // "Establecer categorías" sólo con novelas de las listas (no con descargas)
        bar.librarySelectCategories.isVisible =
            viewModel.selectionIsAllLibraryNovels() && selection.isNotEmpty()

        // "Descargar" sólo si hay alguna novela descargable (los epub/pdf importados no)
        bar.librarySelectDownload.isVisible = viewModel.selectionHasDownloadable()

        // Aniyomi: repinta las tarjetas visibles con su estado de selección. Alternar una
        // selección no cambia los datos del item, así que sin esta llamada el contorno y
        // el check de la tarjeta no aparecerían hasta que se reciclara. Las tarjetas de
        // las demás páginas se repintan al cambiar de pestaña (onPageSelected) o al
        // reenlazarse.
        binding?.viewpager?.let { pager ->
            (pager.adapter as? ViewpagerAdapter)?.refreshSelectionOfPage(pager.currentItem)
        }

        // Reparte la fila de acciones por todo el ancho si todos los botones caben (tamaño
        // de la barra antigua) o la deja desplazable si no; las visibles pueden haber
        // cambiado justo arriba.
        updateSelectionActionWidths(bar)
    }

    /** Aniyomi (ActionToolbar): reparte los botones de la fila de acciones por todo el
     * ancho cuando todos caben (el mismo reparto de la barra antigua) y, si no caben,
     * deja cada botón a su tamaño fijo de 48dp para que la fila se desplace como un
     * carrusel. Se recalcula al cambiar la selección porque puede aparecer o desaparecer
     * algún botón ("Categorías" o "Descargar"). */
    private fun updateSelectionActionWidths(bar: LibrarySelectionBarBinding) {
        val scroll = bar.librarySelectActionsScroll
        val buttons = listOf(
            bar.librarySelectClose,
            bar.librarySelectSelectAll,
            bar.librarySelectCategories,
            bar.librarySelectMarkRead,
            bar.librarySelectMarkUnread,
            bar.librarySelectDownload,
            bar.librarySelectDelete,
        )

        fun apply() {
            val visible = buttons.filter { it.isVisible }
            if (visible.isEmpty()) return
            // Ancho natural de cada botón: los 48dp del layout
            val natural = (48 * resources.displayMetrics.density).roundToInt()
            val viewport = scroll.width
            val fits = viewport > 0 && natural * visible.size <= viewport
            if (fits) {
                // Todos caben: reparto uniforme por todo el ancho (los pocos píxeles
                // sobrantes van al último botón, para que no sobre ni falte nada)
                val base = viewport / visible.size
                val remainder = viewport - base * visible.size
                visible.forEachIndexed { index, button ->
                    val newWidth = if (index == visible.lastIndex) base + remainder else base
                    if (button.layoutParams.width != newWidth) {
                        button.updateLayoutParams { width = newWidth }
                    }
                }
            } else {
                // No caben: tamaño fijo de 48dp y la fila se desplaza horizontalmente
                for (button in buttons) {
                    if (button.layoutParams.width != natural) {
                        button.updateLayoutParams { width = natural }
                    }
                }
            }
        }

        if (scroll.width > 0) apply() else scroll.doOnLayout { apply() }
    }

    /** Rellena la mini ficha del carrusel con los datos guardados de la novela seleccionada
     * (portada, título, valoración, capítulos y sinopsis), sin cargar nada de la red.
     * Si la novela pertenece a una categoría protegida aún bloqueada, la ficha sale
     * censurada (portada pixelada, título y sinopsis ocultos) para no revelar nada. */
    private fun bindSelectionPreview(bar: LibrarySelectionBarBinding, item: Any) {
        val name: String
        val poster: UiImage?
        val rating: Int?
        val chapters: Long
        val synopsis: String?
        when (item) {
            is ResultCached -> {
                name = item.name
                poster = item.image
                rating = item.rating
                chapters = item.totalChapters.toLong()
                synopsis = item.synopsis
            }

            is DownloadFragment.DownloadDataLoaded -> {
                name = item.name
                poster = item.image
                rating = item.rating
                chapters = item.downloadedTotal
                synopsis = item.synopsis
            }

            else -> return
        }

        val hidden = viewModel.isItemHidden(item)
        val hiddenText = getString(R.string.library_lock_hidden_name)
        bar.librarySelectPreviewPoster.setImage(poster, censored = hidden)
        bar.librarySelectPreviewTitle.text = if (hidden) hiddenText else name
        bar.librarySelectPreviewMetaRating.isVisible = !hidden && (rating ?: 0) > 0
        if ((rating ?: 0) > 0) {
            bar.librarySelectPreviewMetaRating.text = context?.getRating(rating!!)
        }
        bar.librarySelectPreviewMetaChapters.isVisible = !hidden && chapters > 0
        if (chapters > 0) {
            bar.librarySelectPreviewMetaChapters.text =
                "$chapters ${getString(R.string.read_action_chapters)}"
        }
        selectionSynopsis = if (hidden) null else synopsis
        bar.librarySelectPreviewDescription.text =
            if (hidden) hiddenText else synopsis ?: getString(R.string.no_data)
    }

    /** Diálogo de categorías en bloque (Mihon: "Establecer categorías") con las listas que
     * ya tienen en común todas las novelas seleccionadas premarcadas. */
    private fun showSelectionCategoriesDialog() {
        val ctx = context ?: return
        // Quitar de su categoría una novela censurada la mostraría sin desbloquear nada:
        // primero se pide la huella de la categoría protegida y luego se vuelve a intentar.
        val lockedId = viewModel.lockedListForSelection()
        if (lockedId != null) {
            LibraryLockManager.requestUnlock(activity, lockedId, viewModel.listName(lockedId)) {
                viewModel.bumpLockState()
                showSelectionCategoriesDialog()
            }
            return
        }
        LibraryCategoriesDialog.show(ctx, viewModel.selectionCommonCategories()) { states ->
            viewModel.setSelectionCategories(states)
        }
    }

    /** Confirmación antes de eliminar todas las novelas seleccionadas. */
    private fun confirmDeleteSelection() {
        val act = activity ?: return
        val count = viewModel.selectionCount()
        AlertDialog.Builder(act)
            .setTitle(act.getString(R.string.delete))
            .setMessage(act.getString(R.string.library_selection_delete_confirm, count))
            .setPositiveButton(R.string.delete) { _, _ ->
                viewModel.deleteSelection()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Abre la página de la única novela seleccionada al tocar la ficha del carrusel;
     * los epub/pdf importados no tienen página web, así que se dejan sin abrir.
     * Las novelas censuradas (categoría bloqueada) piden la huella en vez de abrirse. */
    private fun openSingleSelected() {
        when (val item = selectionSingleItem) {
            is ResultCached -> {
                if (viewModel.isItemHidden(item)) {
                    unlockSelectedItem(item)
                    return
                }
                if (item.apiName != IMPORT_SOURCE && item.apiName != IMPORT_SOURCE_PDF) {
                    loadResult(item.source, item.apiName)
                    viewModel.clearSelection()
                }
            }

            is DownloadFragment.DownloadDataLoaded -> {
                if (viewModel.isItemHidden(item)) {
                    unlockSelectedItem(item)
                    return
                }
                if (!item.isImported) {
                    loadResult(item.source, item.apiName)
                    viewModel.clearSelection()
                }
            }
        }
    }
}