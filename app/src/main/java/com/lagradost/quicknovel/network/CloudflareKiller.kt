package com.lagradost.quicknovel.network

import com.lagradost.quicknovel.CloudflareBlockedException
import com.lagradost.quicknovel.USER_AGENT
import com.lagradost.quicknovel.util.CommonHeaders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.jsoup.Jsoup
import java.io.IOException
import java.net.NetworkInterface
import java.net.URI
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * Puerta única de Cloudflare para toda la app.
 *
 * 1. Intenta la petición normal de OkHttp (rápida), con la sesión del navegador si la hay.
 * 2. Si Cloudflare la desafía o la rechaza, la hace el navegador real ([CloudflareBrowser]) y se
 *    devuelve su resultado como si fuera la respuesta de OkHttp. No basta con copiar la cookie
 *    cf_clearance: hay sitios (NovelUpdates) que rechazan a OkHttp por su huella aunque la lleve,
 *    o que ni siquiera desafían al navegador, así que no hay cookie que copiar.
 * 3. Si un host rechaza a OkHttp justo después de que el navegador sí pasara, durante
 *    [BROWSER_ONLY_MS] sus páginas van directas al navegador.
 * 4. Si el SITIO (no Cloudflare) responde con su propia página de bloqueo —FuckNovelpia y su
 *    "403 — IP Address Restricted"—, durante [REJECTED_MS] no se vuelve a intentar con el
 *    navegador: es el sitio el que no quiere estas peticiones y ninguna verificación lo cambia.
 *    Lo mismo una página de error de Cloudflare que vetan la red o la IP ("error code: 1005") o su
 *    límite de peticiones (1015): el navegador sale por la misma conexión y recibe lo mismo.
 * 5. Cuando el navegador acaba de pasar y OkHttp no, [browserOutperforms] se lo dice a los
 *    caminos sin interceptor (una redirección resuelta solo con su cabecera) para no gastar en
 *    vano una petición directa.
 * 6. Las peticiones directas van con la sesión del navegador y vestidas como él ([BrowserProfile]):
 *    Cloudflare desafía mucho más a un cliente que se presenta como un Chrome 90 sin idioma.
 * 7. Si el navegador no consigue la página, la petición falla con la causa ([CloudflareDetector.explainFailure]),
 *    no con la página de error del sitio.
 *
 * El navegador NUNCA enseña una ventana: el desafío se resuelve siempre en segundo plano, sin
 * que nadie tenga que hacer nada, y lo que no se supera solo ([HiddenSolve]) falla con su causa
 * en vez de interrumpir. Las peticiones de las que nadie espera (descargas, precargas, refresco de
 * la biblioteca) van marcadas como fondo ([background]) para que respeten las pausas de un sitio
 * que acaba de fallar.
 * Nunca se borran cookies: borrarlas cerraba la sesión y obligaba a verificar de nuevo.
 */
class CloudflareKiller(
    /** El cargador de imágenes: solo resuelve en secreto el desafío de una portada, y nunca sustituye respuestas por HTML. */
    private val resourcesOnly: Boolean = false,
    private val engine: BrowserEngine = CloudflareBrowser,
    private val clock: () -> Long = System::currentTimeMillis
) : Interceptor {
    companion object {
        /**
         * Tras resolver un desafío, todas las páginas del sitio se sirven por la pestaña del
         * navegador durante este tiempo. Con la sesión ya resuelta, no hay motivo de volver a
         * intentar OkHttp (que puede volver a desafiar y a pedir la verificación).
         */
        const val BROWSER_ONLY_MS = 2 * 60 * 60_000L
        private const val LEARN_WINDOW_MS = 10 * 60_000L
        private const val RESOURCE_SOLVE_COOLDOWN_MS = 5 * 60_000L
        const val REJECTED_MS = 2 * 60_000L

        private val browserOnlyUntil = ConcurrentHashMap<String, Long>()
        private val browserSuccessAt = ConcurrentHashMap<String, Long>()
        private val directSuccessAt = ConcurrentHashMap<String, Long>()
        private val resourceSolvedAt = ConcurrentHashMap<String, Long>()

        /** Host (sin "www.") → (caducidad, redes activas al ser rechazado). */
        private val rejectedHosts = ConcurrentHashMap<String, Pair<Long, String>>()

        /**
         * Hosts (sin "www.") cuyo proveedor lleva su propio flujo de verificación: aquí solo se
         * les adjunta la sesión del navegador.
         */
        val browserSessionHosts: MutableSet<String> =
            Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

        private val RESOURCE_EXTENSIONS = setOf(
            "jpg", "jpeg", "png", "gif", "webp", "avif", "svg", "ico", "css", "js", "woff",
            "woff2", "ttf", "mp3", "mp4", "epub", "pdf", "zip", "mobi"
        )

        /** Cabeceras que pone el navegador y no se pueden (o no se deben) copiar. */
        private val BROWSER_OWNED = setOf(
            "user-agent", "cookie", "host", "origin", "referer", "content-length", "connection",
            "accept-encoding", "content-type"
        )

        fun isBrowserOnly(host: String): Boolean =
            (browserOnlyUntil[host] ?: 0L) > System.currentTimeMillis()

        /**
         * Cierto cuando el navegador pasó hace menos de [LEARN_WINDOW_MS] y desde entonces OkHttp no
         * ha conseguido nada de este host: para los caminos que van SIN interceptor (la vía rápida
         * de una redirección) es la señal de no gastar una petición directa que casi seguro es un 403.
         */
        fun browserOutperforms(host: String, now: Long = System.currentTimeMillis()): Boolean {
            val browserAt = browserSuccessAt[host] ?: return false
            return now - browserAt < LEARN_WINDOW_MS && browserAt > (directSuccessAt[host] ?: 0L)
        }

        /**
         * Lo marca un camino que acaba de resolver una redirección con el navegador (el `/extnu/`
         * de NovelUpdates): desde entonces, y hasta que OkHttp vuelva a pasar, los caminos sin
         * interceptor se ahorran la petición directa que casi seguro es un 403.
         */
        fun noteBrowserSuccess(host: String, now: Long = System.currentTimeMillis()) {
            browserSuccessAt[host] = now
        }

        /** Lo marca un camino directo que acaba de pasar (p. ej. un `/extnu/` con su Location). */
        fun noteDirectSuccess(host: String, now: Long = System.currentTimeMillis()) {
            directSuccessAt[host] = now
        }

        fun resetState() {
            browserOnlyUntil.clear()
            browserSuccessAt.clear()
            directSuccessAt.clear()
            resourceSolvedAt.clear()
            rejectedHosts.clear()
        }

        /**
         * El sitio rechazó a esta red hace menos de [REJECTED_MS] y desde entonces no cambió de
         * red (Wifi ↔ datos): volver a pedir es inútil.
         */
        fun isRejected(host: String, now: Long = System.currentTimeMillis()): Boolean {
            val (until, networks) = rejectedHosts[bareHost(host)] ?: return false
            if (now > until || networks != activeNetworks()) {
                rejectedHosts.remove(bareHost(host))
                return false
            }
            return true
        }

        fun reject(host: String, now: Long = System.currentTimeMillis()) {
            rejectedHosts[bareHost(host)] = now + REJECTED_MS to activeNetworks()
        }

        /** Un mismo sitio con y sin "www.": el bloqueo es del sitio, no del subdominio. */
        private fun bareHost(host: String): String = host.lowercase().removePrefix("www.")

        /**
         * Redes con dirección IPv4 por su nombre: cambia al pasar de Wifi a datos móviles. Identifica
         * la conexión a la hora de recordar un rechazo ([reject]) o una pausa del navegador.
         */
        fun activeNetworks(): String = runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { nic -> !nic.isLoopback && nic.interfaceAddresses.any { it.address is java.net.Inet4Address } }
                .sortedBy { it.name }
                .joinToString(",") { nic -> nic.name + "=" + nic.interfaceAddresses.first { it.address is java.net.Inet4Address }.address.hostAddress }
        }.getOrDefault("")

        /** Marca de la corrutina: nadie espera sus peticiones (descarga, precarga, biblioteca). */
        private class Silent : AbstractCoroutineContextElement(Key) {
            companion object Key : CoroutineContext.Key<Silent>
        }

        private val silent = Silent()

        suspend fun inBackground(): Boolean = coroutineContext[Silent] != null

        /**
         * Descargas, precargas y refresco de la biblioteca: de ellas no espera nadie, así que
         * tienen menos margen para el desafío oculto ([HiddenSolve]) y respetan las pausas de un
         * sitio que acaba de fallar en vez de volver a intentarlo una petición tras otra.
         */
        suspend fun <T> background(block: suspend () -> T): T = withContext(silent) { block() }

        /**
         * [headers] con la marca de petición de fondo cuando la corrutina es una descarga, una
         * precarga o un refresco de la biblioteca ([background]). La pone el cliente de los
         * proveedores con Cloudflare ([MainActivity.appWithInterceptor]) en cada petición: los
         * interceptores corren en un hilo de OkHttp y no ven la corrutina, así que la marca viaja
         * en la propia petición, y ningún proveedor tiene que acordarse de ponerla. Lo que ya venga
         * en [headers] manda.
         */
        suspend fun contextHeaders(headers: Map<String, String>): Map<String, String> =
            if (inBackground() && CommonHeaders.cloudflareKillerBackgroundHeader !in headers) {
                headers + (CommonHeaders.cloudflareKillerBackgroundHeader to "1")
            } else headers

        /**
         * [headers] con la marca de petición de fondo cuando la corrutina es una descarga o una
         * precarga ([background]): los interceptores corren en un hilo de OkHttp y no ven la
         * corrutina, así que la marca viaja en la propia petición.
         */
        suspend fun backgroundHeaders(headers: Map<String, String>): Map<String, String> =
            if (inBackground()) headers + (CommonHeaders.cloudflareKillerBackgroundHeader to "1")
            else headers

        /** Destino externo de un enlace que redirige fuera del sitio (p. ej. /extnu/). */
        suspend fun resolveRedirect(url: String, referer: String?): String? =
            CloudflareBrowser.resolveRedirect(url, referer)

        /**
         * Carga [url] en el navegador hasta que [expression] devuelva un texto.
         *
         * @param needsHuman expresión JS: true cuando la web pide un captcha propio.
         * @param blocked expresión JS: true en la página con la que el sitio rechaza la petición;
         *   se abandona en el acto en vez de esperar al timeout.
         */
        suspend fun loadUntil(
            url: String,
            expression: String,
            needsHuman: String? = null,
            foreground: Boolean = true,
            blocked: String? = null
        ): String? = CloudflareBrowser.loadUntil(url, expression, needsHuman, foreground, blocked)
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val selector = original.header(CommonHeaders.cloudflareKillerWaitSelectorHeader)
            ?.takeIf { it.isNotBlank() }
        // Una descarga, una precarga o un refresco de la biblioteca: de ella no espera nadie
        val background = original.header(CommonHeaders.cloudflareKillerBackgroundHeader) == "1"
        val preferFetch = original.header(CommonHeaders.cloudflareKillerFetchHeader) == "1"
        val liteResources = original.header(CommonHeaders.cloudflareKillerLiteHeader) == "1"
        val request = original.newBuilder()
            .removeHeader(CommonHeaders.cloudflareKillerWaitSelectorHeader)
            .removeHeader(CommonHeaders.cloudflareKillerBackgroundHeader)
            .removeHeader(CommonHeaders.cloudflareKillerFetchHeader)
            .removeHeader(CommonHeaders.cloudflareKillerLiteHeader)
            .removeHeader(CommonHeaders.useCloudflareKillerHeader)
            .removeHeader(CommonHeaders.useIgnore500Header.first)
            .build()
        val host = request.url.host
        val foreground = !background

        if (isBrowserSessionHost(host)) {
            return chain.proceed(withSession(request, forceUserAgent = true, profile = true))
        }
        if (resourcesOnly || isResource(request)) return interceptResource(chain, request)

        val canUseBrowser = request.method == "GET" || request.method == "POST"
        // La petición directa, con la sesión del navegador y vestida como él (ver [BrowserProfile])
        val direct = withSession(request, profile = true)

        if (canUseBrowser && (browserOnlyUntil[host] ?: 0L) > clock() && !isRejected(host, clock())) {
            loadInBrowser(
                chain, request, selector, foreground = foreground, preferFetch = preferFetch,
                liteResources = liteResources
            )?.let { return it }
            // El navegador falló: una última directa, y si tampoco pasa, la causa de quien falló
            browserOnlyUntil.remove(host)
            return chain.proceed(direct).let { browserFailed(request.url.toString(), it) }
        }

        val response = chain.proceed(direct)
        val verdict = inspect(response)
        when (verdict) {
            CloudflareVerdict.REJECTED -> {
                reject(host, clock())
                return response
            }
            // Ya no rechaza a esta red (página normal, o un desafío que el navegador sí resuelve):
            // se olvida el rechazo y se sigue como siempre
            else -> rejectedHosts.remove(bareHost(host))
        }
        // OkHttp pasa sin navegador: mientras siga así, no hay motivo de darle la razón al navegador
        if (verdict == CloudflareVerdict.PASS && response.isSuccessful) directSuccessAt[host] = clock()

        val missingContent = verdict == CloudflareVerdict.PASS && selector != null &&
                response.isSuccessful && !hasSelector(response, selector)
        if (!canUseBrowser || (verdict == CloudflareVerdict.PASS && !missingContent)) return response

        // Se guarda la respuesta por si el navegador tampoco puede, y se libera la conexión
        val saved = buffered(response)
        if (verdict != CloudflareVerdict.PASS &&
            clock() - (browserSuccessAt[host] ?: -LEARN_WINDOW_MS) < LEARN_WINDOW_MS
        ) {
            browserOnlyUntil[host] = clock() + BROWSER_ONLY_MS
        }
        val fromBrowser = loadInBrowser(
            chain, request, selector, foreground = foreground, preferFetch = preferFetch,
            liteResources = liteResources
        ) ?: return browserFailed(request.url.toString(), saved)
        // La primera vez que el navegador pasa, las demás van por él: esperar al segundo desafío
        // para aprenderlo era volver a pedir la verificación en la carga siguiente.
        if (fromBrowser.code < 400 && verdict != CloudflareVerdict.PASS) {
            browserOnlyUntil[host] = clock() + BROWSER_ONLY_MS
        }
        return fromBrowser
    }

    private fun interceptResource(chain: Interceptor.Chain, request: Request): Response {
        val response = chain.proceed(withSession(request))
        if (inspect(response) != CloudflareVerdict.CHALLENGE) return response

        val host = request.url.host
        val last = resourceSolvedAt[host]
        if (last != null && clock() - last < RESOURCE_SOLVE_COOLDOWN_MS) return response
        resourceSolvedAt[host] = clock()

        val saved = buffered(response)
        // Sin margen de "alguien lo espera": una portada nunca es urgente
        askBrowser(chain, BrowserRequest(request.url.toString(), foreground = false))
        return chain.proceed(withSession(request)).also { saved.close() }
    }

    private fun loadInBrowser(
        chain: Interceptor.Chain,
        request: Request,
        selector: String?,
        foreground: Boolean,
        preferFetch: Boolean = false,
        liteResources: Boolean = false
    ): Response? {
        val body = request.body?.let { Buffer().also(it::writeTo).readUtf8() }
        val headers = request.headers.names()
            .filter { it.lowercase() !in BROWSER_OWNED && !it.lowercase().startsWith("sec-") }
            .associateWith { request.header(it).orEmpty() }
            .toMutableMap()
        request.body?.contentType()?.let { headers["content-type"] = it.toString() }
        request.header("Referer")?.let { headers["referer"] = it }

        val page = askBrowser(
            chain,
            BrowserRequest(
                request.url.toString(), request.method, headers, body, selector, foreground,
                preferFetch, liteResources
            )
        ) ?: return null

        if (page.code < 400) browserSuccessAt[request.url.host] = clock()
        val finalUrl = runCatching { request.newBuilder().url(page.finalUrl).build() }
            .getOrDefault(request)
        val type = "${page.contentType.substringBefore(';')}; charset=utf-8"
        return Response.Builder()
            .request(finalUrl)
            .protocol(Protocol.HTTP_1_1)
            .code(page.code)
            .message("Browser")
            .header("Content-Type", type)
            .body(page.body.toResponseBody(type.toMediaTypeOrNull()))
            .build()
    }

    /** Llama al navegador desde el hilo de OkHttp; cancelar la llamada cancela también la carga del navegador. */
    private fun askBrowser(chain: Interceptor.Chain, request: BrowserRequest): BrowserPage? =
        try {
            runBlocking {
                val job = async { engine.load(request) }
                while (!job.isCompleted) {
                    if (chain.call().isCanceled()) {
                        job.cancel()
                        break
                    }
                    withTimeoutOrNull(200) { job.join() }
                }
                job.await()
            }
        } catch (e: CancellationException) {
            throw IOException("Canceled")
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            // Una excepción que no sea IOException en un interceptor tumba la app
            null
        }

    /**
     * [response] cuando el navegador no falló; si falló, la causa dicha para quien lee en vez de la
     * página de error (que el proveedor convertiría en un "No data" sin explicación). Los proveedores
     * que ya explican sus fallos a su manera siguen haciéndolo: ellos miran [BrowserEngine.lastFailure].
     */
    private fun browserFailed(url: String, response: Response): Response {
        // Si la directa sí trajo la página, no hay nada que explicar
        val reason = if (response.isSuccessful) "" else engine.lastFailure(url)
        if (reason.isEmpty()) return response
        response.close()
        throw CloudflareBlockedException(
            CloudflareDetector.explainFailure(reason, hostName(url))
        )
    }

    private fun hostName(url: String): String = runCatching { URI(url).host ?: url }.getOrDefault(url)

    /**
     * La petición con la sesión del navegador y, con [profile], vestida como él.
     *
     * - Las cookies: las del navegador mandan (la que trae el llamador puede estar caducada).
     * - El User-Agent: cf_clearance va ligada a él, así que con la cookie se usa el del navegador.
     *   Sin ella también cuando la petición lleva el de escritorio por defecto de la app (Chrome 90,
     *   sin idioma): delante de Cloudflare es el perfil que más desafíos provoca (ver [BrowserProfile]).
     *   Un User-Agent puesto a propósito por el proveedor se respeta.
     * - El perfil: las cabeceras de navegador que falten ([BrowserProfile.missing]), solo en páginas.
     */
    private fun withSession(
        request: Request,
        forceUserAgent: Boolean = false,
        profile: Boolean = false
    ): Request {
        val jar = cookieMap(engine.cookies(request.url.toString()))
        val own = cookieMap(request.header("Cookie"))
        val cookies = own + jar
        val builder = request.newBuilder()
        if (cookies.isNotEmpty()) {
            builder.header("Cookie", cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
        }
        // Sin UA propio OkHttp se anunciaría como "okhttp"
        val ownUa = request.header("User-Agent")
        if (forceUserAgent || "cf_clearance" in cookies || ownUa == null || ownUa == USER_AGENT) {
            builder.header("User-Agent", engine.userAgent())
        }
        if (profile) {
            val sent = request.headers.names().associateWith { request.header(it).orEmpty() }
            BrowserProfile.missing(
                request.url.toString(), request.method, builder.build().header("User-Agent"),
                engine.acceptLanguage(), sent
            ).forEach { (name, value) -> builder.header(name, value) }
        }
        return builder.build()
    }

    private fun cookieMap(raw: String?): Map<String, String> =
        raw.orEmpty().split(';').mapNotNull {
            val key = it.substringBefore('=').trim()
            val value = it.substringAfter('=', "").trim()
            if (key.isEmpty() || value.isEmpty()) null else key to value
        }.toMap()

    private fun inspect(response: Response): CloudflareVerdict {
        val type = response.header("Content-Type").orEmpty()
        // No leer una muestra de binarios: solo HTML/texto pueden ser un intersticial
        val textual = type.isEmpty() || "text" in type || "html" in type
        val sample = if (textual) {
            runCatching { response.peekBody(64 * 1024L).string() }.getOrDefault("")
        } else ""
        return CloudflareDetector.classify(
            response.code,
            response.header("server"),
            response.header("cf-ray"),
            response.header("cf-mitigated"),
            response.header("location"),
            sample
        )
    }

    private fun hasSelector(response: Response, selector: String): Boolean = runCatching {
        Jsoup.parse(response.peekBody(1024 * 1024L).string()).selectFirst(selector) != null
    }.getOrDefault(false)

    private fun buffered(response: Response): Response {
        val copy = response.peekBody(512 * 1024L)
        response.close()
        return response.newBuilder().body(copy).build()
    }

    private fun isResource(request: Request): Boolean =
        request.url.encodedPath.substringAfterLast('/').substringAfterLast('.', "")
            .lowercase() in RESOURCE_EXTENSIONS ||
                request.header("Accept")?.startsWith("image/") == true

    private fun isBrowserSessionHost(host: String): Boolean {
        val bare = host.lowercase().removePrefix("www.")
        return browserSessionHosts.any { bare == it || bare.endsWith(".$it") }
    }
}
