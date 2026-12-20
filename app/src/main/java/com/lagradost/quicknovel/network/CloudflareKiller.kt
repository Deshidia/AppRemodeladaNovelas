package com.lagradost.quicknovel.network

import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebSettings
import androidx.annotation.AnyThread
import com.lagradost.nicehttp.Requests.Companion.await
import com.lagradost.quicknovel.BaseApplication.Companion.context
import com.lagradost.quicknovel.MainActivity.Companion.app
import com.lagradost.quicknovel.USER_AGENT
import com.lagradost.quicknovel.network.utils.CookiesUtils.clearCookiesForHost
import com.lagradost.quicknovel.network.utils.CookiesUtils.getAllCookiesForUrl
import com.lagradost.quicknovel.network.utils.CookiesUtils.toCookieString
import com.lagradost.quicknovel.util.CommonHeaders
import org.jsoup.Jsoup
import java.net.URI
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Interceptor designed to bypass Cloudflare and Turnstile protections.
 * It detects challenges and uses a hidden WebView to solve them and capture the resulting session.
 */
@AnyThread
class CloudflareKiller : Interceptor {
    companion object {
        const val TAG = "CloudflareKiller"
        private val mutex = Mutex() // Ensures only one bypass runs at a time

        /** Intentos del bypass por WebView; los managed challenges suelen pasar a la 2ª evaluación. */
        const val BYPASS_ATTEMPTS = 3

        /** Pausa entre intentos del bypass (crece con el intento: 800 ms, 1,6 s, ...): arrancar
         * otra sesión de Turnstile sin dejar reposar unos instantes suele repetir el mismo
         * resultado. */
        const val BYPASS_RETRY_DELAY_MS = 800L

        /** Tope del bypass en el WebView montado en pantalla ([BackgroundWebView]). */
        const val BYPASS_BG_TIMEOUT_SECONDS = 40L

        /** Espera máxima por un hueco del WebView en pantalla (compartido con fichas y /extnu/). */
        const val BYPASS_BG_LOCK_SECONDS = 12L

        /**
         * User-Agent con el que se ganó el cf_clearance de cada host. Cloudflare LIGA la
         * clearance al UA que resolvió el challenge: replicar con otro UA invalida la cookie
         * y devuelve un challenge nuevo. Antes se tomaba WebViewResolver.webViewUserAgent, que
         * cualquier otro WebView del proceso (otros proveedores) sobreescribe con su UA: el
         * resultado era que la réplica fallaba intermitentemente "sin motivo" según qué
         * WebView hubiera corrido último.
         */
        val hostUserAgent = ConcurrentHashMap<String, String>()

        /**
         * Hosts (sin "www.") cuyo proveedor resuelve las verificaciones en su propio WebView.
         * Para ellos este interceptor solo adjunta la sesión del navegador: nunca borra
         * cookies ni abre otro WebView, o destruiría la clearance que la persona acaba de ganar.
         */
        val browserSessionHosts: MutableSet<String> =
            Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    }

    /*//this is used to testing
    init {
        CookieManager.getInstance().removeAllCookies(null)
    }
    */
    /** In-memory cache for cookies associated with each host*/
    val savedCookies = ConcurrentHashMap<String, Map<String, String>>()

    override fun intercept(chain: Interceptor.Chain): Response = runBlocking {
        val request = chain.request()
        val url = request.url.toString()
        val host = request.url.host

        // --- Portado del oficial QuickNovel: selector/script opcional para esperar el contenido ---
        val selectorToWait = request.header(CommonHeaders.cloudflareKillerWaitSelectorHeader)
        val scriptToWait = request.header(CommonHeaders.cloudflareKillerWaitScriptHeader)
        val cleanRequest = request.newBuilder()
            .removeHeader(CommonHeaders.cloudflareKillerWaitSelectorHeader)
            .removeHeader(CommonHeaders.cloudflareKillerWaitScriptHeader)
            .build()

        if (isBrowserSessionHost(host)) {
            val builder = cleanRequest.newBuilder()
            // El mismo UA que usa el WebView: la clearance va ligada a él. Si lo ganó el
            // BackgroundWebView, ese UA es el chromeizado y está en hostUserAgent (del host o,
            // para un subdominio como cdn.<sitio>, el de su dominio padre).
            context?.let {
                builder.header(
                    "User-Agent",
                    hostUserAgent[host] ?: hostUserAgent[host.substringAfter('.')]
                        ?: WebSettings.getDefaultUserAgent(it)
                )
            }
            CookieManager.getInstance().getCookie(url)?.let { builder.header("Cookie", it) }
            return@runBlocking chain.proceed(builder.build())
        }

        // If we already have cookies in CookieManager, use them
        val initialCookies = savedCookies[host] ?: getAllCookiesForUrl(url)
        if (initialCookies.containsKey("cf_clearance")) {
            val response = proceed(cleanRequest, initialCookies)
            if (!looksLikeCloudflareChallenge(response, selectorToWait)) return@runBlocking response

            // If the saved cookies still trigger a challenge, they are expired/invalid
            response.close()
            clearCookiesForHost(request.url)
            savedCookies.remove(host)
        }

        // try the request normally. Only invoke WebView bypass when
        // the response actually looks like a Cloudflare challenge
        val initialResponse = chain.proceed(cleanRequest)
        if (!looksLikeCloudflareChallenge(initialResponse, selectorToWait)) return@runBlocking initialResponse
        initialResponse.close()

        // Bypass needed. Locked section to prevent multiple WebViews from opening
        mutex.withLock {
            val currentCookies = savedCookies[host] ?: getAllCookiesForUrl(url)
            if (currentCookies.containsKey("cf_clearance")) {
                val response = proceed(cleanRequest, currentCookies)
                if (!looksLikeCloudflareChallenge(response, selectorToWait)) return@runBlocking response

                response.close()
                clearCookiesForHost(request.url)
                savedCookies.remove(host)
            }

            Log.d(TAG, "Resolving Cloudflare for $host...")
            val bypassResponse = bypassCloudflare(cleanRequest, selectorToWait, scriptToWait)

            if (bypassResponse != null) {
                if (!looksLikeCloudflareChallenge(bypassResponse, selectorToWait)) {
                    Log.d(TAG, "Succeeded bypassing cloudflare: ${request.url}")
                    return@runBlocking bypassResponse
                }
                bypassResponse.close()
            }
        }

        // Último intento. Si el bypass ganó cf_clearance (aunque su réplica se hubiera
        // seguido considerando challenge), la usamos: salir aquí SIN cookies repite el
        // 403 del challenge y tira por tierra el WebView entero.
        val finalCookies = savedCookies[host] ?: getAllCookiesForUrl(url)
        if (finalCookies.containsKey("cf_clearance")) {
            return@runBlocking proceed(cleanRequest, finalCookies)
        }
        return@runBlocking chain.proceed(cleanRequest)
    }

    /**
     * ¿[host] (o su dominio padre) se verifica en el WebView? Incluye los subdominios: las
     * portadas de NovelUpdates salen de cdn.novelupdates.com, y como TODAS las imágenes de la
     * app pasan por este interceptor, si ese host no contaba como "de navegador" un desafío a
     * una portada llegaba al camino de limpieza y borraba las cookies de TODO el dominio
     * (la cf_clearance recién ganada y la sesión de login), obligando a verificar otra vez.
     */
    private fun isBrowserSessionHost(host: String): Boolean {
        val bare = host.lowercase().removePrefix("www.")
        return browserSessionHosts.any { bare == it || bare.endsWith(".$it") }
    }

    private fun looksLikeCloudflareChallenge(response: Response, selectorToWait: String? = null): Boolean {
        val hasCloudflareHeaders =
            response.header("cf-ray") != null ||
                    response.header("server")?.contains("cloudflare", ignoreCase = true) == true

        // Cloudflare marca sus challenges explícitamente con "cf-mitigated: challenge"
        // (es como distingue chapter.php: 403 con esa cabecera, sin texto en el cuerpo).
        // Es la señal autoritativa: decide sola, sin mirar el cuerpo.
        val isMitigatedChallenge = response.header("cf-mitigated")
            ?.contains("challenge", ignoreCase = true) == true
        if (isMitigatedChallenge) return true

        // Read a small sample of the body to check for challenge scripts.
        val bodySample = runCatching {
            response.peekBody(1024 * 10).string().lowercase()
        }.getOrDefault("")

        // Marcadores FUERTES: solo aparecen en intersticiales reales de Cloudflare.
        val isChallengeBody = bodySample.contains("cf-browser-verification") ||
                bodySample.contains("checking your browser") ||
                bodySample.contains("just a moment") ||
                bodySample.contains("one moment...") ||
                bodySample.contains("un momento…")

        // "/cdn-cgi/" NO es un marcador de challenge por sí solo: Cloudflare inyecta
        // snippets legítimos ("/cdn-cgi/challenge-platform/scripts/jsd/main.js") al FINAL
        // de las páginas NORMALES de los sitios que protege (medido en fucknovelpia.com:
        // index.php, search.php y las fichas llevan ese tail; una página pequeña vista ya
        // descomprimida puede meterlo en los primeros 10 KB de peekBody). Tratarlo como
        // challenge en un 200 descartaba respuestas correctas tras un bypass exitoso y
        // borraba las cf_clearance recién ganadas, forzando otro WebView en cada carga.
        // Solo sirve como evidencia de apoyo en códigos de error, donde las cabeceras
        // ya suelen acusar a Cloudflare.
        val isCdnCgiBody = bodySample.contains("/cdn-cgi/")

        // --- Portado del oficial QuickNovel: si se pide esperar un selector, se considera
        // challenge mientras el selector no exista en el cuerpo (hasta 500 KB) ---
        if (!selectorToWait.isNullOrBlank()) {
            val fullBody = runCatching {
                response.peekBody(1024 * 500).string()
            }.getOrDefault("")
            val isFound = runCatching {
                Jsoup.parse(fullBody).selectFirst(selectorToWait) != null
            }.getOrDefault(false)
            return !isFound
        }

        // Un 429 sin marca de challenge es un límite de tasa: abrir un WebView no lo
        // resuelve y solo añade espera; lo cubren los reintentos con pausa del provider.
        if (response.code == 429) return isChallengeBody || isCdnCgiBody

        if (response.code in listOf(403, 503)) {
            if (hasCloudflareHeaders || isChallengeBody || isCdnCgiBody) return true
        }

        // Redirigir a /cdn-cgi/ sí es señal de challenge en cualquier código;
        // en un 2xx solo cuentan los marcadores fuertes.
        return response.header("location")
            .orEmpty()
            .lowercase()
            .contains("/cdn-cgi/") || isChallengeBody
    }

    /**
     * Reconstructs the request to mirror a real browser's identity.
     * This clones the WebView's header order and Client Hints to bypass bot detection.
     *
     * Fidelidad de la réplica: Cloudflare compara la petición de OkHttp con la del navegador
     * que ganó la cf_clearance. Un GET de navegación de Chrome real envía Client Hints
     * (sec-ch-ua*) SIEMPRE, `Upgrade-Insecure-Requests` y los `Sec-Fetch-*` de una navegación
     * de nivel superior, y NO envía `Origin` (eso queda para peticiones con cuerpo). Antes la
     * réplica omitía los Client Hints si no había capturados y añadi `Origin` a todo: dos
     * señales que ningún navegador da, suficientes para que el challenge reapareciera aunque
     * la clearance fuese válida.
     */
    private suspend fun proceed(
        request: Request,
        cookiesMap: Map<String, String>,
        uaOverride: String? = null,
    ): Response {
        val host = request.url.host
        // El UA DEBE ser el mismo que resolvió el challenge (cf_clearance va ligado a él).
        // Orden: el del host si lo anotó quien ganó la clearance (hostUserAgent: el bypass de
        // aquí o el BackgroundWebView); si la ganó otro WebView que no toca el UA
        // (LoginWebView), el UA REAL del sistema; y solo como último recurso el "chromeificado".
        val ua = uaOverride
            ?: hostUserAgent[host]
            ?: WebViewResolver.getSystemUserAgent()
            ?: WebViewResolver.chromeifyUserAgent(WebViewResolver.webViewUserAgent)
            ?: WebViewResolver.chromeifyUserAgent(WebViewResolver.getWebViewUserAgent())
            ?: USER_AGENT
        val captured = WebViewResolver.capturedHeaders[host] ?: emptyMap()
        val isNavigation = request.method == "GET" || request.method == "HEAD"

        val builder = Headers.Builder()
        builder.add("Host", host)

        // Client Hints: los capturados del WebView si los hay; si no, un juego coherente con
        // el UA (Chrome los envía en TODA navegación; la réplica sin ellos no se parece al
        // navegador que ganó la clearance).
        val capturedHints = captured.filter { it.key.lowercase().startsWith("sec-ch-ua") }
        if (capturedHints.isNotEmpty()) {
            capturedHints.forEach { (k, v) -> builder.add(k, maskWebViewClientHint(v)) }
        } else {
            val chromeMajor = Regex("""Chrome/(\d+)""").find(ua)?.groupValues?.getOrNull(1) ?: "130"
            builder.add("sec-ch-ua", "\"Chromium\";v=\"$chromeMajor\", \"Not_A Brand\";v=\"24\"")
            builder.add("sec-ch-ua-mobile", "?1")
            builder.add("sec-ch-ua-platform", "\"Android\"")
        }

        if (isNavigation) builder.add("Upgrade-Insecure-Requests", "1")

        builder.add("User-Agent", ua)
        builder.add(
            "Accept",
            captured["Accept"]
                ?: "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8,application/signed-exchange;v=b3;q=0.7"
        )

        // Sec-Fetch-*: los del WebView si se capturaron; si no, los de una navegación top-level
        val capturedFetch = captured.filter { it.key.lowercase().startsWith("sec-fetch-") }
        if (capturedFetch.isNotEmpty()) {
            capturedFetch.forEach { (k, v) -> builder.add(k, v) }
        } else {
            val refererHost = (request.header("Referer") ?: captured["Referer"])
                ?.let { runCatching { URI(it).host }.getOrNull() }
            builder.add("Sec-Fetch-Site", if (refererHost == host) "same-origin" else "none")
            builder.add("Sec-Fetch-Mode", "navigate")
            if (request.method == "GET") builder.add("Sec-Fetch-User", "?1")
            builder.add("Sec-Fetch-Dest", "document")
        }

        val referer = request.header("Referer") ?: captured["Referer"]
        ?: "${request.url.scheme}://${request.url.host}/"
        builder.add("Referer", referer)
        builder.add("Accept-Language", captured["Accept-Language"] ?: "en-US,en;q=0.9")

        // Origin SOLO con cuerpo (POST/PUT/...): un navegador no lo envía en un GET de
        // navegación, y mandarlo ahí delata a la réplica.
        if (!isNavigation) {
            builder.add("Origin", "${request.url.scheme}://${request.url.host}")
        }

        val finalCookies = cookiesMap + request.headers.values("Cookie").associate {
            val split = it.split("=", limit = 2)
            (split.getOrNull(0)?.trim() ?: "") to (split.getOrNull(1)?.trim() ?: "")
        }.filter { it.key.isNotBlank() && it.value.isNotBlank() }

        builder.add("Cookie", finalCookies.toCookieString())

        val usedKeys = builder.build().names()
        request.headers.forEach { (k, v) ->
            if (!usedKeys.contains(k) //&&
            //!k.equals(DefaultImagesHeaders.useCloudflareKillerHeader.first, true) &&
            /*!k.equals(DefaultImagesHeaders.useIgnore500Header.first, true)*/) {
                builder.add(k, v)
            }
        }

        return app.baseClient.newCall(
            request.newBuilder()
                .headers(builder.build())
                .build()
        ).await()
    }

    /** Enmascara los Client Hints que delatan al WebView ("Android WebView" -> "Chromium").
     * Antes la versión iba hardcodeada (";v=\"150\""), así que con otra versión del sistema
     * dejaba de quitarse el brand del WebView. */
    private fun maskWebViewClientHint(value: String): String = value
        .replace(Regex(""",?\s*"Android WebView";v="\d+""""), "")
        .replace("Android WebView", "Chromium")

    /**
     * Script del bypass en pantalla ([BackgroundWebView]): espera a que la página deje de ser
     * un desafío de Cloudflare y da un margen para que la cf_clearance (httpOnly, invisible al
     * JS) quede escrita; luego devuelve el control y el que llama comprueba la cookie de verdad.
     */
    private fun backgroundBypassScript(maxPolls: Int = 150): String = """
        (function() {
            var n = 0;
            var t = setInterval(function() {
                n++;
                var title = (document.title || '').toLowerCase();
                var challenged = title.indexOf('just a moment') >= 0 ||
                                 title.indexOf('attention required') >= 0 ||
                                 title.indexOf('un momento') >= 0 ||
                                 title.indexOf('checking your browser') >= 0 ||
                                 document.querySelector('#challenge-running') ||
                                 document.querySelector('#challenge-form') ||
                                 document.querySelector('#challenge-stage');
                if (!challenged && n >= 3) {
                    clearInterval(t);
                    NativeAndroid.onElementFound(document.title || window.location.href);
                } else if (n > $maxPolls) { clearInterval(t); }
            }, 700);
        })();
    """.trimIndent()

    /** Invokes the WebView to solve the challenge and extract new cookies*/
    private suspend fun bypassCloudflare(
        request: Request,
        selectorToFinish: String? = null,
        scriptToFinish: String? = null
    ): Response? {
        val url = request.url.toString()
        val host = request.url.host

        // --- 1) Bypass en PANTALLA ([BackgroundWebView]): el único sitio donde el Turnstile
        // gestionado de Cloudflare llega a completarse (el WebView desacoplado de
        // [WebViewResolver] se queda en bucle con los desafíos interactivos). Compartir los
        // dos huecos del BackgroundWebView con las fichas y /extnu/ de los proveedores está
        // acotado por [BYPASS_BG_LOCK_SECONDS]. ---
        if (BackgroundWebView.isAvailable()) {
            // El BackgroundWebView navega con el UA de [BackgroundWebView.userAgent] (el del
            // sistema sin "; wv" ni "Version/4.0"): la clearance queda ligada a ESE UA, y la
            // réplica OkHttp debe presentarse exactamente con él.
            val bgUa = BackgroundWebView.userAgent()
            Log.d(TAG, "Resolviendo Cloudflare en pantalla para $host...")
            runCatching {
                BackgroundWebView.run(
                    url,
                    backgroundBypassScript(),
                    timeoutSeconds = BYPASS_BG_TIMEOUT_SECONDS,
                    referer = request.header("Referer"),
                    lockTimeoutSeconds = BYPASS_BG_LOCK_SECONDS
                )
            }
            val bgCookies = getAllCookiesForUrl(url)
            if (bgCookies.containsKey("cf_clearance")) {
                savedCookies[host] = bgCookies
                hostUserAgent[host] = bgUa
                val replayed = proceed(request, bgCookies, bgUa)
                if (!looksLikeCloudflareChallenge(replayed, selectorToFinish)) {
                    Log.d(TAG, "Bypass de Cloudflare resuelto en pantalla: ${request.url}")
                    return replayed
                }
                replayed.close()
                // La clearance existe pero la réplica siguió desafiada: quedan guardadas las
                // cookies/UA y se prueba el camino desacoplado antes de rendirse.
            }
        }

        // --- 2) WebView desacoplado (sin pantalla o fallido el de pantalla) ---
        // UA determinista para todo el bypass: el mismo con el que el WebView resuelve el
        // challenge es el de la réplica OkHttp. Si getWebViewUserAgent() aún no está en caché
        // puede devolver null y entonces userAgent=null activa el camino useChromeUserAgent
        // de dentro del resolver, que hace el mismo chromeify sobre el UA real del WebView.
        val bypassUa = WebViewResolver.chromeifyUserAgent(WebViewResolver.webViewUserAgent)
            ?: WebViewResolver.chromeifyUserAgent(WebViewResolver.getWebViewUserAgent())
            ?: USER_AGENT

        // Sin Cookie: clearCookiesForHost acaba de vaciar la sesión del host y reenviar la
        // cookie caducada en el loadUrl re-establece lo recién borrado — Cloudflare ve una
        // clearance muerta y vuelve a desafiar en bucle. Tampoco se envían al WebView los
        // headers de control internos de la app: el WebView los reenviaría al servidor.
        val cleanForWebView = request.newBuilder()
            .removeHeader("Cookie")
            .removeHeader("cookie")
            .removeHeader(CommonHeaders.useCloudflareKillerHeader)
            .removeHeader(CommonHeaders.useIgnore500Header.first)
            .removeHeader(CommonHeaders.cloudflareKillerWaitSelectorHeader)
            .removeHeader(CommonHeaders.cloudflareKillerWaitScriptHeader)
            .build()

        repeat(BYPASS_ATTEMPTS) { attempt ->
            Log.d(TAG, "Loading webview to solve cloudflare for ${request.url} (intento ${attempt + 1}/$BYPASS_ATTEMPTS)")
            clearCookiesForHost(request.url)
            savedCookies.remove(host)

            WebViewResolver(
                // Never exit based on url
                interceptUrl = null,
                // TODAS las subpeticiones pasan por el callback: la cf_clearance se detecta
                // en el instante en que Turnstile la escribe (a veces sin navegación
                // posterior que dispare onPageFinished) y el WebView termina ya, en vez de
                // quemar su tope entero.
                additionalUrls = listOf(Regex("""^https?://""")),
                // --- Portado del oficial QuickNovel ---
                selectorToFinish = selectorToFinish,
                scriptToFinish = scriptToFinish,
                // UA fijo e idéntico al de la réplica: cf_clearance queda ligado a él
                userAgent = bypassUa,
                // Cannot use okhttp (i think intercepting cookies fails which causes the issues)
                useOkhttp = false,
                // Present as Chrome: the WebView UA markers make managed challenges loop
                useChromeUserAgent = true,
            ).resolveUsingWebView(
                cleanForWebView
            ) {
                /**
                 * Returns true if the cf cookies were successfully fetched from the CookieManager
                 * */
                getAllCookiesForUrl(it.url.toString()).containsKey("cf_clearance") ||
                        getAllCookiesForUrl(url).containsKey("cf_clearance")
            }

            val cookies = getAllCookiesForUrl(url)
            if (cookies.containsKey("cf_clearance")) {
                savedCookies[host] = cookies
                hostUserAgent[host] = bypassUa
                val replayed = proceed(request, cookies, bypassUa)
                if (!looksLikeCloudflareChallenge(replayed, selectorToFinish)) {
                    return replayed
                }
                // El clearance se ganó pero la réplica sigue en challenge (p. ej. la petición
                // de OkHttp no es idéntica a la del WebView). Devolver esta respuesta sería
                // devolver un challenge; se cierra y se informa de fallo para que el llamador
                // use su último recurso con las mismas cookies/UA ya guardadas.
                replayed.close()
                return null
            }

            // Reposo entre rondas, creciente con el intento: la reevaluación tras un primer
            // intento fallido suele salir mejor con unos instantes de margen.
            if (attempt + 1 < BYPASS_ATTEMPTS) delay(BYPASS_RETRY_DELAY_MS * (attempt + 1))
        }
        return null
    }
}