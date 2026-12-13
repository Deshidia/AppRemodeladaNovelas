package com.lagradost.quicknovel.network

import android.annotation.SuppressLint
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.lagradost.quicknovel.CommonActivity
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
    // Dos páginas a la vez como mucho: una ficha larga (hasta 150 s) ya no deja esperando al
    // ranking o a la búsqueda. Las cookies las comparte el CookieManager, que es seguro entre hilos.
    private val slots = Semaphore(2)

    /** Cada cuánto se reintenta inyectar el script sin esperar a `onPageFinished`. */
    private const val INJECT_EVERY_MS = 700L

    /** Hay una pantalla a la que montar el WebView (si no, hay que usar [WebViewResolver]). */
    fun isAvailable(): Boolean {
        val activity = CommonActivity.activity
        return activity != null && !activity.isFinishing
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
        lockTimeoutSeconds: Long = timeoutSeconds
    ): String? {
        // acquire() es cancelable: si vence el plazo, la corrutina se cancela SIN llegar a
        // ocupar el hueco y withTimeoutOrNull devuelve null.
        val acquired = withTimeoutOrNull(lockTimeoutSeconds.seconds) { slots.acquire() } != null
        if (!acquired) return null

        val deferred = CompletableDeferred<String?>()
        var webView: WebView? = null // solo se toca en el hilo principal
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
                        // El user agent no se toca: Cloudflare se rompe si se cambia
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
                                view?.evaluateJavascript(guarded, null)
                            }

                            // Sin red / DNS / conexión cortada: fallar ya, no agotar el plazo.
                            // (El desafío de Cloudflare es un error HTTP y no pasa por aquí.)
                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: WebResourceError?
                            ) {
                                if (request?.isForMainFrame == true) deferred.complete(null)
                            }

                            override fun onRenderProcessGone(
                                view: WebView?,
                                detail: RenderProcessGoneDetail?
                            ): Boolean {
                                deferred.complete(null)
                                return true
                            }
                        }
                    }
                    // Índice 0 = por debajo de todo el contenido de la app
                    host.addView(
                        view, 0,
                        ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    )
                    webView = view
                    if (referer != null) view.loadUrl(url, mapOf("Referer" to referer))
                    else view.loadUrl(url)
                } catch (e: Exception) {
                    deferred.complete(null)
                }
            }

            // `onPageFinished` espera a todos los recursos y a veces tarda muchísimo (o no llega)
            // aunque la página ya se pueda leer: se inyecta también periódicamente.
            return withTimeoutOrNull(timeoutSeconds.seconds) {
                while (!deferred.isCompleted) {
                    withTimeoutOrNull(INJECT_EVERY_MS) { deferred.join() }
                    runOnMainThread {
                        if (!deferred.isCompleted) webView?.evaluateJavascript(guarded, null)
                    }
                }
                deferred.await()
            }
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
