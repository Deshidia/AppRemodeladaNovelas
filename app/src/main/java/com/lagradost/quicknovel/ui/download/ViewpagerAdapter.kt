package com.lagradost.quicknovel.ui.download

import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.doOnAttach
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.SimpleItemAnimator
import com.lagradost.quicknovel.databinding.ViewpagerPageBinding
import com.lagradost.quicknovel.ui.BaseAdapter
import com.lagradost.quicknovel.ui.BaseDiffCallback
import com.lagradost.quicknovel.ui.ViewHolderState
import com.lagradost.quicknovel.ui.setRecycledViewPool
import com.lagradost.quicknovel.util.SettingsHelper.getDownloadIsCompact
import com.lagradost.quicknovel.widget.AutofitRecyclerView
import java.lang.ref.WeakReference

data class Page(
    val title: String,
    val unsortedItems: List<Any>,
    val items: List<Any>
)

@Suppress("DEPRECATION")
inline fun <reified T> Bundle.getSafeParcelable(key: String): T? =
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) getParcelable(key)
    else getParcelable(key, T::class.java)

class ViewpagerAdapterViewHolderState(val binding: ViewpagerPageBinding) :
    ViewHolderState<Bundle>(binding) {
    override fun save(): Bundle =
        Bundle().apply {
            putParcelable(
                "pageRecyclerview",
                binding.pageRecyclerview.layoutManager?.onSaveInstanceState()
            )
        }

    override fun restore(state: Bundle) {
        state.getSafeParcelable<Parcelable>("pageRecyclerview")?.let { recycle ->
            binding.pageRecyclerview.layoutManager?.onRestoreInstanceState(recycle)
        }
    }
}

class ViewpagerAdapter(
    private val downloadViewModel: DownloadViewModel,
    val fragment: Fragment,
    val scrollCallback: (isScrollingDown: Boolean) -> Unit,
) : BaseAdapter<Page, Bundle>(
    id = "ViewpagerAdapter".hashCode(),
    diffCallback = BaseDiffCallback(
        itemSame = { a, b ->
            a.title == b.title
        },
        contentSame = { a, b ->
            // items == items sólo compara el equals() de la data class: el progreso de lectura
            // y el total de capítulos que pinta la portada salen de getters calculados, así que
            // tras leer o tras el refresco automático la página parecía idéntica, no se
            // reenviaba su lista al AnyAdapter y las tarjetas se quedaban desfasadas. La
            // comparación por tarjeta (sameCardContent) incluye esos getters.
            if (a.title != b.title || a.items != b.items) {
                false
            } else {
                a.items.asSequence().zip(b.items.asSequence())
                    .all { (x, y) -> sameCardContent(x, y) }
            }
        }
    )) {

    override fun onCreateContent(parent: ViewGroup): ViewHolderState<Bundle> {
        return ViewpagerAdapterViewHolderState(
            ViewpagerPageBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        ).apply {
            // Sin esta línea, cada notifyItemRangeChanged crea un par viejo/nuevo para animar el
            // cambio; la conciliación de esos pares por stable ID es justo la ruta donde
            // RecyclerView lanza "Two different ViewHolders have the same stable ID" cuando las
            // notificaciones y la lista viva se desincronizan. Igual que hacía la app original.
            (binding.pageRecyclerview.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations =
                false
        }
    }

    override fun onUpdateContent(
        holder: ViewHolderState<Bundle>,
        item: Page,
        position: Int
    ) {
        val binding = holder.view
        if (binding !is ViewpagerPageBinding) return
        (binding.pageRecyclerview.adapter as? AnyAdapter)?.submitList(item.items)
    }

    /*fun setupGridView(context : Context) {
        val compactView = context.getDownloadIsCompact()

        val spanCountLandscape = if (compactView) 2 else 6
        val spanCountPortrait = if (compactView) 1 else 3
        val orientation = context.resources.configuration.orientation

        val spanCount = if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
            spanCountLandscape
        } else {
            spanCountPortrait
        }

        notifyDataSetChanged()
    }*/


    val collectionsOfRecyclerView = mutableMapOf<Int, WeakReference<AutofitRecyclerView>>()

    /** Fuerza el repintado de todas las tarjetas visibles de todas las páginas. Se usa cuando
     * cambia el estado de censura de las categorías protegidas con huella (desbloqueo por
     * BiometricPrompt o re-bloqueo al salir de la biblioteca): los items NO cambian de
     * contenido, así que DiffUtil no detectaría nada por sí solo. */
    @androidx.annotation.MainThread
    fun notifyCensorshipChanged() {
        for ((_, reference) in collectionsOfRecyclerView) {
            val rv = reference.get() ?: continue
            (rv.adapter as? AnyAdapter)?.notifyDataSetChanged()
        }
    }

    fun updateProgressOfPage(tab: Int) {
        val rv = collectionsOfRecyclerView[tab]?.get() ?: return
        // Todo se calcula DENTRO del post: entre que se programa y se ejecuta, la lista puede
        // haber cambiado (submitList de progreso de descarga, reordenación, búsqueda...). Con
        // posiciones calculadas antes, el notifyItemRangeChanged apuntaba a items equivocados y
        // generaba registros de cambio sin pre-layout -> IllegalStateException de stable IDs.
        rv.post {
            val ad = rv.adapter as? AnyAdapter ?: return@post
            val layoutManager = rv.layoutManager as? LinearLayoutManager ?: return@post

            val firstVisible = layoutManager.findFirstVisibleItemPosition()
            val lastVisible = layoutManager.findLastVisibleItemPosition()

            if (firstVisible == -1 || lastVisible == -1) return@post

            val start = (firstVisible - 3).coerceAtLeast(0)

            val end = (lastVisible + 3).coerceAtMost(ad.itemCount - 1)

            if (end >= start) {
                ad.notifyItemRangeChanged(start, end - start + 1, "new")
            }
        }
    }

    /** Repinta el estado de selección (Aniyomi) de las tarjetas visibles de una página,
     * p. ej. al alternar una selección o al cambiar de categoría con la selección activa. */
    fun refreshSelectionOfPage(tab: Int) {
        val rv = collectionsOfRecyclerView[tab]?.get() ?: return
        // Igual que updateProgressOfPage: el rango visible y el itemCount se leen al ejecutar
        // el post, con la lista ya sincronizada, nunca con posiciones capturadas antes.
        rv.post {
            val ad = rv.adapter as? AnyAdapter ?: return@post
            val layoutManager = rv.layoutManager as? LinearLayoutManager ?: return@post

            val firstVisible = layoutManager.findFirstVisibleItemPosition()
            val lastVisible = layoutManager.findLastVisibleItemPosition()

            if (firstVisible == -1 || lastVisible == -1) return@post

            val start = (firstVisible - 3).coerceAtLeast(0)
            val end = (lastVisible + 3).coerceAtMost(ad.itemCount - 1)

            if (end >= start) {
                ad.notifyItemRangeChanged(start, end - start + 1, AnyAdapter.SELECTION_PAYLOAD)
            }
        }
    }
    override fun onBindContent(holder: ViewHolderState<Bundle>, item: Page, position: Int) {
        val binding = holder.view
        if (binding !is ViewpagerPageBinding) return

        binding.pageRecyclerview.tag = position
        binding.pageRecyclerview.apply {
            val compactView = binding.root.context.getDownloadIsCompact()

            val spanCountLandscape = if (compactView) 2 else 6
            val spanCountPortrait = if (compactView) 1 else 3
            val orientation = resources.configuration.orientation

            spanCount = if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
                spanCountLandscape
            } else {
                spanCountPortrait
            }

            if (adapter == null) { //  || rebind
                // Only add the items after it has been attached since the items rely on ItemWidth
                // Which is only determined after the recyclerview is attached.
                // If this fails then item height becomes 0 when there is only one item
                doOnAttach {
                    setRecycledViewPool(AnyAdapter.sharedPool)
                    adapter = AnyAdapter(
                        this,
                        downloadViewModel
                    ).apply {
                        footers = if(position == 0) 1 else 0
                        collectionsOfRecyclerView[position] = WeakReference(binding.pageRecyclerview)
                        setHasStableIds(true)
                        submitList(item.items)
                    }
                }
            } else {
                if(!collectionsOfRecyclerView.containsKey(position)){
                    collectionsOfRecyclerView[position] = WeakReference(binding.pageRecyclerview)
                }
                (adapter as? AnyAdapter)?.apply {
                    val newFooters = if(position == 0) 1 else 0
                    if (footers != newFooters) {
                        // El ViewPager ha reciclado este RecyclerView y lo reutiliza para otra
                        // página: cambiar el número de footers altera el itemCount SIN que
                        // DiffUtil lo sepa. Si no se notifica, RecyclerView lleva posiciones
                        // desfasadas al conciliar los stable IDs y revienta. Con un reset limpio
                        // (notifyDataSetChanged) las ops pendientes del differ se consumen sin
                        // tocar posiciones y todo se re-vincula desde cero.
                        footers = newFooters
                        notifyDataSetChanged()
                        submitIncomparableList(item.items)
                    } else {
                        submitList(item.items)
                    }
                }
                // scrollToPosition(0)
            }
            clearOnScrollListeners()
            addOnScrollListener(object : androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: androidx.recyclerview.widget.RecyclerView, dx: Int, dy: Int) {
                    super.onScrolled(recyclerView, dx, dy)
                    if (dy != 0) {
                        scrollCallback.invoke(dy > 0)
                    }
                }
            })
        }
    }
}