package com.example.quicknovel

import com.lagradost.quicknovel.CloudflareBlockedException
import com.lagradost.quicknovel.USER_AGENT
import com.lagradost.quicknovel.network.BrowserEngine
import com.lagradost.quicknovel.network.BrowserProfile
import com.lagradost.quicknovel.network.CloudflareDetector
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
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CloudflareKillerTest {
    private class FakeBrowser(
        var page: BrowserPage? = BrowserPage(200, "<p>real</p>", URL),
        var ua: String = "BrowserUA",
        var lang: String = "",
        var failure: String = ""
    ) : BrowserEngine {
        val requests = mutableListOf<BrowserRequest>()
        var cookie: String? = null
        override fun userAgent() = ua
        override fun acceptLanguage() = lang
        override fun lastFailure(url: String) = failure
        override fun cookies(url: String) = cookie
        override suspend fun load(request: BrowserRequest): BrowserPage? {
            requests += request
            return page
        }
    }

    private class Server(var code: Int, var body: String = "", var headers: Map<String, String> = emptyMap()) :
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
        const val CHROME_MOBILE =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.135 Mobile Safari/537.36"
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
        assertFalse(browser.requests.single().foreground)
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
    fun backgroundRequestsAreNotForeground() {
        val browser = FakeBrowser()
        val server = Server(403, "", MITIGATED)
        val request = Request.Builder().url(URL)
            .header(CommonHeaders.cloudflareKillerBackgroundHeader, "1").build()
        assertEquals(200 to "<p>real</p>", call(browser, server, request))
        assertFalse(browser.requests.single().foreground)
        // La marca es para CloudflareKiller: no viaja hasta el sitio
        assertEquals(null, server.seen.single().header(CommonHeaders.cloudflareKillerBackgroundHeader))
    }

    @Test
    fun backgroundRequestsOfABrowserOnlyHostAreSilentToo() {
        val browser = FakeBrowser()
        val server = Server(403, "denied", CLOUDFLARE)
        repeat(2) { call(browser, server) }
        assertTrue(browser.requests.last().foreground)
        val request = Request.Builder().url(URL)
            .header(CommonHeaders.cloudflareKillerBackgroundHeader, "1").build()
        assertEquals(200, call(browser, server, request).first)
        assertFalse(browser.requests.last().foreground)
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

    /**
     * No hay ventana para nadie: lo que distingue una petición de la interfaz (una ficha, una
     * búsqueda, el capítulo del lector) de una descarga, una precarga o el refresco de la
     * biblioteca es solo si alguien la espera ([BrowserRequest.foreground]), que decide el margen
     * del desafío oculto y las pausas.
     */
    @Test
    fun interfaceRequestsAreForegroundAndBackgroundOnesAreNot() {
        val browser = FakeBrowser()
        call(browser, Server(403, "", MITIGATED))
        assertTrue(browser.requests.single().foreground)
        val download = Request.Builder().url(URL)
            .header(CommonHeaders.cloudflareKillerBackgroundHeader, "1").build()
        call(browser, Server(403, "", MITIGATED), download)
        assertFalse(browser.requests.last().foreground)
    }

    /** Las portadas y los estáticos se resuelven ocultos, sin margen de "alguien espera". */
    @Test
    fun resourcesAreNeverForeground() {
        val browser = FakeBrowser()
        val image = Request.Builder().url("https://cdn.novelupdates.com/a.jpg").build()
        call(browser, Server(403, "", MITIGATED), image, resourcesOnly = true)
        assertFalse(browser.requests.single().foreground)
    }

    /**
     * Las marcas de la corrutina viajan en la petición: así el refresco silencioso de la
     * biblioteca, la descarga o la precarga de CUALQUIER proveedor (también los que no se acuerdan
     * de marcar sus peticiones) se trata como fondo.
     */
    @Test
    fun contextHeadersCarryTheBackgroundMark() = runBlocking {
        val plain = mapOf("accept" to "text/html")
        assertEquals(plain, CloudflareKiller.contextHeaders(plain))
        val downloaded = CloudflareKiller.background { CloudflareKiller.contextHeaders(plain) }
        assertEquals("1", downloaded[CommonHeaders.cloudflareKillerBackgroundHeader])
        assertEquals("text/html", downloaded["accept"])
        // Lo que ya viene marcado por el llamador manda (FuckNovelpia marca a mano sus precargas)
        val explicit = mapOf("accept" to "text/html", CommonHeaders.cloudflareKillerBackgroundHeader to "1")
        assertEquals(explicit, CloudflareKiller.contextHeaders(explicit))
        assertEquals(explicit, CloudflareKiller.background { CloudflareKiller.contextHeaders(explicit) })
    }

    // ------------------------------------------------------------------ vestida como el navegador

    /** El User-Agent de escritorio por defecto de la app (Chrome 90) se cambia por el del navegador. */
    @Test
    fun theDefaultDesktopUserAgentIsReplacedByTheBrowsers() {
        val browser = FakeBrowser(ua = CHROME_MOBILE, lang = "es-ES,en-US;q=0.9,en;q=0.8")
        val server = Server(200, "ok")
        call(browser, server, Request.Builder().url(URL).header("User-Agent", USER_AGENT).build())
        val sent = server.seen.single()
        assertEquals(CHROME_MOBILE, sent.header("User-Agent"))
        // Y con él, el perfil completo de un navegador
        assertEquals(BrowserProfile.DOCUMENT_ACCEPT, sent.header("Accept"))
        assertEquals("es-ES,en-US;q=0.9,en;q=0.8", sent.header("Accept-Language"))
        assertEquals("\"Google Chrome\";v=\"131\", \"Chromium\";v=\"131\", \"Not_A Brand\";v=\"24\"", sent.header("sec-ch-ua"))
        assertEquals("?1", sent.header("sec-ch-ua-mobile"))
        assertEquals("\"Android\"", sent.header("sec-ch-ua-platform"))
        assertEquals("1", sent.header("Upgrade-Insecure-Requests"))
        assertEquals("navigate", sent.header("Sec-Fetch-Mode"))
        assertEquals("document", sent.header("Sec-Fetch-Dest"))
        assertEquals("?1", sent.header("Sec-Fetch-User"))
        assertEquals("none", sent.header("Sec-Fetch-Site"))
    }

    /** Un User-Agent puesto a propósito por el proveedor se respeta, y las pistas van con él. */
    @Test
    fun aProviderUserAgentIsRespected() {
        val browser = FakeBrowser(ua = CHROME_MOBILE)
        val server = Server(200, "ok")
        val desktop = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        call(browser, server, Request.Builder().url(URL).header("User-Agent", desktop).build())
        val sent = server.seen.single()
        assertEquals(desktop, sent.header("User-Agent"))
        assertEquals("\"Windows\"", sent.header("sec-ch-ua-platform"))
        assertEquals("?0", sent.header("sec-ch-ua-mobile"))
    }

    /** Una petición de datos (AJAX) no va como una navegación. */
    @Test
    fun aDataRequestIsNotDressedAsANavigation() {
        val browser = FakeBrowser(ua = CHROME_MOBILE, lang = "es-ES")
        val server = Server(200, "{}")
        val ajax = Request.Builder().url(URL)
            .header("User-Agent", USER_AGENT)
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Accept", "application/json, text/javascript, */*; q=0.01")
            .header("Referer", URL).build()
        call(browser, server, ajax)
        val sent = server.seen.single()
        assertEquals("application/json, text/javascript, */*; q=0.01", sent.header("Accept"))
        assertEquals(null, sent.header("Upgrade-Insecure-Requests"))
        assertEquals(null, sent.header("Sec-Fetch-User"))
        assertEquals("cors", sent.header("Sec-Fetch-Mode"))
        assertEquals("empty", sent.header("Sec-Fetch-Dest"))
        assertEquals("same-origin", sent.header("Sec-Fetch-Site"))
        assertEquals("es-ES", sent.header("Accept-Language"))
    }

    /** Lo que el proveedor ya pone (su idioma, sus pistas) no se pisa. */
    @Test
    fun headersSetByTheProviderAreNeverOverridden() {
        val browser = FakeBrowser(ua = CHROME_MOBILE, lang = "es-ES")
        val server = Server(200, "ok")
        call(browser, server, Request.Builder().url(URL)
            .header("User-Agent", USER_AGENT)
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("sec-ch-ua", "\"Chromium\";v=\"99\"").build())
        val sent = server.seen.single()
        assertEquals("en-US,en;q=0.9", sent.header("Accept-Language"))
        assertEquals("\"Chromium\";v=\"99\"", sent.header("sec-ch-ua"))
    }

    // ------------------------------------------------------------------ la causa del fallo

    /**
     * Si el navegador no consigue la página, la petición falla con la causa dicha para quien lee:
     * con la página de error del sitio, el proveedor solo habría dicho "No data".
     */
    @Test
    fun aBrowserFailureRaisesItsCause() {
        val browser = FakeBrowser(page = null, failure = CloudflareDetector.NEEDS_PERSON)
        try {
            call(browser, Server(403, "", MITIGATED))
            org.junit.Assert.fail("tenía que fallar")
        } catch (e: CloudflareBlockedException) {
            assertTrue(e.message!!.contains("casilla"))
            assertTrue(e.message!!.contains("novelupdates.com"))
        }
    }

    /** Pero si la petición directa sí trajo la página (el sitio dejó de desafiar), se devuelve sin más. */
    @Test
    fun aDirectSuccessAfterABrowserFailureIsReturned() {
        val browser = FakeBrowser()
        val server = Server(403, "", MITIGATED)
        // El navegador pasa: desde entonces el sitio se sirve por él
        repeat(2) { assertEquals(200, call(browser, server).first) }
        // Ahora el navegador falla... pero la directa ya pasa (el sitio dejó de desafiar)
        browser.page = null
        browser.failure = CloudflareDetector.UNSOLVED
        server.code = 200
        server.body = "direct ok"
        server.headers = emptyMap()
        assertEquals(200 to "direct ok", call(browser, server))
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
