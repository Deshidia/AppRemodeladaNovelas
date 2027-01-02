package com.lagradost.quicknovel.util
object CommonHeaders  {
    val useCloudflareKillerHeader = "useCloudflareKiller"
    val useIgnore500Header = "useIgnore500" to "true"
    val cloudflareKillerWaitSelectorHeader = "X-Cloudflare-Wait-Selector"

    /** Petición de una descarga, una precarga o un refresco de la biblioteca: de ella no espera nadie. */
    val cloudflareKillerBackgroundHeader = "X-Cloudflare-Background"

    /**
     * Petición de una página que el navegador sirve con `fetch()` desde su pestaña del sitio (con
     * su sesión y su huella) en cuanto la pestaña está caliente, en vez de navegar a ella. La
     * primera carga de la pestaña sí navega (ahí se resuelve el desafío de Cloudflare). Es para
     * sitios cuya página ya viene entera del servidor (NovelUpdates): la navegación completa
     * carga decenas de scripts y tarda segundos; el fetch tarda una fracción. Nunca viaja al sitio.
     */
    val cloudflareKillerFetchHeader = "X-Cloudflare-Fetch"

    /**
     * Petición cuya página, en el navegador, carga con "bloqueo ligero": se permiten los scripts,
     * estilos y peticiones del PROPIO sitio (su JavaScript corre y puede avisar de que hay un
     * navegador de verdad, como al navegar a mano) y se bloquean la publicidad y los rastreadores
     * de terceros y las imágenes, fuentes y vídeos del sitio. Para sitios con anti-scraping propio
     * que se fijan en si corre su JavaScript (FuckNovelpia). Nunca viaja al sitio.
     */
    val cloudflareKillerLiteHeader = "X-Cloudflare-Lite"

    fun ajaxHeaders(refer:String = "") =
        if(refer.isNotEmpty())
            mapOf(
                "X-Requested-With" to "XMLHttpRequest",
                "Referer" to refer,
                "Accept" to "application/json, text/javascript, */*; q=0.01"
            )
        else emptyMap()
}