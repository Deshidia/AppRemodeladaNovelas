package com.lagradost.quicknovel.network

/** Petición que [CloudflareKiller] delega en un navegador real. */
data class BrowserRequest(
    val url: String,
    val method: String = "GET",
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    /** Selector CSS que debe existir para dar la página por cargada. */
    val selector: String? = null,
    /** ¿Se puede enseñar una ventana si Cloudflare pide una persona? */
    val interactive: Boolean = true,
    /**
     * Servir la página con `fetch()` desde la pestaña del sitio en cuanto esté caliente, en vez de
     * navegar a ella. Con la pestaña fría se navega igual (ahí se resuelve el desafío). Si el
     * fetch recibe un desafío, se vuelve a la navegación.
     */
    val preferFetch: Boolean = false,
    /** La página carga en el navegador con bloqueo ligero de recursos (ver [CommonHeaders.cloudflareKillerLiteHeader]). */
    val liteResources: Boolean = false
)

data class BrowserPage(
    val code: Int,
    val body: String,
    val finalUrl: String,
    val contentType: String = "text/html"
)

/** Lo que [CloudflareKiller] necesita del sistema. La implementación real es [CloudflareBrowser]. */
interface BrowserEngine {
    fun userAgent(): String
    fun cookies(url: String): String?

    /** null si el navegador no consiguió la página. */
    suspend fun load(request: BrowserRequest): BrowserPage?
}
