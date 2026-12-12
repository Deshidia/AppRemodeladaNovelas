package com.lagradost.quicknovel.ui.mainpage

import com.lagradost.quicknovel.APIRepository
import com.lagradost.quicknovel.HeadMainPageResponse
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.mvvm.Resource
import com.lagradost.quicknovel.mvvm.safeApiCall

class MainPageRepository(val api: APIRepository) {
    suspend fun loadMainPage(
        page: Int,
        mainCategory: Int?,
        orderBy: Int?,
        tag: Int?,
    ): Resource<HeadMainPageResponse> {
        return api.loadMainPage(
            page,
            if (mainCategory != null && api.mainCategories.size > mainCategory) api.mainCategories[mainCategory].second else null,
            if (orderBy != null && api.orderBys.size > orderBy) api.orderBys[orderBy].second else null,
            if (tag != null && api.tags.size > tag) api.tags[tag].second else null
        )
    }

    /** Página de inicio con los desplegables del proveedor ([MainAPI.pageFilterGroups]). */
    suspend fun loadMainPage(
        page: Int,
        filters: Map<String, List<String>>,
    ): Resource<HeadMainPageResponse> {
        return api.loadMainPage(page, filters)
    }

    suspend fun search(query: String): Resource<List<SearchResponse>> {
        return api.search(query)
    }

    /** Búsqueda dentro de la pestaña, combinada con los desplegables elegidos. */
    suspend fun search(
        query: String,
        filters: Map<String, List<String>>,
    ): Resource<List<SearchResponse>> {
        return api.search(query, filters)
    }
}