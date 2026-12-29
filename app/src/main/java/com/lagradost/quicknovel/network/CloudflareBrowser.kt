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
import com.lagradost.quicknovel.Foreground
import com.lagradost.quicknovel.BaseApplication.Companion.context
import com.lagradost.quicknovel.R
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
 *   hace la app contra un sitio pasa por SU pestaña, de una en una: un solo desafío, una sola
 *   ventana, y la sesión ganada sirve al resto de peticiones que esperaban.
 * - La ventana solo se enseña si el desafío sigue ahí tras la espera oculta y la petición viene
 *   de la interfaz (una descarga o una precarga nunca interrumpe). Se enseña EL MISMO WebView, sin
 *   reiniciar el desafío, y se cierra sola.
 *
 * La ventana es la actividad en primer plano, sea la principal o el lector ([Foreground]): en la
 * actividad principal, que queda detenida mientras se lee, el WebView no se dibuja y Turnstile no
 * avanza. Todo el estado se toca solo en el hilo principal.
 */
@SuppressLint("StaticFieldLeak", "SetJavaScriptEnabled")
object CloudflareBrowser : BrowserEngine {
    private const val TAG = "CloudflareBrowser"
    private const val POLL_MS = 250L
    private const val PAGE_TIMEOUT_MS = 30_000L

    /**
     * Oculto, con la app en primer plano y alguien delante: si no pasa, se le enseña la ventana.
     * El desafío de Cloudflare tarda a veces varios segundos en resolverse solo (más en un móvil
     * modesto o con mala red); con un margen corto la ventana salía antes de tiempo y había que
     * pulsarla a mano en cada carga. Se prefiere esperar un poco más a interrumpir a quien lee.
     */
    private const val HIDDEN_MS = 18_000L

    /** Sin nadie a quien preguntar (app en segundo plano, descargas): solo margen antes de rendirse. */
    private const val HIDDEN_SILENT_MS = 12_000L

    /**
     * Este sitio ya pidió ayuda hace poco. Antes se le daban solo 4 s: si el desafío tardaba un
     * poco más en resolverse solo, la ventana volvía a salir en la siguiente carga. Ahora se le
     * deja el mismo margen que a cualquier desafío.
     */
    private const val HIDDEN_REPEAT_MS = 15_000L
    private const val HUMAN_MEMORY_MS = 10 * 60_000L
    private const val SELECTOR_TIMEOUT_MS = 10_000L
    private const val NO_REDIRECT_MS = 8_000L
    private const val HUMAN_TIMEOUT_MS = 180_000L
    private const val FETCH_TIMEOUT_MS = 20_000L

    /**
     * La pestaña con la sesión resuelta se conserva entre pantallas y pausas de lectura: crear
     * otra re-desafía (y re-abre la ventana donde hace falta ayuda). Dos horas cubren una
     * lectura larga con pausas sin volver a pedir la verificación.
     */
    private const val IDLE_MS = 2 * 60 * 60_000L
    private const val COOLDOWN_MS = 30_000L

    /** Tras quedarse sin ventana una petición de fondo, las demás del sitio fallan rápido un rato. */
    private const val SILENT_COOLDOWN_MS = 30_000L
    private const val MAX_TABS = 2

    /** Causas de un fallo ([lastFailure]): los proveedores las convierten en un mensaje útil. */
    const val NEEDS_PERSON = "requiere verificación manual"
    const val CANCELLED = "verificación cancelada"
    const val UNFINISHED = "verificación sin completar"
    /** Cloudflare rechazó esta conexión con una de sus páginas de bloqueo ("Attention Required", "Access denied"). */
    const val BLOCKED = "Cloudflare ha bloqueado esta petición"
    /** Página de error de Cloudflare con código; va seguida del código (1005, 1015…), que dice qué hacer. */
    const val CLOUDFLARE_ERROR = "error de Cloudflare "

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
    private var dialogOwner: Page? = null

    /** Alcance de una pausa tras un fallo. */
    private enum class Pause { NONE, SILENT, ALL }

    /** Tras cancelar la ventana o no pasar el desafío, fallar al instante un rato. */
    private val cooldownUntil = HashMap<String, Long>()

    /** Lo mismo, solo para las peticiones que no pueden pedir ventana (la interfaz sigue normal). */
    private val silentUntil = HashMap<String, Long>()
    private val failures = ConcurrentHashMap<String, String>()

    /** Cuándo pidió por última vez una persona este sitio. */
    private val humanAt = HashMap<String, Long>()

    fun lastFailure(url: String): String = failures[originOf(url)].orEmpty()

    /** ¿Hay alguna actividad con vida, aunque esté en segundo plano, a la que pedir ayuda? */
    fun hasScreen(): Boolean = Foreground.hasScreen()

    override fun userAgent(): String = BrowserIdentity.userAgent()

    override fun cookies(url: String): String? = CookieManager.getInstance().getCookie(url)

    private fun hostActivity(): Activity? = Foreground.host()

    private fun resumedActivity(): Activity? = Foreground.resumedActivity()

    // ------------------------------------------------------------------------------- API

    override suspend fun load(request: BrowserRequest): BrowserPage? {
        // Bloquear el hilo principal esperando a un WebView sería un interbloqueo
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        return withContext(Dispatchers.Main) {
            val origin = originOf(request.url)
            if (paused(origin, request.interactive)) return@withContext null
            useTab(origin) { tab -> loadInTab(tab, request) }
        }
    }

    suspend fun loadUntil(
        url: String,
        expression: String,
        needsHuman: String?,
        interactive: Boolean,
        blocked: String?
    ): String? = withContext(Dispatchers.Main) {
        val origin = originOf(url)
        val wantsWindow = interactive && !CloudflareKiller.inBackground()
        if (paused(origin, wantsWindow)) return@withContext null
        useTab(origin) { tab ->
            tab.mutex.withLock {
                val page = tab.page(url)
                val spec = Spec(
                    ready = "!!($expression)", human = needsHuman ?: "false",
                    blocked = blocked ?: "false", interactive = wantsWindow,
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
            val wantsWindow = !CloudflareKiller.inBackground()
            if (paused(origin, wantsWindow)) return@withContext null
            useTab(origin) { tab ->
                tab.mutex.withLock {
                    val page = tab.page(url)
                    val wasWarm = tab.warm
                    val before = page.web.url
                    tab.warm = false // la pestaña puede salir del sitio: se vuelve a entrar cuando haga falta
                    page.watchLeaving = true
                    try {
                        val outcome = navigate(page, url, referer, Spec(blockLevel = Page.BLOCK_FULL, interactive = wantsWindow))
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

    /**
     * ¿Este sitio está en pausa para una petición que puede (o no) pedir ventana? La pausa de las
     * peticiones de fondo existe para que una descarga o una precarga no vuelva a esperar ni a
     * pedir lo mismo en vano; una petición de la interfaz la ignora, porque detrás hay alguien
     * que acaba de cambiar de red o de servidor VPN y recarga a propósito (la ventana que
     * canceló no vuelve a salir igual: ver [navigate]).
     */
    private fun paused(origin: String, wantsWindow: Boolean): Boolean =
        !wantsWindow &&
            ((cooldownUntil[origin] ?: 0L) > now() || (silentUntil[origin] ?: 0L) > now())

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
            interactive = request.interactive,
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
                Spec(interactive = spec.interactive, blockLevel = spec.blockLevel)) is Outcome.Ready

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
        val interactive: Boolean = true,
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
                // Sin ventana no hay nada que hacer hasta que alguien la resuelva desde la
                // interfaz: las demás peticiones de fondo del sitio fallan en el acto un rato
                Pause.SILENT -> silentUntil[origin] = now() + SILENT_COOLDOWN_MS
                Pause.ALL -> cooldownUntil[origin] = now() + COOLDOWN_MS
            }
            return Outcome.Failed
        }

        page.eval("window.__cfStale=1")
        page.generation++
        page.status = 200
        page.error = null
        page.leftTo = null
        page.blockLevel = spec.blockLevel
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
        // Oculto, un desafío se aguanta tanto como se vea que puede terminar solo
        fun hiddenBudget(): Long = when {
            now() - (humanAt[origin] ?: 0L) < HUMAN_MEMORY_MS -> HIDDEN_REPEAT_MS
            spec.interactive && resumedActivity() != null -> HIDDEN_MS
            else -> HIDDEN_SILENT_MS
        }
        try {
            while (true) {
                delay(POLL_MS)
                if (dialog == null) followHost(page)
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

                    "blocked" -> {
                        // Solo la petición que iba a pedir ayuda frena al sitio: la portada de
                        // un listado no frena la ficha que sí la pedía
                        val pause = if (spec.interactive) Pause.ALL else Pause.NONE
                        return fail(BLOCKED, pause)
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
                        return fail("$CLOUDFLARE_ERROR$code", Pause.ALL)
                    }
                }

                if (dialog != null) {
                    // Pantalla recreada con la ventana abierta: soltar el turno ya
                    if (page.activity?.isDestroyed == true) return fail("la pantalla se cerró")
                    if (cancelled) {
                        // La persona dijo que no: nada de este sitio vuelve a preguntar un rato
                        return fail(CANCELLED, Pause.ALL)
                    }
                    if (now() - shownAt > HUMAN_TIMEOUT_MS) {
                        return fail(UNFINISHED, Pause.ALL)
                    }
                    continue
                }

                val needsPerson = state == "human" ||
                        (state == "challenge" && now() - challengeAt > hiddenBudget())
                if (needsPerson) {
                    if ((cooldownUntil[origin] ?: 0L) > now()) {
                        return fail(CANCELLED)
                    }
                    // Una descarga o una precarga, o la app en segundo plano: la ventana solo la
                    // merece algo que una persona está esperando
                    val activity = resumedActivity()
                    if (!spec.interactive || activity == null) {
                        return fail(NEEDS_PERSON, Pause.SILENT)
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
                        humanAt[origin] = now()
                        dialog = show(page, activity, reload = state == "human") { cancelled = true }
                        shownAt = now()
                        if (dialog == null) return fail("no se pudo enseñar la ventana", Pause.SILENT)
                    }
                } else if (now() - startedAt > PAGE_TIMEOUT_MS + HIDDEN_SILENT_MS ||
                    (challengeAt == 0L && now() - startedAt > PAGE_TIMEOUT_MS)
                ) {
                    return fail("la página no terminó de cargar")
                }
            }
        } finally {
            dialog?.let { hide(page, it) }
        }
    }

    /**
     * Cambió la actividad en pantalla mientras se resolvía el desafío (tocar un capítulo abre el
     * lector): el WebView sigue en la ventana que se ve. En la anterior, que queda detenida, no se
     * dibuja y Turnstile no avanza. Si su ventana ya no existe, se suelta: la próxima petición de
     * este sitio crea otra pestaña en la nueva.
     */
    private fun followHost(page: Page) {
        val host = hostActivity() ?: return
        if (page.activity === host) return
        if (page.activity?.isDestroyed == true) {
            page.dead = true
            return
        }
        page.remount(host)
    }

    private fun show(
        page: Page,
        activity: Activity,
        reload: Boolean,
        onCancel: () -> Unit
    ): AlertDialog? {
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
            // El nombre del sitio dice quién está pidiendo la verificación
            .setTitle(activity.getString(R.string.site_verification_title_format, page.site))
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
            page.blockLevel = Page.BLOCK_NONE
            web.reload()
        }
        return dialog
    }

    private fun hide(page: Page, dialog: AlertDialog) {
        if (dialogOwner === page) dialogOwner = null
        (page.web.parent as? ViewGroup)?.removeView(page.web)
        runCatching { dialog.dismiss() }
        if (!page.dead) page.remount(hostActivity())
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
