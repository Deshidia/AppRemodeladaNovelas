package com.example.quicknovel

import com.lagradost.quicknovel.network.BrowserEngine
import com.lagradost.quicknovel.network.BrowserPage
import com.lagradost.quicknovel.network.BrowserRequest
import com.lagradost.quicknovel.network.CloudflareKiller
import com.lagradost.quicknovel.util.CommonHeaders
import okhttp3.FormBody
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CloudflareKillerTest {
    private class FakeBrowser(var page: BrowserPage? = BrowserPage(200, "<p>real</p>", URL)) : BrowserEngine {
        val requests = mutableListOf<BrowserRequest>()
        var cookie: String? = null
        override fun userAgent() = "BrowserUA"
        override fun cookies(url: String) = cookie
        override suspend fun load(request: BrowserRequest): BrowserPage? {
            requests += request
            return page
        }
    }

    private class Server(var code: Int, var body: String = "", val headers: Map<String, String> = emptyMap()) :
        Interceptor {
        val seen = mutableListOf<Request>()
        override fun intercept(chain: Interceptor.Chain): Response {
            seen += chain.request()
            val builder = Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(code).message("x").body(body.toResponseBody())
            headers.forEach { builder.header(it.key, it.value) }
            return builder.build()
        }
    }

    private companion object {
        const val URL = "https://www.novelupdates.com/series/x/"
        val CLOUDFLARE = mapOf("server" to "cloudflare")
        val MITIGATED = mapOf("server" to "cloudflare", "cf-mitigated" to "challenge")
    }

    @Before
    fun reset() = CloudflareKiller.resetState()

    private fun call(
        browser: FakeBrowser,
        server: Server,
        request: Request = Request.Builder().url(URL).build(),
        resourcesOnly: Boolean = false
    ): Pair<Int, String> {
        val client = OkHttpClient.Builder()
            .addInterceptor(CloudflareKiller(resourcesOnly, browser))
            .addInterceptor(server)
            .build()
        return client.newCall(request).execute().use { it.code to it.body!!.string() }
    }

    @Test
    fun normalPageNeverTouchesTheBrowser() {
        val browser = FakeBrowser()
        assertEquals(200 to "ok", call(browser, Server(200, "ok", CLOUDFLARE)))
        assertTrue(browser.requests.isEmpty())
    }

    @Test
    fun challengeIsSolvedByTheBrowser() {
        val browser = FakeBrowser()
        assertEquals(200 to "<p>real</p>", call(browser, Server(403, "", MITIGATED)))
        assertEquals(1, browser.requests.size)
    }

    @Test
    fun hostThatRejectsOkHttpGoesStraightToTheBrowser() {
        val browser = FakeBrowser()
        val server = Server(403, "denied", CLOUDFLARE)
        repeat(4) { assertEquals(200, call(browser, server).first) }
        // 1ª: OkHttp no pasa y el navegador sí; desde entonces (2ª-4ª) ni se intenta OkHttp
        assertEquals(1, server.seen.size)
        assertEquals(4, browser.requests.size)
    }

    @Test
    fun novelTextIsNotAChallenge() {
        val browser = FakeBrowser()
        val chapter = "<title>Capítulo 3</title><p>Un momento… just a moment, checking your browser</p>"
        val series = "<title>Just a Moment - Novel Updates</title>" +
                "<script src=\"/cdn-cgi/challenge-platform/scripts/jsd/main.js\"></script>"
        call(browser, Server(200, chapter, CLOUDFLARE))
        call(browser, Server(200, series, CLOUDFLARE))
        assertTrue(browser.requests.isEmpty())
    }

    @Test
    fun rateLimitAndForeignForbiddenDoNotOpenTheBrowser() {
        val browser = FakeBrowser()
        assertEquals(429, call(browser, Server(429, "slow down", CLOUDFLARE)).first)
        assertEquals(403, call(browser, Server(403, "forbidden", mapOf("server" to "nginx"))).first)
        assertTrue(browser.requests.isEmpty())
    }

    @Test
    fun originalResponseSurvivesABrowserFailure() {
        val browser = FakeBrowser(page = null)
        assertEquals(403 to "denied", call(browser, Server(403, "denied", CLOUDFLARE)))
    }

    @Test
    fun browserOnlyHostFailingAsksTheBrowserOnlyOnce() {
        val browser = FakeBrowser()
        val server = Server(403, "denied", CLOUDFLARE)
        repeat(2) { call(browser, server) }
        browser.page = null
        val before = browser.requests.size
        assertEquals(403, call(browser, server).first)
        assertEquals(before + 1, browser.requests.size)
    }

    @Test
    fun postKeepsItsBody() {
        val browser = FakeBrowser()
        val post = Request.Builder().url(URL).header("x-requested-with", "XMLHttpRequest")
            .post(FormBody.Builder().add("action", "nd_getchapters").build()).build()
        call(browser, Server(403, "", MITIGATED), post)
        val sent = browser.requests.single()
        assertEquals("POST", sent.method)
        assertEquals("action=nd_getchapters", sent.body)
        assertEquals("XMLHttpRequest", sent.headers["x-requested-with"])
        assertTrue(sent.headers["content-type"]!!.startsWith("application/x-www-form-urlencoded"))
    }

    @Test
    fun imagesNeverGetAWindow() {
        val browser = FakeBrowser()
        val image = Request.Builder().url("https://cdn.novelupdates.com/a.jpg").build()
        call(browser, Server(403, "", CLOUDFLARE), image, resourcesOnly = true)
        assertTrue(browser.requests.isEmpty())
        repeat(3) { call(browser, Server(403, "", MITIGATED), image, resourcesOnly = true) }
        assertEquals(1, browser.requests.size)
        assertFalse(browser.requests.single().interactive)
    }

    @Test
    fun siteRejectionNeverOpensTheBrowser() {
        val browser = FakeBrowser()
        // La página con la que FuckNovelpia bloquea una IP: va detrás de Cloudflare, pero la
        // escribe el sitio y llega igual a cualquier navegador
        val block = "<title>403 — IP Address Restricted</title>" +
            "<h1>403 — IP Address Restricted</h1>" +
            "<p>HTTP 403 · IP ADDRESS RESTRICTED · ANTI-SCRAPING. " +
            "Requests from this specific IP address are blocked on fucknovelpia.com.</p>"
        val server = Server(403, block, mapOf("server" to "cloudflare", "cf-ray" to "8f1"))
        assertEquals(403 to block, call(browser, server))
        // Mientras sigue rechazando no hay ni WebView ni ventana: solo la petición, y su respuesta
        assertEquals(403 to block, call(browser, server))
        assertTrue(browser.requests.isEmpty())
        assertEquals(2, server.seen.size)
    }

    @Test
    fun rejectionIsForgottenWhenTheSiteStopsRejecting() {
        val browser = FakeBrowser()
        val block = "<title>403 — IP Address Restricted</title><p>IP ADDRESS RESTRICTED · ANTI-SCRAPING</p>"
        assertEquals(403, call(browser, Server(403, block, CLOUDFLARE)).first)
        assertTrue(browser.requests.isEmpty())
        // El sitio levanta el bloqueo y Cloudflare pide la verificación: se resuelve como siempre
        assertEquals(200 to "<p>real</p>", call(browser, Server(403, "", MITIGATED)))
        assertEquals(1, browser.requests.size)
    }

    /**
     * Medido en vivo el 2026-12-27 con una red vetada: NovelUpdates responde 403 en texto plano.
     * Antes se tomaba por desafío: WebView, una espera de 10–16 s y un "no respondió" sin causa.
     */
    @Test
    fun cloudflareAsnBanNeverOpensTheBrowser() {
        val browser = FakeBrowser()
        val server = Server(403, "error code: 1005", CLOUDFLARE)
        repeat(3) { assertEquals(403 to "error code: 1005", call(browser, server)) }
        assertTrue(browser.requests.isEmpty())
        // Tres peticiones y tres respuestas: ni ventana ni espera, y el host queda marcado
        assertEquals(3, server.seen.size)
        assertTrue(CloudflareKiller.isRejected("www.novelupdates.com"))
    }

    @Test
    fun browserVictoryIsRememberedForThePathsWithoutInterceptor() {
        val browser = FakeBrowser()
        val host = "www.novelupdates.com"
        assertFalse(CloudflareKiller.browserOutperforms(host))
        // OkHttp no pasa y el navegador sí
        assertEquals(200, call(browser, Server(403, "denied", CLOUDFLARE)).first)
        assertTrue(CloudflareKiller.browserOutperforms(host))
        // Un camino directo que pasa (p. ej. el /extnu/ con su Location) ya no tiene
        // motivo de evitar las peticiones directas
        CloudflareKiller.noteDirectSuccess(host)
        assertFalse(CloudflareKiller.browserOutperforms(host))
    }

    /** La redirección de un /extnu/ se resuelve fuera del interceptor: también deja su marca. */
    @Test
    fun redirectPathsRememberWhoPassed() {
        val host = "www.novelupdates.com"
        assertFalse(CloudflareKiller.browserOutperforms(host))
        CloudflareKiller.noteBrowserSuccess(host)
        assertTrue(CloudflareKiller.browserOutperforms(host))
        CloudflareKiller.noteDirectSuccess(host)
        assertFalse(CloudflareKiller.browserOutperforms(host))
    }

    /** Un mismo sitio con y sin "www.": el bloqueo es del sitio. */
    @Test
    fun rejectionIgnoresTheWww() {
        CloudflareKiller.reject("www.fucknovelpia.com")
        assertTrue(CloudflareKiller.isRejected("fucknovelpia.com"))
    }

    @Test
    fun backgroundRequestsNeverOpenAWindow() {
        val browser = FakeBrowser()
        val server = Server(403, "", MITIGATED)
        val request = Request.Builder().url(URL)
            .header(CommonHeaders.cloudflareKillerBackgroundHeader, "1").build()
        assertEquals(200 to "<p>real</p>", call(browser, server, request))
        assertFalse(browser.requests.single().interactive)
        // La marca es para CloudflareKiller: no viaja hasta el sitio
        assertEquals(null, server.seen.single().header(CommonHeaders.cloudflareKillerBackgroundHeader))
    }

    @Test
    fun backgroundRequestsOfABrowserOnlyHostAreSilentToo() {
        val browser = FakeBrowser()
        val server = Server(403, "denied", CLOUDFLARE)
        repeat(2) { call(browser, server) }
        assertTrue(browser.requests.last().interactive)
        val request = Request.Builder().url(URL)
            .header(CommonHeaders.cloudflareKillerBackgroundHeader, "1").build()
        assertEquals(200, call(browser, server, request).first)
        assertFalse(browser.requests.last().interactive)
    }

    /** La marca de "fetch preferido" es para el navegador: nunca viaja hasta el sitio. */
    @Test
    fun fetchPreferredFlagReachesTheBrowserAndNeverTheSite() {
        val browser = FakeBrowser()
        val server = Server(403, "", MITIGATED)
        val request = Request.Builder().url(URL)
            .header(CommonHeaders.cloudflareKillerFetchHeader, "1")
            .header("accept-language", "es-ES,es;q=0.9").build()
        assertEquals(200, call(browser, server, request).first)
        assertTrue(browser.requests.single().preferFetch)
        assertEquals("es-ES,es;q=0.9", browser.requests.single().headers["accept-language"])
        assertEquals(null, server.seen.single().header(CommonHeaders.cloudflareKillerFetchHeader))
        // Sin la marca, la página se pide como siempre (navegación completa)
        val plain = FakeBrowser()
        call(plain, Server(403, "", MITIGATED), Request.Builder().url("https://other.example/x/").build())
        assertFalse(plain.requests.single().preferFetch)
    }

    /** La marca de "bloqueo ligero" es para el navegador: nunca viaja hasta el sitio. */
    @Test
    fun liteResourceFlagReachesTheBrowserAndNeverTheSite() {
        val browser = FakeBrowser()
        val server = Server(403, "", MITIGATED)
        val request = Request.Builder().url("https://fucknovelpia.com/chapter.php?id=1")
            .header(CommonHeaders.cloudflareKillerLiteHeader, "1").build()
        assertEquals(200, call(browser, server, request).first)
        assertTrue(browser.requests.single().liteResources)
        assertEquals(null, server.seen.single().header(CommonHeaders.cloudflareKillerLiteHeader))
    }

    @Test
    fun requestsFromTheInterfaceCanAskForAWindow() {
        val browser = FakeBrowser()
        call(browser, Server(403, "", MITIGATED))
        assertTrue(browser.requests.single().interactive)
    }

    @Test
    fun sessionHostsAlwaysUseTheBrowserUserAgent() {
        CloudflareKiller.browserSessionHosts.add("ranobes.net")
        val server = Server(200, "ok")
        val request = Request.Builder().url("https://ranobes.net/").header("User-Agent", "desktop").build()
        call(FakeBrowser(), server, request)
        assertEquals("BrowserUA", server.seen.single().header("User-Agent"))
    }

    @Test
    fun browserCookieWinsOverStaleOneAndUserAgentMatches() {
        val browser = FakeBrowser().apply { cookie = "cf_clearance=new; wordpress_logged_in_a=me" }
        val server = Server(200, "ok")
        val request = Request.Builder().url(URL).header("User-Agent", "old")
            .header("Cookie", "cf_clearance=old; extra=1")
            .header(CommonHeaders.useCloudflareKillerHeader, "true").build()
        call(browser, server, request)
        val sent = server.seen.single()
        val cookies = sent.header("Cookie")!!
        assertTrue("cf_clearance=new" in cookies && "extra=1" in cookies && "wordpress_logged_in_a=me" in cookies)
        assertEquals("BrowserUA", sent.header("User-Agent"))
        assertEquals(null, sent.header(CommonHeaders.useCloudflareKillerHeader))
    }
}
