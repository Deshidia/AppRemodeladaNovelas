package com.example.quicknovel

import com.lagradost.nicehttp.NiceFile
import com.lagradost.nicehttp.NiceResponse
import com.lagradost.nicehttp.Requests
import com.lagradost.nicehttp.ResponseParser
import com.lagradost.quicknovel.network.BrowserEngine
import com.lagradost.quicknovel.network.BrowserPage
import com.lagradost.quicknovel.network.BrowserRequest
import com.lagradost.quicknovel.network.CloudflareKiller
import com.lagradost.quicknovel.util.CommonHeaders
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * El cliente real de los proveedores con Cloudflare ([Requests] + [CloudflareKiller], como
 * `MainActivity.appWithInterceptor`) lleva en CADA petición la marca de fondo de la corrutina que
 * la hace. Es lo que faltaba: solo tres proveedores marcaban sus peticiones de fondo, y el refresco
 * silencioso de la biblioteca —que recarga la ficha de todas las novelas— trataba las de los otros
 * diecinueve como si alguien las estuviera esperando.
 */
class CloudflareContextPropagationTest {
    private class FakeBrowser : BrowserEngine {
        val requests = mutableListOf<BrowserRequest>()
        override fun userAgent() = "BrowserUA"
        override fun cookies(url: String): String? = null
        override suspend fun load(request: BrowserRequest): BrowserPage {
            requests += request
            return BrowserPage(200, "<p>real</p>", request.url)
        }
    }

    /** Siempre devuelve el desafío de Cloudflare: toda petición acaba en el navegador. */
    private class Server : Interceptor {
        val seen = mutableListOf<Request>()
        override fun intercept(chain: Interceptor.Chain): Response {
            seen += chain.request()
            return Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(403).message("x")
                .header("server", "cloudflare").header("cf-mitigated", "challenge")
                .body("".toResponseBody()).build()
        }
    }

    /** El mismo cliente que `MainActivity.appWithInterceptor`. */
    private fun client(browser: FakeBrowser, server: Server): Requests =
        object : Requests(
            baseClient = OkHttpClient.Builder()
                .addInterceptor(CloudflareKiller(engine = browser))
                .addInterceptor(server)
                .build(),
            responseParser = null
        ) {
            override suspend fun custom(
                method: String,
                url: String,
                headers: Map<String, String>,
                referer: String?,
                params: Map<String, String>,
                cookies: Map<String, String>,
                data: Map<String, String>?,
                files: List<NiceFile>?,
                json: Any?,
                requestBody: RequestBody?,
                allowRedirects: Boolean,
                cacheTime: Int,
                cacheUnit: TimeUnit,
                timeout: Long,
                interceptor: Interceptor?,
                verify: Boolean,
                responseParser: ResponseParser?
            ): NiceResponse = super.custom(
                method, url, CloudflareKiller.contextHeaders(headers), referer, params, cookies,
                data, files, json, requestBody, allowRedirects, cacheTime, cacheUnit, timeout,
                interceptor, verify, responseParser
            )
        }

    private companion object {
        // Ranobes: un proveedor con Cloudflare que NO marca sus peticiones a mano
        const val RANOBES = "https://ranobes.net/novel/x/"
        const val NU = "https://www.novelupdates.com/series/x/"
    }

    @Before
    fun reset() {
        CloudflareKiller.resetState()
        // Otra prueba registra ranobes.net como "de sesión de navegador" (que no pasa por el
        // navegador) y ese registro no es estado del interceptor: aquí estorbaría
        CloudflareKiller.browserSessionHosts.clear()
    }

    /**
     * El refresco silencioso de la biblioteca (`getNewTotalChapters` → `api.load` dentro de
     * [CloudflareKiller.background]) de un proveedor que no marca nada: es una petición de fondo.
     */
    @Test
    fun libraryRefreshOfAnUnmarkedProviderIsBackground() = runBlocking {
        val browser = FakeBrowser()
        val app = client(browser, Server())
        assertEquals(200, CloudflareKiller.background { app.get(RANOBES) }.code)
        assertFalse(browser.requests.single().foreground)
    }

    /** Lo que alguien está esperando (la ficha, la búsqueda, el capítulo del lector). */
    @Test
    fun interfaceRequestIsForeground() = runBlocking {
        val browser = FakeBrowser()
        val app = client(browser, Server())
        assertEquals(200, app.get(NU).code)
        assertTrue(browser.requests.single().foreground)
    }

    /** Una petición de fondo dentro de otra de la interfaz (la precarga del lector) sigue siendo fondo. */
    @Test
    fun backgroundInsideAForegroundLoadStaysBackground() = runBlocking {
        val browser = FakeBrowser()
        val app = client(browser, Server())
        assertEquals(200, CloudflareKiller.background { app.get(NU) }.code)
        assertFalse(browser.requests.single().foreground)
    }

    /** Las marcas son para CloudflareKiller: el sitio nunca las recibe. */
    @Test
    fun marksNeverReachTheSite() = runBlocking {
        val browser = FakeBrowser()
        val server = Server()
        val app = client(browser, server)
        CloudflareKiller.background { app.get(NU) }
        assertEquals(null, server.seen.single().header(CommonHeaders.cloudflareKillerBackgroundHeader))
    }
}
