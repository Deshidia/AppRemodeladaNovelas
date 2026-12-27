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
