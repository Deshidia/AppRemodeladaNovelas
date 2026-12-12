package com.lagradost.quicknovel.util

/**
 * Reparación de URLs de portada guardadas por la app durante la migración de la
 * CDN de imágenes de FuckNovelpia (dic 2026).
 *
 * Qué pasó: la CDN (`img.kfcok.net` en la web principal,
 * `assets.raw-fucknovelpia.com` en la hermana de raws) dejó de servir
 * `covers/<hash>/cover.webp` — 404 medido 2026-12-13; hoy responde `cover.jpg`
 * y `cover_thumb.jpg`. La web lo tapa con el `onerror` del `<img>`, que la app
 * no ejecuta. El proveedor antiguo guardaba `og:image` TAL CUAL en las tarjetas
 * que la app persiste (ResultCached de historial/marcadores, registro de la
 * biblioteca), así que toda novela abierta o guardada en esa ventana quedó con
 * la URL muerta grabada.
 *
 * Por qué no se cura solo: abrir la ficha desde HISTORIAL o BIBLIOTECA usa la
 * tarjeta guardada ([com.lagradost.quicknovel.ui.result.ResultViewModel.initState])
 * y NO vuelve a llamar a load() del proveedor — con el proveedor ya arreglado,
 * esas pantallas seguían mostrando la portada vacía para siempre. Las fichas
 * abiertas desde búsqueda sí refrescan y sanearon su tarjeta, pero las de
 * historial/biblioteca no.
 *
 * [repair] reescribe esas URLs al thumb (`covers/<hash>/cover_thumb.jpg`), la
 * única variante garantizada para cada hash: es la que usan TODOS los listados
 * del sitio (y el destino del onerror de sus imágenes). Es una operación pura de
 * texto, sin red y sin dependencias: si la URL no encaja en el patrón conocido
 * (otro proveedor, el logo del sitio, un thumb ya sano, `cover.jpg` vivo, una
 * ruta ajena a las CDNs) se devuelve intacta, y con null entra null sale null.
 */
object PosterUrlRepair {

    /** `covers/<hash>/cover.webp` en cualquiera de las dos CDNs, con query opcional. */
    private val DEAD_FULL_COVER = Regex(
        pattern = "^(https?://(?:img\\.kfcok\\.net|assets\\.raw-fucknovelpia\\.com)/covers/[0-9a-fA-F]+/)cover\\.webp(\\?.*)?$",
        options = setOf(RegexOption.IGNORE_CASE),
    )

    /**
     * Devuelve la URL de portada reparada, o la original si no encaja en el
     * patrón de la URL muerta. Null-safe.
     */
    fun repair(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return DEAD_FULL_COVER.replace(url) { match ->
            match.groupValues[1] + "cover_thumb.jpg" + match.groupValues[2]
        }
    }
}
