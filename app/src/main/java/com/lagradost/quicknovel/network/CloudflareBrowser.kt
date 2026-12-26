package com.lagradost.quicknovel.network

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.lagradost.quicknovel.BaseApplication.Companion.context
import com.lagradost.quicknovel.CommonActivity
import com.lagradost.quicknovel.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * El navegador de [CloudflareKiller].
 *
 * - Mantiene una pestaña por sitio (máximo [MAX_TABS]) montada en la ventana pero sin verse. La
 *   primera carga navega; las siguientes se piden con `fetch()` desde dentro de la página, que
 *   usa la red y la sesión del propio navegador y tarda una fracción.
 * - La ventana solo se enseña si el desafío sigue ahí tras [HIDDEN_CHALLENGE_MS] (o la web pide
 *   un captcha propio). Se enseña EL MISMO WebView, sin reiniciar el desafío, y se cierra sola.
 *
 * Todo el estado se toca solo en el hilo principal.
 */
@SuppressLint("StaticFieldLeak", "SetJavaScriptEnabled")
object CloudflareBrowser : BrowserEngine {
    private const val TAG = "CloudflareBrowser"
    private const val POLL_MS = 250L
    private const val PAGE_TIMEOUT_MS = 30_000L
    private const val HIDDEN_CHALLENGE_MS = 18_000L
    private const val SELECTOR_TIMEOUT_MS = 10_000L
    private const val NO_REDIRECT_MS = 8_000L
    private const val HUMAN_TIMEOUT_MS = 180_000L
    private const val FETCH_TIMEOUT_MS = 20_000L
    private const val IDLE_MS = 120_000L
    private const val COOLDOWN_MS = 30_000L
    private const val MAX_TABS = 2

    private val STATIC_EXTENSIONS = listOf(
        ".css", ".png", ".jpg", ".jpeg", ".gif", ".webp", ".avif", ".svg", ".ico",
        ".woff", ".woff2", ".ttf", ".otf", ".mp4", ".webm", ".mp3"
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val tabs = LinkedHashMap<String, Tab>()
    private val redirectSlots = Semaphore(2)
    private var dialogOwner: Page? = null

    /** Tras cancelar la ventana o no pasar el desafío, fallar al instante un rato. */
    private val cooldownUntil = HashMap<String, Long>()
    private val failures = ConcurrentHashMap<String, String>()

    fun lastFailure(url: String): String = failures[originOf(url)].orEmpty()

    fun hasScreen(): Boolean = CommonActivity.activity?.isFinishing == false

    override fun userAgent(): String = BrowserIdentity.userAgent()

    override fun cookies(url: String): String? = CookieManager.getInstance().getCookie(url)

    // ------------------------------------------------------------------------------- API

    override suspend fun load(request: BrowserRequest): BrowserPage? {
        // Bloquear el hilo principal esperando a un WebView sería un interbloqueo
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        return withContext(Dispatchers.Main) {
            val origin = originOf(request.url)
            if (coolingDown(origin)) return@withContext null
            useTab(origin) { tab -> loadInTab(tab, request) }
        }
    }

    suspend fun loadUntil(
        url: String,
        expression: String,
        needsHuman: String?,
        interactive: Boolean
    ): String? = withContext(Dispatchers.Main) {
        val origin = originOf(url)
        if (coolingDown(origin)) return@withContext null
        useTab(origin) { tab ->
            tab.mutex.withLock {
                val page = tab.page(url)
                val spec = Spec(
                    ready = "!!($expression)", human = needsHuman ?: "false",
                    interactive = interactive, block = true
                )
                if (navigate(page, url, null, spec) !is Outcome.Ready) return@withLock null
                tab.warm = true
                page.eval(expression) as? String
            }
        }
    }

    suspend fun resolveRedirect(url: String, referer: String?): String? =
        withContext(Dispatchers.Main) {
            val origin = originOf(url)
            val key = "redirect:$origin"
            if (coolingDown(key) || coolingDown(origin)) return@withContext null
            redirectSlots.withPermit {
                val page = newPage(url) ?: return@withPermit null
                try {
                    page.watchLeaving = true
                    (navigate(page, url, referer, Spec(block = true)) as? Outcome.Left)?.url
                } finally {
                    page.destroy()
                }
            }
        }

    // ------------------------------------------------------------------------------- Pestañas

    private class Tab(val origin: String) {
        val mutex = Mutex()
        var current: Page? = null
        var warm = false
        var users = 0
        var lastUse = 0L

        fun page(url: String): Page {
            val old = current
            if (old != null && !old.dead && old.activity === CommonActivity.activity) return old
            old?.destroy()
            warm = false
            return (newPage(url) ?: error("No se pudo crear el WebView")).also { current = it }
        }
    }

    private suspend fun <T> useTab(origin: String, block: suspend (Tab) -> T?): T? {
        val tab = tabs.remove(origin) ?: Tab(origin)
        tabs[origin] = tab // al final: el primero es el menos usado
        tab.users++
        tabs.values.filter { it.users == 0 }.take((tabs.size - MAX_TABS).coerceAtLeast(0))
            .forEach(::close)
        return try {
            block(tab)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            failures[origin] = e.message ?: e.javaClass.simpleName
            null
        } finally {
            tab.users--
            tab.lastUse = now()
            scope.launch {
                delay(IDLE_MS)
                if (tab.users == 0 && now() - tab.lastUse >= IDLE_MS) close(tab)
            }
        }
    }

    private fun close(tab: Tab) {
        tab.current?.destroy()
        tab.current = null
        tab.warm = false
        if (tabs[tab.origin] === tab) tabs.remove(tab.origin)
    }

    private suspend fun loadInTab(tab: Tab, request: BrowserRequest): BrowserPage? {
        // Una navegación "de documento" se puede resolver cargando la URL tal cual
        val document = request.method == "GET" && request.selector == null &&
                request.headers.keys.none { it.equals("x-requested-with", true) }
        val spec = Spec(
            ready = request.selector?.let { "!!document.querySelector(${JSONObject.quote(it)})" }
                ?: "true",
            selector = request.selector != null,
            interactive = request.interactive,
            // Con selector la web puede necesitar scripts de terceros para pintar el contenido
            block = request.selector == null
        )

        suspend fun open(url: String): Page? {
            val page = tab.page(request.url)
            if (navigate(page, url, request.headers["referer"], spec) !is Outcome.Ready) return null
            tab.warm = true
            return page
        }

        // Con selector hay que ejecutar el JavaScript de la página: siempre se navega
        if (request.selector != null) {
            return tab.mutex.withLock { open(request.url)?.snapshot() }
        }

        var direct: BrowserPage? = null
        val ready = tab.mutex.withLock {
            val page = tab.page(request.url)
            if (tab.warm) return@withLock true
            if (document) {
                direct = open(request.url)?.snapshot()
                direct != null
            } else open(tab.origin + "/") != null
        }
        direct?.let { return it }
        if (!ready) return null

        repeat(3) {
            tab.mutex.withLock { } // no lanzar un fetch mientras otra petición está navegando
            val page = tab.page(request.url)
            val generation = page.generation
            val result = page.fetch(request)
            if (result != null && !result.challenged) return result.page
            // Si nadie ha navegado entretanto, lo hace esta petición
            val solved = tab.mutex.withLock {
                if (page.generation != generation) return@withLock null
                tab.warm = false
                if (document) open(request.url)?.snapshot()
                else {
                    open(tab.origin + "/")
                    null
                }
            }
            if (solved != null) return solved
            if (!tab.warm) return null
        }
        return null
    }

    // ------------------------------------------------------------------------------- Navegación

    private class Spec(
        val ready: String = "true",
        val human: String = "false",
        val selector: Boolean = false,
        val interactive: Boolean = true,
        val block: Boolean = true
    )

    private sealed class Outcome {
        object Ready : Outcome()
        class Left(val url: String) : Outcome()
        object Failed : Outcome()
    }

    private suspend fun navigate(page: Page, url: String, referer: String?, spec: Spec): Outcome {
        val origin = originOf(url)
        failures.remove(origin)
        // La pausa solo por desafíos sin superar y en cargas que podían pedir ayuda: una
        // portada (no interactiva) o un enlace roto no deben frenar las demás cargas
        fun fail(reason: String, cooldown: Boolean = false): Outcome {
            Log.d(TAG, "$reason ($url)")
            failures[origin] = reason
            if (cooldown && spec.interactive) {
                val key = if (page.watchLeaving) "redirect:$origin" else origin
                cooldownUntil[key] = now() + COOLDOWN_MS
            }
            return Outcome.Failed
        }

        page.eval("window.__cfStale=1")
        page.generation++
        page.status = 200
        page.error = null
        page.leftTo = null
        page.blockExtras = spec.block
        fun start() {
            if (referer != null) page.web.loadUrl(url, mapOf("Referer" to referer))
            else page.web.loadUrl(url)
        }
        start()

        var startedAt = now()
        var challengeAt = 0L
        var idleAt = 0L
        var shownAt = 0L
        var queued = false
        var dialog: AlertDialog? = null
        var cancelled = false
        try {
            while (true) {
                delay(POLL_MS)
                page.checkLeft()
                page.leftTo?.let { return Outcome.Left(it) }
                if (page.dead) return fail("el WebView se cerró")
                page.error?.let { return fail("error de red: $it") }

                val state = page.probe(spec)
                when (state) {
                    "ready", "waiting" -> {
                        challengeAt = 0L
                        if (idleAt == 0L) idleAt = now()
                        if (page.watchLeaving) {
                            if (now() - idleAt > NO_REDIRECT_MS) return fail("el enlace no redirigió")
                        } else if (state == "ready" ||
                            (spec.selector && now() - idleAt > SELECTOR_TIMEOUT_MS)
                        ) {
                            CookieManager.getInstance().flush()
                            return Outcome.Ready
                        }
                    }

                    "challenge", "human" -> {
                        page.status = 200
                        idleAt = 0L
                        if (challengeAt == 0L) challengeAt = now()
                    }

                    "blocked" -> return fail("Cloudflare ha bloqueado esta petición", true)
                }

                if (dialog != null) {
                    // Pantalla recreada con la ventana abierta: soltar el turno ya
                    if (page.activity?.isDestroyed == true) return fail("la pantalla se cerró")
                    if (cancelled) {
                        // La persona dijo que no: nada de este sitio vuelve a preguntar un rato
                        cooldownUntil[origin] = now() + COOLDOWN_MS
                        return fail("verificación cancelada", true)
                    }
                    if (now() - shownAt > HUMAN_TIMEOUT_MS) return fail("verificación sin completar", true)
                    continue
                }

                val needsPerson = state == "human" ||
                        (state == "challenge" && now() - challengeAt > HIDDEN_CHALLENGE_MS)
                if (needsPerson) {
                    if (coolingDown(origin)) return fail("verificación cancelada")
                    if (!spec.interactive || resumedActivity() == null) {
                        return fail("requiere verificación manual")
                    }
                    if (dialogOwner != null) {
                        queued = true // una sola ventana a la vez
                    } else if (queued) {
                        // Otra ventana acaba de cerrarse: probablemente ya hay sesión
                        queued = false
                        challengeAt = 0L
                        startedAt = now()
                        start()
                    } else {
                        dialog = show(page, reload = state == "human") { cancelled = true }
                        shownAt = now()
                    }
                } else if (now() - startedAt > PAGE_TIMEOUT_MS + HIDDEN_CHALLENGE_MS ||
                    (challengeAt == 0L && now() - startedAt > PAGE_TIMEOUT_MS)
                ) {
                    return fail("la página no terminó de cargar")
                }
            }
        } finally {
            dialog?.let { hide(page, it) }
        }
    }

    private fun resumedActivity(): Activity? = CommonActivity.activity?.takeIf {
        !it.isFinishing &&
                (it as? LifecycleOwner)?.lifecycle?.currentState
                    ?.isAtLeast(Lifecycle.State.RESUMED) != false
    }

    private fun show(page: Page, reload: Boolean, onCancel: () -> Unit): AlertDialog? {
        val activity = resumedActivity() ?: return null
        val web = page.web
        (web.parent as? ViewGroup)?.removeView(web)
        web.alpha = 1f
        web.isFocusable = true
        web.isFocusableInTouchMode = true
        web.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        val height = (activity.resources.displayMetrics.heightPixels * 0.7).toInt()
        val container = FrameLayout(activity)
        container.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height))
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.site_verification_title)
            .setView(container)
            .setNegativeButton(android.R.string.cancel) { _, _ -> onCancel() }
            .setOnCancelListener { onCancel() }
            .create()
        if (runCatching { dialog.show() }.isFailure) {
            container.removeView(web)
            page.mountHidden()
            return null
        }
        dialog.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        dialogOwner = page
        if (reload) {
            // Un captcha propio necesita los recursos que estaban bloqueados
            page.blockExtras = false
            web.reload()
        }
        return dialog
    }

    private fun hide(page: Page, dialog: AlertDialog) {
        dialogOwner = null
        (page.web.parent as? ViewGroup)?.removeView(page.web)
        runCatching { dialog.dismiss() }
        if (!page.dead) page.mountHidden()
    }

    // ------------------------------------------------------------------------------- WebView

    private fun newPage(url: String): Page? {
        val activity = CommonActivity.activity?.takeIf { !it.isFinishing }
        val ctx: Context = activity ?: context ?: return null
        val site = Uri.parse(url).host?.lowercase()?.removePrefix("www.") ?: return null
        return runCatching { Page(ctx, activity, site) }.getOrNull()
    }

    private class FetchResult(val page: BrowserPage, val challenged: Boolean)

    private class Page(ctx: Context, val activity: Activity?, val site: String) {
        val web = WebView(ctx)

        @Volatile
        var blockExtras = true
        var watchLeaving = false
        var leftTo: String? = null
        var status = 200
        var error: String? = null
        var dead = false
        var generation = 0

        init {
            web.settings.javaScriptEnabled = true
            web.settings.domStorageEnabled = true
            web.settings.databaseEnabled = true
            BrowserIdentity.apply(web.settings)
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
            web.webViewClient = client()
            mountHidden()
        }

        /** En la ventana (Turnstile no avanza desacoplado), detrás de todo y sin tocar. */
        fun mountHidden() {
            web.alpha = 0.01f
            web.isFocusable = false
            web.isFocusableInTouchMode = false
            web.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            val decor = activity?.takeIf { !it.isFinishing }?.window?.decorView as? ViewGroup
            if (decor != null) {
                decor.addView(
                    web, 0, ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
            } else web.layout(0, 0, 1080, 1920) // sin pantalla (descargas en segundo plano)
        }

        fun destroy() {
            dead = true
            runCatching { web.stopLoading() }
            runCatching { (web.parent as? ViewGroup)?.removeView(web) }
            runCatching { web.destroy() }
        }

        /** Por si el WebView no avisó de la redirección (p. ej. tras un POST del desafío). */
        fun checkLeft() {
            if (!watchLeaving || leftTo != null || dead) return
            web.url?.takeIf { leaves(Uri.parse(it)) }?.let { leftTo = it }
        }

        private fun leaves(uri: Uri): Boolean {
            val host = uri.host?.lowercase() ?: return false
            return (uri.scheme == "http" || uri.scheme == "https") &&
                    host != site && !host.endsWith(".$site") &&
                    host != "cloudflare.com" && !host.endsWith(".cloudflare.com")
        }

        /** Publicidad, rastreadores y estáticos fuera; lo de Cloudflare NUNCA se bloquea. */
        private fun blocked(uri: Uri): Boolean {
            val host = uri.host?.lowercase() ?: return false
            val path = uri.path?.lowercase().orEmpty()
            if (host == "cloudflare.com" || host.endsWith(".cloudflare.com")) return false
            if ("/cdn-cgi/" in path) return false
            if (host != site && !host.endsWith(".$site")) return true
            return STATIC_EXTENSIONS.any { path.endsWith(it) }
        }

        private fun client() = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?, request: WebResourceRequest?
            ): WebResourceResponse? {
                if (request == null || request.isForMainFrame || !blockExtras) return null
                if (!blocked(request.url)) return null
                return WebResourceResponse(
                    "text/plain", "UTF-8", 404, "Blocked", emptyMap(),
                    ByteArrayInputStream(ByteArray(0))
                )
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?, request: WebResourceRequest?
            ): Boolean {
                val uri = request?.url ?: return false
                if (uri.scheme != "http" && uri.scheme != "https") return true
                if (watchLeaving && request.isForMainFrame && leaves(uri)) {
                    // Basta la URL: no hace falta descargar la web de destino
                    leftTo = uri.toString()
                    return true
                }
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                if (watchLeaving && url != null && leaves(Uri.parse(url))) {
                    leftTo = url
                    view?.stopLoading()
                }
            }

            override fun onReceivedHttpError(
                view: WebView?, request: WebResourceRequest?, errorResponse: WebResourceResponse?
            ) {
                if (request?.isForMainFrame == true) status = errorResponse?.statusCode ?: status
            }

            override fun onReceivedError(
                view: WebView?, request: WebResourceRequest?, error: WebResourceError?
            ) {
                if (request?.isForMainFrame != true) return
                val description = error?.description?.toString().orEmpty()
                if ("ERR_HTTP_RESPONSE_CODE_FAILURE" in description || "ERR_ABORTED" in description) return
                this@Page.error = description
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                dead = true
                return true
            }
        }

        suspend fun eval(js: String): Any? = withTimeoutOrNull(3_000) {
            suspendCancellableCoroutine<Any?> { continuation ->
                if (dead) continuation.resume(null)
                else web.evaluateJavascript(js) { json ->
                    val value = runCatching { JSONTokener(json).nextValue() }.getOrNull()
                    if (continuation.isActive) continuation.resume(value)
                }
            }
        }

        suspend fun probe(spec: Spec): String = eval(
            """
            (function(){try{
              if(window.__cfStale||!/^https?:/.test(location.protocol))return 'loading';
              var t=(document.title||'').toLowerCase();
              if(window._cf_chl_opt||t==='just a moment...'||document.querySelector(
                '#challenge-form,#challenge-running,#challenge-stage,#cf-challenge-running'))return 'challenge';
              if(t.indexOf('attention required')===0&&document.querySelector('#cf-error-details'))return 'blocked';
              if(document.readyState==='loading'||!document.body)return 'loading';
              if(${spec.human})return 'human';
              return (${spec.ready})?'ready':'waiting';
            }catch(e){return 'loading';}})()
            """.trimIndent()
        ) as? String ?: "loading"

        suspend fun snapshot(): BrowserPage? {
            val type = eval("document.contentType") as? String ?: "text/html"
            val body = eval(
                if ("html" in type) "document.documentElement.outerHTML"
                else "document.body.innerText"
            ) as? String ?: return null
            return BrowserPage(status, body, web.url ?: return null, type)
        }

        /** Petición desde dentro de la página: misma red, cookies y huella que el navegador. */
        suspend fun fetch(request: BrowserRequest): FetchResult? {
            val id = JSONObject.quote(UUID.randomUUID().toString())
            val headers = JSONObject(request.headers.filterKeys { !it.equals("referer", true) })
            val options = StringBuilder("method:${JSONObject.quote(request.method)},")
                .append("credentials:'include',headers:$headers")
            request.body?.let { options.append(",body:${JSONObject.quote(it)}") }
            request.headers["referer"]?.takeIf { originOf(it) == originOf(request.url) }
                ?.let { options.append(",referrer:${JSONObject.quote(it)}") }
            val started = generation
            eval(
                """
                (function(){var s=window.__cfR||(window.__cfR={}),c,i=$id;
                fetch(${JSONObject.quote(request.url)},{$options}).then(function(r){
                  c=r.headers.get('content-type')||'';
                  return r.arrayBuffer().then(function(b){
                    var m=/charset=([\w-]+)/i.exec(c),d;
                    try{d=new TextDecoder(m?m[1]:'utf-8')}catch(e){d=new TextDecoder()}
                    s[i]=JSON.stringify({s:r.status,u:r.url,c:c,
                      m:r.headers.get('cf-mitigated')||'',t:d.decode(b)});
                  });
                }).catch(function(e){s[i]=JSON.stringify({e:String(e)})});})()
                """.trimIndent()
            )
            val raw = withTimeoutOrNull(FETCH_TIMEOUT_MS) {
                var value: String? = null
                while (value == null && !dead && generation == started) {
                    delay(100)
                    value = eval(
                        "(function(){var s=window.__cfR,i=$id;if(!s||!s[i])return null;" +
                                "var v=s[i];delete s[i];return v})()"
                    ) as? String
                }
                value
            } ?: return null
            val json = JSONObject(raw)
            if (json.has("e")) return null
            val code = json.getInt("s")
            val body = json.getString("t")
            val verdict = CloudflareDetector.classify(
                code, null, null, json.optString("m"), null, body.take(64 * 1024)
            )
            return FetchResult(
                BrowserPage(code, body, json.getString("u"), json.optString("c", "text/html")),
                verdict == CloudflareVerdict.CHALLENGE
            )
        }
    }

    private fun originOf(url: String): String {
        val uri = Uri.parse(url)
        return "${uri.scheme}://${uri.authority}"
    }

    private fun coolingDown(key: String) = (cooldownUntil[key] ?: 0L) > now()

    private fun now() = System.currentTimeMillis()
}
