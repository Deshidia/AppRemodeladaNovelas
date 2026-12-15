package com.lagradost.quicknovel.ui.home

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import com.lagradost.quicknovel.CommonActivity.activity
import com.lagradost.quicknovel.DataStore.getKey
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.PROVIDER_ORDER
import com.lagradost.quicknovel.util.Apis
import com.lagradost.quicknovel.util.Apis.Companion.getApiProviderLangSettings

class HomeViewModel : ViewModel() {
    val homeApis: LiveData<List<MainAPI>> by lazy {
        MutableLiveData(
            let {
                val langs = getApiProviderLangSettings()
                val apis = Apis.apis.filter { api -> api.hasMainPage && (langs.contains(api.lang)) }

                // Orden personalizado: el usuario puede arrastrar los iconos en Explorar y el
                // orden queda guardado. Los proveedores nuevos o reactivados (que no están en
                // el orden guardado) se añaden al final en su posición por defecto, y los
                // guardados que ya no existan se ignoran.
                val savedOrder = activity?.getKey<List<String>>(PROVIDER_ORDER).orEmpty()
                if (savedOrder.isEmpty()) {
                    apis
                } else {
                    val byName = apis.associateBy { it.name }
                    val ordered = savedOrder.mapNotNull { byName[it] }
                    val missing = apis.filter { api -> ordered.none { it.name == api.name } }
                    ordered + missing
                }
            }
        )
    }
}
