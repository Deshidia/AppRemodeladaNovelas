package com.lagradost.quicknovel.ui.home

import android.content.res.Configuration
import android.view.View
import androidx.fragment.app.viewModels
import com.lagradost.quicknovel.CommonActivity.showToast
import com.lagradost.quicknovel.DataStore.getKey
import com.lagradost.quicknovel.DataStore.setKey
import com.lagradost.quicknovel.PROVIDER_ORDER
import com.lagradost.quicknovel.PROVIDER_ORDER_HINT_SHOWN
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.databinding.FragmentHomeBinding
import com.lagradost.quicknovel.mvvm.observe
import com.lagradost.quicknovel.ui.BaseFragment
import com.lagradost.quicknovel.util.UIHelper.fixPaddingStatusbar

class HomeFragment : BaseFragment<FragmentHomeBinding>(
    BindingCreator.Inflate(FragmentHomeBinding::inflate)
) {
    private val viewModel: HomeViewModel by viewModels()

    override fun fixLayout(view: View) {
        val compactView = false
        val spanCountLandscape = if (compactView) 2 else 6
        val spanCountPortrait = if (compactView) 1 else 3
        val orientation = resources.configuration.orientation
        if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
            binding?.homeBrowselist?.spanCount = spanCountLandscape
        } else {
            binding?.homeBrowselist?.spanCount = spanCountPortrait
        }
    }

    override fun onBindingCreated(binding: FragmentHomeBinding) {
        val browseAdapter = BrowseAdapter(
            dragEnabled = true,
            // al soltar el icono arrastrado se guarda el orden para las próximas veces
            onOrderChanged = { ordered ->
                context?.setKey(
                    PROVIDER_ORDER,
                    ordered.map { it.name }
                )
            }
        )
        binding.homeBrowselist.apply {
            browseAdapter.attachTo(this)
            // layoutManager = GridLayoutManager(context, 1)
            setHasFixedSize(true)
        }

        // pista de una sola vez: el reordenado se hace manteniendo pulsado el icono
        if (context?.getKey<Boolean>(PROVIDER_ORDER_HINT_SHOWN) != true) {
            context?.setKey(PROVIDER_ORDER_HINT_SHOWN, true)
            showToast(R.string.browse_drag_hint)
        }

        observe(viewModel.homeApis) { list ->
            browseAdapter.submitList(list)
        }

        activity?.fixPaddingStatusbar(binding.homeToolbar)
    }
}
