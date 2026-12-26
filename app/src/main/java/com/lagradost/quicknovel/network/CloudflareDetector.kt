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

/** Lógica pura de detección, sin dependencias de Android para poder probarla en la JVM. */
object CloudflareDetector {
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
            return if (cloudflare) CloudflareVerdict.BLOCKED else CloudflareVerdict.PASS
        }
        // En un 2xx se exigen DOS señales: las páginas normales llevan scripts /cdn-cgi/
        return if (challengeTitle && (hard || "/cdn-cgi/challenge-platform/h/" in body)) {
            CloudflareVerdict.CHALLENGE
        } else CloudflareVerdict.PASS
    }
}
