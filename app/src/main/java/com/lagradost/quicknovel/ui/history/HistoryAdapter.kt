package com.lagradost.quicknovel.ui.history

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.ImageView
import androidx.recyclerview.widget.DiffUtil
import androidx.core.view.isVisible
import com.lagradost.quicknovel.CommonActivity
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.databinding.HistoryResultCompactBinding
import com.lagradost.quicknovel.ui.LibraryCategoriesDialog
import com.lagradost.quicknovel.ui.LibraryListManager
import com.lagradost.quicknovel.ui.LibraryLockManager
import com.lagradost.quicknovel.ui.NoStateAdapter
import com.lagradost.quicknovel.ui.ViewHolderState
import com.lagradost.quicknovel.ui.newSharedPool
import com.lagradost.quicknovel.util.ResultCached
import com.lagradost.quicknovel.util.PosterUrlRepair
import com.lagradost.quicknovel.util.UIHelper.setImage

class HistoryAdapter(private val viewModel: HistoryViewModel) :
    NoStateAdapter<ResultCached>(DiffCallback()) {

    companion object {
        val sharedPool =
            newSharedPool {
                setMaxRecycledViews(CONTENT, 10)
            }
    }

    override fun onCreateContent(parent: ViewGroup): ViewHolderState<Any> {
        return ViewHolderState(HistoryResultCompactBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    }

    @SuppressLint("SetTextI18n")
    override fun onBindContent(
        holder: ViewHolderState<Any>,
        item: ResultCached,
        position: Int
    ) {
        val binding = holder.view as? HistoryResultCompactBinding ?: return

        binding.apply {
            // Censura de categorías protegidas con huella: el historial también delataba el
            // nombre y la portada de las novelas de una categoría bloqueada.
            val hidden = lockedListFor(item) != null
            imageText.text =
                if (hidden) root.context.getString(R.string.library_lock_hidden_name) else item.name
            censorOverlay.isVisible = hidden
            // currentTotalChapters (getter) lee la tarjeta guardada en el momento del bind:
            // si la web añadió capítulos y el refresco los detectó, aquí se ve el total nuevo;
            // item.totalChapters era la instantánea con la que se escribió la tarjeta y podía
            // quedarse desfasado para siempre.
            historyExtraText.text = "${item.currentTotalChapters} " + root.context.getString(R.string.read_action_chapters)
            historyExtraText.isVisible = !hidden
            // La tarjeta pudo guardarse con la URL de portada muerta de la
            // migración de la CDN de FuckNovelpia (PosterUrlRepair la reescribe
            // al thumb vivo); si no es de esa CDN queda intacta.
            imageView.setImage(PosterUrlRepair.repair(item.poster), censored = hidden)

            updateBookmarkIcon(historyBookmark, item)
            historyBookmark.setOnClickListener { view ->
                guarded(item) {
                    LibraryCategoriesDialog.show(view.context, viewModel.getLibraryStates(item)) { states ->
                        viewModel.setLibraryStates(item, states)
                        updateBookmarkIcon(historyBookmark, item)
                    }
                }
            }
            historyPlay.setOnClickListener {
                guarded(item) { viewModel.stream(item) }
            }
            imageView.setOnClickListener {
                guarded(item) { viewModel.open(item) }
            }
            historyDelete.setOnClickListener {
                guarded(item) { viewModel.deleteAlert(item) }
            }
            imageView.setOnLongClickListener {
                guarded(item) { viewModel.showMetadata(item) }
                return@setOnLongClickListener true
            }
        }
    }

    /** Primera categoría protegida aún bloqueada a la que pertenece la novela, si la hay. */
    private fun lockedListFor(item: ResultCached): Int? {
        if (!LibraryLockManager.hasHiddenCategories()) return null
        return LibraryLockManager.firstLockedCategoryFor(LibraryListManager.getNovelLists(item.id))
    }

    /** Ejecuta [action] salvo que la novela esté censurada: entonces pide la huella y repinta
     * (el estado se comprueba al pulsar, no al pintar, por si se bloqueó entre medias). */
    @SuppressLint("NotifyDataSetChanged")
    private fun guarded(item: ResultCached, action: () -> Unit) {
        val listId = lockedListFor(item)
        if (listId == null) {
            action()
            return
        }
        LibraryLockManager.requestUnlock(
            CommonActivity.activity,
            listId,
            LibraryListManager.getLists().firstOrNull { it.id == listId }?.name,
        ) { notifyDataSetChanged() }
    }

    private fun updateBookmarkIcon(icon: ImageView, item: ResultCached) {
        val saved = viewModel.getLibraryStates(item).isNotEmpty()
        icon.setImageResource(
            if (saved) R.drawable.ic_baseline_bookmark_24 else R.drawable.ic_baseline_bookmark_border_24
        )
    }

    class DiffCallback : DiffUtil.ItemCallback<ResultCached>() {
        override fun areItemsTheSame(oldItem: ResultCached, newItem: ResultCached): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: ResultCached, newItem: ResultCached): Boolean =
            // lastChapterRead y currentTotalChapters son getters calculados fuera del equals()
            // de la data class: si no se comparan aquí, al volver del lector DiffUtil cree que
            // la tarjeta es idéntica y la fila del historial no se repinta (capítulo viejo).
            oldItem == newItem &&
                oldItem.lastChapterRead == newItem.lastChapterRead &&
                oldItem.currentTotalChapters == newItem.currentTotalChapters
    }
}