package com.example.quicknovel

import com.lagradost.quicknovel.network.CloudflareDetector
import com.lagradost.quicknovel.network.CloudflareVerdict
import org.junit.Assert.assertEquals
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
        // "Access denied … Error code 1005": lo bloquea Cloudflare, no el sitio
        assertEquals(CloudflareVerdict.BLOCKED, classify(403, body = CF_DENIED))
        assertEquals(CloudflareVerdict.BLOCKED, classify(403, body = "<title>Attention Required! | Cloudflare</title>"))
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
