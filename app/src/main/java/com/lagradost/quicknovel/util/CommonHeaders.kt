package com.lagradost.quicknovel.util
object CommonHeaders  {
    val useCloudflareKillerHeader = "useCloudflareKiller"
    val useIgnore500Header = "useIgnore500" to "true"
    val cloudflareKillerWaitSelectorHeader = "X-Cloudflare-Wait-Selector"
    val cloudflareKillerWaitScriptHeader = "X-Cloudflare-Wait-Script"

    /**
     * Sonda sin bypass: pide a [com.lagradost.quicknovel.network.CloudflareKiller] que NO
     * arranque su WebView desacoplado si la petición recibe un challenge; se le devuelve la
     * respuesta del challenge tal cual para que el llamador aplique su propio respaldo
     * (p. ej. el WebView montado en ventana de BackgroundWebView, donde Turnstile sí pasa).
     */
    val cloudflareKillerNoBypassHeader = "X-Cloudflare-No-Bypass"

    fun ajaxHeaders(refer:String = "") =
        if(refer.isNotEmpty())
            mapOf(
                "X-Requested-With" to "XMLHttpRequest",
                "Referer" to refer,
                "Accept" to "application/json, text/javascript, */*; q=0.01"
            )
        else emptyMap()
}