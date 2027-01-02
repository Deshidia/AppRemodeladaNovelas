package com.lagradost.quicknovel.network

enum class CloudflareVerdict {
    /** Respuesta normal (incluye 404, 500, límites de tasa...). */
    PASS,

    /** Intersticial de Cloudflare: hace falta un navegador. */
    CHALLENGE,

    /** 403/503 de Cloudflare sin desafío (p. ej. huella TLS de OkHttp rechazada). */
    BLOCKED,

    /**
     * El SITIO rechaza a esta red con una página suya (anti-scraping, "IP Address Restricted"):
     * no es un desafío de Cloudflare y ni el navegador ni una ventana lo quitan.
     */
    REJECTED
}

/**
 * Lógica pura de detección, sin dependencias de Android para poder probarla en la JVM.
 */
object CloudflareDetector {
    /**
     * Causas de un fallo del navegador ([com.lagradost.quicknovel.network.CloudflareBrowser.lastFailure]);
     * [explainFailure] las convierte en un mensaje útil para quien lee.
     */
    /** Cloudflare pide una persona (desafío `interactive`, que exige marcar la casilla de Turnstile, o el captcha propio del sitio). */
    const val NEEDS_PERSON = "requiere verificación manual"

    /** El desafío no se superó solo en el margen de [HiddenSolve], ni recargando, o el sitio lo repite. */
    const val UNSOLVED = "no se pudo superar la verificación"

    /** Cloudflare rechazó esta conexión con una de sus páginas de bloqueo ("Attention Required", "Access denied"). */
    const val BLOCKED = "Cloudflare ha bloqueado esta petición"

    /** Página de error de Cloudflare con código; va seguida del código (1005, 1015…), que dice qué hacer. */
    const val CLOUDFLARE_ERROR = "error de Cloudflare "

    /** El WebView no pudo cargar la página por la red; va seguida del error de Chromium. */
    const val NETWORK_ERROR = "error de red: "

    // Títulos EXACTOS de los intersticiales: una novela puede llamarse "Just a Moment" o empezar
    // un capítulo con "Un momento…", y eso no puede abrir un navegador.
    private val challengeTitles = setOf(
        "just a moment...", "un momento...", "un momento…", "one moment, please...",
        "checking your browser before accessing"
    )
    private val hardMarkers = listOf(
        "_cf_chl_opt", "cf-browser-verification", "id=\"challenge-form\"", "id=\"challenge-running\""
    )

    /** Páginas con las que un sitio avisa de que ha bloqueado la IP: no hay nada que resolver. */
    private val rejectedMarkers = listOf(
        "ip address restricted", "anti-scraping", "ip address blocked", "ip has been blocked",
        "your access to this site has been limited"
    )
    private val TITLE = Regex("<title[^>]*>([^<]*)</title>", RegexOption.IGNORE_CASE)

    /** El código en una página de error de Cloudflare: "error code: 1005" en texto plano o "Error code 1020" en su HTML. */
    private val ERROR_CODE = Regex("error code:?\\s*(\\d{4})", RegexOption.IGNORE_CASE)

    /** Código del error de Cloudflare en [bodySample], si la página es una de las suyas. */
    fun errorCode(bodySample: String): Int? =
        ERROR_CODE.find(bodySample)?.groupValues?.get(1)?.toIntOrNull()

    /**
     * Qué significa una página de error de Cloudflare, dicho para quien lee
     * (https://developers.cloudflare.com/support/troubleshooting/http-status-codes/cloudflare-1xxx-errors/).
     */
    fun explainError(code: Int, site: String): String = when (code) {
        1005 -> "Cloudflare denegó el acceso a $site (error 1005): el sitio vetó la red por la que sale " +
            "esta conexión (el proveedor del VPN o el operador), no a la app. Cambia de servidor VPN, " +
            "desconéctalo o usa otra red."
        1006, 1007, 1008 -> "Cloudflare denegó el acceso a $site (error $code): el sitio vetó esta " +
            "dirección IP. Cambia de servidor VPN, desconéctalo o usa otra red."
        1010 -> "Cloudflare denegó el acceso a $site (error 1010): el sitio rechaza la identificación " +
            "de este navegador."
        1015 -> "Cloudflare limitó las peticiones a $site (error 1015): demasiadas en poco tiempo. " +
            "Espera un rato antes de volver; insistir alarga el bloqueo."
        1020 -> "Cloudflare denegó el acceso a $site (error 1020): una regla del sitio prohíbe esta " +
            "petición. Prueba desde otra red u otro servidor VPN."
        else -> "Cloudflare denegó el acceso a $site (error $code). Vuelve a intentarlo más tarde " +
            "o cambia de red."
    }

    /**
     * Por qué [CloudflareKiller] no consiguió una página de [site], dicho para quien lee: [reason]
     * es la causa que dejó el navegador ([lastFailure]).
     */
    fun explainFailure(reason: String, site: String): String {
        val name = site.lowercase().removePrefix("www.").ifEmpty { site }
        return when {
            reason.startsWith(CLOUDFLARE_ERROR) ->
                reason.substringAfter(CLOUDFLARE_ERROR).toIntOrNull()?.let { explainError(it, name) }
                    ?: "$name no respondió (error de Cloudflare). Vuelve a intentarlo más tarde."
            reason == BLOCKED ->
                "Cloudflare rechazó la conexión a $name. Si usas VPN, cambia de servidor o " +
                    "desconéctalo; en otra red suele volver a responder."
            reason == NEEDS_PERSON ->
                "$name pide una verificación de Cloudflare que exige marcar una casilla, y la app no " +
                    "puede hacerla por ti. Suele depender de la red: cambia de red o de servidor VPN " +
                    "y vuelve a intentarlo."
            reason == UNSOLVED ->
                "$name no superó la verificación de Cloudflare en segundo plano. Vuelve a intentarlo " +
                    "en unos segundos; si sigue igual, cambia de red o desconecta el VPN."
            reason.startsWith(NETWORK_ERROR) ->
                "No se pudo conectar con $name desde el navegador integrado " +
                    "(${reason.substringAfter(NETWORK_ERROR)}). Revisa la conexión y vuelve a intentarlo."
            reason.isEmpty() -> "$name no respondió. Vuelve a intentarlo en unos segundos."
            else -> "$name no terminó de cargar ($reason). Vuelve a intentarlo en unos segundos."
        }
    }

    /** ¿La página con la que el sitio avisa de que ha bloqueado a quien pide? Nada que resolver. */
    fun isRejection(bodySample: String): Boolean {
        val body = bodySample.lowercase()
        return rejectedMarkers.any { it in body }
    }

    fun classify(
        code: Int,
        server: String?,
        cfRay: String?,
        cfMitigated: String?,
        location: String?,
        bodySample: String
    ): CloudflareVerdict {
        if (cfMitigated?.contains("challenge", true) == true) return CloudflareVerdict.CHALLENGE
        if (location?.contains("/cdn-cgi/challenge", true) == true) return CloudflareVerdict.CHALLENGE

        val body = bodySample.lowercase()
        val title = TITLE.find(body)?.groupValues?.get(1)?.trim().orEmpty()
        val challengeTitle = title in challengeTitles
        val hard = hardMarkers.any { it in body }
        val cloudflare = cfRay != null || server?.contains("cloudflare", true) == true

        if (code == 403 || code == 503 || code == 429) {
            if (hard || (challengeTitle && cloudflare)) return CloudflareVerdict.CHALLENGE
            // Un 429 sin desafío es un límite de tasa: un navegador no lo arregla
            if (code == 429) return CloudflareVerdict.PASS
            // El rechazo propio del sitio manda sobre "es Cloudflare": delante está, pero la
            // página la ha escrito el sitio y devuelve la misma a cualquier navegador
            if (isRejection(body)) return CloudflareVerdict.REJECTED
            // Vetados de Cloudflare por red o por IP (1000–1008, 1012) y su límite de peticiones
            // (1015): el navegador sale por la misma dirección y recibe lo mismo; abrirlo era
            // solo una espera más y un "no respondió" sin causa. Los demás (1010, 1020) dependen
            // del navegador, que sí puede pasar
            errorCode(bodySample)?.let { cf ->
                return when (cf) {
                    in 1000..1008, 1012, 1015 -> CloudflareVerdict.REJECTED
                    else -> if (cloudflare) CloudflareVerdict.BLOCKED else CloudflareVerdict.PASS
                }
            }
            return if (cloudflare) CloudflareVerdict.BLOCKED else CloudflareVerdict.PASS
        }
        // En un 2xx se exigen DOS señales: las páginas normales llevan scripts /cdn-cgi/
        return if (challengeTitle && (hard || "/cdn-cgi/challenge-platform/h/" in body)) {
            CloudflareVerdict.CHALLENGE
        } else CloudflareVerdict.PASS
    }
}
