package com.lagradost.quicknovel.network

import java.net.URI

/**
 * Las cabeceras con las que un navegador real pide una página, para que las peticiones directas de
 * OkHttp se presenten como el navegador que resuelve los desafíos de Cloudflare ([CloudflareBrowser]).
 *
 * Por qué importa (medido contra Cloudflare el 2026-01, misma IP y mismo sitio): una petición con
 * el perfil completo de un navegador moderno recibe un desafío `managed`, que el WebView oculto
 * supera solo; una petición incompleta (un User-Agent viejo, sin idioma, sin las cabeceras de
 * navegador) recibe uno `interactive`, que exige marcar una casilla y nunca se supera solo. Las
 * peticiones de OkHttp salían con el perfil más pobre de todos: el User-Agent de escritorio por
 * defecto de la app, Chrome 90, y nada más.
 *
 * Es la "réplica" del CloudflareKiller anterior a diciembre de 2026: nunca pisa una cabecera que
 * el proveedor haya puesto a propósito; solo completa las que faltan.
 */
object BrowserProfile {
    /** Lo que un navegador pide al navegar a una página. */
    const val DOCUMENT_ACCEPT =
        "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng," +
            "*/*;q=0.8,application/signed-exchange;v=b3;q=0.7"

    private val CHROME_MAJOR = Regex("""Chrome/(\d+)""")

    /**
     * Las cabeceras de navegador que le faltan a una petición.
     *
     * @param userAgent el que finalmente envía la petición (los Client Hints tienen que decir lo mismo)
     * @param acceptLanguage el del sistema, como el navegador
     */
    fun missing(
        url: String,
        method: String,
        userAgent: String?,
        acceptLanguage: String,
        headers: Map<String, String>
    ): Map<String, String> {
        val have = headers.mapKeys { it.key.lowercase() }
        val accept = have["accept"]
        // Una petición de datos (AJAX, JSON) no va como una navegación: así la manda un navegador
        val isFetch = "x-requested-with" in have ||
            (accept != null && "text/html" !in accept && accept.trim() != "*/*")
        val add = LinkedHashMap<String, String>()

        if (accept == null) add["Accept"] = if (isFetch) "*/*" else DOCUMENT_ACCEPT
        if ("accept-language" !in have && acceptLanguage.isNotBlank()) add["Accept-Language"] = acceptLanguage

        if (isFetch) {
            if ("sec-fetch-mode" !in have) add["Sec-Fetch-Mode"] = "cors"
            if ("sec-fetch-dest" !in have) add["Sec-Fetch-Dest"] = "empty"
        } else {
            if ("upgrade-insecure-requests" !in have) add["Upgrade-Insecure-Requests"] = "1"
            if ("sec-fetch-mode" !in have) add["Sec-Fetch-Mode"] = "navigate"
            if ("sec-fetch-dest" !in have) add["Sec-Fetch-Dest"] = "document"
            if (method == "GET" && "sec-fetch-user" !in have) add["Sec-Fetch-User"] = "?1"
        }
        if ("sec-fetch-site" !in have) add["Sec-Fetch-Site"] = fetchSite(url, have["referer"])
        // Chrome manda las tres pistas de baja entropía juntas: se completa cada una que falte
        clientHints(userAgent).forEach { (name, value) -> if (name !in have) add[name] = value }
        return add
    }

    /**
     * Los Client Hints de baja entropía que Chrome envía siempre, coherentes con [userAgent] (la
     * marca de Android WebView se sustituye por la de Chrome, como en [BrowserIdentity]). Vacío si
     * el User-Agent no es de Chrome: no se inventan pistas falsas.
     */
    fun clientHints(userAgent: String?): Map<String, String> {
        val ua = userAgent ?: return emptyMap()
        val major = CHROME_MAJOR.find(ua)?.groupValues?.getOrNull(1) ?: return emptyMap()
        val platform = when {
            "Android" in ua -> "Android"
            "Windows" in ua -> "Windows"
            "Mac OS X" in ua -> "macOS"
            "Linux" in ua -> "Linux"
            else -> null
        }
        val out = LinkedHashMap<String, String>()
        out["sec-ch-ua"] = "\"Google Chrome\";v=\"$major\", \"Chromium\";v=\"$major\", \"Not_A Brand\";v=\"24\""
        out["sec-ch-ua-mobile"] = if ("Mobile" in ua) "?1" else "?0"
        if (platform != null) out["sec-ch-ua-platform"] = "\"$platform\""
        return out
    }

    /** `Sec-Fetch-Site`: desde dónde llega el navegador a [url] según su Referer. */
    fun fetchSite(url: String, referer: String?): String {
        val site = hostOf(url) ?: return "none"
        val from = referer?.let(::hostOf) ?: return "none"
        val bare = site.removePrefix("www.")
        val fromBare = from.removePrefix("www.")
        return when {
            from == site -> "same-origin"
            fromBare == bare -> "same-site"
            else -> "cross-site"
        }
    }

    private fun hostOf(url: String): String? = runCatching { URI(url).host?.lowercase() }.getOrNull()
}
