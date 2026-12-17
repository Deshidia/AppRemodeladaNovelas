package com.lagradost.quicknovel.providers

import android.webkit.CookieManager
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.quicknovel.*
import com.lagradost.quicknovel.mvvm.logError
import com.lagradost.quicknovel.network.BackgroundWebView
import com.lagradost.quicknovel.network.CloudflareKiller
import com.lagradost.quicknovel.network.VerificationWebView
import com.lagradost.quicknovel.util.AppUtils.parseJson
import com.lagradost.quicknovel.util.Coroutines.ioSafe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * Proveedor de https://ranobes.net (CMS DataLife Engine).
 *
 * PROTECCIÓN DEL SITIO (medida dic 2026): ranobes.net (y su espejo .com) ya no sirve las
 * páginas a cualquier cliente HTTP. Ante una identidad sospechosa o tras agotar un presupuesto
 * de ~45-48 peticiones por dirección, DDoS-Guard/«vb» intercala dos intersticiales:
 *
 *  1. «Проверяем браузер…» (HTTP 429): mini-página con script que recarga dos veces y
 *     reenvía a la misma URL con `?vb_nc=<token>`. Se resuelve SOLO en un navegador (JS).
 *  2. «Одну минуту…» (HTTP 503): captcha visual propio («Si es humano, pulse la imagen
 *     parecida», canvas 90x90 corrompido contra 6 opciones, prueba de trabajo SHA-256 y
 *     telemetría de puntero). Necesita que una PERSONA pulse la opción correcta; un fallo
 *     repetido provoca 403 durante 30 minutos.
 *
 * Al superarlo, la sesión queda en cookies del WebView (browser_check ~24 h, vb_t, …) y las
 * peticiones normales vuelven a funcionar un tiempo.
 *
 * Síntoma en la app: sin nada de esto, `app.get` devolvía el intersticial, el parser no
 * encontraba ni `#arrticle` ni `window.__DATA__` y el lector se quedaba en blanco / «Can't
 * load chapter» de forma intermitente (según cuándo agotaba el presupuesto la IP).
 *
 * Flujo de este proveedor (idéntico al de FuckNovelpiaProvider, ya probado en producción):
 *  - Petición directa OkHttp con la sesión del WebView ([CloudflareKiller.browserSessionHosts]
 *    adjunta cookies + User-Agent del WebView; el interceptor general no la borra nunca).
 *  - Si la respuesta es un intersticial: WebView oculto en ventana ([BackgroundWebView]),
 *    que resuelve solo la fase 1 (la 2 avisa enseguida con un centinela).
 *  - Si el captcha pide a una persona: diálogo visible ([VerificationWebView]) donde la
 *    persona pulsa la imagen una vez; las cookies quedan en el CookieManager del sistema.
 *  - Todo se cachea con TTL (listados 1 min, fichas/TOC 15 min, capítulos 30 min): menos
 *    peticiones → el presupuesto por dirección dura mucho más.
 *
 * El resto del parseo (selectores `#arrticle`, `window.__DATA__`, paginación del TOC a 25
 * capítulos por página) sigue siendo el del sitio (verificado contra lightnovel-crawler,
 * que sigue usándolos en 2026).
 *
 * FILTROS DE LA PESTAÑA (iguales al bloque «ranking-filter» de la web,
 * https://ranobes.net/ranking/, con las etiquetas en español):
 *  - «Rango del ranking» (rank-range): Mensual ≤30 d, Temporada 31-90 d, Trimestre 91-180 d,
 *    Semestral 181-365 d, 2 años 1/2 366-548 d, 2 años 2/2 549-731 d, 3 años 1/2 732-913 d,
 *    3 años 2/2 914-1095 d y Histórico >1095 d.
 *  - «Ordenar por» (rank-sort): Valoración, Comentarios, Vistas, Favoritos y Capítulos.
 *  - «Género»: los géneros de siempre (`/tags/genre/<género>/`, con el nombre en español y
 *    el valor original del sitio), que en la web conviven con el ranking.
 *
 * Las URLs siguen el patrón nativo del sitio: `/ranking/{orden}/{rango}/`, donde Vistas es el
 * orden por defecto (no lleva segmento) y Mensual el rango del estado inicial de la web
 * (`/ranking/month/`); la excepción es Temporada, cuyo enlace propio es la URL corta
 * `/ranking/` a secas. La paginación es la estándar del CMS (`/page/N/`, la misma de los
 * géneros). Con la pestaña sin filtros se ve el ranking mensual por vistas y el filtro se
 * pinta con «Mensual» y «Vistas» activos, exactamente el estado por defecto de la propia web.
 */
object RanobesProvider : MainAPI() {
    override val name = "Ranobes"
    override val mainUrl = "https://ranobes.net"
    override val hasMainPage = true
    override val iconId = R.drawable.icon_ranobes
    override val iconBackgroundId = R.color.white
    override val usesCloudFlareKiller = true
    override val rateLimitTime = 2000L
    override val hasReviews = true

    init {
        // Las verificaciones del sitio se ganan en el WebView (cookies en el CookieManager
        // del sistema): el interceptor adjunta esa sesión a cada petición OkHttp de este
        // host y, a diferencia del camino Cloudflare, nunca la borra ni la renueva.
        CloudflareKiller.browserSessionHosts.add("ranobes.net")
    }

    /**
     * Géneros del sitio (navegación `/tags/genre/<valor>/`). Ya no alimenta el desplegable
     * antiguo de la pestaña ([tags] queda vacío): los géneros, como el ranking, van por los
     * filtros propios ([pageFilterGroups]), que es la única superficie de filtros del tab.
     */
    private val genres = listOf(
        "Acción" to "Action",
        "Adulto" to "Adult",
        "Aventura" to "Adventure",
        "Comedia" to "Comedy",
        "Drama" to "Drama",
        "Ecchi" to "Ecchi",
        "Fantasía" to "Fantasy",
        "Juegos" to "Game",
        "Cambio de género" to "Gender%20Bender",
        "Harem" to "Harem",
        "Josei" to "Josei",
        "Histórico" to "Historical",
        "Terror" to "Horror",
        "Artes marciales" to "Martial%20Arts",
        "Maduro" to "Mature",
        "Mecha" to "Mecha",
        "Misterio" to "Mystery",
        "Psicológico" to "Psychological",
        "Romance" to "Romance",
        "Vida escolar" to "School%20Life",
        "Ciencia ficción" to "Sci-fi",
        "Seinen" to "Seinen",
        "Shōjo" to "Shoujo",
        "Shōnen" to "Shounen",
        "Vida cotidiana" to "Slice%20of%20Life",
        "Shōnen Ai" to "Shounen%20Ai",
        "Deportes" to "Sports",
        "Sobrenatural" to "Supernatural",
        "Erótico" to "Smut",
        "Tragedia" to "Tragedy",
        "Xianxia" to "Xianxia",
        "Xuanhuan" to "Xuanhuan",
        "Wuxia" to "Wuxia",
        "Yaoi" to "Yaoi",
    )

    // ================= Filtros (ranking de la web) =================

    /**
     * Rangos de días del «rank-range» de la web. `season` y `views` NO llevan segmento en la
     * URL (`/ranking/`, `/ranking/{orden}/`): los enlaces propios de esas dos opciones de la
     * web apuntan a la URL corta; se nombran igualmente para que el usuario pueda elegirlos
     * (y el resumen del filtro los muestre).
     */
    private val rankingRanges = listOf(
        SearchFilterOption("Mensual (≤30 días)", "month"),
        SearchFilterOption("Temporada (31-90 días)", "season"),
        SearchFilterOption("Trimestre (91-180 días)", "quarter"),
        SearchFilterOption("Semestral (181-365 días)", "bi_annual"),
        SearchFilterOption("2 años 1/2 (366-548 días)", "two_years"),
        SearchFilterOption("2 años 2/2 (549-731 días)", "two_years_2"),
        SearchFilterOption("3 años 1/2 (732-913 días)", "three_years"),
        SearchFilterOption("3 años 2/2 (914-1095 días)", "three_years_2"),
        SearchFilterOption("Histórico (>1095 días)", "all_time"),
    )

    /** Criterios del «rank-sort» de la web (Valoración, Comentarios, Vistas, Favoritos, Capítulos). */
    private val rankingSorts = listOf(
        SearchFilterOption("Valoración", "rated"),
        SearchFilterOption("Comentarios", "commented"),
        SearchFilterOption("Vistas", "views"),
        SearchFilterOption("Favoritos", "bookmarks"),
        SearchFilterOption("Capítulos", "chapters"),
    )

    /** Rango y orden que la web muestra al entrar sin elegir nada (Monthly y Views). */
    private const val DEFAULT_RANGE = "month"
    private const val DEFAULT_SORT = "views"

    override val searchFilters: List<SearchFilter> by lazy {
        listOf(
            SearchFilter(
                key = "range",
                label = "Rango del ranking",
                type = SearchFilterType.SINGLE,
                options = rankingRanges,
                emptyLabel = "Mensual (por defecto)",
                defaultValue = DEFAULT_RANGE,
            ),
            SearchFilter(
                key = "sort",
                label = "Ordenar por",
                type = SearchFilterType.SINGLE,
                options = rankingSorts,
                emptyLabel = "Vistas (por defecto)",
                defaultValue = DEFAULT_SORT,
            ),
            SearchFilter(
                key = "genre",
                label = "Género",
                type = SearchFilterType.MULTI,
                options = genres.map { SearchFilterOption(it.first, it.second) },
            ),
        )
    }

    /** Un desplegable por apartado, como en la web: rango y orden juntos forman su filtro. */
    override val pageFilterGroups: List<PageFilterGroup> by lazy {
        fun filterOf(key: String) = searchFilters.first { it.key == key }
        listOf(
            PageFilterGroup("Rango del ranking", listOf(filterOf("range"))),
            PageFilterGroup("Ordenar por", listOf(filterOf("sort"))),
            PageFilterGroup("Género", listOf(filterOf("genre"))),
        )
    }

    // Constantes y estado compartidos del proveedor (los «const val» no van en companion
    // dentro de un object standalone; viven directamente aquí).
    /** Listados (portada/búsqueda): se reusan un minuto */
    private const val LISTING_TTL_MS = 60_000L

    /** Fichas de novela y páginas del índice de capítulos: un cuarto de hora */
    private const val DETAIL_TTL_MS = 15 * 60_000L

    /** Texto de capítulos: es inmutable */
    private const val CHAPTER_TTL_MS = 30 * 60_000L

    /** Margen del WebView oculto antes de pedir ayuda a la persona.
     *  La fase 1 (vb_gate) se resuelve sola en ~4 s (dos recargas de 1,2 s + la página
     *  real); si lo que aparece es el captcha, el centinela avisa antes de este plazo. */
    private const val HIDDEN_TIMEOUT_S = 20L

    /** Plazo del diálogo visible: una persona resolviendo el captcha con calma. */
    private const val DIALOG_TIMEOUT_S = 150L

    /** Tras cancelar la verificación no se vuelve a mostrar durante este tiempo. */
    private const val DIALOG_COOLDOWN_MS = 60_000L

    /**
     * Los intersticiales del sitio son diminutos (429: ~1 KB; 503: ~30 KB) y las páginas
     * reales pesan mucho más: por encima de este tamaño no se buscan marcadores.
     */
    private const val SMALL_PAGE_CHARS = 40_000

    /** Elementos que demuestran que la página real del sitio ya cargó
     *  (ficha, listado, índice de capítulos o capítulo). */
    private const val CONTENT_SELECTOR =
        "#arrticle, h1.title, div.short-cont, ul.chapters-scroll-list, a.read-continue, div.chapters-list"

    /** Centinela que entrega el script del WebView oculto cuando el captcha necesita a
     *  una persona: así el diálogo salta en ~1 s en vez de esperar el plazo entero. */
    private const val NEEDS_HUMAN = "__ranobes_needs_human__"

    /** Reintentos ante fallos de red puros (timeout, conexión reiniciada, DNS). */
    private const val NETWORK_ATTEMPTS = 3

    /** Páginas de resultados de la búsqueda DLE que se piden por búsqueda (la 1 + extra). */
    private const val SEARCH_PAGES = 3

    /** Pausa base entre reintentos de red: se duplica en cada intento (más jitter). */
    private const val NETWORK_RETRY_DELAY_MS = 400L

    /** Una sola verificación a la vez (comparten cookies, no deben pisarse) */
    private val browserMutex = Mutex()

    @Volatile
    private var dialogDismissedAt = 0L

    private val listingCache = TtlCache<Document>(LISTING_TTL_MS, maxEntries = 20)
    private val detailCache = TtlCache<Document>(DETAIL_TTL_MS, maxEntries = 8)
    private val tocCache = TtlCache<Document>(DETAIL_TTL_MS, maxEntries = 8)
    private val chapterCache = TtlCache<String>(CHAPTER_TTL_MS, maxEntries = 60)

    /**
     * Caché en memoria con caducidad y tope de tamaño (portado de FuckNovelpiaProvider).
     * Al superar el tope se purgan las caducadas y, si aún sobran, las más viejas.
     */
    private class TtlCache<T : Any>(private val ttlMs: Long, private val maxEntries: Int = 20) {
        private val entries = ConcurrentHashMap<String, Pair<Long, T>>()

        fun get(key: String): T? {
            val entry = entries[key] ?: return null
            val (savedAt, value) = entry
            if (System.currentTimeMillis() - savedAt > ttlMs) {
                entries.remove(key)
                return null
            }
            return value
        }

        fun put(key: String, value: T) {
            val now = System.currentTimeMillis()
            entries[key] = now to value
            if (entries.size <= maxEntries) return

            val expiredKeys = ArrayList<String>()
            for ((k, v) in entries) {
                if (now - v.first > ttlMs) {
                    expiredKeys.add(k)
                }
            }
            for (k in expiredKeys) entries.remove(k)

            // Sin removeIf (API 24+; minSdk 21): expulsión una a una de las más viejas.
            while (entries.size > maxEntries) {
                var victimKey: String? = null
                var victimAt = Long.MAX_VALUE
                for ((k, v) in entries) {
                    if (v.first < victimAt) {
                        victimAt = v.first
                        victimKey = k
                    }
                }
                if (victimKey == null) break
                entries.remove(victimKey)
            }
        }
    }

    /**
     * Reintenta [block] ante fallos de red puros (timeout, conexión reiniciada, DNS)
     * con retardo exponencial y jitter.
     */
    private suspend fun <T> withNetworkRetries(tag: String, block: suspend () -> T): T {
        var lastError: Throwable? = null
        repeat(NETWORK_ATTEMPTS) { attempt ->
            try {
                return block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ErrorLoadingException) {
                throw e
            } catch (e: Throwable) {
                lastError = e
                logError(e)
                if (attempt + 1 < NETWORK_ATTEMPTS) {
                    delay(NETWORK_RETRY_DELAY_MS * (1L shl attempt) + Random.nextLong(200))
                }
            }
        }
        throw lastError ?: IllegalStateException("$tag falló sin excepción")
    }

    /**
     * Marcadores de las páginas de bloqueo del sitio: geobloqueo de DDoS-Guard y las dos
     * fases del anti-bot «vb». Solo se mira el cuerpo en páginas pequeñas.
     */
    private fun isBlockedPage(document: Document, responseText: String): Boolean {
        if (responseText.length < SMALL_PAGE_CHARS) {
            if (responseText.contains("vb-custom-captcha-target") ||
                responseText.contains("vb-captcha-shell") ||
                responseText.contains("vb_gate") ||
                responseText.contains("DDoS-Guard") ||
                responseText.contains("geoblocked") ||
                responseText.contains("restricted access from your current IP")
            ) {
                return true
            }
        }
        // Título de ambas fases («Одну минуту…»); también vale como señal en páginas grandes
        val title = document.title()
        return title.contains("Одну минуту") ||
            title.contains("DDoS-Guard")
    }

    /**
     * Expresión JavaScript para los WebView (oculto y diálogo): devuelve null mientras la
     * página no sea contenido real del sitio, y el HTML completo cuando lo sea.
     */
    private fun pageExpression(): String = """
        (function () {
            if (document.readyState === 'loading') return null;
            if (!/(^|\.)ranobes\.(net|com)$/.test(location.hostname)) return null;
            // Fase 1 (vb_gate, «Проверяем браузер»): se recarga sola con el token; no es contenido
            if (document.getElementById('vb-go')) return null;
            // Fase 2 (captcha visual «Одну минуту»): hace falta una persona; no es contenido
            if (document.getElementById('vb-captcha-shell')) return null;
            if (!document.querySelector('$CONTENT_SELECTOR')) return null;
            return document.documentElement.outerHTML;
        })()
    """.trimIndent()

    /**
     * Script del WebView oculto: sondea la expresión y entrega el HTML al puente; si
     * aparece el captcha, entrega el centinela para pedir ayuda cuanto antes.
     */
    private fun backgroundScript(): String = """
        var t = setInterval(function () {
            try {
                if (document.getElementById('vb-captcha-shell')) {
                    clearInterval(t);
                    NativeAndroid.onElementFound('$NEEDS_HUMAN');
                    return;
                }
                var r = ${pageExpression()};
                if (r) { clearInterval(t); NativeAndroid.onElementFound(r); }
            } catch (e) {}
        }, 500);
    """.trimIndent()

    /** Petición directa OkHttp. Devuelve null si la respuesta es un bloqueo del sitio. */
    private suspend fun requestDirect(url: String): Document? {
        val response = withNetworkRetries("GET $url") { app.get(url) }
        val code = response.code
        if (code !in 200..299) {
            // 429/403/503 son los intersticiales del sitio (o un bloqueo parecido):
            // que el WebView decida. Otros códigos son errores reales.
            if (code == 429 || code == 403 || code == 503) return null
            throw ErrorLoadingException("Ranobes devolvió HTTP $code.")
        }
        val document = response.document
        return document.takeUnless { isBlockedPage(it, response.text) }
    }

    /**
     * Descarga la página en el navegador: primero el WebView oculto en ventana (resuelve
     * solo la fase 1 y avisa enseguida si hay captcha) y, si hace falta una persona, el
     * diálogo visible de verificación. Las cookies quedan en el CookieManager del sistema.
     */
    private suspend fun requestInBrowser(url: String, interactive: Boolean): Document {
        if (!BackgroundWebView.isAvailable()) {
            throw ErrorLoadingException("Abre la app para completar la verificación de Ranobes.")
        }
        var html: String? = null
        try {
            val hidden = BackgroundWebView.run(
                url = url,
                script = backgroundScript(),
                timeoutSeconds = HIDDEN_TIMEOUT_S,
            )
            if (hidden != null && hidden != NEEDS_HUMAN) html = hidden
        } catch (e: Exception) {
            logError(e)
        }
        if (html == null && interactive &&
            System.currentTimeMillis() - dialogDismissedAt > DIALOG_COOLDOWN_MS
        ) {
            html = VerificationWebView.open(url, pageExpression(), timeoutSeconds = DIALOG_TIMEOUT_S)
            if (html == null) dialogDismissedAt = System.currentTimeMillis()
        }
        if (html == null) {
            throw ErrorLoadingException("No se completó la verificación de Ranobes. Vuelve a intentarlo.")
        }
        CookieManager.getInstance().flush()

        val document = Jsoup.parse(html, url)
        if (isBlockedPage(document, html)) {
            throw ErrorLoadingException("Ranobes ha bloqueado esta petición. Prueba de nuevo en unos minutos.")
        }
        return document
    }

    /**
     * Punto único de descarga de páginas HTML: directo con la sesión del navegador y, si
     * hay bloqueo, el navegador (oculto y, si hace falta, diálogo visible). La caché se
     * vuelve a mirar dentro del mutex para no descargar dos veces lo mismo.
     */
    private suspend fun fetchDocument(
        url: String,
        cache: TtlCache<Document>?,
        useCache: Boolean = true,
        interactive: Boolean = true,
    ): Document {
        if (useCache) cache?.get(url)?.let { return it }
        val direct = requestDirect(url)
        if (direct != null) {
            if (useCache) cache?.put(url, direct)
            return direct
        }

        return browserMutex.withLock {
            (if (useCache) cache?.get(url) else null)
                ?: requestInBrowser(url, interactive).also { if (useCache) cache?.put(url, it) }
        }
    }

    /**
     * Para puntos de entrada que no son páginas HTML (búsqueda POST, AJAX de reseñas):
     * comprueba si la sesión sirve con una sonda a la portada y, si no, la gana en el
     * navegador. Devuelve false si no se pudo (sin diálogo cuando no es interactiva).
     */
    private suspend fun ensureSession(interactive: Boolean): Boolean {
        if (requestDirectSafely()) return true
        return try {
            browserMutex.withLock {
                requestDirectSafely() ||
                    runCatching {
                        requestInBrowser("$mainUrl/", interactive)
                        true
                    }.getOrDefault(false)
            }
        } catch (e: Exception) {
            logError(e)
            false
        }
    }

    private suspend fun requestDirectSafely(): Boolean =
        runCatching { requestDirect("$mainUrl/") != null }.getOrDefault(false)

    // ================= Portada =================

    /**
     * Pestaña sin filtros elegidos: el ranking mensual por vistas, el estado por defecto de
     * la propia web. El parámetro [tag] ya no llega nunca (los géneros van por filtros, [tags]
     * está vacío), pero se respeta por si algo pide un listado de género directamente.
     */
    override suspend fun loadMainPage(
        page: Int, mainCategory: String?, orderBy: String?, tag: String?
    ): HeadMainPageResponse {
        if (tag != null) return genrePage(tag, page)
        return rankingPage(sort = null, range = null, page = page)
    }

    /**
     * Pestaña con los filtros del ranking ([pageFilterGroups]). Sin género, la URL nativa
     * `/ranking/{orden}/{rango}/` con su paginación `/page/N/`; con género, el listado de
     * siempre de ese género (la web no combina género y ranking en una misma lista).
     */
    override suspend fun loadMainPage(
        page: Int,
        filters: Map<String, List<String>>,
    ): HeadMainPageResponse {
        val genre = filters["genre"].orEmpty().firstOrNull { it.isNotBlank() }
        if (genre != null) return genrePage(genre, page)
        return rankingPage(
            sort = filters["sort"]?.firstOrNull { it.isNotBlank() },
            range = filters["range"]?.firstOrNull { it.isNotBlank() },
            page = page,
        )
    }

    /** Listado por género (navegación clásica, la misma de antes de los filtros). */
    private suspend fun genrePage(genre: String, page: Int): HeadMainPageResponse {
        val url = if (page <= 1) "$mainUrl/tags/genre/$genre/"
        else "$mainUrl/tags/genre/$genre/page/$page/"
        val document = fetchDocument(url, listingCache)
        return HeadMainPageResponse(url, parseListing(document))
    }

    /** Página de ranking con el orden y el rango elegidos (null = por defecto del sitio). */
    private suspend fun rankingPage(sort: String?, range: String?, page: Int): HeadMainPageResponse {
        val url = rankingUrl(sort, range, page)
        val document = fetchDocument(url, listingCache)
        return HeadMainPageResponse(url, parseListing(document))
    }

    /**
     * URL del ranking con el patrón nativo del sitio: `/ranking/{orden}/{rango}/` + `/page/N/`.
     * Vistas no lleva segmento (el enlace «Views» de la web apunta a `/ranking/{rango}/`) y
     * Temporada es la única opción cuyo enlace propio es `/ranking/` a secas.
     */
    private fun rankingUrl(sort: String?, range: String?, page: Int): String = buildString {
        append(mainUrl).append("/ranking")
        // «Vistas» no lleva segmento (su enlace en la web es la URL corta con el rango solo);
        // sin orden elegido la pestaña está viendo Vistas, que es el defecto de la web.
        if (!sort.isNullOrBlank() && sort != DEFAULT_SORT) append('/').append(sort)
        // Sin rango elegido la pestaña está viendo Mensual («Temporada» es la única opción
        // cuyo enlace propio es la URL corta `/ranking/` a secas).
        val rangeChosen = range?.takeIf { it.isNotBlank() } ?: DEFAULT_RANGE
        if (rangeChosen != "season") append('/').append(rangeChosen)
        append('/')
        if (page > 1) append("page/").append(page).append('/')
    }

    /**
     * Tarjetas de cualquier listado del sitio (géneros, ranking): las mismas que ya se
     * parseaban en la búsqueda, así todos los listados comparten portadas y títulos.
     * Si la página no trae la cuadrícula estándar (el ranking usa una plantilla propia),
     * se cae a cualquier ficha «h2.title» de la página — sacando también su póster, que
     * sin esto las tarjetas del ranking se quedaban con la portada en negro.
     */
    private fun parseListing(document: Document): List<SearchResponse> =
        document.select("div.short-cont").mapNotNull { h ->
            parseCard(h)
        }.ifEmpty {
            document.select("h2.title > a").mapNotNull { a ->
                val url = a.attr("href").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                newSearchResponse(name = a.text(), url = url) {
                    posterUrl = fixUrlNull(cardPoster(a))
                }
            }
        }

    /** Convierte una tarjeta «short-cont» en [SearchResponse] (título, enlace y portada). */
    private fun parseCard(h: Element): SearchResponse? {
        val h2 = h.selectFirst("h2.title > a") ?: return null
        val url = h2.attr("href").takeIf { it.isNotBlank() } ?: return null
        return newSearchResponse(name = h2.text(), url = url) {
            posterUrl = fixUrlNull(
                backgroundUrl(
                    h.selectFirst("div.cont.showcont > div > a > figure")?.attr("style")
                ) ?: imageSrc(h)
            )
        }
    }

    /**
     * Póster de una tarjeta del ranking: su plantilla no usa la cuadrícula «short-cont»,
     * así que desde el enlace del título se sube por los bloques que la envuelven (con
     * tope de niveles, para no arrastrar imágenes ajenas al listado) buscando primero un
     * figure con background-image — el formato de portada de la cuadrícula — y después
     * cualquier img, directa o de carga diferida.
     */
    private fun cardPoster(titleLink: Element): String? {
        var node: Element? = titleLink
        for (level in 1..3) {
            node = node?.parent() ?: return null
            val container: Element = node ?: return null
            backgroundUrl(
                container.selectFirst("figure[style]")?.attr("style")
                    ?: container.selectFirst("[style*=background]")?.attr("style")
            )?.let { return it }
            imageSrc(container)?.let { return it }
        }
        return null
    }

    /** La URL «url(…)» de un atributo style (admite comillas y espacios: como traiga el CMS). */
    private fun backgroundUrl(style: String?): String? {
        if (style.isNullOrBlank()) return null
        return Regex("""url\(\s*['"]?([^'")]+)['"]?\s*\)""", RegexOption.IGNORE_CASE)
            .find(style)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() }
    }

    /** La primera imagen de un bloque: directa o lazy (los marcadores habituales del DLE). */
    private fun imageSrc(container: Element): String? {
        for (img in container.select("img")) {
            for (attr in listOf("data-src", "data-original", "data-lazy-src", "src")) {
                val value = img.attr(attr).trim()
                if (value.isBlank()) continue
                // Placeholder típico del lazy-load del DLE: no es una portada real.
                if (value.contains("empty.", true) || value.contains("loading.", true)) continue
                return value
            }
        }
        return null
    }

    // ================= Búsqueda =================

    override suspend fun search(query: String): List<SearchResponse> = searchByText(query)

    /**
     * Búsqueda de la pestaña con filtros. Con texto: el buscador DLE (la web no combina
     * texto con ranking ni género, así que el texto manda y los filtros se ignoran, igual
     * que hace el buscador del sitio). Sin texto: el mismo listado que la pestaña con esos
     * filtros (ranking con su rango/orden o el género elegido), primera página.
     */
    override suspend fun search(
        query: String,
        filters: Map<String, List<String>>
    ): List<SearchResponse> {
        val anyFilter = filters.values.any { values -> values.any { it.isNotBlank() } }
        if (query.isBlank() && anyFilter) return loadMainPage(1, filters).list
        return searchByText(query)
    }

    /**
     * Búsqueda DLE en paralelo: la página 1 (la única que puede recurrir al WebView, lenta)
     * y las extra directas y sin WebView a la vez; si una extra falla o viene vacía, no
     * aporta nada. Todo deduplicado por URL conservando el orden del sitio. La caché es por
     * página ([searchPageDirect]), así una búsqueda repetida devuelve SIEMPRE las mismas
     * páginas que la primera vez y no solo la primera.
     */
    private suspend fun searchByText(query: String): List<SearchResponse> {
        var document = searchPageDirect(query, 0)
        if (document == null) {
            // Bloqueo del sitio: se gana la sesión en el navegador y se reintenta
            if (!ensureSession(interactive = true)) {
                throw ErrorLoadingException("No se completó la verificación de Ranobes. Vuelve a intentarlo.")
            }
            document = searchPageDirect(query, 0)
        }
        val realDocument = document ?: throw ErrorLoadingException(
            "Ranobes no respondió a la búsqueda. Prueba de nuevo en unos minutos."
        )

        val results = LinkedHashMap<String, SearchResponse>()
        parseSearch(realDocument).forEach { results.putIfAbsent(it.url, it) }

        // Páginas extra: solo con texto (la búsqueda vacía del sitio no pagina). Directas:
        // si la sesión está ganada no necesitan navegador y ahorran presupuesto por dirección.
        if (query.isNotBlank() && SEARCH_PAGES > 1) {
            coroutineScope {
                (1 until SEARCH_PAGES).map { page ->
                    async {
                        try {
                            searchPageDirect(query, page)?.let(::parseSearch)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            logError(e)
                            emptyList()
                        }
                    }
                }.awaitAll()
            }.forEach { rows -> rows?.forEach { results.putIfAbsent(it.url, it) } }
        }
        return results.values.toList()
    }

    /**
     * Una página de resultados del buscador DLE ([page] empieza en 0, `search_start`).
     * Nunca escala al navegador: un bloqueo devuelve null y lo gestiona [searchByText]
     * (página 1) o simplemente no aporta resultados (páginas extra).
     */
    private suspend fun searchPageDirect(query: String, page: Int): Document? {
        val pageCacheKey = "search:$query:$page"
        listingCache.get(pageCacheKey)?.let { return it }

        val response = withNetworkRetries("POST search") {
            app.post(
                "$mainUrl/index.php?do=search/", headers = mapOf(
                    "referer" to mainUrl,
                    "content-type" to "application/x-www-form-urlencoded",
                ), data = mapOf(
                    "do" to "search",
                    "subaction" to "search",
                    "search_start" to page.toString(),
                    "full_search" to "0",
                    "result_from" to (page * 10 + 1).toString(),
                    "story" to query,
                    "dosearch" to "Start search",
                    """dofullsearch\""" to "Advanced"
                )
            )
        }
        // Un bloqueo aquí solo lo resuelve el flujo con navegador de [searchByText];
        // las páginas extra directas devuelven null y no aportan resultados.
        if (response.code !in 200..299) return null
        val document = response.document
        if (isBlockedPage(document, response.text)) return null
        listingCache.put(pageCacheKey, document)
        return document
    }

    private fun parseSearch(document: Document): List<SearchResponse> =
        document.select("div.short-cont").mapNotNull(::parseCard)

    // ================= Ficha de la novela =================

    override suspend fun load(url: String): LoadResponse? {
        val document = fetchDocument(url, detailCache)
        val name = document.selectFirst("h1.title")?.ownText()
            ?: throw ErrorLoadingException("No se encontró la ficha de la novela en Ranobes.")
        val chapters = getChapters(document)
        return newStreamResponse(url = url, name = name, data = chapters) {
            author = document.select("h1.title > span").last()?.text()
            tags = document.select("#mc-fs-genre > div > a").map {
                it.text()
            }
            try {
                score = Score.from5(
                    document.selectFirst("#rate_b > div > div > div > span.bold")?.text()
                        ?.substringBefore("/")
                )
            } catch (_: Throwable) {
            }
            // Los votos de la ficha: sin «!!» (el elemento puede no estar y antes tiraba un
            // NPE silencioso dentro del try)
            peopleVoted = document.selectFirst("div.rate-stat-num > span.small.grey")
                ?.text()?.filter { it.isDigit() }?.toIntOrNull()
            synopsis = document.selectFirst("div.moreless")?.text()
            // Vistas: selector exacto y, si la página reordenó la lista, un respaldo que
            // busca la fila «View…» por su título en vez de por su posición.
            views = document.selectFirst("#fs-info > div.r-fullstory-spec > ul:nth-child(2) > li:nth-child(1) > span")
                ?.text()?.filter { it.isDigit() }?.toIntOrNull()
                ?: document.select("#fs-info li[title]").firstOrNull {
                    it.attr("title").contains("iew", ignoreCase = true)
                }?.selectFirst("span")?.text()?.filter { it.isDigit() }?.toIntOrNull()
            posterUrl = fixUrlNull(document.selectFirst("div.poster > a > img")?.attr("src"))
            val statusHeader =
                document.selectFirst("li[title=Original status in: Chinese, Japanese, English, etc.] > span")
            setStatus(statusHeader?.text())
            related = getRelated(document)
            reviewData = document.selectFirst("input[name=newsid]")?.attr("value")
        }
    }

    private fun getRelated(dc: Document): List<SearchResponse> {
        return dc.select("div.tab-content > div.tab-pane > div.story_line").mapNotNull { element ->
            val href = element.selectFirst("a")?.attr("href") ?: return@mapNotNull null
            val title = element.selectFirst("span.title")?.text() ?: return@mapNotNull null
            newSearchResponse(
                name = title,
                url = href
            ) {
                posterUrl =
                    element.selectFirst("i.image.cover")?.attr("style")?.substringAfter(":url(")
                        ?.substringBefore(")")
            }
        }
    }

    // ================= Reseñas =================

    override suspend fun loadReviews(url: String, page: Int, data: String?): List<UserReview> {
        val id = data ?: return emptyList()
        val ajaxUrl =
            "$mainUrl/engine/ajax/controller.php?mod=comments&cstart=$page&news_id=$id&skin=Dark"

        // Las reseñas son secundarias: se intenta directo, se gana la sesión si hay
        // bloqueo (sin diálogo) y, si sigue sin salir, lista vacía.
        var res = withNetworkRetries("GET reviews") {
            app.get(ajaxUrl).parsedSafe<RanobesCommentsResponse>()
        }
        if (res?.comments == null && ensureSession(interactive = false)) {
            res = withNetworkRetries("GET reviews retry") {
                app.get(ajaxUrl).parsedSafe<RanobesCommentsResponse>()
            }
        }
        val htmlContent = res?.comments ?: return emptyList()
        val document = Jsoup.parse(htmlContent)

        return document.select("div.comment").mapNotNull { item ->
            val info = item.selectFirst("div.com_info")
            val body = item.selectFirst("div.com_content")

            val contentElement = body?.selectFirst("div.cont-text")

            val isSpoiler =
                // getElementsByClass no lleva punto delante: con ".spoiler-cont" nunca
                // encontraba nada y los spoilers siempre se marcaban como texto normal
                contentElement?.select(".spoiler-cont")?.isNotEmpty() == true

            val reviewTxt = contentElement?.text() ?: ""
            if (reviewTxt.isBlank()) return@mapNotNull null

            val scoreRaw = item.selectFirst("span.review-rating-num")?.text()?.toFloatOrNull()
            val overallScore = scoreRaw?.times(200)?.toInt()

            newReview(reviewTxt) {
                username = info?.selectFirst(".name")?.text()
                date = info?.selectFirst("time")?.text()
                avatarUrl = info?.selectFirst(".avatar .cover")?.attr("style")
                    ?.substringAfter("url(")
                    ?.substringBefore(")")
                    ?.replace("'", "")

                rating = overallScore
                containsSpoilers = isSpoiler
            }
        }
    }

    // ================= Índice de capítulos =================

    private fun getChapters(document: Document): List<ChapterData> {
        val chapterListUrl = fixUrlNull(document.selectFirst("a.read-continue")?.attr("href"))
        val totalChapters =
            document.selectFirst("li[title=\"Glossary + illustrations + division of chapters, etc.\"] span")
                ?.text()?.replace(Regex("[^0-9]"), "")?.toIntOrNull() ?: 0
        if (totalChapters > 25 && chapterListUrl != null) {
            // Lista perezosa: cada capítulo se resuelve bajo demanda contra la página del
            // índice que le toca (25 capítulos por página), sin descargar el índice entero.
            return (0..<totalChapters).map { chapterNumber ->
                val chapterUrl = "$chapterListUrl-------$chapterNumber-------$totalChapters"
                newChapterData("Chapter ${chapterNumber + 1}", chapterUrl)
            }
        }

        return document.select("ul.chapters-scroll-list li").reversed()
            .mapIndexedNotNull { index, li ->
                val name = li.selectFirst("span.title")?.text() ?: "Chapter $index"
                val url = li.selectFirst("a")?.attr("href") ?: ""
                newChapterData(name, url)
            }
    }

    /**
     * Capítulos de una página del índice: primero `window.__DATA__` (el JSON del sitio) y,
     * como respaldo, los enlaces del HTML deduplicados por su id numérico. Siempre en orden
     * de lectura (el más antiguo primero), como espera la paginación de [loadHtml].
     */
    private fun getChapter(document: Document): List<String> {
        val script = document.selectFirst("script:containsData(window.__DATA__)")?.data()
        if (script != null) {
            val jsonString = extractBalancedJson(script.substringAfter("window.__DATA__"))
            val chapters = jsonString?.let {
                runCatching { parseJson<Root>(it) }.getOrNull()?.chapters
            }
            if (!chapters.isNullOrEmpty()) {
                return chapters.mapNotNull { it.link }.reversed()
            }
        }

        // Respaldo: el id numérico del enlace crece con la publicación, así que ordenar
        // por él restaura el orden de lectura aunque la página cambie de marcado.
        val byNumber = LinkedHashMap<Long, String>()
        for (href in document.select("a[href*='/chapters/']").map { it.attr("href") }) {
            val match = Regex("""/chapters/[^/]+/(\d+)-""").find(href) ?: continue
            val number = match.groupValues[1].toLongOrNull() ?: continue
            byNumber.putIfAbsent(number, href)
        }
        return byNumber.toSortedMap().values.toList()
    }

    /** Extrae el objeto JSON que sigue a «window.__DATA__» contando llaves (respetando cadenas). */
    private fun extractBalancedJson(scriptData: String): String? {
        val braceStart = scriptData.indexOf('{')
        if (braceStart == -1) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in braceStart until scriptData.length) {
            val c = scriptData[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return scriptData.substring(braceStart, i + 1)
                }
            }
        }
        return null
    }

    private fun getPaginationPositionAndRelativeIndexDescendant(
        arguments: List<String>,
        itemsPerPage: Int
    ): Pair<Int, Int> {
        val chapterBigIndex = arguments[1].toIntOrNull()
            ?: throw ErrorLoadingException("Capítulo de Ranobes corrupto.")
        val totalChapters = arguments[2].toIntOrNull()
            ?: throw ErrorLoadingException("Capítulo de Ranobes corrupto.")
        val totalPages = (totalChapters + itemsPerPage - 1) / itemsPerPage

        val page = (totalChapters - 1 - chapterBigIndex) / itemsPerPage + 1

        val chaptersInLastPage = totalChapters % itemsPerPage.let {
            if (it == 0) itemsPerPage else it
        }

        val index = if (page == totalPages) {
            chapterBigIndex % itemsPerPage
        } else {
            (chapterBigIndex - chaptersInLastPage) % itemsPerPage
        }

        return page to index
    }

    // ================= Lector =================

    override suspend fun loadHtml(url: String): String? {
        val html = fetchChapter(url)
        // Precarga silenciosa del siguiente capítulo: nunca despierta el diálogo de
        // verificación. El índice ya está cacheado, así que solo cuesta una petición
        // que la persona gastaría de todos modos al pasar de página.
        nextSchemeUrl(url)?.let { siguiente ->
            ioSafe {
                runCatching { fetchChapter(siguiente, interactive = false) }
                    .onFailure { logError(it) }
            }
        }
        return html
    }

    /** Como [loadHtml] pero descargando de nuevo: «Recargar capítulo» no sirve la caché. */
    override suspend fun reloadHtml(url: String): String? = fetchChapter(url, useCache = false)

    /** URL perezosa del capítulo siguiente dentro del esquema de la ficha. */
    private fun nextSchemeUrl(url: String): String? {
        val parts = url.split("-------")
        if (parts.size < 3) return null
        val nextIndex = parts[1].toIntOrNull()?.plus(1) ?: return null
        val total = parts[2].toIntOrNull() ?: return null
        if (nextIndex >= total) return null
        return "${parts[0]}-------$nextIndex-------$total"
    }

    private suspend fun fetchChapter(
        url: String,
        useCache: Boolean = true,
        interactive: Boolean = true,
    ): String {
        val parts = url.split("-------")
        return if (parts.size < 3) {
            // URL directa de capítulo (novelas cortas listadas en la propia ficha)
            fetchChapterByUrl(url, useCache, interactive)
        } else {
            fetchChapterByScheme(parts, useCache, interactive)
        }
    }

    private suspend fun fetchChapterByScheme(
        parts: List<String>,
        useCache: Boolean,
        interactive: Boolean,
    ): String {
        val baseUrl = parts[0].removeSuffix("/")
        val itemsPerPage = 25

        val (page, index) = getPaginationPositionAndRelativeIndexDescendant(
            parts,
            itemsPerPage
        )

        val pageUrl = if (page <= 1) "$baseUrl/" else "$baseUrl/page/$page/"
        val tocDocument = fetchDocument(pageUrl, tocCache, useCache, interactive)
        val chaptersInPage = getChapter(tocDocument)

        val chapterUrl = chaptersInPage.getOrNull(index)
            ?: throw ErrorLoadingException(
                "Ranobes ya no lista este capítulo (¿se actualizó la novela?). " +
                    "Vuelve a abrir la ficha para refrescar el índice."
            )
        return fetchChapterByUrl(chapterUrl, useCache, interactive)
    }

    private suspend fun fetchChapterByUrl(
        chapterUrl: String,
        useCache: Boolean,
        interactive: Boolean,
    ): String {
        if (useCache) chapterCache.get(chapterUrl)?.let { return it }
        // Sin mutex aquí: fetchDocument ya serializa la parte del navegador y un Mutex de
        // corrutina NO es reentrante (anidarlo con el de fetchDocument sería un bloqueo).
        // Si dos corrutinas descargan el mismo capítulo a la vez, la última simplemente
        // sobreescribe la caché con el mismo contenido.
        val document = fetchDocument(chapterUrl, null, useCache, interactive)
        val html = extractChapterHtml(document) ?: throw ErrorLoadingException(
            "No se encontró el texto del capítulo en Ranobes. El lector puede haber cambiado."
        )
        if (useCache) chapterCache.put(chapterUrl, html)
        return html
    }

    /** HTML del capítulo para el lector: título + contenido limpio, con imágenes resueltas. */
    private fun extractChapterHtml(document: Document): String? {
        val title =
            document.selectFirst("#dle-content > article > div.block.story.shortstory > h1")?.html()
                ?: ""
        val content = document.selectFirst("#arrticle") ?: return null
        content.select("script, style, iframe, noscript, ins.adsbygoogle, .adsbygoogle").remove()
        content.select("img").forEach { img ->
            // El sitio difiere imágenes: data-src trae la real y src el marcador
            val lazy = img.attr("data-src")
            if (lazy.isNotBlank()) img.attr("src", lazy)
            val src = img.attr("src")
            if (src.isNotBlank()) {
                fixUrlNull(src)?.let { fixed -> img.attr("src", fixed) }
            }
        }
        if (content.text().isBlank() && content.select("img").isEmpty()) return null
        return title + content.html()
    }

    // ================= Modelos del sitio =================

    data class Root(
        @JsonProperty("book_title")
        val bookTitle: String? = null,
        @JsonProperty("book_link")
        val bookLink: String? = null,
        @JsonProperty("book_id")
        val bookId: Long? = null,
        @JsonProperty("chapters")
        val chapters: List<Chapter> = emptyList(),
        @JsonProperty("pages_count")
        val pagesCount: Long? = null,
        @JsonProperty("count_all")
        val countAll: Long? = null,
        @JsonProperty("cstart")
        val cstart: Long? = null,
        @JsonProperty("limit")
        val limit: Long? = null,
        @JsonProperty("search")
        val search: String? = null,
        @JsonProperty("default")
        val default: List<Any?> = emptyList(),
        @JsonProperty("search_timeout")
        val searchTimeout: Any? = null,
    )

    data class Chapter(
        @JsonProperty("id")
        val id: String? = null,
        @JsonProperty("title")
        val title: String? = null,
        @JsonProperty("date")
        val date: String? = null,
        @JsonProperty("comm_num")
        val commNum: String? = null,
        @JsonProperty("show_date")
        val showDate: String? = null,
        @JsonProperty("link")
        val link: String? = null,
    )

    data class RanobesCommentsResponse(
        @JsonProperty("comments") val comments: String? = null
    )
}
