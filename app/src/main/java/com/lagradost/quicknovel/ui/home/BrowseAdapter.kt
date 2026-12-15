package com.lagradost.quicknovel.ui.home

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.lagradost.quicknovel.CommonActivity.activity
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.MainActivity.Companion.navigate
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.databinding.BrowseListCompactBinding
import com.lagradost.quicknovel.ui.mainpage.MainPageFragment

/**
 * Adapter de la parrilla de iconos de proveedores.
 *
 * Se usa un adapter plano en vez de [com.lagradost.quicknovel.ui.BaseAdapter]
 * (AsyncListDiffer) por el mismo motivo que LibraryListsAdapter: el reordenado
 * por arrastre necesita control síncrono de la lista con notifyItemMoved.
 *
 * Con dragEnabled se puede reordenar de dos formas: tocar el tirador (⋮⋮) y mover
 * directamente, o mantener pulsado el icono hasta que se "levante" y arrastrarlo.
 * Al soltar se avisa por onOrderChanged para que quien lo use guarde el orden nuevo.
 */
class BrowseAdapter(
    private val dragEnabled: Boolean = false,
    private val onOrderChanged: (List<MainAPI>) -> Unit = {},
) : RecyclerView.Adapter<BrowseAdapter.ViewHolder>() {

    val currentList: MutableList<MainAPI> = mutableListOf()

    inner class ViewHolder(val binding: BrowseListCompactBinding) :
        RecyclerView.ViewHolder(binding.root)

    fun submitList(list: List<MainAPI>?) {
        currentList.clear()
        if (list != null) currentList.addAll(list)
        notifyDataSetChanged()
    }

    private var touchHelper: ItemTouchHelper? = null

    /** Asigna el adapter al RecyclerView y, si el arrastre está activo, el ItemTouchHelper. */
    fun attachTo(recyclerView: RecyclerView) {
        recyclerView.adapter = this
        if (!dragEnabled) return

        val callback = object : ItemTouchHelper.Callback() {
            override fun getMovementFlags(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder
            ): Int = makeMovementFlags(
                ItemTouchHelper.UP or ItemTouchHelper.DOWN or
                        ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT,
                0
            )

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
                currentList.add(to, currentList.removeAt(from))
                notifyItemMoved(from, to)
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                // no hay swipe, solo arrastre
            }

            // mantener pulsado el icono inicia el arrastre
            override fun isLongPressDragEnabled(): Boolean = true

            override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(viewHolder, actionState)
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                    viewHolder?.itemView?.animate()
                        ?.scaleX(1.1f)?.scaleY(1.1f)?.alpha(0.85f)
                        ?.setDuration(100)?.start()
                }
            }

            override fun clearView(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder
            ) {
                super.clearView(recyclerView, viewHolder)
                viewHolder.itemView.animate()
                    .scaleX(1f).scaleY(1f).alpha(1f)
                    .setDuration(100).start()
                onOrderChanged(currentList.toList())
            }
        }
        touchHelper = ItemTouchHelper(callback).also { it.attachToRecyclerView(recyclerView) }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        return ViewHolder(
            BrowseListCompactBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
        )
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = currentList[position]

        holder.binding.apply {
            browseText.text = item.name
            item.iconId?.let { browseIcon.setImageResource(it) }
            browseIconBackground.setCardBackgroundColor(
                ContextCompat.getColor(
                    browseIconBackground.context,
                    item.iconBackgroundId
                )
            )
            browseBackground.setOnClickListener {
                activity?.navigate(
                    R.id.global_to_navigation_mainpage,
                    MainPageFragment.newInstance(item.name)
                )
            }
            // tirador: tocarlo y mover arranca el arrastre al instante (sin esperar la pulsación larga)
            if (dragEnabled) {
                browseDragHandle.isVisible = true
                browseDragHandle.setOnTouchListener { _, event ->
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                        touchHelper?.startDrag(holder)
                    }
                    false
                }
            } else {
                browseDragHandle.isVisible = false
                browseDragHandle.setOnTouchListener(null)
            }
        }
    }

    override fun getItemCount(): Int = currentList.size
}
