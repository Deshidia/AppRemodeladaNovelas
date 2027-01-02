package com.example.quicknovel

import com.lagradost.quicknovel.network.BrowserProfile
import com.lagradost.quicknovel.network.CloudflareDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * El perfil con el que OkHttp se presenta como el navegador. Medido contra Cloudflare (2026-01,
 * misma IP y sitio): con él el desafío es `managed` (supera solo el WebView oculto); sin él,
 * `interactive` (casilla obligatoria).
 */
class BrowserProfileTest {
    private companion object {
        const val CHROME_MOBILE =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.135 Mobile Safari/537.36"
        const val CHROME_DESKTOP =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        const val URL = "https://www.scribblehub.com/series/1/x/"
        const val LANG = "es-ES,en-US;q=0.9,en;q=0.8"
    }

    @Test
    fun aBareRequestGetsTheWholeBrowserProfile() {
        val add = BrowserProfile.missing(URL, "GET", CHROME_MOBILE, LANG, mapOf("user-agent" to CHROME_MOBILE))
        assertEquals(BrowserProfile.DOCUMENT_ACCEPT, add["Accept"])
        assertEquals(LANG, add["Accept-Language"])
        assertEquals("1", add["Upgrade-Insecure-Requests"])
        assertEquals("navigate", add["Sec-Fetch-Mode"])
        assertEquals("document", add["Sec-Fetch-Dest"])
        assertEquals("?1", add["Sec-Fetch-User"])
        assertEquals("none", add["Sec-Fetch-Site"])
        assertEquals("\"Google Chrome\";v=\"131\", \"Chromium\";v=\"131\", \"Not_A Brand\";v=\"24\"", add["sec-ch-ua"])
        assertEquals("?1", add["sec-ch-ua-mobile"])
        assertEquals("\"Android\"", add["sec-ch-ua-platform"])
    }

    @Test
    fun aPostIsANavigationWithoutTheUserMark() {
        val add = BrowserProfile.missing(URL, "POST", CHROME_MOBILE, LANG, emptyMap())
        assertEquals("navigate", add["Sec-Fetch-Mode"])
        assertEquals(null, add["Sec-Fetch-User"])
    }

    @Test
    fun aDataRequestGoesAsFetch() {
        val ajax = mapOf("accept" to "application/json, text/javascript, */*; q=0.01", "x-requested-with" to "XMLHttpRequest")
        val add = BrowserProfile.missing(URL, "POST", CHROME_MOBILE, LANG, ajax)
        assertEquals(null, add["Accept"])
        assertEquals(null, add["Upgrade-Insecure-Requests"])
        assertEquals(null, add["Sec-Fetch-User"])
        assertEquals("cors", add["Sec-Fetch-Mode"])
        assertEquals("empty", add["Sec-Fetch-Dest"])
        // También por el Accept, sin X-Requested-With
        val json = BrowserProfile.missing(URL, "GET", CHROME_MOBILE, LANG, mapOf("accept" to "application/json"))
        assertEquals("cors", json["Sec-Fetch-Mode"])
        assertEquals("empty", json["Sec-Fetch-Dest"])
        // Un Accept de todo vale para una página
        val star = BrowserProfile.missing(URL, "GET", CHROME_MOBILE, LANG, mapOf("accept" to "*/*"))
        assertEquals("navigate", star["Sec-Fetch-Mode"])
    }

    @Test
    fun nothingAlreadyThereIsRepeated() {
        val have = mapOf(
            "Accept" to "text/html", "accept-language" to "en", "sec-fetch-mode" to "navigate",
            "sec-fetch-dest" to "document", "sec-fetch-site" to "same-origin", "sec-ch-ua" to "\"Chromium\";v=\"99\"",
            "upgrade-insecure-requests" to "1"
        )
        val add = BrowserProfile.missing(URL, "GET", CHROME_MOBILE, LANG, have)
        assertEquals(setOf("sec-ch-ua-mobile", "sec-ch-ua-platform", "Sec-Fetch-User"), add.keys)
    }

    @Test
    fun clientHintsFollowTheUserAgentAndAreNeverInvented() {
        assertEquals(emptyMap<String, String>(), BrowserProfile.clientHints(null))
        assertEquals(emptyMap<String, String>(), BrowserProfile.clientHints("BrowserUA"))
        assertEquals("\"Windows\"", BrowserProfile.clientHints(CHROME_DESKTOP)["sec-ch-ua-platform"])
        assertEquals("?0", BrowserProfile.clientHints(CHROME_DESKTOP)["sec-ch-ua-mobile"])
        assertTrue(BrowserProfile.clientHints(CHROME_DESKTOP)["sec-ch-ua"]!!.contains("v=\"120\""))
    }

    @Test
    fun fetchSiteFollowsTheReferer() {
        assertEquals("none", BrowserProfile.fetchSite(URL, null))
        assertEquals("same-origin", BrowserProfile.fetchSite(URL, URL))
        assertEquals("same-site", BrowserProfile.fetchSite(URL, "https://scribblehub.com/home"))
        assertEquals("cross-site", BrowserProfile.fetchSite(URL, "https://novelupdates.com/x"))
    }

    @Test
    fun failuresAreExplainedForTheReader() {
        val site = "www.scribblehub.com"
        val person = CloudflareDetector.explainFailure(CloudflareDetector.NEEDS_PERSON, site)
        assertTrue(person.contains("scribblehub.com") && person.contains("casilla") && person.contains("VPN"))
        val unsolved = CloudflareDetector.explainFailure(CloudflareDetector.UNSOLVED, site)
        assertTrue(unsolved.contains("no superó"))
        val blocked = CloudflareDetector.explainFailure(CloudflareDetector.BLOCKED, site)
        assertTrue(blocked.contains("rechazó"))
        assertTrue(CloudflareDetector.explainFailure(CloudflareDetector.CLOUDFLARE_ERROR + "1005", site).contains("1005"))
        val net = CloudflareDetector.explainFailure(CloudflareDetector.NETWORK_ERROR + "ERR_NAME_NOT_RESOLVED", site)
        assertTrue(net.contains("ERR_NAME_NOT_RESOLVED") && net.contains("No se pudo conectar"))
        val generic = CloudflareDetector.explainFailure("la página no terminó de cargar", site)
        assertTrue(generic.contains("no terminó de cargar"))
        assertFalse(CloudflareDetector.explainFailure("", site).isEmpty())
    }
}
