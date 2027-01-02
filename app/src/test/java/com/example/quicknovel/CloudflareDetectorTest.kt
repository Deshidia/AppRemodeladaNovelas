package com.example.quicknovel

import com.lagradost.quicknovel.network.CloudflareDetector
import com.lagradost.quicknovel.network.CloudflareVerdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * La página de bloqueo de IP de FuckNovelpia es la real, acortada (medida el 2026-12-26): va
 * detrás de Cloudflare pero la escribe el sitio.
 */
class CloudflareDetectorTest {
    private companion object {
        const val IP_BLOCK = "<html><head><title>403 — IP Address Restricted</title></head><body>" +
            "<h1>403 — IP Address Restricted</h1>" +
            "<p>HTTP 403 · IP ADDRESS RESTRICTED · ANTI-SCRAPING. Requests from this specific " +
            "IP address are blocked on fucknovelpia.com. Reason for IP Block: Automated Scraping / " +
            "Bulk Content Extraction on This IP.</p><p>Status: IP ADDRESS BLOCKED</p></body></html>"

        const val CF_DENIED = "<title>Access denied | www.novelupdates.com | Cloudflare</title>" +
            "<h1>Access denied</h1><div id=\"cf-error-details\">Error code 1005</div>"

        const val CF_MANAGED = "<title>Just a moment...</title>" +
            "<script>window._cf_chl_opt={cvId:'3'}</script>" +
            "<form id=\"challenge-form\"></form>"

        /**
         * Respuesta real de Cloudflare a una petición sin navegador (scribblehub.com, 2026-01-01),
         * acortada: 403 con `cf-mitigated: challenge`. La página NO trae `challenge-form` ni
         * `challenge-running` (el widget lo monta después su script, dentro de un shadow DOM
         * cerrado): solo `_cf_chl_opt` y el título. El detector no puede depender de los ids antiguos.
         */
        const val CF_LIVE_2026 = "<!DOCTYPE html><html lang=\"en-US\"><head><title>Just a moment...</title>" +
            "<meta name=\"robots\" content=\"noindex,nofollow\"><meta http-equiv=\"refresh\" content=\"360\">" +
            "</head><body><div class=\"main-wrapper\" role=\"main\"><div class=\"main-content\">" +
            "<noscript><div class=\"h2\"><span id=\"challenge-error-text\">Enable JavaScript and " +
            "cookies to continue</span></div></noscript></div></div><script>(function(){window._cf_chl_opt = " +
            "{cType: 'interactive',cZone: 'scribblehub.com',cvId: '3'};var a = document.createElement('script');" +
            "a.src = '/cdn-cgi/challenge-platform/h/g/orchestrate/chl_page/v1?ray=a735003a1d9aa880';" +
            "document.getElementsByTagName('head')[0].appendChild(a);}());</script></body></html>"

        fun classify(
            code: Int,
            server: String? = "cloudflare",
            ray: String? = "8f1a2b3c4d5e6f7",
            mitigated: String? = null,
            body: String
        ) = CloudflareDetector.classify(code, server, ray, mitigated, null, body)
    }

    @Test
    fun fucknovelpiaIpBlockIsARejectionNotAChallenge() {
        assertEquals(CloudflareVerdict.REJECTED, classify(403, body = IP_BLOCK))
        assertEquals(CloudflareVerdict.REJECTED, classify(503, body = IP_BLOCK))
        // Aunque el sitio lo sirva él mismo, sin Cloudflare delante
        assertEquals(CloudflareVerdict.REJECTED, classify(403, server = null, ray = null, body = IP_BLOCK))
    }

    @Test
    fun cloudflareManagedChallengeIsAChallenge() {
        assertEquals(CloudflareVerdict.CHALLENGE, classify(403, body = CF_MANAGED))
        assertEquals(CloudflareVerdict.CHALLENGE, classify(403, mitigated = "challenge", body = ""))
        assertEquals(CloudflareVerdict.CHALLENGE, classify(503, body = CF_MANAGED))
    }

    /** La página de desafío real de 2026 se reconoce con y sin la cabecera `cf-mitigated`. */
    @Test
    fun liveChallengePageIsAChallenge() {
        assertEquals(CloudflareVerdict.CHALLENGE, classify(403, mitigated = "challenge", body = CF_LIVE_2026))
        assertEquals(CloudflareVerdict.CHALLENGE, classify(403, body = CF_LIVE_2026))
    }

    /**
     * Con el móvil en español el título del desafío se traduce («Un momento…», medido en un
     * Chromium real): `_cf_chl_opt` es la señal que no depende del idioma, y el título traducido
     * también cuenta.
     */
    @Test
    fun localizedChallengeTitleIsAChallenge() {
        val spanish = "<title>Un momento…</title><div>Verificación de seguridad en curso</div>" +
            "<input id=\"cf-chl-widget-dzixz_response\" name=\"cf-chl-widget-dzixz_response\">"
        // En un 403 de Cloudflare, el título traducido ya lo dice
        assertEquals(CloudflareVerdict.CHALLENGE, classify(403, body = spanish))
        // Sin Cloudflare delante, una página que se llame así es una página
        assertEquals(
            CloudflareVerdict.PASS,
            classify(403, server = "nginx", ray = null, body = spanish)
        )
        // Y con `_cf_chl_opt`, aunque el título fuera otro
        assertEquals(
            CloudflareVerdict.CHALLENGE,
            classify(403, body = "<title>Otro título</title><script>window._cf_chl_opt={cType:'managed'}</script>")
        )
        // En un 200 (el fetch() del navegador) hacen falta dos señales, como siempre
        assertEquals(CloudflareVerdict.CHALLENGE, classify(200, body = "<script>window._cf_chl_opt={}</script>" + spanish))
    }

    @Test
    fun cloudflareHardBlocksAreNotRejections() {
        // Sin código: es un rechazo de Cloudflare que el navegador sí puede superar
        assertEquals(CloudflareVerdict.BLOCKED, classify(403, body = "<title>Attention Required! | Cloudflare</title>"))
        // Regla del sitio (1020) o vetado del navegador (1010): dependen de quién pide, el navegador puede pasar
        assertEquals(
            CloudflareVerdict.BLOCKED,
            classify(403, body = "<title>Access denied | www.novelupdates.com | Cloudflare</title><div id=\"cf-error-details\">Error code: 1020</div>")
        )
        assertEquals(
            CloudflareVerdict.BLOCKED,
            classify(403, body = "<title>Access denied | example.com | Cloudflare</title><h2>error code: 1010</h2>")
        )
    }

    /** Medido en vivo el 2026-12-27: NovelUpdates responde exactamente esto a una red vetada. */
    @Test
    fun cloudflareNetworkAndIpBansAreRejections() {
        val ASN_BAN = "error code: 1005"
        assertEquals(CloudflareVerdict.REJECTED, classify(403, body = ASN_BAN))
        // El navegador sale por la misma red: no hay desafío que resolver
        assertEquals(
            CloudflareVerdict.REJECTED,
            classify(403, body = CF_DENIED) // "Access denied … Error code 1005"
        )
        assertEquals(
            CloudflareVerdict.REJECTED,
            classify(403, body = "<title>Access denied | example.com | Cloudflare</title><h2>error code: 1006</h2>")
        )
        // El límite de peticiones de Cloudflare tampoco lo quita un navegador
        assertEquals(
            CloudflareVerdict.REJECTED,
            classify(403, body = "<title>Attention Required! | Cloudflare</title><div id=\"cf-error-details\">Error code 1015</div>")
        )
        // Un capítulo normal que cite un código de error en un 2xx no es una página de error
        assertEquals(CloudflareVerdict.PASS, classify(200, body = "<title>Capítulo 5</title><p>la pantalla decía «error code: 1005»</p>"))
    }

    @Test
    fun cloudflareErrorCodeIsReadFromPlainAndHtmlErrorPages() {
        assertEquals(1005, CloudflareDetector.errorCode("error code: 1005"))
        assertEquals(1020, CloudflareDetector.errorCode("<h2>Error code 1020</h2>"))
        assertEquals(1015, CloudflareDetector.errorCode("Attention Required! | example.com - Cloudflare<br>Error code: 1015"))
        // Un capítulo que hable de errores y de años no es una página de error de Cloudflare
        assertEquals(null, CloudflareDetector.errorCode("<title>Capítulo 1</title><p>Todo fue un error de cálculo en 1984.</p>"))
        assertEquals(null, CloudflareDetector.errorCode(""))
    }

    @Test
    fun cloudflareErrorExplanationNamesTheCodeTheSiteAndWhatToDo() {
        val asn = CloudflareDetector.explainError(1005, "NovelUpdates")
        assertTrue("1005" in asn && "NovelUpdates" in asn)
        // Vetado de la RED (el proveedor del VPN o el operador), no de la app
        assertTrue(asn.contains("red", ignoreCase = true) && asn.contains("VPN", ignoreCase = true))
        val rate = CloudflareDetector.explainError(1015, "FuckNovelpia")
        assertTrue("1015" in rate && "FuckNovelpia" in rate && "insistir" in rate)
        assertTrue("error 1023" in CloudflareDetector.explainError(1023, "X"))
    }

    @Test
    fun rateLimitsAndPlainPagesAreNeverRejections() {
        assertEquals(CloudflareVerdict.PASS, classify(429, body = IP_BLOCK))
        // Un capítulo que HABLA de "anti-scraping" en un 200 es un capítulo
        assertEquals(
            CloudflareVerdict.PASS,
            classify(200, body = "<title>Capítulo 3</title><p>anti-scraping, ip address restricted…</p>")
        )
        assertEquals(CloudflareVerdict.PASS, classify(403, server = "nginx", ray = null, body = "<title>Forbidden</title>"))
    }
}
