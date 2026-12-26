package com.lagradost.quicknovel.util
object CommonHeaders  {
    val useCloudflareKillerHeader = "useCloudflareKiller"
    val useIgnore500Header = "useIgnore500" to "true"
    val cloudflareKillerWaitSelectorHeader = "X-Cloudflare-Wait-Selector"

    /** Petición de una descarga o una precarga: CloudflareKiller no le enseña una ventana a nadie. */
    val cloudflareKillerBackgroundHeader = "X-Cloudflare-Background"

    fun ajaxHeaders(refer:String = "") =
        if(refer.isNotEmpty())
            mapOf(
                "X-Requested-With" to "XMLHttpRequest",
                "Referer" to refer,
                "Accept" to "application/json, text/javascript, */*; q=0.01"
            )
        else emptyMap()
}