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
        const val BYPASS_ATTEMPTS = 2

        /** Pausa entre intentos del bypass: arrancar otra sesión de Turnstile sin dejar
         * reposar unos instantes suele repetir el mismo resultado. */
        const val BYPASS_RETRY_DELAY_MS = 800L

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

        if (host.removePrefix("www.") in browserSessionHosts) {
            val builder = cleanRequest.newBuilder()
            // El mismo UA que usa el WebView: la clearance va ligada a él
            context?.let { builder.header("User-Agent", WebSettings.getDefaultUserAgent(it)) }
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
     * Reconstructs the request to mirror a real browser's identity
     * This clones the WebView's header order and Client Hints to bypass bot detection
     */
    private suspend fun proceed(
        request: Request,
        cookiesMap: Map<String, String>,
        uaOverride: String? = null,
    ): Response {
        val host = request.url.host
        // El UA DEBE ser el mismo que resolvió el challenge (cf_clearance va ligado a él).
        // chromeifyUserAgent es idempotente: da igual si el UA guardado viene ya presentado
        // como Chrome (bypass de este interceptor) o es el WebView desnudo de otro proveedor.
        val ua = uaOverride
            ?: hostUserAgent[host]
            ?: WebViewResolver.chromeifyUserAgent(WebViewResolver.webViewUserAgent)
            ?: WebViewResolver.chromeifyUserAgent(WebViewResolver.getWebViewUserAgent())
            ?: USER_AGENT
        val captured = WebViewResolver.capturedHeaders[host] ?: emptyMap()

        val builder = Headers.Builder()
        builder.add("Host", host)
        captured.filter { it.key.lowercase().startsWith("sec-ch-ua") }.forEach { (k, v) ->
            val masked = v.replace(", \"Android WebView\";v=\"150\"", "")
                .replace("Android WebView", "Chromium")
            builder.add(k, masked)
        }
        builder.add("User-Agent", ua)
        builder.add(
            "Accept",
            captured["Accept"]
                ?: "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8,application/signed-exchange;v=b3;q=0.7"
        )
        builder.add("Origin", "${request.url.scheme}://${request.url.host}")

        captured.filter { it.key.lowercase().startsWith("sec-fetch-") }.forEach { (k, v) ->
            builder.add(k, v)
        }
        val referer = request.header("Referer") ?: captured["Referer"]
        ?: "${request.url.scheme}://${request.url.host}/"
        builder.add("Referer", referer)
        builder.add("Accept-Language", captured["Accept-Language"] ?: "en-US,en;q=0.9")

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

    /** Invokes the WebView to solve the challenge and extract new cookies*/
    private suspend fun bypassCloudflare(
        request: Request,
        selectorToFinish: String? = null,
        scriptToFinish: String? = null
    ): Response? {
        val url = request.url.toString()
        val host = request.url.host

        // Los managed challenges de Cloudflare (Turnstile) pueden no superar la primera
        // evaluación del WebView. Se reintenta con cookies limpias: cada intento arranca
        // una sesión nueva y a menudo la segunda ronda sí emite cf_clearance.
        // UA determinista para todo el bypass: el mismo con el que el WebView resuelve el
        // challenge es el de la réplica OkHttp. Si getWebViewUserAgent() aún no está en caché
        // puede devolver null y entonces userAgent=null activa el camino useChromeUserAgent
        // de dentro del resolver, que hace el mismo chromeify sobre el UA real del WebView.
        val bypassUa = WebViewResolver.chromeifyUserAgent(WebViewResolver.webViewUserAgent)
            ?: WebViewResolver.chromeifyUserAgent(WebViewResolver.getWebViewUserAgent())
            ?: USER_AGENT

        repeat(BYPASS_ATTEMPTS) { attempt ->
            Log.d(TAG, "Loading webview to solve cloudflare for ${request.url} (intento ${attempt + 1}/$BYPASS_ATTEMPTS)")
            clearCookiesForHost(request.url)
            savedCookies.remove(host)

            WebViewResolver(
                // Never exit based on url
                interceptUrl = null,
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
                url
            ) {
                /**
                 * Returns true if the cf cookies were successfully fetched from the CookieManager
                 * */
                getAllCookiesForUrl(it.url.toString()).containsKey("cf_clearance")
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

            // Reposo entre rondas: la reevaluación tras un primer intento fallido
            // suele salir mejor con unos instantes de margen.
            if (attempt + 1 < BYPASS_ATTEMPTS) delay(BYPASS_RETRY_DELAY_MS)
        }
        return null
    }
}