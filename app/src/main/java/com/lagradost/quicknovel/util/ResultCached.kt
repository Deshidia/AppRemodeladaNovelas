package com.lagradost.quicknovel.util

import com.lagradost.quicknovel.BaseApplication.Companion.getKey
import com.lagradost.quicknovel.EPUB_CURRENT_POSITION
import com.lagradost.quicknovel.RESULT_BOOKMARK
import com.lagradost.quicknovel.ui.UiImage
import com.lagradost.quicknovel.ui.img

data class ResultCached(
    val source : String,
    val name: String,
    val apiName : String,
    val id : Int,
    val author : String?,
    val poster: String?,
    val tags : List<String>?,
    val rating : Int?,
    val totalChapters : Int,
    val cachedTime : Long, // milliseconds
    val synopsis : String? = null,
    /** Título original de la fuente (sin traducir), para poder buscar la novela en otros
     * proveedores sin tener que cargar su ficha. Null si no se tradujo o es una entrada antigua. */
    val originalName : String? = null
) {
    /**
     * La tarjeta pudo guardarse durante la migración de la CDN de FuckNovelpia con
     * `covers/<hash>/cover.webp`, que la CDN dejó de servir (404). Reparar AQUÍ, en el
     * getter que consumen todos los listados, sanea la biblioteca entera (grid y lista
     * compacta de AnyAdapter, preview de selección de DownloadFragment y cualquier
     * pantalla futura que pinte [ResultCached.image]) sin tocar cada llamador.
     * [PosterUrlRepair] es una operación pura de texto: si la URL no es de esa CDN
     * queda intacta.
     */
    val image : UiImage? get() = img(PosterUrlRepair.repair(poster))

    override fun hashCode(): Int {
        return id
    }
    val currentTotalChapters:Int get() = (
            getKey(RESULT_BOOKMARK, this.id.toString()) as? ResultCached
            )?.totalChapters ?: totalChapters
    val lastChapterRead:Int get() = getKey<Int>(EPUB_CURRENT_POSITION, this.name)?.let{it+1}?:0
}