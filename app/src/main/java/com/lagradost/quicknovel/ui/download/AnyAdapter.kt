package com.lagradost.quicknovel.ui.download

import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.view.isGone
import androidx.core.view.isVisible
import com.lagradost.quicknovel.BaseApplication.Companion.getKey
import com.lagradost.quicknovel.BookDownloader2.preloadPartialImportedPdf
import com.lagradost.quicknovel.BookDownloader2Helper.IMPORT_SOURCE_PDF
import com.lagradost.quicknovel.CommonActivity
import com.lagradost.quicknovel.DOWNLOAD_EPUB_SIZE
import com.lagradost.quicknovel.DownloadState
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.databinding.DownloadImportBinding
import com.lagradost.quicknovel.databinding.DownloadImportCardBinding
import com.lagradost.quicknovel.databinding.DownloadResultCompactBinding
import com.lagradost.quicknovel.databinding.DownloadResultGridBinding
import com.lagradost.quicknovel.databinding.HistoryResultCompactBinding
import com.lagradost.quicknovel.ui.BaseDiffCallback
import com.lagradost.quicknovel.ui.LibraryLockManager
import com.lagradost.quicknovel.ui.NoStateAdapter
import com.lagradost.quicknovel.ui.ViewHolderState
import com.lagradost.quicknovel.ui.newSharedPool
import com.lagradost.quicknovel.util.PosterUrlRepair
import com.lagradost.quicknovel.util.ResultCached
import com.lagradost.quicknovel.util.SettingsHelper.getDownloadIsCompact
import com.lagradost.quicknovel.util.UIHelper.hideKeyboard
import com.lagradost.quicknovel.util.UIHelper.setImage
import com.lagradost.quicknovel.widget.AutofitRecyclerView
import kotlin.math.roundToInt

/**
 * Compara el contenido visible de dos items de la biblioteca.
 *
 * lastChapterRead y currentTotalChapters de [ResultCached] son getters calculados que leen el
 * almacén en el momento del bind, así que NO forman parte del equals() de la data class: sin
 * esta comparación extra, al volver de leer DiffUtil creía que la tarjeta era idéntica y la
 * portada seguía mostrando un capítulo anterior (o un total de capítulos desfasado) aunque los
 * datos ya hubieran cambiado.
 *
 * También lo usa [ViewpagerAdapter]: si la página entera se considerara "igual", ni siquiera
 * reenviaría su lista al adaptador interno y ninguna tarjeta se repintaría.
 */
fun sameCardContent(a: Any, b: Any): Boolean {
    if (a is ResultCached && b is ResultCached) {
        return a == b &&
            a.lastChapterRead == b.lastChapterRead &&
            a.currentTotalChapters == b.currentTotalChapters
    }
    return a == b
}

class AnyAdapter(
    private val resView: AutofitRecyclerView,
    private val downloadViewModel: DownloadViewModel,
) : NoStateAdapter<Any>(
    diffCallback = BaseDiffCallback(
        // IMPORTANTE: la identidad de DiffUtil (itemSame) DEBE ser la misma que la de
        // getItemId(). Si DiffUtil considera "el mismo" un item cuyo id estable cambia (o dos
        // items distintos comparten id), RecyclerView no puede conciliar las animaciones de
        // cambio y lanza "Two different ViewHolders have the same stable ID".
        // Antes ResultCached se comparaba por .source (la URL): la misma novela con el nombre
        // cambiado en la web obtenía otro id con la misma source -> id estable que "cambia".
        itemSame = { a, b ->
            if (a is ResultCached && b is ResultCached) {
                a.id == b.id
            } else if (a is DownloadFragment.DownloadDataLoaded && b is DownloadFragment.DownloadDataLoaded) {
                a.id == b.id//if you use .source, when you delete a novel, this crashes
            } else {
                false
            }
        },
        contentSame = { a, b ->
            sameCardContent(a, b)
        }
    )
) {
    companion object {
        val sharedPool =
            newSharedPool {
                setMaxRecycledViews(RESULT_CACHED, 20)
                setMaxRecycledViews(DOWNLOAD_DATA_LOADED, 20)
            }

        const val RESULT_CACHED: Int = 1
        const val DOWNLOAD_DATA_LOADED: Int = 2

        /** Payload para repintar sólo el estado de selección de una tarjeta sin recargarla. */
        const val SELECTION_PAYLOAD: String = "selection"

        /** Aniyomi (GRID_SELECTED_COVER_ALPHA): la portada seleccionada se atenúa. */
        const val SELECTED_COVER_ALPHA: Float = 0.76f

        // IDs estables: el id real de la novela va en los 32 bits bajos y el TIPO de item en
        // los altos. Un ResultCached y un DownloadDataLoaded salen del mismo generateId(), así
        // que su id Int puede coincidir; sin esta mezcla, si los dos tipos coincidieran en la
        // misma lista (o entre listas reutilizadas), getItemId devolvería dos holders con el
        // mismo id estable y RecyclerView lanzaría IllegalStateException.
        private const val TYPE_RESULT_CACHED: Long = 1L
        private const val TYPE_DOWNLOAD_DATA_LOADED: Long = 2L

        /** Id del footer / posiciones sin item. Ningún item real puede producirlo (los ids de
         * item siempre son positivos tras mezclar el tipo), así que nunca colisiona. */
        private const val NO_ITEM_STABLE_ID: Long = Long.MIN_VALUE
    }

    /** Pinta el estado seleccionado de la tarjeta: contorno + distintivo de check (Aniyomi
     * dibuja el borde con el color secundario; aquí además se atenúa la portada en el bind). */
    private fun applySelectionVisual(outline: View, badge: View, selected: Boolean) {
        outline.isVisible = selected
        badge.isVisible = selected
    }

    /** Long-press (Aniyomi, onToggleRangeSelection): entra en el modo selección marcando la
     * novela, con vibración. Sustituye a la mini ficha que aparecía sobre la novela. */
    private fun onItemLongClick(view: View, item: Any): Boolean {
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        hideKeyboard(view)
        downloadViewModel.toggleRangeSelection(item)
        return true
    }

    /** Tap sobre una novela censurada (categoría protegida con huella): en vez de abrirla
     * se pide la huella; al desbloquear, el bump repinta todas las tarjetas al estado real. */
    private fun onHiddenItemClick(item: Any) {
        LibraryLockManager.requestUnlock(
            CommonActivity.activity,
            downloadViewModel.hiddenLockedListFor(item),
            downloadViewModel.lockedListName(item),
        ) {
            downloadViewModel.bumpLockState()
        }
    }

    override fun getItemId(position: Int): Long {
        return when (val item = getItemOrNull(position)) {
            is ResultCached ->
                (TYPE_RESULT_CACHED shl 32) or (item.id.toLong() and 0xFFFF_FFFFL)
            is DownloadFragment.DownloadDataLoaded ->
                (TYPE_DOWNLOAD_DATA_LOADED shl 32) or (item.id.toLong() and 0xFFFF_FFFFL)
            // footer (o posición fuera de la lista): id único que ningún item puede producir.
            // Antes se devolvía 0L, que colisionaba con cualquier item real de id 0.
            else -> NO_ITEM_STABLE_ID
        }
    }


    override fun onCreateFooter(parent: ViewGroup): ViewHolderState<Any> {
        val compact = parent.context.getDownloadIsCompact()

        return ViewHolderState(
            if (compact) {
                DownloadImportBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false
                )
            } else {
                DownloadImportCardBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false
                )
            }
        )
    }

    override fun onClearView(holder: ViewHolderState<Any>) {
        when (val binding = holder.view) {
            is DownloadResultGridBinding -> {
                clearImage(binding.imageView)
            }

            is HistoryResultCompactBinding -> {
                clearImage(binding.imageView)
            }

            is DownloadResultCompactBinding -> {
                clearImage(binding.imageView)
            }
        }
    }

    override fun onBindFooter(holder: ViewHolderState<Any>) {
        when (val binding = holder.view) {
            is DownloadImportBinding -> {
                binding.backgroundCard.setOnClickListener {
                    downloadViewModel.importEpub()
                }
            }

            is DownloadImportCardBinding -> {
                binding.backgroundCard.apply {
                    setOnClickListener {
                        downloadViewModel.importEpub()
                    }
                    val coverHeight: Int = (resView.itemWidth / 0.68).roundToInt()
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        coverHeight
                    )
                }
            }
        }
    }

    override fun onCreateCustomContent(parent: ViewGroup, viewType: Int): ViewHolderState<Any> {
        val compact = parent.context.getDownloadIsCompact()
        val binding = when (viewType) {
            RESULT_CACHED -> {
                if (compact) {
                    HistoryResultCompactBinding.inflate(
                        LayoutInflater.from(parent.context),
                        parent,
                        false
                    )
                } else {
                    DownloadResultGridBinding.inflate(
                        LayoutInflater.from(parent.context),
                        parent,
                        false
                    )
                }
            }

            DOWNLOAD_DATA_LOADED -> {
                if (compact) {
                    DownloadResultCompactBinding.inflate(
                        LayoutInflater.from(parent.context),
                        parent,
                        false
                    )
                } else {
                    DownloadResultGridBinding.inflate(
                        LayoutInflater.from(parent.context),
                        parent,
                        false
                    )
                }
            }

            else -> throw NotImplementedError()
        }

        return ViewHolderState(binding)
    }

    @SuppressLint("SetTextI18n")
    override fun onBindContent(holder: ViewHolderState<Any>, item: Any, position: Int) {
        when (val view = holder.view) {
            is HistoryResultCompactBinding -> {
                val card = item as ResultCached
                view.apply {
                    // Censura de categorías protegidas con huella: nombre oculto, progreso
                    // oculto y portada pixelada mientras la categoría siga bloqueada.
                    val hidden = downloadViewModel.isItemHidden(card)
                    imageText.text = if (hidden) {
                        root.context.getString(R.string.library_lock_hidden_name)
                    } else {
                        card.name
                    }
                    historyExtraText.text =
                        "${card.lastChapterRead}/${card.currentTotalChapters} ${
                            root.context.getString(
                                R.string.read_action_chapters
                            )
                        }"
                    historyExtraText.isVisible = !hidden

                    // Pinta la URL GUARDADA de la tarjeta: las guardadas durante la
                    // migración de la CDN de FuckNovelpia apuntan al cover.webp muerto
                    // (PosterUrlRepair las reescribe al thumb vivo). La rama grid usa
                    // card.image, que ya repara en ResultCached.
                    imageView.setImage(PosterUrlRepair.repair(card.poster), censored = hidden)
                    censorOverlay.isVisible = hidden
                    historyPlay.isVisible = !hidden
                    historyDelete.isVisible = !hidden

                    historyPlay.setOnClickListener {
                        if (hidden) {
                            onHiddenItemClick(card)
                            return@setOnClickListener
                        }
                        downloadViewModel.stream(card)
                    }
                    imageView.setOnClickListener {
                        // Novela censurada: pedir la huella antes de revelar nada
                        if (hidden) {
                            onHiddenItemClick(card)
                            return@setOnClickListener
                        }
                        // Modo selección (Aniyomi): el tap alterna la tarjeta pulsada
                        if (downloadViewModel.hasSelection) {
                            downloadViewModel.toggleSelection(card)
                        } else {
                            downloadViewModel.load(card)
                        }
                    }
                    historyDelete.setOnClickListener {
                        downloadViewModel.deleteAlert(card)
                    }
                    backgroundCard.setOnClickListener {
                        if (hidden) {
                            onHiddenItemClick(card)
                            return@setOnClickListener
                        }
                        if (downloadViewModel.hasSelection) {
                            downloadViewModel.toggleSelection(card)
                        } else {
                            downloadViewModel.load(card)
                        }
                    }
                    // Aniyomi: la pulsación larga entra en el modo selección; la mini ficha
                    // ya no aparece sobre la novela, sólo en el carrusel de abajo.
                    backgroundCard.setOnLongClickListener { view ->
                        onItemLongClick(view, card)
                    }
                    imageView.setOnLongClickListener { view ->
                        onItemLongClick(view, card)
                    }

                    val selected = downloadViewModel.isSelected(card)
                    applySelectionVisual(selectionOutline, selectionBadge, selected)
                    imageView.alpha = if (selected) SELECTED_COVER_ALPHA else 1.0f
                }
            }

            is DownloadResultGridBinding -> {
                when (item) {
                    is DownloadFragment.DownloadDataLoaded -> {
                        view.apply {
                            val hidden = downloadViewModel.isItemHidden(item)
                            backgroundCard.apply {
                                val coverHeight: Int = (resView.itemWidth / 0.68).roundToInt()
                                layoutParams = LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    coverHeight
                                )
                                setOnClickListener {
                                    // Novela censurada: pedir la huella antes de abrir
                                    if (hidden) {
                                        onHiddenItemClick(item)
                                        return@setOnClickListener
                                    }
                                    // Modo selección (Aniyomi): el tap alterna la tarjeta pulsada
                                    if (downloadViewModel.hasSelection) {
                                        downloadViewModel.toggleSelection(item)
                                        return@setOnClickListener
                                    }
                                    if (item.apiName == IMPORT_SOURCE_PDF && item.downloadedCount < item.downloadedTotal) {
                                        preloadPartialImportedPdf(item, context)
                                        if (item.state != DownloadState.IsDownloading && item.state != DownloadState.IsPaused) {
                                            downloadViewModel.refreshCard(item)
                                        }
                                    }
                                    downloadViewModel.readEpub(item)
                                }
                                // Aniyomi: la pulsación larga entra en el modo selección; la
                                // mini ficha ya no aparece sobre la novela.
                                setOnLongClickListener { view ->
                                    onItemLongClick(view, item)
                                }
                            }

                            downloadProgressbarIndeterment.isVisible = item.generating
                            val showDownloadLoading = item.state == DownloadState.IsPending

                            val isAPdfDownloading =
                                item.apiName == IMPORT_SOURCE_PDF && (item.downloadedTotal != item.downloadedCount)
                            downloadUpdateLoading.isVisible =
                                showDownloadLoading || isAPdfDownloading

                            val epubSize = getKey(DOWNLOAD_EPUB_SIZE, item.id.toString()) ?: 0
                            val diff = item.downloadedCount - epubSize
                            imageTextMore.text = "+$diff "
                            imageTextMore.isVisible =
                                diff > 0 && !showDownloadLoading && !item.isImported && !hidden
                            imageText.text = if (hidden) {
                                root.context.getString(R.string.library_lock_hidden_name)
                            } else {
                                item.name
                            }

                            val selected = downloadViewModel.isSelected(item)
                            applySelectionVisual(selectionOutline, selectionBadge, selected)
                            imageView.alpha = when {
                                selected -> SELECTED_COVER_ALPHA
                                isAPdfDownloading -> 0.6f
                                else -> 1.0f
                            }
                            imageView.setImage(item.image, censored = hidden)
                            censorOverlay.isVisible = hidden

                            progressReading.isVisible = false
                            resumeReading.isVisible = !hidden
                            resumeReading.setOnClickListener {
                                if (hidden) {
                                    onHiddenItemClick(item)
                                    return@setOnClickListener
                                }
                                downloadViewModel.readEpub(item)
                            }
                        }
                    }

                    is ResultCached -> {
                        view.apply {
                            val hidden = downloadViewModel.isItemHidden(item)
                            backgroundCard.apply {
                                val coverHeight: Int = (resView.itemWidth / 0.68).roundToInt()
                                layoutParams = LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    coverHeight
                                )
                                setOnClickListener {
                                    // Novela censurada: pedir la huella antes de abrir
                                    if (hidden) {
                                        onHiddenItemClick(item)
                                        return@setOnClickListener
                                    }
                                    // Modo selección (Aniyomi): el tap alterna la tarjeta pulsada
                                    if (downloadViewModel.hasSelection) {
                                        downloadViewModel.toggleSelection(item)
                                    } else {
                                        downloadViewModel.load(item)
                                    }
                                }
                                // Aniyomi: la pulsación larga entra en el modo selección; la
                                // mini ficha ya no aparece sobre la novela.
                                setOnLongClickListener { view ->
                                    onItemLongClick(view, item)
                                }
                            }
                            imageView.setImage(
                                item.image,
                                censored = hidden
                            ) // skipCache = false
                            censorOverlay.isVisible = hidden

                            imageText.text = if (hidden) {
                                root.context.getString(R.string.library_lock_hidden_name)
                            } else {
                                item.name
                            }
                            imageTextMore.isVisible = false

                            val selected = downloadViewModel.isSelected(item)
                            applySelectionVisual(selectionOutline, selectionBadge, selected)
                            imageView.alpha = if (selected) SELECTED_COVER_ALPHA else 1.0f

                            progressReading.text =
                                "${item.lastChapterRead}/${item.currentTotalChapters}"
                            progressReading.isVisible = !hidden
                            resumeReading.isVisible = !hidden
                            resumeReading.setOnClickListener {
                                if (hidden) {
                                    onHiddenItemClick(item)
                                    return@setOnClickListener
                                }
                                downloadViewModel.stream(item)
                            }
                        }
                    }

                    else -> throw NotImplementedError()
                }
            }

            is DownloadResultCompactBinding -> {
                val card = item as DownloadFragment.DownloadDataLoaded
                view.apply {
                    // Censura de categorías protegidas con huella: sin portada reconocible,
                    // sin nombre y sin controles de descarga hasta desbloquear.
                    val hidden = downloadViewModel.isItemHidden(card)
                    downloadHolder.isGone =
                        hidden || card.isImported && (card.apiName != IMPORT_SOURCE_PDF || card.downloadedTotal == card.downloadedCount)
                    val same = imageText.text == card.name
                    backgroundCard.apply {
                        setOnClickListener {
                            // Novela censurada: pedir la huella antes de abrir
                            if (hidden) {
                                onHiddenItemClick(card)
                                return@setOnClickListener
                            }
                            // Modo selección (Aniyomi): el tap alterna la tarjeta pulsada
                            if (downloadViewModel.hasSelection) {
                                downloadViewModel.toggleSelection(card)
                                return@setOnClickListener
                            }
                            if (card.apiName == IMPORT_SOURCE_PDF && card.downloadedCount < card.downloadedTotal)
                                preloadPartialImportedPdf(card, context)
                            downloadViewModel.readEpub(card)
                        }
                        // Aniyomi: la pulsación larga entra en el modo selección; la mini
                        // ficha ya no aparece sobre la novela.
                        setOnLongClickListener { view ->
                            onItemLongClick(view, card)
                        }
                    }
                    imageView.apply {
                        setOnClickListener {
                            // Novela censurada: pedir la huella antes de revelar nada
                            if (hidden) {
                                onHiddenItemClick(card)
                                return@setOnClickListener
                            }
                            // Modo selección (Aniyomi): el tap alterna la tarjeta pulsada
                            if (downloadViewModel.hasSelection) {
                                downloadViewModel.toggleSelection(card)
                            } else {
                                if (!item.isImported)
                                    downloadViewModel.load(card)
                            }
                        }
                        setOnLongClickListener { view ->
                            onItemLongClick(view, card)
                        }
                    }

                    downloadDeleteTrash.setOnClickListener {
                        downloadViewModel.deleteAlert(card)
                    }

                    val epubSize = getKey(DOWNLOAD_EPUB_SIZE, card.id.toString()) ?: 0
                    val diff = card.downloadedCount - epubSize
                    imageTextMore.text = if (hidden) "" else if (diff > 0) "+$diff " else ""

                    val selected = downloadViewModel.isSelected(card)
                    applySelectionVisual(selectionOutline, selectionBadge, selected)
                    val isAPdfDownloadingCompact =
                        card.apiName == IMPORT_SOURCE_PDF && (card.downloadedTotal != card.downloadedCount)
                    imageView.alpha = when {
                        selected -> SELECTED_COVER_ALPHA
                        isAPdfDownloadingCompact -> 0.6f
                        else -> 1.0f
                    }
                    imageView.setImage(card.image, censored = hidden)
                    censorOverlay.isVisible = hidden

                    downloadProgressText.text =
                        "${card.downloadedCount}/${card.downloadedTotal}" + if (card.ETA == "") "" else " - ${card.ETA}"
                    downloadProgressText.isVisible = !hidden

                    downloadProgressbar.apply {
                        max = card.downloadedTotal.toInt() * 100

                        // shitty check for non changed
                        if (same || imageText.text.isEmpty()) {//the first time, imageText.text is empty
                            val animation: ObjectAnimator = ObjectAnimator.ofInt(
                                this,
                                "progress",
                                progress,
                                card.downloadedCount.toInt() * 100
                            )

                            animation.duration = 500
                            animation.setAutoCancel(true)
                            animation.interpolator = DecelerateInterpolator()
                            animation.start()
                        } else {
                            progress = card.downloadedCount.toInt() * 100
                        }
                        //download_progressbar.progress = card.downloadedCount
                        isIndeterminate = card.generating
                        isVisible = !hidden && (card.generating || (card.downloadedCount < card.downloadedTotal))
                    }

                    imageText.text = if (hidden) {
                        root.context.getString(R.string.library_lock_hidden_name)
                    } else {
                        card.name
                    }
                    val realState = card.state
                    /*if (card.downloadedCount >= card.downloadedTotal) {
                        downloadUpdate.alpha = 0.5f
                        downloadUpdate.isEnabled = false
                    } else {*/
                    downloadUpdate.alpha = 1f
                    downloadUpdate.isEnabled = true
                    downloadUpdate.isVisible = !hidden
                    //}
                    downloadUpdate.contentDescription = when (realState) {
                        DownloadState.IsDone -> "Done"
                        DownloadState.IsDownloading -> "Pause"
                        DownloadState.IsPaused -> "Resume"
                        DownloadState.IsFailed -> "Re-Download"
                        DownloadState.IsStopped -> "Update"
                        DownloadState.IsPending -> "Pending"
                        DownloadState.Nothing -> "Update"
                    }

                    downloadUpdate.setImageResource(
                        when (realState) {
                            DownloadState.IsDownloading -> R.drawable.ic_baseline_pause_24
                            DownloadState.IsPaused -> R.drawable.netflix_play
                            DownloadState.IsStopped -> R.drawable.ic_baseline_autorenew_24
                            DownloadState.IsFailed -> R.drawable.ic_baseline_autorenew_24
                            DownloadState.IsDone -> R.drawable.ic_baseline_check_24
                            DownloadState.IsPending -> R.drawable.nothing
                            DownloadState.Nothing -> R.drawable.ic_baseline_autorenew_24
                        }
                    )
                    downloadUpdate.setOnClickListener {
                        when (realState) {
                            DownloadState.IsDownloading -> downloadViewModel.pause(card)
                            DownloadState.IsPaused -> downloadViewModel.resume(card)
                            DownloadState.IsPending -> {}
                            else -> downloadViewModel.refreshCard(card)//this also resume download of imported pdfs
                        }
                    }

                    downloadUpdateLoading.isVisible = !hidden && realState == DownloadState.IsPending
                }
            }

            else -> throw NotImplementedError()
        }
    }

    override fun customContentViewType(item: Any): Int {
        if (item is ResultCached) {
            return RESULT_CACHED
        } else if (item is DownloadFragment.DownloadDataLoaded) {
            return DOWNLOAD_DATA_LOADED
        }
        throw NotImplementedError()
    }
}