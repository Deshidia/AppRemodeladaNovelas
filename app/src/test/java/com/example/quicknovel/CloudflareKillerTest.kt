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
        // 1ª: aprende que el navegador pasa; 2ª: confirma el rechazo; 3ª y 4ª: sin OkHttp
        assertEquals(2, server.seen.size)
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
