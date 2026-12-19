package com.lagradost.quicknovel.network

import android.annotation.SuppressLint
import android.net.Uri
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.lagradost.quicknovel.CommonActivity
import com.lagradost.quicknovel.USER_AGENT
import com.lagradost.quicknovel.util.Coroutines.main
import com.lagradost.quicknovel.util.Coroutines.runOnMainThread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream
import kotlin.time.Duration.Companion.seconds

/**
 * WebView que corre en segundo plano pero **montado en la ventana** de la app, detrás del contenido
 * y sin capturar toques: la persona no ve ni toca nada.
 *
 * Por qué no vale [WebViewResolver]: su WebView nunca se añade a la ventana. Cloudflare Turnstile (el
 * desafío que NovelUpdates pone en las fichas de serie, y FuckNovelpia en chapter.php) no se completa
 * en un WebView desacoplado, y en el log aparece como un timeout; en cuanto el WebView está en
 * pantalla, el desafío se resuelve solo y las cookies quedan en el CookieManager del sistema.
 *
 * El script recibido debe llamar a `NativeAndroid.onElementFound(texto)` con el resultado.
 *
 * El host permitido se deriva de la URL cargada (antes estaba fijado a novelupdates.com), así que
 * cualquier proveedor detrás de un managed challenge de Cloudflare puede usarlo.
 */
object BackgroundWebView {
    private const val TAG = "BackgroundWebView"

    // Dos páginas a la vez como mucho: una ficha larga (hasta 150 s) ya no deja esperando al
    // ranking o a la búsqueda. Las cookies las comparte el CookieManager, que es seguro entre hilos.
    private val slots = Semaphore(2)

    /**
     * Motivo del último fallo de [run]. Cada punto en que la carga termina en null lo rellena con
     * la causa concreta (timeout, sin actividad, error de red, challenge no resuelto...), y el
     * proveedor lo copia en el mensaje de error: la pantalla de error pasa a ser el diagnóstico.
     */
    @Volatile
    private var lastFailure: String = ""

    /** Motivo del último fallo; "" si la última carga no falló. Para el mensaje de error. */
    fun lastFailureText(): String = lastFailure

    /** Registra un motivo de fallo (lo usan también los puntos fuera de [run]). */
    fun noteFailure(reason: String) {
        lastFailure = reason
        Log.d(TAG, reason)
    }

    /** Cada cuánto se reintenta inyectar el script sin esperar a `onPageFinished`. */
    private const val INJECT_EVERY_MS = 700L

    /** Hay una pantalla a la que montar el WebView (si no, hay que usar [WebViewResolver]). */
    fun isAvailable(): Boolean {
        val activity = CommonActivity.activity
        return activity != null && !activity.isFinishing
    }

    /**
     * El UA con el que el WebView de fondo carga las páginas, y el MISMO que después deben
     * usar las réplicas directas del proveedor (la cookie `cf_clearance` va ligada al UA que
     * la ganó).
     *
     * Se parte del UA del sistema quitándole las dos marcas que delatan un WebView —
     * "; wv" y " Version/4.0"—: con ellas Cloudflare clasifica el navegador como bot y le
     * da un desafío que no se completa nunca en segundo plano. Con el UA resultante,
     * idéntico al Chrome real del dispositivo, el desafío se resuelve solo igual que en el
     * navegador. (Antes el UA no se tocaba y el ranking se quedaba en "Just a moment..."
     * hasta el timeout.)
     */
    fun userAgent(): String {
        val system = WebViewResolver.getSystemUserAgent()
            ?: WebViewResolver.webViewUserAgent
            ?: WebViewResolver.getWebViewUserAgent()
            ?: USER_AGENT
        return system.replace("; wv)", ")").replace(" Version/4.0", "").trim()
    }

    /**
     * Anota el UA de este WebView como el de [url]: lo que gane aquí (cf_clearance) queda ligado a
     * ese UA, y [CloudflareKiller] —el interceptor de TODAS las peticiones de la app— rehace las
     * cabeceras de cada réplica OkHttp con su propio UA, ignorando el que ponga el proveedor.
     * Sin esta anotación replicaba con el UA del sistema ("; wv", "Version/4.0") una clearance
     * ganada con el UA chromeizado: 403, y el interceptor borraba la cookie recién ganada.
     */
    private fun rememberUserAgentFor(url: String) {
        val host = Uri.parse(url).host?.lowercase() ?: return
        val bare = host.removePrefix("www.")
        val ua = userAgent()
        CloudflareKiller.hostUserAgent[bare] = ua
        CloudflareKiller.hostUserAgent["www.$bare"] = ua
        CloudflareKiller.hostUserAgent[host] = ua
    }

    /**
     * Identidad de navegador para un WebView que va a pasar por Cloudflare: el UA chromeizado
     * ([userAgent]), anotado como el del host de [url] (la clearance va ligada a él), y sin la
     * cabecera `X-Requested-With: <paquete de la app>` que Android WebView añade a TODAS sus
     * peticiones y que Chrome no envía: es una de las señales con las que Cloudflare distingue
     * un WebView embebido de un navegador, y con ella el desafío puede no completarse nunca.
     * Lo usan [BackgroundWebView] y [LoginWebView], para que el desafío del login y el de las
     * fichas se resuelvan con la MISMA identidad y su cf_clearance valga para las réplicas.
     */
    fun applyBrowserIdentity(settings: WebSettings, url: String) {
        settings.userAgentString = userAgent()
        rememberUserAgentFor(url)
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                // Lista vacía: no se envía X-Requested-With a ningún origen
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(settings, emptySet())
            }
        }.onFailure { Log.d(TAG, "no se pudo quitar X-Requested-With: ${it.message}") }
    }

    /** El título de la página es el de un intersticial de Cloudflare (aún sin resolver). */
    private fun isChallengeTitle(title: String?): Boolean {
        val t = title?.lowercase().orEmpty()
        return t.contains("just a moment") || t.contains("un momento") ||
            t.contains("attention required") || t.contains("checking your browser")
    }

    private val STATIC_EXTENSIONS = listOf(
        ".css", ".png", ".jpg", ".jpeg", ".gif", ".webp", ".avif", ".svg", ".ico",
        ".woff", ".woff2", ".ttf", ".otf", ".mp4", ".webm", ".mp3"
    )

    /** Host base (sin "www.") de la URL que se va a cargar: sus peticiones se permiten. */
    private fun baseHost(url: String): String? =
        Uri.parse(url).host?.lowercase()?.removePrefix("www.")

    /**
     * Solo se permite el host del propio destino (y sus subdominios; el desafío Turnstile corre
     * en un iframe de cloudflare.com, que también se permite) menos sus recursos estáticos.
     * Todo lo demás (anuncios, analítica, CDNs de terceros) se bloquea. Antes el destino estaba
     * fijado a novelupdates.com; ahora se deriva de la URL cargada para que otros proveedores
     * (p. ej. FuckNovelpia en chapter.php) puedan usar este mismo WebView en ventana.
     */
    private fun shouldBlock(uri: Uri, targetBase: String?): Boolean {
        val host = uri.host?.lowercase() ?: return true
        if (host == "cloudflare.com" || host.endsWith(".cloudflare.com")) return false
        val isTarget = targetBase != null &&
            (host == targetBase || host.endsWith(".$targetBase"))
        if (!isTarget) return true
        val path = uri.path?.lowercase().orEmpty()
        return STATIC_EXTENSIONS.any { path.endsWith(it) }
    }

    private fun blockedResponse() = WebResourceResponse(
        "text/plain", "UTF-8", 404, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0))
    )

    private class Bridge(private val deferred: CompletableDeferred<String?>) {
        @JavascriptInterface
        fun onElementFound(result: String) {
            if (result.isNotEmpty()) deferred.complete(result)
        }
    }

    /**
     * Carga [url], inyecta [script] en cada página y devuelve lo que éste entregue (null si vence).
     *
     * [lockTimeoutSeconds] acota cuánto se espera por un hueco libre. Antes la espera era indefinida:
     * abrir un capítulo se quedaba "cargando" minutos detrás de una ficha o de un rastreo de
     * serie que retuvieran el WebView. Con timeout, quien llama recibe null y puede usar su
     * propio respaldo (o fallar con un mensaje claro) en segundos.
     */
    @SuppressLint("SetJavaScriptEnabled")
    suspend fun run(
        url: String,
        script: String,
        timeoutSeconds: Long = 45,
        referer: String? = null,
        lockTimeoutSeconds: Long = timeoutSeconds,
        // > 0: si pasado ese plazo la página sigue siendo el intersticial de Cloudflare, se
        // abandona al instante (en vez de esperar el timeout entero) para que quien llama pueda
        // pedir la verificación a la persona. 0 = esperar siempre hasta el timeout.
        challengeGiveUpSeconds: Long = 0
    ): String? {
        lastFailure = ""
        val startedAt = System.currentTimeMillis()
        // acquire() es cancelable: si vence el plazo, la corrutina se cancela SIN llegar a
        // ocupar el hueco y withTimeoutOrNull devuelve null.
        val acquired = withTimeoutOrNull(lockTimeoutSeconds.seconds) { slots.acquire() } != null
        if (!acquired) {
            noteFailure("espera de hueco libre agotada (${lockTimeoutSeconds}s)")
            return null
        }

        val deferred = CompletableDeferred<String?>()
        var webView: WebView? = null // solo se toca en el hilo principal
        // Última página que llegó a terminar de cargar (y su título): en un timeout dejan ver
        // si el WebView se quedó atascado en el challenge ("Just a moment...") o no cargó nada.
        var lastPageUrl: String? = null
        var lastPageTitle: String? = null
        // Host permitido además de Cloudflare: el del propio destino (ver shouldBlock).
        val targetBase = baseHost(url)
        // El script se instala una sola vez por documento, se inyecte cuantas veces se inyecte
        val guarded = "if(!window.__bgInjected){window.__bgInjected=true;\n$script\n}"
        try {
            main {
                // Cancelado antes de llegar aquí: no crear un WebView que nadie destruiría
                if (deferred.isCompleted) return@main
                val activity = CommonActivity.activity
                val host = activity?.window?.decorView as? ViewGroup
                if (activity == null || activity.isFinishing || host == null) {
                    noteFailure("sin actividad en pantalla para montar el WebView")
                    deferred.complete(null)
                    return@main
                }
                try {
                    val view = WebView(activity).apply {
                        // Casi transparente y no interactivo; no puede ser INVISIBLE/GONE porque
                        // entonces Chromium lo trata como oculto y Turnstile no avanza
                        alpha = 0.01f
                        isClickable = false
                        isFocusable = false
                        isFocusableInTouchMode = false
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.databaseEnabled = true
                        settings.loadsImagesAutomatically = false
                        settings.blockNetworkImage = true
                        // UA chromeizado (ver [userAgent]): sin "; wv" ni " Version/4.0",
                        // Cloudflare deja resolver el desafío; el del sistema no pasa nunca
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        addJavascriptInterface(Bridge(deferred), "NativeAndroid")
                        webViewClient = object : WebViewClient() {
                            // Sin publicidad ni rastreadores ni CSS/imágenes/fuentes: la ficha de
                            // NovelUpdates carga decenas de scripts de anuncios que, en un móvil
                            // modesto o un emulador, la dejan minutos sin responder
                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): WebResourceResponse? {
                                val req = request ?: return null
                                if (req.isForMainFrame) return null
                                return if (shouldBlock(req.url, targetBase)) blockedResponse() else null
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                lastPageUrl = url
                                view?.evaluateJavascript("document.title") { title ->
                                    lastPageTitle = title?.trim()?.trim('"')
                                    Log.d(TAG, "página lista: $lastPageUrl — título: \"$lastPageTitle\"")
                                }
                                view?.evaluateJavascript(guarded, null)
                            }

                            // Sin red / DNS / conexión cortada: fallar ya, no agotar el plazo.
                            // Un HTTP >= 400 del frame principal SÍ pasa por aquí desde API 23:
                            // Chromium lo notifica con net::ERR_HTTP_RESPONSE_CODE_FAILURE y
                            // el body se renderiza igual. El desafío de Cloudflare llega justo
                            // así (403/503 con su página de challenge), así que NO se aborta:
                            // se deja que Turnstile la resuelva solo, como en un navegador.
                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: WebResourceError?
                            ) {
                                if (request?.isForMainFrame != true) return
                                val description = error?.description?.toString().orEmpty()
                                if (description.contains("ERR_HTTP_RESPONSE_CODE_FAILURE")) return
                                noteFailure("error de red del frame principal: $description")
                                deferred.complete(null)
                            }

                            override fun onRenderProcessGone(
                                view: WebView?,
                                detail: RenderProcessGoneDetail?
                            ): Boolean {
                                noteFailure("el proceso de render del WebView murió")
                                deferred.complete(null)
                                return true
                            }
                        }
                    }
                    // UA chromeizado y sin X-Requested-With (ver [applyBrowserIdentity]); fuera del
                    // apply de arriba para que `url` sea el parámetro y no `WebView.getUrl()`
                    applyBrowserIdentity(view.settings, url)
                    // Índice 0 = por debajo de todo el contenido de la app
                    host.addView(
                        view, 0,
                        ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    )
                    webView = view
                    Log.d(TAG, "cargando $url (UA: ${view.settings.userAgentString?.take(100)})")
                    if (referer != null) view.loadUrl(url, mapOf("Referer" to referer))
                    else view.loadUrl(url)
                } catch (e: Exception) {
                    noteFailure("excepción creando el WebView: ${e.message ?: e.javaClass.simpleName}")
                    deferred.complete(null)
                }
            }

            // `onPageFinished` espera a todos los recursos y a veces tarda muchísimo (o no llega)
            // aunque la página ya se pueda leer: se inyecta también periódicamente.
            val result = withTimeoutOrNull(timeoutSeconds.seconds) {
                while (!deferred.isCompleted) {
                    withTimeoutOrNull(INJECT_EVERY_MS) { deferred.join() }
                    if (challengeGiveUpSeconds > 0 && !deferred.isCompleted &&
                        System.currentTimeMillis() - startedAt > challengeGiveUpSeconds * 1000 &&
                        isChallengeTitle(lastPageTitle)
                    ) {
                        noteFailure(
                            "desafío de Cloudflare sin resolver tras ${challengeGiveUpSeconds}s " +
                                "(título: \"$lastPageTitle\")"
                        )
                        deferred.complete(null)
                        break
                    }
                    runOnMainThread {
                        if (!deferred.isCompleted) webView?.evaluateJavascript(guarded, null)
                    }
                }
                deferred.await()
            }
            if (result != null) {
                lastFailure = ""
            } else if (!deferred.isCompleted) {
                // El plazo venció sin que el script entregara ni un cliente abortara: lo habitual
                // es un challenge de Cloudflare que no llega a resolverse (o una página que no
                // es la esperada). La última URL/título dejan distinguir ambos casos.
                noteFailure(
                    "timeout de ${timeoutSeconds}s sin página real; última página: " +
                        "${lastPageUrl ?: "ninguna"} (título: \"$lastPageTitle\")"
                )
            }
            return result
        } finally {
            // En finally: también al CANCELAR (salir de la pantalla, cambiar de filtro). Antes el
            // WebView se quedaba vivo en la ventana, descargando páginas sin que nadie esperase.
            deferred.cancel()
            runOnMainThread {
                webView?.let { view ->
                    runCatching { view.stopLoading() }
                    runCatching { (view.parent as? ViewGroup)?.removeView(view) }
                    runCatching { view.destroy() }
                }
                webView = null
            }
            slots.release()
        }
    }
}
