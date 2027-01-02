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
import com.lagradost.quicknovel.Foreground
import com.lagradost.quicknovel.BaseApplication.Companion.context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
 * - Mantiene una pestaña por sitio (máximo [MAX_TABS]) montada en la ventana que se ve, pero sin
 *   verse. La primera carga navega; las siguientes se piden con `fetch()` desde dentro de la
 *   página, que usa la red y la sesión del propio navegador y tarda una fracción. Todo lo que
 *   hace la app contra un sitio pasa por SU pestaña, de una en una: un solo desafío, y la sesión
 *   ganada sirve al resto de peticiones que esperaban.
 * - NUNCA se enseña una ventana: todo se resuelve en segundo plano, sin que nadie tenga que hacer
 *   nada. Un desafío que no se supera solo no se arregla esperando ni preguntando: se abandona
 *   por la causa justa ([HiddenSolve]) y la petición falla con su mensaje, sin interrumpir a nadie.
 *
 * El WebView se monta en la ventana de la actividad en primer plano, sea la principal o el lector
 * ([Foreground]), detrás del contenido y sin verse: desacoplado, Turnstile no avanza. En una
 * actividad que queda detenida (la principal mientras se lee) tampoco se dibuja, por eso la
 * pestaña se muda a la que está en pantalla ([followHost]). Todo el estado se toca en el hilo
 * principal.
 */
@SuppressLint("StaticFieldLeak", "SetJavaScriptEnabled")
object CloudflareBrowser : BrowserEngine {
    private const val TAG = "CloudflareBrowser"
    private const val POLL_MS = 250L
    private const val PAGE_TIMEOUT_MS = 30_000L

    /**
     * Techo de una carga con desafío: todos los intentos de [HiddenSolve] (con alguien delante)
     * más la carga de la página final, y de sobra. Una redirección que nunca llega no puede
     * eternizar una petición.
     */
    private const val PAGE_TOTAL_TIMEOUT_MS = 120_000L

    private const val SELECTOR_TIMEOUT_MS = 10_000L
    private const val NO_REDIRECT_MS = 8_000L
    private const val FETCH_TIMEOUT_MS = 20_000L

    /**
     * La pestaña con la sesión resuelta se conserva entre pantallas y pausas de lectura: crear
     * otra vuelve a pedir el desafío. Dos horas cubren una lectura larga con pausas.
     */
    private const val IDLE_MS = 2 * 60 * 60_000L

    /** Tras un bloqueo o un rechazo del sitio, fallar al instante un rato (cambiar de red lo anula). */
    private const val COOLDOWN_MS = 30_000L

    /**
     * Tras un desafío que no se dejó superar, las peticiones de fondo del sitio fallan rápido un
     * rato en vez de volver a intentarlo una por una; las de la interfaz pueden reintentar cuando
     * quieran.
     */
    private const val SILENT_COOLDOWN_MS = 30_000L

    /**
     * Pestañas (WebViews) vivas a la vez, una por sitio. El refresco de la biblioteca puede pasar
     * por varios sitios con desafío a la vez: con pocas, la menos usada se cerraba en cuanto
     * quedaba libre y el sitio volvía a pedir la verificación en su siguiente petición.
     */
    private const val MAX_TABS = 3

    private val STATIC_EXTENSIONS = listOf(
        ".css", ".png", ".jpg", ".jpeg", ".gif", ".webp", ".avif", ".svg", ".ico",
        ".woff", ".woff2", ".ttf", ".otf", ".mp4", ".webm", ".mp3"
    )

    /** Imágenes, fuentes y vídeos: lo pesado que no hace falta para leer la página. */
    private val MEDIA_EXTENSIONS = listOf(
        ".png", ".jpg", ".jpeg", ".gif", ".webp", ".avif", ".svg", ".ico",
        ".woff", ".woff2", ".ttf", ".otf", ".mp4", ".webm", ".mp3"
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val tabs = LinkedHashMap<String, Tab>()

    /** Alcance de una pausa tras un fallo. */
    private enum class Pause { NONE, SILENT, ALL }

    /**
     * Pausa de un sitio tras un bloqueo o un rechazo: fallar al instante hasta [until]. Guarda
     * también las redes activas al marcarla: si cambian (Wifi ↔ datos, otro servidor VPN), ya no
     * cuenta.
     */
    private class SitePause(val until: Long, val networks: String)

    private val cooldownUntil = HashMap<String, SitePause>()

    /** Lo mismo, solo para las peticiones de fondo ([SILENT_COOLDOWN_MS]): la interfaz puede reintentar. */
    private val silentUntil = HashMap<String, Long>()
    private val failures = ConcurrentHashMap<String, String>()

    override fun acceptLanguage(): String = BrowserIdentity.acceptLanguage()

    override fun lastFailure(url: String): String = failures[originOf(url)].orEmpty()

    /** ¿Hay alguna actividad con vida, aunque esté en segundo plano, donde montar el WebView? */
    fun hasScreen(): Boolean = Foreground.hasScreen()

    override fun userAgent(): String = BrowserIdentity.userAgent()

    override fun cookies(url: String): String? = CookieManager.getInstance().getCookie(url)

    private fun hostActivity(): Activity? = Foreground.host()

    // ------------------------------------------------------------------------------- API

    override suspend fun load(request: BrowserRequest): BrowserPage? {
        // Bloquear el hilo principal esperando a un WebView sería un interbloqueo
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        return withContext(Dispatchers.Main) {
            val origin = originOf(request.url)
            if (paused(origin, request.foreground)) return@withContext null
            useTab(origin) { tab -> loadInTab(tab, request) }
        }
    }

    suspend fun loadUntil(
        url: String,
        expression: String,
        needsHuman: String?,
        foreground: Boolean,
        blocked: String?
    ): String? = withContext(Dispatchers.Main) {
        val origin = originOf(url)
        // De una descarga o una precarga ([CloudflareKiller.background]) no espera nadie
        val awaited = foreground && !CloudflareKiller.inBackground()
        if (paused(origin, awaited)) return@withContext null
        useTab(origin) { tab ->
            tab.mutex.withLock {
                val page = tab.page(url)
                val spec = Spec(
                    ready = "!!($expression)", human = needsHuman ?: "false",
                    blocked = blocked ?: "false", foreground = awaited,
                    blockLevel = Page.BLOCK_FULL
                )
                if (navigate(page, url, null, spec) !is Outcome.Ready) return@withLock null
                tab.warm = true
                page.eval(expression) as? String
            }
        }
    }

    /**
     * `/extnu/<id>/` → la web del traductor. Va por la MISMA pestaña del sitio que sus páginas:
     * las peticiones concurrentes (el lector reintenta, la precarga del siguiente capítulo)
     * esperan su turno y heredan la sesión que la primera haya ganado, en vez de abrir cada una
     * su propio desafío.
     */
    suspend fun resolveRedirect(url: String, referer: String?): String? =
        withContext(Dispatchers.Main) {
            val origin = originOf(url)
            val awaited = !CloudflareKiller.inBackground()
            if (paused(origin, awaited)) return@withContext null
            useTab(origin) { tab ->
                tab.mutex.withLock {
                    val page = tab.page(url)
                    val wasWarm = tab.warm
                    val before = page.web.url
                    tab.warm = false // la pestaña puede salir del sitio: se vuelve a entrar cuando haga falta
                    page.watchLeaving = true
                    try {
                        val outcome = navigate(page, url, referer, Spec(blockLevel = Page.BLOCK_FULL, foreground = awaited))
                        // La redirección se cortó antes de salir: la página del sitio que había sigue
                        // cargada (el desafío no hizo falta) y la pestaña sigue caliente para los fetch()
                        if (outcome is Outcome.Left && wasWarm && page.web.url == before) tab.warm = true
                        (outcome as? Outcome.Left)?.url
                    } finally {
                        page.watchLeaving = false
                    }
                }
            }
        }

    /** La pausa vigente de [origin]; la de otra red (o ya caducada) se olvida. */
    private fun pauseOf(origin: String): SitePause? {
        val pause = cooldownUntil[origin] ?: return null
        if (now() > pause.until || pause.networks != CloudflareKiller.activeNetworks()) {
            cooldownUntil.remove(origin)
            return null
        }
        return pause
    }

    /**
     * ¿Este sitio está en pausa para una petición de fondo? La pausa existe para que una descarga,
     * una precarga o el refresco de la biblioteca no vuelvan a esperar ni a pedir lo mismo en vano.
     * Una petición de la interfaz la ignora: detrás hay alguien que la ha pedido a propósito
     * (quizá acaba de cambiar de red o de servidor VPN).
     */
    private fun paused(origin: String, foreground: Boolean): Boolean =
        !foreground &&
            (pauseOf(origin) != null || (silentUntil[origin] ?: 0L) > now())

    // ------------------------------------------------------------------------------- Pestañas

    private class Tab(val origin: String) {
        val mutex = Mutex()
        var current: Page? = null
        var warm = false
        var users = 0
        var lastUse = 0L

        /**
         * La pestaña del sitio. Si cambió la actividad en pantalla (portada ↔ lector) y la
         * ventana anterior sigue viva, el WebView se muda a la nueva; si ya no existe (pantalla
         * recreada) se crea otro, porque el anterior no puede volver a dibujarse.
         */
        fun page(url: String): Page {
            val old = current
            val host = hostActivity()
            val usable = old != null && !old.dead &&
                    !(old.activity !== host && old.activity?.isDestroyed == true)
            if (usable) {
                old.remount(host)
                return old
            }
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
        // Con fetch preferido ([BrowserRequest.preferFetch]) la página sale de la pestaña con
        // fetch(), pero con la pestaña fría (o si el fetch recibe un desafío) se navega a la
        // propia página: ahí se resuelve el desafío de Cloudflare y la pestaña queda caliente
        val navigateWhenCold = document || (request.preferFetch && request.method == "GET")
        // Con selector la web puede necesitar scripts de terceros para pintar el contenido (no se
        // bloquea nada); sin selector se bloquea todo lo que no sea el documento. Con el bloqueo
        // ligero ([BrowserRequest.liteResources]) se dejan los scripts y estilos del propio sitio.
        val spec = Spec(
            ready = request.selector?.let { "!!document.querySelector(${JSONObject.quote(it)})" }
                ?: "true",
            selector = request.selector != null,
            foreground = request.foreground,
            blockLevel = when {
                request.liteResources -> Page.BLOCK_LITE
                request.selector == null -> Page.BLOCK_FULL
                else -> Page.BLOCK_NONE
            }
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

        // La pestaña fría solo necesita una página del sitio desde la que lanzar su fetch():
        // /robots.txt pesa nada, mientras que la portada tardaba segundos en cargar, y con el
        // selector de la petición encima, aguantaba otros diez esperando un elemento que no trae
        suspend fun warm(): Boolean =
            navigate(tab.page(request.url), tab.origin + "/robots.txt", null,
                Spec(foreground = spec.foreground, blockLevel = spec.blockLevel)) is Outcome.Ready

        var direct: BrowserPage? = null
        val ready = tab.mutex.withLock {
            val page = tab.page(request.url)
            if (tab.warm) return@withLock true
            if (navigateWhenCold) {
                direct = open(request.url)?.snapshot()
                direct != null
            } else warm()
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
                if (navigateWhenCold) open(request.url)?.snapshot() else {
                    warm()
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
        /** Expresión JS cierta en la página con la que el sitio rechaza la petición. */
        val blocked: String = "false",
        val selector: Boolean = false,
        /** Alguien espera esta página (ficha, búsqueda, capítulo del lector): condiciona los márgenes de [HiddenSolve]. */
        val foreground: Boolean = true,
        /** Cuánto se bloquea de lo que carga la página además del documento (ver [Page.BLOCK_*]). */
        val blockLevel: Int = Page.BLOCK_FULL
    )

    private sealed class Outcome {
        object Ready : Outcome()
        class Left(val url: String) : Outcome()
        object Failed : Outcome()
    }

    private suspend fun navigate(page: Page, url: String, referer: String?, spec: Spec): Outcome {
        val origin = originOf(url)
        val site = page.site
        failures.remove(origin)
        // La pausa solo la provocan los desafíos sin superar y los rechazos, en la medida en que
        // frenan cargas que iban a llegar a lo mismo: un enlace roto no frena a las demás
        fun fail(reason: String, pause: Pause = Pause.NONE): Outcome {
            Log.d(TAG, "$reason ($url)")
            failures[origin] = reason
            when (pause) {
                Pause.NONE -> Unit
                // Las peticiones de fondo del sitio fallan en el acto un rato; las de la interfaz
                // pueden volver a intentarlo cuando quieran
                Pause.SILENT -> silentUntil[origin] = now() + SILENT_COOLDOWN_MS
                Pause.ALL -> cooldownUntil[origin] = SitePause(
                    now() + COOLDOWN_MS, CloudflareKiller.activeNetworks()
                )
            }
            return Outcome.Failed
        }

        page.generation++
        page.status = 200
        page.leftTo = null
        page.blockLevel = spec.blockLevel
        suspend fun start() {
            // La página anterior no cuenta: hasta que llegue la nueva, nada está "listo"
            page.eval("window.__cfStale=1")
            page.error = null
            if (referer != null) page.web.loadUrl(url, mapOf("Referer" to referer))
            else page.web.loadUrl(url)
        }
        start()

        var startedAt = now()
        var idleAt = 0L
        // El desafío en curso: desde cuándo está, cuántas recargas se hicieron y cuántas veces
        // volvió a aparecer justo después de superarse ([HiddenSolve.Tracker])
        val solve = HiddenSolve.Tracker()
        var retried = false
        while (true) {
            delay(POLL_MS)
            followHost(page)
            page.checkLeft()
            page.leftTo?.let { return Outcome.Left(it) }
            if (page.dead) return fail("el WebView se cerró")
            page.error?.let { error ->
                // Un corte pasajero (la red cambia, se reinicia la conexión) tiene una segunda
                // oportunidad si el desafío aún no había empezado; lo demás se cuenta tal cual
                if (retried || solve.inChallenge || !isTransientNetworkError(error)) {
                    return fail("${CloudflareDetector.NETWORK_ERROR}$error")
                }
                Log.d(TAG, "error de red pasajero en $site ($error): se reintenta")
                retried = true
                delay(HiddenSolve.RELOAD_DELAY_MS)
                page.error = null
                startedAt = now()
                start()
            }

            val state = page.probe(spec)
            when (state) {
                "ready", "waiting" -> {
                    solve.onPage()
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
                    // Un captcha propio del sitio (Ranobes, FuckNovelpia) solo lo supera una persona
                    if (state == "human") return fail(CloudflareDetector.NEEDS_PERSON, Pause.SILENT)
                    val info = page.challengeInfo() ?: HiddenSolve.Info()
                    when (solve.onChallenge(now(), spec.foreground, info)) {
                        HiddenSolve.Action.WAIT -> Unit
                        HiddenSolve.Action.RELOAD -> {
                            // El desafío no avanzaba: otro, limpio
                            Log.d(TAG, "el desafío de $site no avanza; se recarga (intento ${solve.attempt + 2})")
                            delay(HiddenSolve.RELOAD_DELAY_MS)
                            if (page.dead) return fail("el WebView se cerró")
                            solve.onReloaded()
                            startedAt = now()
                            start()
                        }
                        HiddenSolve.Action.GIVE_UP -> return fail(
                            if (info.interactive) CloudflareDetector.NEEDS_PERSON else CloudflareDetector.UNSOLVED, Pause.SILENT
                        )
                    }
                }

                "blocked" -> {
                    // Solo la petición que alguien espera frena al sitio: la portada de un listado
                    // no frena la ficha que sí se pidió
                    val pause = if (spec.foreground) Pause.ALL else Pause.NONE
                    return fail(CloudflareDetector.BLOCKED, pause)
                }

                "rejected" -> {
                    // El sitio no quiere estas peticiones desde esta red: el interceptor
                    // deja de insistir con el navegador un rato
                    CloudflareKiller.reject(Uri.parse(url).host ?: site)
                    return fail("$site ha bloqueado las peticiones de esta red", Pause.ALL)
                }

                // Página de error de Cloudflare con código (1005: red vetada, 1015: límite de
                // peticiones): llega igual al navegador que a OkHttp; nada que esperar
                else -> if (state.startsWith("cferror")) {
                    val code = state.substringAfter("cferror").toIntOrNull()
                    if (code != null && (code in 1000..1008 || code == 1015)) {
                        CloudflareKiller.reject(Uri.parse(url).host ?: site)
                    }
                    return fail("$CloudflareDetector.CLOUDFLARE_ERROR$code", Pause.ALL)
                }
            }

            // Sin desafío en pantalla, una página que no termina de cargar en [PAGE_TIMEOUT_MS]
            // no va a terminar; y con él, tampoco una redirección que nunca llega ([PAGE_TOTAL_TIMEOUT_MS])
            if ((!solve.inChallenge && now() - startedAt > PAGE_TIMEOUT_MS) ||
                now() - startedAt > PAGE_TOTAL_TIMEOUT_MS
            ) {
                return fail("la página no terminó de cargar")
            }
        }
    }

    /**
     * Cambió la actividad en pantalla mientras se resolvía el desafío (tocar un capítulo abre el
     * lector): el WebView sigue en la ventana que se ve. En la anterior, que queda detenida, no se
     * dibuja y Turnstile no avanza. Si su ventana ya no existe, se suelta: la próxima petición de
     * este sitio crea otra pestaña en la nueva.
     */
    /**
     * Errores de Chromium que se arreglan solos con otra conexión. Los de nombre, ruta o SSL no:
     * repetirlos solo repite el fallo.
     */
    private fun isTransientNetworkError(description: String): Boolean = TRANSIENT_NETWORK_ERRORS.any { it in description }

    private val TRANSIENT_NETWORK_ERRORS = listOf(
        "ERR_CONNECTION_RESET", "ERR_CONNECTION_CLOSED", "ERR_CONNECTION_ABORTED", "ERR_TIMED_OUT",
        "ERR_NETWORK_CHANGED", "ERR_SOCKET_NOT_CONNECTED", "ERR_HTTP2_PROTOCOL_ERROR",
        "ERR_QUIC_PROTOCOL_ERROR", "ERR_HTTP2_PING_FAILED", "ERR_SSL_PROTOCOL_ERROR"
    )

    private fun followHost(page: Page) {
        val host = hostActivity() ?: return
        if (page.activity === host) return
        if (page.activity?.isDestroyed == true) {
            page.dead = true
            return
        }
        page.remount(host)
    }

    // ------------------------------------------------------------------------------- WebView

    private fun newPage(url: String): Page? {
        val activity = hostActivity()
        val ctx: Context = activity ?: context ?: return null
        val site = Uri.parse(url).host?.lowercase()?.removePrefix("www.") ?: return null
        return runCatching { Page(ctx, activity, site) }.getOrNull()
    }

    private class FetchResult(val page: BrowserPage, val challenged: Boolean)

    private class Page(ctx: Context, activity: Activity?, val site: String) {
        companion object {
            /** La página carga entera, como en un navegador. */
            const val BLOCK_NONE = 0
            /** Sin terceros ni imágenes/fuentes/vídeos; los scripts y estilos del sitio pasan. */
            const val BLOCK_LITE = 1
            /** Sólo el documento. */
            const val BLOCK_FULL = 2
        }

        /** Ventana a la que está montado el WebView: cambia con la actividad en pantalla. */
        var activity: Activity? = activity
            private set
        val web = WebView(ctx)

        @Volatile
        var blockLevel: Int = BLOCK_FULL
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
            val decor = activity?.windowIfAlive()
            if (decor != null) {
                if (web.parent !== decor) {
                    (web.parent as? ViewGroup)?.removeView(web)
                    decor.addView(
                        web, 0, ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    )
                }
            } else {
                (web.parent as? ViewGroup)?.removeView(web)
                web.layout(0, 0, 1080, 1920) // sin pantalla (descargas en segundo plano)
            }
        }

        /**
         * El WebView se muda a otra ventana: la navegación en curso sigue. Tras cerrarse la
         * ventana visible está suelto aunque la actividad no cambiara: se vuelve a montar.
         */
        fun remount(host: Activity?) {
            if (host === activity && web.parent != null) return
            activity = host
            runCatching { mountHidden() }.onFailure { dead = true }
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

        /**
         * Publicidad, rastreadores y estáticos fuera; lo de Cloudflare NUNCA se bloquea. Con
         * [BLOCK_LITE] los scripts, estilos y peticiones del propio sitio pasan (su JavaScript
         * corre, como al navegar a mano) y sólo se cortan los de terceros y sus imágenes, fuentes
         * y vídeos; con [BLOCK_FULL], todo lo que no sea el documento.
         */
        private fun blocked(uri: Uri): Boolean {
            val host = uri.host?.lowercase() ?: return false
            val path = uri.path?.lowercase().orEmpty()
            if (host == "cloudflare.com" || host.endsWith(".cloudflare.com")) return false
            if ("/cdn-cgi/" in path) return false
            if (host != site && !host.endsWith(".$site")) return true
            return if (blockLevel >= BLOCK_FULL) {
                STATIC_EXTENSIONS.any { path.endsWith(it) }
            } else {
                MEDIA_EXTENSIONS.any { path.endsWith(it) }
            }
        }

        private fun client() = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?, request: WebResourceRequest?
            ): WebResourceResponse? {
                if (request == null || request.isForMainFrame || blockLevel == BLOCK_NONE) return null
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

        /** loading | challenge | blocked (Cloudflare) | rejected (el sitio) | cferrorNNNN (página de error de Cloudflare) | human | ready | waiting */
        suspend fun probe(spec: Spec): String = eval(
            """
            (function(){try{
              if(window.__cfStale||!/^https?:/.test(location.protocol))return 'loading';
              var t=(document.title||'').toLowerCase();
              if(window._cf_chl_opt||t==='just a moment...'||document.querySelector(
                '#challenge-form,#challenge-running,#challenge-stage,#cf-challenge-running'))return 'challenge';
              // "error code: 1005" en texto plano, o el código dentro de #cf-error-details
              var d=document.body?document.body.innerText:'',m=/error code:?\s*(\d{4})/i.exec(d);
              if(m&&(document.querySelector('#cf-error-details')||/text\/plain/i.test(document.contentType)))return 'cferror'+m[1];
              if(t.indexOf('attention required')===0&&document.querySelector('#cf-error-details'))return 'blocked';
              if(t.indexOf('access denied')===0&&document.querySelector('#cf-error-details'))return 'blocked';
              if(${spec.blocked})return 'rejected';
              if(document.readyState==='loading'||!document.body)return 'loading';
              if(${spec.human})return 'human';
              return (${spec.ready})?'ready':'waiting';
            }catch(e){return 'loading';}})()
            """.trimIndent()
        ) as? String ?: "loading"

        /**
         * Lo que dice la página del desafío, en una sola evaluación por sondeo:
         *
         * - `n`: es OTRO documento desde la última vez (el desafío navega a la página real al
         *   superarse; si la nueva sigue siendo un desafío, el sitio lo está repitiendo). Se marca el
         *   documento actual para saberlo la siguiente vez.
         * - `i`: Cloudflare exige una persona (`window._cf_chl_opt.cType` es "interactive": hay que
         *   marcar la casilla de Turnstile, y ningún navegador oculto lo hace).
         * - `t`: el widget ya obtuvo su token (la redirección a la página real está al caer).
         *
         * Null si no se puede leer.
         */
        suspend fun challengeInfo(): HiddenSolve.Info? {
            val json = eval(
                """
                (function(){try{
                  var o=window._cf_chl_opt||{};
                  var r=document.querySelector('[id^="cf-chl-widget-"][id$="_response"]');
                  var n=!window.__qnDoc;window.__qnDoc=1;
                  return {n:n,i:o.cType==='interactive',t:!!(r&&r.value)};
                }catch(e){return null}})()
                """.trimIndent()
            ) as? JSONObject ?: return null
            return HiddenSolve.Info(
                json.optBoolean("n"), json.optBoolean("i"), json.optBoolean("t")
            )
        }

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

    private fun Activity.windowIfAlive(): ViewGroup? =
        takeIf { !isFinishing && !isDestroyed }?.window?.decorView as? ViewGroup

    private fun originOf(url: String): String {
        val uri = Uri.parse(url)
        return "${uri.scheme}://${uri.authority}"
    }

    private fun now() = System.currentTimeMillis()
}
