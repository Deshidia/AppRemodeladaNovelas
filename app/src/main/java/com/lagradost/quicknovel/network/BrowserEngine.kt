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
    val interactive: Boolean = true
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
