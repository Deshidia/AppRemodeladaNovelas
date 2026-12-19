package com.lagradost.quicknovel.providers

import com.lagradost.quicknovel.ChapterData
import com.lagradost.quicknovel.EPUB_CURRENT_POSITION
import com.lagradost.quicknovel.EPUB_CURRENT_POSITION_CHAPTER
import com.lagradost.quicknovel.ErrorLoadingException
import com.lagradost.quicknovel.HeadMainPageResponse
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.MainActivity
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.PageFilterGroup
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.ReleaseStatus
import com.lagradost.quicknovel.SearchFilter
import com.lagradost.quicknovel.SearchFilterOption
import com.lagradost.quicknovel.SearchFilterType
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.UserReview
import com.lagradost.quicknovel.fixUrl
import com.lagradost.quicknovel.fixUrlNull
import com.lagradost.nicehttp.requestCreator
import com.lagradost.quicknovel.BaseApplication.Companion.getKey
import com.lagradost.quicknovel.BaseApplication.Companion.removeKey
import com.lagradost.quicknovel.BaseApplication.Companion.setKey
import android.util.Log
import android.webkit.CookieManager
import com.lagradost.quicknovel.network.BackgroundWebView
import com.lagradost.quicknovel.network.LoginWebView
import com.lagradost.quicknovel.network.VerificationWebView
import com.lagradost.quicknovel.network.WebViewResolver
import com.lagradost.quicknovel.network.utils.CookiesUtils
import com.lagradost.quicknovel.newChapterData
import com.lagradost.quicknovel.newSearchResponse
import com.lagradost.quicknovel.newStreamResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URI
import java.net.URLEncoder

/**
 * NovelUpdates (https://www.novelupdates.com).
 *
 * NovelUpdates NO aloja los capítulos: es un índice de novelas traducidas por fans. Cada capítulo es
 * un enlace `/extnu/<id>/` que redirige a la web del traductor.
 *
 *  - Inicio   -> /series-ranking/?rank=<semana>   (solo el ranking semanal, "Activity (Week)")
 *                o, con los desplegables de la pestaña (los cuatro apartados del series-finder:
 *                Novel Type, Language, Genre y Tags, con incluir/excluir como en la web),
 *                /series-finder/?sf=1&... ordenado por lo último actualizado
 *  - Búsqueda -> /series-finder/?sf=1&...         (los mismos cuatro apartados de filtros)
 *  - Ficha    -> HTML de /series/<slug>/ + lista de capítulos por admin-ajax.php (nd_getchapters)
 *  - Capítulo -> se sigue la redirección de /extnu/ y el texto se extrae de la web externa con el
 *                extractor genérico de [WebLinkProvider].
 *
 * Parámetros del finder contrastados con el plugin de NovelUpdates de LNReader y con el paquete
 * `novel-updates-scraper`.
 *
 * RED: las páginas se piden con el cliente normal (`MainActivity.app`, con las cookies y el
 * User-Agent del WebView) y NO con el interceptor de Cloudflare, que esperaba 60 s a una cookie
 * `cf_clearance` que no llega cuando Cloudflare no desafía al WebView (caso del ranking). Si la
 * página pedida no es la real (título sin "Novel Updates"), se usa [BackgroundWebView]: un WebView
 * montado en la ventana (sin verse), con el que el desafío Turnstile de las fichas se resuelve solo.
 *
 * CAPÍTULOS: `nd_getchapters` se pide SIN `mygrr`; con `mygrr=0` NovelUpdates responde "0". La
 * lista que se entrega al usuario tiene UN enlace por capítulo y sin el grupo en el título:
 * así la da la API cuando hay sesión y, sin ella, la tabla pública se reduce a lo mismo en
 * [parseChapters] (el release elegido es el del grupo con más capítulos de la serie).
 *
 * ORDEN: la lista final se ordena por el NÚMERO del capítulo ([orderChaptersForReading]), no
 * por su fecha de estreno. NovelUpdates publica a veces capítulos fuera de orden (un grupo
 * rellena uno que se saltó, extras "c5.5") y por estreno un capítulo ANTERIOR quedaba en mitad
 * de los más avanzados: el lector lo enseñaba justo al avanzar.
 *
 * LISTA COMPLETA: la tabla pública se pagina en paralelo y con tope de tiempo, en el cliente
 * normal cuando Cloudflare lo deja ([fetchTableDirect]) y en el WebView cuando no. Si el WebView
 * se queda sin plazo y faltan páginas, un pase extra pide SOLO las que faltan (marcadores
 * `#PAGE`/`#PAGES`): con huecos, además de faltar capítulos, se desplazarían las posiciones.
 *
 * SEGURIDAD: el id de la serie para `nd_getchapters` sale de `input#mypostid`, de la clase
 * `postid-<id>` del <body> o, como último recurso, del `sid=` MÁS REPETIDO entre los enlaces de la
 * ficha; además, la lista que devuelve la API tiene que compartir /extnu/ con la tabla pública de
 * la ficha ([listBelongsToSeries]). Sin esas dos comprobaciones, un enlace ajeno con `sid=` (una
 * recomendación, un anuncio...) entregaba la lista de capítulos de OTRA novela y abrir un capítulo
 * mandaba a una serie cualquiera.
 *
 * POSICIÓN DE LECTURA: el lector reanuda por NOMBRE de capítulo y, si no lo encuentra en la
 * lista, por el índice guardado —índice de la lista con la que se leyó—. Al cambiar el formato
 * de los títulos (las listas antiguas añadían " [grupo]" a cada capítulo; la API usa el nombre
 * completo y la tabla el código), el nombre guardado desaparecía de la lista nueva y el índice
 * suelto abría "varios capítulos atrás" del real. [repairStoredReadingPosition] recoloca el
 * índice a partir del nombre guardado cada vez que se abre o actualiza la ficha, y los
 * capítulos se nombran igual venga la lista de la API o de la tabla, para que el nombre siga
 * casando en adelante.
 *
 * RENDIMIENTO: portada, búsqueda y FICHAS se guardan 5 min en memoria ([TtlCache]) —reabrir una
 * novela o refrescar la biblioteca no repite la carga—; la redirección de cada /extnu/ se recuerda
 * una semana; el login cancelado se recuerda en disco (no solo en la sesión); y las esperas del
 * WebView quedan acotadas (listas 30 s, ficha 70 s —con 30 s de tope para paginar la tabla—,
 * /extnu/ 35 s). Cuando Cloudflare retiene el WebView y un /extnu/ agota su tope, los demás
 * capítulos de la cola fallan AL INSTANTE durante una pausa ([EXTNU_BACKOFF_MS]) en vez de
 * esperar su tope uno tras otro —esa cola era la que dejaba sin hueco al WebView y hacía que
 * abrir una novela tardase lo que quedase de ella—; en cuanto una ficha o una redirección SÍ
 * carga, la pausa se levanta. Y las peticiones directas que Cloudflare rechaza (403) abren un
 * bloqueo EXPONENCIAL ([directBlockedUntil]): el log muestra que cuando el camino directo está
 * caído lo está para TODAS las páginas y TODOS los /extnu/ de la sesión, y cada reintento
 * inútil solo gasta un viaje y reputación de IP.
 */
class NovelUpdatesProvider : MainAPI() {
    override val name = "NovelUpdates"
    override val mainUrl = "https://www.novelupdates.com"
    override val iconId = R.drawable.icon_novelupdates

    override val usesCloudFlareKiller = true
    override val rateLimitTime: Long = 1000L
    override val hasMainPage = true

    /**
     * Si la petición directa fue rechazada, hasta cuándo no se vuelve a intentar. El bloqueo es
     * EXPONENCIAL y está centralizado en [directDocument]: en el log se ve que Cloudflare
     * rechaza (403) TODAS las peticiones del cliente normal aunque el WebView pase sin problema
     * —el navegador real no recibe desafío, así que no existe ninguna cf_clearance que copiar—,
     * y cada 403 es un viaje inútil que además alimenta la mala reputación de la IP. Se reintenta
     * a los 2 min, luego 4, 8, 16 y 30 (tope); cualquier éxito lo levanta del todo.
     */
    @Volatile
    private var directBlockedUntil = 0L

    /** Fallos consecutivos del camino directo; lo reinicia cualquier éxito ([noteDirectSuccess]). */
    @Volatile
    private var directFailures = 0

    /** Un 403/429/503 (o un 200 con el intersticial): el camino directo se retira un rato. */
    private fun noteDirectFailure() {
        val minutes = minOf(
            DIRECT_RETRY_MINUTES shl directFailures.coerceAtMost(4),
            DIRECT_RETRY_MAX_MINUTES
        )
        directFailures++
        directBlockedUntil = System.currentTimeMillis() + minutes * 60_000L
        dbg("directo bloqueado ${minutes} min (fallos consecutivos: $directFailures)")
    }

    /** Una página real conseguida en directo: se levanta el bloqueo entero. */
    private fun noteDirectSuccess() {
        directFailures = 0
        directBlockedUntil = 0L
    }

    /**
     * Hasta cuándo no se vuelve a resolver /extnu/ en línea. Cuando Cloudflare desafía al WebView
     * y el desafío no resuelve, cada capítulo de la cola del lector (el actual y los que precarga)
     * esperaba su tope de WebView uno detrás de otro: los dos huecos del WebView quedaban ocupados
     * en ello y abrir una novela esperaba tras esa cola hasta su propio tope. Ahora el primer
     * fallo real abre una pausa ([EXTNU_BACKOFF_MS]) en la que los capítulos fallan al instante
     * con un mensaje claro; una ficha o una redirección que SÍ cargan levantan la pausa.
     */
    @Volatile
    private var extnuBlockedUntil = 0L

    /** Un solo diálogo de verificación a la vez ([browserFetchVerified]). */
    private val verifyMutex = Mutex()

    /** Cuándo la persona superó la última verificación (sin segundo diálogo durante un rato). */
    @Volatile
    private var verifiedAt = 0L

    /** Cuándo cerró o dejó caducar el último diálogo: no se le insiste durante un rato. */
    @Volatile
    private var verifyDismissedAt = 0L

    /** Última ficha abierta: es el `Referer` natural al abrir un capítulo. */
    @Volatile
    private var lastSeriesUrl: String? = null

    /**
     * Login cancelado. Antes se recordaba solo durante la sesión: al arrancar la app, la PRIMERA
     * ficha de cada sesión volvía a sacar el diálogo y la carga no seguía hasta cerrarlo. Ahora
     * la cancelación se recuerda también en disco; si una ficha llega a necesitar el login de
     * verdad (tabla sin filas), se rehabilita como antes.
     */
    @Volatile
    private var loginDeclinedThisSession = false

    private var loginDeclined: Boolean
        get() = loginDeclinedThisSession || getKey<Boolean>(NU_SETTINGS, LOGIN_DECLINED_KEY) == true
        set(value) {
            loginDeclinedThisSession = value
            setKey(NU_SETTINGS, LOGIN_DECLINED_KEY, value)
        }

    /** `rank` del ranking semanal en uso; si la web lo cambia, se descubre y se recuerda. */
    @Volatile
    private var weeklyRank: String = WEEKLY_RANK

    /** Portada y búsqueda, 5 min en memoria: volver a la pestaña o repetir búsqueda es instantáneo. */
    private val mainPageCache = TtlCache<List<SearchResponse>>(MAIN_CACHE_TTL_MS, 32)
    private val searchCache = TtlCache<List<SearchResponse>>(MAIN_CACHE_TTL_MS, 16)

    /**
     * Fichas recientes (HTML + lista sin parsear), también 5 min: reabrir la misma novela, volver
     * de leer o refrescar la biblioteca no repiten la petición —y con Cloudflare bloqueando el
     * camino directo, cada ficha es un WebView de varios segundos—.
     */
    private val seriesCache = TtlCache<Pair<Document, String?>>(MAIN_CACHE_TTL_MS, SERIES_CACHE_SIZE)

    private fun dbg(message: String) {
        Log.d(TAG, message)
    }

    // El visor de reseñas de la app llama siempre a esto; sin implementarlo lanza NotImplementedError
    override suspend fun loadReviews(url: String, page: Int, data: String?): List<UserReview> =
        emptyList()

    // ---------------------------------------------------------------------------------------------
    // Inicio: solo el ranking semanal
    // ---------------------------------------------------------------------------------------------

    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?,
    ): HeadMainPageResponse {
        val url = rankingUrl(weeklyRank, page)
        mainPageCache[url]?.let { return HeadMainPageResponse(url, it) }

        var list = parseSeriesRows(getDocument(url))

        if (list.isEmpty()) {
            // Si el valor de `rank` hubiese cambiado, se lee de la propia página el que corresponde
            // a "Activity (Week)" en vez de enseñar otro ranking.
            val discovered = findWeeklyRank(getDocument("$mainUrl/series-ranking/"))
            if (discovered != null && discovered != weeklyRank) {
                weeklyRank = discovered
                list = parseSeriesRows(getDocument(rankingUrl(weeklyRank, page)))
            }
        }
        if (list.isNotEmpty()) mainPageCache[url] = list
        return HeadMainPageResponse(url, list)
    }

    /**
     * Pestaña con los desplegables del series-finder ([pageFilterGroups]). Sin ningún valor
     * elegido, el ranking semanal de siempre; con alguno, los resultados del finder para esos
     * filtros ordenados por lo último actualizado (el orden por defecto del finder, como al
     * abrir series-finder sin tocar nada) y paginado con `?pg=N`, la paginación nativa del
     * propio finder (la misma que ya usa la búsqueda).
     */
    override suspend fun loadMainPage(
        page: Int,
        filters: Map<String, List<String>>,
    ): HeadMainPageResponse {
        if (filters.values.none { values -> values.any { it.isNotBlank() } }) {
            return loadMainPage(page, null, null, null)
        }
        val url = finderUrl("", filters, page)
        mainPageCache[url]?.let { return HeadMainPageResponse(url, it) }
        val list = parseSeriesRows(getDocument(url))
        if (list.isNotEmpty()) mainPageCache[url] = list
        return HeadMainPageResponse(url, list)
    }

    private fun rankingUrl(rank: String, page: Int): String {
        val pg = if (page > 1) "&pg=$page" else ""
        return "$mainUrl/series-ranking/?rank=$rank$pg"
    }

    /** Busca en el selector "Ranking Type" la opción "Activity (Week)" y devuelve su `rank`. */
    private fun findWeeklyRank(document: Document): String? {
        val element = document.select("option, a").firstOrNull {
            it.text().trim().equals("Activity (Week)", ignoreCase = true)
        } ?: return null
        val raw = element.attr("value").ifBlank { element.attr("href") }
        return Regex("[?&]rank=([^&#]+)").find(raw)?.groupValues?.get(1)
            ?: raw.takeIf { it.isNotBlank() && !it.contains('/') }
    }

    // ---------------------------------------------------------------------------------------------
    // Búsqueda: series-finder con sus filtros
    // ---------------------------------------------------------------------------------------------

    override val searchFilters: List<SearchFilter> by lazy { buildSearchFilters() }

    /**
     * Los apartados del carrusel de la pestaña de NovelUpdates (una fila única con un chip
     * por apartado; tocar el chip abre su ventana de filtros). Solo los cuatro del
     * series-finder: Tipo de novela e Idioma son listas múltiples; Género y Etiquetas son
     * grupos con incluir, excluir y su combinación Y/O, tal cual los maneja el formulario
     * web.
     */
    override val pageFilterGroups: List<PageFilterGroup> by lazy {
        fun filterOf(key: String) = searchFilters.first { it.key == key }
        listOf(
            PageFilterGroup("Tipo de novela", listOf(filterOf("nt"))),
            PageFilterGroup("Idioma", listOf(filterOf("org"))),
            PageFilterGroup("Género", listOf(filterOf("gi"), filterOf("ge"), filterOf("mgi"))),
            PageFilterGroup("Etiquetas", listOf(filterOf("tgi"), filterOf("tge"), filterOf("mtgi"))),
        )
    }

    override suspend fun search(query: String): List<SearchResponse> = search(query, emptyMap())

    override suspend fun search(
        query: String,
        filters: Map<String, List<String>>
    ): List<SearchResponse> {
        val cacheKey = finderUrl(query, filters, 1)
        searchCache[cacheKey]?.let { return it }

        // La página 1 primero (es la que puede recurrir al WebView, lento); las demás se piden
        // en paralelo y sin WebView: si una extra falla o viene vacía, no aporta nada.
        val results = LinkedHashMap<String, SearchResponse>()
        parseSeriesRows(getDocument(cacheKey)).forEach {
            results.putIfAbsent(it.url, it)
        }

        coroutineScope {
            (2..SEARCH_PAGES).map { page ->
                async {
                    try {
                        parseSeriesRows(
                            getDocument(finderUrl(query, filters, page), allowWebView = false)
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        emptyList()
                    }
                }
            }.awaitAll()
        }.forEach { rows -> rows.forEach { results.putIfAbsent(it.url, it) } }

        val list = results.values.toList()
        if (list.isNotEmpty()) searchCache[cacheKey] = list
        return list
    }

    private fun finderUrl(query: String, filters: Map<String, List<String>>, page: Int): String {
        val text = query.trim()
        val params = LinkedHashMap<String, String>()
        params["sf"] = "1"
        if (text.isNotEmpty()) params["sh"] = text

        fun values(key: String): List<String> = filters[key].orEmpty().filter { it.isNotBlank() }

        for (filter in searchFilters) {
            if (filter.key in HANDLED_APART) continue
            val v = values(filter.key)
            if (v.isEmpty()) continue
            params[filter.key] = v.joinToString(",")
            // Los filtros numéricos y de fecha llevan siempre su operador (mín./máx.)
            filter.operatorKey?.let { op ->
                params[op] = values(op).firstOrNull() ?: filter.defaultOperator
            }
        }

        // Operadores de géneros y etiquetas: solo tienen sentido si hay algo que combinar
        if ("gi" in params || "ge" in params) params["mgi"] = values("mgi").firstOrNull() ?: "and"
        if ("tgi" in params || "tge" in params) params["mtgi"] = values("mtgi").firstOrNull() ?: "and"

        // Orden: con texto, por relevancia ("rank" asc); sin texto, lo último actualizado
        val sort = values("sort").firstOrNull() ?: if (text.isEmpty()) "sdate" else "srank"
        val order = values("order").firstOrNull()
            ?: if (sort == "abc" || sort == "srank") "asc" else "desc"
        params["sort"] = sort
        params["order"] = order
        if (page > 1) params["pg"] = page.toString()

        val queryString = params.entries.joinToString("&") { (k, v) ->
            "$k=${URLEncoder.encode(v, "UTF-8")}"
        }
        return "$mainUrl/series-finder/?$queryString"
    }

    /**
     * Las etiquetas son cientos: se leen del propio formulario de la web (select#tags_include).
     * El carrusel pide «incluir» y «excluir» a la vez y los dos comparten la MISMA lista: con
     * el mutex solo se descarga una vez — el segundo entra al acabar el primero y encuentra
     * [cachedTags] llena — y si la web se resiste (Cloudflare, red lenta) hay un reintento.
     */
    override suspend fun loadSearchFilterOptions(filter: SearchFilter): List<SearchFilterOption> {
        if (!filter.lazyOptions) return filter.options
        cachedTags?.let { return it }
        return tagsMutex.withLock {
            cachedTags?.let { return it }
            try {
                fetchTagOptions()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Un respiro y se vuelve a intentar: la primera suele quedar a medias
                // cuando el WebView aún está resolviendo el bloqueo de la web.
                delay(1500)
                fetchTagOptions()
            }
        }
    }

    private suspend fun fetchTagOptions(): List<SearchFilterOption> {
        val document = getDocument("$mainUrl/series-finder/?sf=1")
        val options = document
            .select("select#tags_include option, select[name=tgi] option, select#tags_exclude option")
            .mapNotNull { option ->
                val value = option.attr("value").trim()
                val label = option.text().trim()
                if (value.isBlank() || label.isBlank()) null else SearchFilterOption(label, value)
            }
            .distinctBy { it.value }

        if (options.isEmpty()) throw ErrorLoadingException("No se encontró la lista de etiquetas")
        cachedTags = options
        return options
    }

    private fun buildSearchFilters(): List<SearchFilter> {
        fun options(vararg pairs: Pair<String, String>) =
            pairs.map { SearchFilterOption(it.first, it.second) }

        val genres = options(
            "Acción" to "8", "Adulto" to "280", "Aventura" to "13", "Comedia" to "17",
            "Drama" to "9", "Ecchi" to "292", "Fantasía" to "5", "Cambio de género" to "168",
            "Harén" to "3", "Histórico" to "330", "Terror" to "343", "Josei" to "324",
            "Artes marciales" to "14", "Maduro" to "4", "Mecha" to "10", "Misterio" to "245",
            "Psicológico" to "486", "Romance" to "15", "Vida escolar" to "6", "Ciencia ficción" to "11",
            "Seinen" to "18", "Shoujo" to "157", "Shoujo Ai" to "851", "Shounen" to "12",
            "Shounen Ai" to "1692", "Vida cotidiana" to "7", "Erótico" to "281", "Deportes" to "1357",
            "Sobrenatural" to "16", "Tragedia" to "132", "Wuxia" to "479", "Xianxia" to "480",
            "Xuanhuan" to "3954", "Yaoi" to "560", "Yuri" to "922",
        )
        val andOr = options("Y" to "and", "O" to "or")

        // Solo los apartados pedidos: Tipo de novela, Idioma, Género y Etiquetas (incluir/excluir).
        // El resto del finder (orden, estado, números y fechas) se deja fuera a propósito.
        return listOf(
            SearchFilter(
                "nt", "Tipo de novela", SearchFilterType.MULTI,
                options(
                    "Novela ligera" to "2443", "Novela publicada" to "26874", "Novela web" to "2444",
                ),
            ),
            SearchFilter(
                "org", "Idioma", SearchFilterType.MULTI,
                // Solo los idiomas con traducciones relevantes; el resto del finder
                // (filipino, indonesio, jemer, malayo, tailandés, vietnamita) se queda fuera.
                options(
                    "Chino" to "495", "Japonés" to "496", "Coreano" to "497",
                ),
            ),
            SearchFilter("gi", "Géneros (incluir)", SearchFilterType.MULTI, genres),
            SearchFilter("ge", "Géneros (excluir)", SearchFilterType.MULTI, genres),
            SearchFilter(
                "mgi", "Géneros: combinar con", SearchFilterType.SINGLE, andOr,
                emptyLabel = "Y (por defecto)",
            ),
            SearchFilter(
                "tgi", "Etiquetas (incluir)", SearchFilterType.MULTI, lazyOptions = true,
            ),
            SearchFilter(
                "tge", "Etiquetas (excluir)", SearchFilterType.MULTI, lazyOptions = true,
            ),
            SearchFilter(
                "mtgi", "Etiquetas: combinar con", SearchFilterType.SINGLE, andOr,
                emptyLabel = "Y (por defecto)",
            ),
        )
    }

    /**
     * Series-ranking y series-finder comparten el bloque `div.search_main_box_nu` por serie.
     */
    private fun parseSeriesRows(document: Document): List<SearchResponse> {
        return document.select("div.search_main_box_nu").mapNotNull { row ->
            val a = row.selectFirst(".search_title > a[href]")
                ?: row.selectFirst("div.search_title a[href*=/series/]")
                ?: return@mapNotNull null
            val title = a.text().trim().ifBlank { return@mapNotNull null }

            newSearchResponse(name = title, url = a.attr("href")) {
                posterUrl = fixUrlNull(
                    row.selectFirst("img")?.let { img ->
                        img.attr("src").ifBlank { img.attr("data-src") }
                    }
                )
                // NovelUpdates puntúa sobre 5; la app usa 0-1000
                rating = row.selectFirst("span.search_ratings")?.text()
                    ?.let { RATING_REGEX.find(it)?.groupValues?.get(1)?.toFloatOrNull() }
                    ?.times(200)?.toInt()
                latestChapter = CHAPTERS_REGEX.find(row.selectFirst("div.search_stats")?.text().orEmpty())
                    ?.groupValues?.get(1)?.let { "$it Chapters" }
            }
        }
    }

    /**
     * Obras de un autor dentro del proveedor. [authorUrl] es la página del autor que el
     * propio sitio enlaza en la ficha (`/nauthor/<slug>/`); por seguridad solo se aceptan
     * URLs del propio dominio. La página de autor lista las series con el mismo bloque
     * `div.search_main_box_nu` que ranking y finder ([parseSeriesRows]); si el sitio cambiase
     * ese layout, se recogen como respaldo los enlaces a series del contenido.
     */
    override suspend fun searchByAuthor(authorUrl: String): List<SearchResponse>? {
        val base = URI(mainUrl).host?.removePrefix("www.") ?: return null
        val host = try {
            URI(authorUrl).host?.removePrefix("www.")
        } catch (e: Exception) {
            null
        }
        if (host != base) {
            dbg("searchByAuthor → URL de autor de otro dominio: $authorUrl")
            return null
        }

        dbg("searchByAuthor → $authorUrl")
        val document = getDocument(authorUrl)
        parseSeriesRows(document).let { if (it.isNotEmpty()) return it }

        // Respaldo: la página de autor usa otro layout. Cualquier enlace a una serie del
        // propio sitio vale (la navegación no enlaza a /series/), deduplicado por URL.
        val seen = mutableSetOf<String>()
        return document.select("a[href*='/series/']").mapNotNull { a ->
            val href = a.attr("href").trim().ifBlank { return@mapNotNull null }
            val url = fixUrl(href)
            if (!seen.add(url)) return@mapNotNull null
            val title = a.text().trim().ifBlank { return@mapNotNull null }
            newSearchResponse(name = title, url = url)
        }.ifEmpty { null }
    }

    // ---------------------------------------------------------------------------------------------
    // Ficha de la serie
    // ---------------------------------------------------------------------------------------------

    override suspend fun load(url: String): LoadResponse {
        lastSeriesUrl = url

        // Sin sesión la API de capítulos no entrega enlaces, pero la tabla pública de la ficha sí se
        // puede leer (es lo que ve cualquier visitante). Se pregunta el login UNA vez —y la
        // cancelación se recuerda en disco: antes la primera ficha de CADA sesión volvía a sacar
        // el diálogo y la carga no seguía hasta cerrarlo—; a quien lo cancela no se le vuelve a
        // preguntar. Solo se pregunta con pantalla: una carga en segundo plano (descargas,
        // actualización de biblioteca) no puede contestar y no debe agotar la única pregunta.
        if (!isLoggedIn() && BackgroundWebView.isAvailable() && !loginDeclined && !askLogin()) {
            loginDeclined = true
            dbg("sin sesión iniciada; los capítulos saldrán de la tabla pública")
        }

        val (document, chaptersRaw) = fetchSeries(url)
        val parsed = parseChapters(document, chaptersRaw)

        val title = document.selectFirst(".seriestitlenu")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw ErrorLoadingException("No se encontró el título de la serie en $url")

        if (parsed.chapters.isEmpty()) {
            when {
                // Sin tabla en la ficha: no es una serie vacía, es una carga incompleta
                parsed.rowCount == -1 -> throw ErrorLoadingException(
                    "La ficha de NovelUpdates cargó sin la lista de capítulos (verificación de " +
                            "Cloudflare a medias). Inténtalo de nuevo en unos segundos"
                )
                // Con la tabla sin filas: serie sin capítulos publicados todavía
                parsed.rowCount == 0 -> Unit
                // Sin sesión ni la API ni nada entrega enlaces: solo aquí el login es imprescindible
                !isLoggedIn() -> {
                    // La próxima apertura volverá a ofrecer el login, que ahora sí hace falta
                    loginDeclined = false
                    throw ErrorLoadingException(LOGIN_REQUIRED_MESSAGE)
                }
                else -> throw ErrorLoadingException(
                    "No se encontraron enlaces de capítulo en la ficha " +
                            "(filas: ${parsed.rowCount ?: "tabla no encontrada"}; muestra: ${parsed.sample ?: "-"})"
                )
            }
        }
        val chapters = parsed.chapters
        // La posición de lectura se reanuda por nombre de capítulo y, si el nombre ya no está
        // en la lista, por el índice guardado —que era de la lista con la que se leyó—: se
        // recoloca a partir del nombre antes de devolver la ficha
        if (chapters.isNotEmpty()) repairStoredReadingPosition(title, chapters)

        return newStreamResponse(name = title, url = url, data = chapters) {
            posterUrl = fixUrlNull(
                document.selectFirst(".seriesimg img")?.attr("src")
                    ?: document.selectFirst(".wpb_wrapper img")?.attr("src")
                    ?: document.selectFirst("meta[property=og:image]")?.attr("content")
            )
            // NovelUpdates enlaza cada autor a SU página (/nauthor/<slug>/), que lista sus
            // series. Se guarda el nombre (todos, separados por coma) y la página del primer
            // autor para mostrar sus obras desde la ficha.
            val authorLinks = document.select("#showauthors a, a#authtag")
            author = authorLinks
                .joinToString(", ") { it.text().trim() }
                .takeIf { it.isNotBlank() }
            authorUrl = authorLinks.firstOrNull()
                ?.attr("href")?.trim()?.ifBlank { null }
                ?.let(::fixUrl)
            // Nombres alternativos ("Associated Names"): la ficha los muestra debajo de la
            // línea de autor, ocultos hasta pulsar "Autor:" (ver ResultFragment.setupAuthorLine).
            alternativeNames = novelUpdatesAssociatedNames(document).ifEmpty { null }
            synopsis = document.selectFirst("#editdescription")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
            tags = (document.select("#seriesgenre a") + document.select("#showtags a"))
                .map { it.text().trim() }
                .filter { it.isNotBlank() }
                .distinct()

            val votes = document.selectFirst(".seriesother .uvotes, span.uvotes")?.text().orEmpty()
            rating = VOTES_RATING_REGEX.find(votes)?.groupValues?.get(1)?.toFloatOrNull()
                ?.times(200)?.toInt()
            peopleVoted = VOTES_COUNT_REGEX.find(votes)?.groupValues?.get(1)
                ?.replace(",", "")?.toIntOrNull()

            status = parseStatus(document.selectFirst("#editstatus")?.text())
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Posición de lectura: índice + nombre de capítulo, y el lector reanuda por nombre
    // ---------------------------------------------------------------------------------------------

    /**
     * Recoloca el índice de lectura guardado de la novela a partir del NOMBRE del capítulo.
     *
     * El lector reanuda así: abre el capítulo que se llame EXACTAMENTE como el guardado
     * ([EPUB_CURRENT_POSITION_CHAPTER]) y, si no existe en la lista, el índice guardado tal cual
     * ([EPUB_CURRENT_POSITION]). Al cambiar el formato de los títulos —las listas antiguas
     * añadían " [grupo]" a cada capítulo y la API nombra con "Volume V Chapter N" lo que la
     * tabla llama "vNcN"— el nombre guardado deja de estar en la lista nueva y el índice, que
     * era de OTRA lista, abre varios capítulos antes o después del real. Aquí, al abrir o
     * actualizar la ficha, se buscan puentes entre el nombre guardado y los nombres actuales
     * y, con UNA coincidencia única, se recoloca el índice. El NOMBRE no se toca: las descargas
     * hechas con listas antiguas siguen reanudando por él.
     */
    private fun repairStoredReadingPosition(title: String, chapters: List<ChapterData>) {
        try {
            val savedIndex = getKey<Int>(EPUB_CURRENT_POSITION, title) ?: return
            val savedName = getKey<String>(EPUB_CURRENT_POSITION_CHAPTER, title) ?: return
            if (savedName.isBlank()) return

            val names = chapters.map { it.name }
            val repaired = candidateNames(savedName).firstNotNullOfOrNull { candidate ->
                names.withIndex().filter { it.value == candidate }.singleOrNull()?.index
            } ?: return
            if (repaired == savedIndex) return

            setKey(EPUB_CURRENT_POSITION, title, repaired)
            dbg("posición recolocada por nombre: '$savedName' -> '${names[repaired]}' ($savedIndex -> $repaired)")
        } catch (e: Exception) {
            dbg("recolocar la posición de lectura falló: ${e.message}")
        }
    }

    /**
     * Nombres actuales posibles para [savedName], de más a menos específico: tal cual; sin el
     * sufijo " [grupo]" que añadían las listas antiguas; y el código de los nombres completos de
     * la API ("Volume 1, Chapter 5" -> "v1c5" y también "c5", por si el código real no lleva
     * tomo). Todos exigen luego coincidencia ÚNICA, así que un puente que no casa no hace nada.
     */
    private fun candidateNames(savedName: String): List<String> {
        val out = mutableListOf(savedName)
        val stripped = savedName.replace(LEGACY_GROUP_SUFFIX, "").trim()
        if (stripped.isNotBlank() && stripped != savedName) out.add(stripped)
        val base = stripped.takeIf { it.isNotBlank() } ?: savedName
        LEGACY_FULL_NAME.find(base)?.let { match ->
            val chapter = match.groupValues[2].replace(',', '.')
            out.add("v${match.groupValues[1]}c$chapter")
            out.add("c$chapter")
        } ?: LEGACY_CHAPTER_NAME.find(base)?.let { match ->
            out.add("c${match.groupValues[1].replace(',', '.')}")
        }
        return out.distinct()
    }

    private fun parseStatus(raw: String?): ReleaseStatus? {
        val text = raw?.lowercase() ?: return null
        return when {
            "complete" in text -> ReleaseStatus.Completed
            "hiatus" in text -> ReleaseStatus.Paused
            "dropped" in text -> ReleaseStatus.Dropped
            "ongoing" in text -> ReleaseStatus.Ongoing
            else -> null
        }
    }

    /**
     * Ficha + lista de capítulos. Todo en un WebView ([browserFetch]) porque la ficha lleva el
     * desafío de Cloudflare y los capítulos se leen desde dentro de la propia página.
     *
     * La lista se saca de la tabla de la ficha (`table#myTable`, paginada con `?pg=N`), que es lo
     * que ve cualquier visitante. `admin-ajax.php?action=nd_getchapters` ya no la entrega a quien no
     * ha iniciado sesión (responde "0" o una página HTML), así que solo se usa como último recurso.
     */
    private suspend fun fetchSeries(url: String): Pair<Document, String?> {
        // Ficha reciente: reabrir la novela, volver del lector o refrescar la biblioteca no repite
        // la carga (con Cloudflare bloqueando el camino directo, cada ficha es un WebView entero).
        seriesCache[url]?.let {
            dbg("ficha en caché")
            return it
        }

        fetchSeriesDirect(url)?.let {
            // El camino directo ha pasado: Cloudflare está tranquilo y se levantan las pausas
            directBlockedUntil = 0L
            extnuBlockedUntil = 0L
            seriesCache[url] = it
            return it
        }

        dbg("ficha por WebView: $url")
        val started = System.currentTimeMillis()
        val combined = browserFetchVerified(
            url, SERIES_TIMEOUT_SECONDS, SERIES_LOCK_SECONDS, polls = SERIES_POLLS
        ) { polls -> seriesScript(polls) }
            ?: throw blockedError(BackgroundWebView.lastFailureText().ifBlank { null })
        dbg("WebView devolvió ${combined.length} bytes en ${System.currentTimeMillis() - started} ms")
        val page = Jsoup.parse(combined.substringBefore(CHAPTERS_MARKER), url)
        if (!isRealPage(page)) throw blockedError()
        // La ficha ha pasado el desafío: los capítulos tienen otra oportunidad
        extnuBlockedUntil = 0L
        var raw = combined.substringAfter(CHAPTERS_MARKER, "").takeIf { it.isNotBlank() }

        // La tabla paginada puede agotar su tope de tiempo y dejar páginas sin leer: la lista
        // saldría con huecos (capítulos que faltan y posiciones desplazadas). Un pase extra SOLO
        // con las páginas que faltan completa la lista —cf_clearance ya está puesta y carga rápido—.
        var attempts = 0
        while (attempts < 2 && raw != null) {
            val maxPage = tableMaxPageFrom(raw) ?: break
            val missing = missingTablePages(raw, maxPage)
            if (missing.isEmpty()) break
            attempts++
            dbg("faltan ${missing.size} de $maxPage páginas de la tabla; pase extra $attempts")
            val retry = browserFetch(
                url, SERIES_TIMEOUT_SECONDS, SERIES_LOCK_SECONDS, polls = SERIES_POLLS
            ) { polls -> seriesScript(polls, missing, maxPage) } ?: break
            val retryPage = Jsoup.parse(retry.substringBefore(CHAPTERS_MARKER), url)
            if (!isRealPage(retryPage)) break
            val retryRaw = retry.substringAfter(CHAPTERS_MARKER, "").takeIf { it.isNotBlank() } ?: break
            raw = mergeChapterRows(raw, retryRaw, maxPage)
        }
        // ¿Sigue con huecos tras los pases extra? La lista sale igualmente (mejor una lista
        // corta que ninguna) pero se deja rastro en el log para el diagnóstico.
        if (raw != null) {
            val stillMissing = tableMaxPageFrom(raw)
                ?.let { maxPage -> missingTablePages(raw, maxPage) }
                .orEmpty()
            if (stillMissing.isNotEmpty()) {
                dbg("tabla incompleta tras los pases extra: faltan las páginas $stillMissing")
            }
        }

        val pair = page to raw
        // Una ficha sin tabla no se recuerda: reabrirla tiene que volver a pedirla
        if (raw?.contains("#DIAG\t-1") != true) seriesCache[url] = pair
        return pair
    }

    /** Total de páginas de la tabla anunciado por el script (`#PAGES\t<n>`). */
    private fun tableMaxPageFrom(raw: String): Int? =
        raw.lineSequence().firstOrNull { it.startsWith("#PAGES\t") }
            ?.split('\t')?.getOrNull(1)?.trim()?.toIntOrNull()
            ?.takeIf { it >= 1 }

    /** Páginas de la tabla (sin contar la 1, que va inline) que no llegaron a leerse. */
    private fun missingTablePages(raw: String, maxPage: Int): List<Int> {
        val present = HashSet<Int>()
        raw.lineSequence().forEach { line ->
            if (line.startsWith("#PAGE\t")) {
                line.split('\t').getOrNull(1)?.trim()?.toIntOrNull()?.let { present.add(it) }
            }
        }
        return (2..maxPage).filter { it !in present }
    }

    /**
     * Fusiona los pases del WebView por nº de página (`#PAGE\t<n>`): de cada página valen las
     * filas del pase MÁS NUEVO y el conjunto se reordena por página, que es el orden de la tabla
     * —del que sale el orden por estreno—. Las líneas de control se reemiten limpias.
     */
    private fun mergeChapterRows(first: String, retry: String, maxPage: Int): String {
        val groups = LinkedHashMap<Int, MutableList<String>>()
        fun absorb(raw: String) {
            var current = -1
            raw.lineSequence().forEach { line ->
                when {
                    line.startsWith("#PAGE\t") -> {
                        val page = line.split('\t').getOrNull(1)?.trim()?.toIntOrNull() ?: -1
                        if (page >= 1) {
                            current = page
                            groups[page] = mutableListOf()
                        }
                    }
                    line.startsWith("#") -> Unit
                    line.isBlank() -> Unit
                    else -> {
                        if (current < 0) current = 1 // filas de la página 1 sin marcador
                        groups.getOrPut(current) { mutableListOf() }.add(line)
                    }
                }
            }
        }
        absorb(first)
        absorb(retry)
        val lines = mutableListOf<String>()
        for (page in groups.keys.sorted()) {
            lines.add("#PAGE\t$page")
            lines.addAll(groups[page].orEmpty())
        }
        return "$ROWS_HEADER\n#PAGES\t$maxPage\n${lines.joinToString("\n")}"
    }

    /**
     * Camino barato: peticiones HTTP normales con las cookies del WebView (ficha + API de
     * capítulos o, sin sesión, la tabla pública paginada), sin cargar ninguna página con su
     * publicidad. Devuelve null si Cloudflare no deja pasar la ficha o ninguna vía entrega la
     * lista completa; entonces se usa el WebView. Si fallara, no se vuelve a intentar durante
     * unos minutos para no perder tiempo en cada novela.
     */
    private suspend fun fetchSeriesDirect(url: String): Pair<Document, String?>? {
        // El bloqueo del camino directo ya vive en [directDocument] (exponencial y compartido
        // con ranking, búsqueda y /extnu/): no hace falta repetirlo aquí.
        val started = System.currentTimeMillis()
        val document = directDocument(url) ?: run {
            dbg("la ficha directa no está disponible; se usará el WebView")
            return null
        }
        val postId = postIdFrom(document)
        if (postId != null) {
            val list = postChapters(postId, url)
            if (list != null) {
                if (listBelongsToSeries(document, list)) {
                    dbg("ficha + API directas en ${System.currentTimeMillis() - started} ms (${list.length} bytes)")
                    return document to list
                }
                dbg("la lista de la API no es de esta serie (id ajeno); se leerá la tabla")
            }
        }
        // Sin sesión (o id ajeno): la tabla pública, paginada TAMBIÉN con el cliente normal.
        // Antes esto caía siempre al WebView: cada ficha costaba un navegador de varios segundos
        // y la tabla podía quedarse a medias al agotar su tope de tiempo.
        val table = fetchTableDirect(document, url)
        if (table != null) {
            dbg("ficha + tabla directas en ${System.currentTimeMillis() - started} ms")
            return document to table
        }
        dbg("directo sin lista completa de capítulos; se usará el WebView")
        return null
    }

    /**
     * Tabla pública de la ficha paginada con el cliente normal (sin WebView): las filas de la
     * ficha más las demás páginas (`?pg=N`), [TABLE_WORKERS] a la vez. Mismo formato que entrega
     * el script del WebView ([ROWS_HEADER], marcadores `#PAGES`/`#PAGE` y filas
     * `href\tcódigo\tgrupo`). Devuelve null si la ficha no trae tabla o alguna página sigue
     * fallando tras reintentar: con huecos faltarían capítulos y el orden por estreno sería
     * falso, así que prefiere al WebView, que reintenta solo lo que falte.
     */
    private suspend fun fetchTableDirect(document: Document, url: String): String? {
        val rows = tableRowsFrom(document)
        if (rows.isEmpty()) return null
        val maxPage = tableMaxPage(document)
        val results = HashMap<Int, List<String>>()
        results[1] = rows
        if (maxPage > 1) {
            val permits = Semaphore(TABLE_WORKERS)
            coroutineScope {
                (2..maxPage).map { page ->
                    async {
                        permits.withPermit {
                            var fetched: List<String>? = null
                            repeat(2) { attempt ->
                                if (fetched == null) fetched = tablePageRows(url, page)
                                if (fetched == null && attempt == 0) delay(400)
                            }
                            if (fetched != null) synchronized(results) { results[page] = fetched!! }
                        }
                    }
                }.awaitAll()
            }
            if (results.size < maxPage) return null
        }
        val lines = mutableListOf<String>()
        for (page in 1..maxPage) {
            lines.add("#PAGE\t$page")
            lines.addAll(results[page].orEmpty())
        }
        return "$ROWS_HEADER\n#PAGES\t$maxPage\n${lines.joinToString("\n")}"
    }

    /** Filas de una página de la tabla (`?pg=N`), o null si no cargó o no trae filas. */
    private suspend fun tablePageRows(url: String, page: Int): List<String>? {
        val document = directDocument("$url?pg=$page") ?: return null
        return tableRowsFrom(document).takeIf { it.isNotEmpty() }
    }

    /**
     * Filas de la tabla de la ficha en un documento, en el formato del script del WebView:
     * `href\tcódigo\tgrupo` por release —el enlace del release es `a.chp-release` o el que
     * trae `data-id`; el PRIMER enlace de la fila es el del grupo, salvo que sea el mismo—.
     */
    private fun tableRowsFrom(document: Document): List<String> {
        val out = mutableListOf<String>()
        document.select("table#myTable > tbody > tr").forEach { row ->
            val a = row.selectFirst("a.chp-release") ?: row.selectFirst("a[data-id]") ?: return@forEach
            var href = a.attr("href")
            if (!href.contains("/extnu/")) {
                val id = a.attr("data-id").trim()
                if (id.isEmpty()) return@forEach
                href = "/extnu/$id/"
            }
            if (!href.contains("/extnu/")) return@forEach
            val groupEl = row.selectFirst("a")
            val group = if (groupEl != null && groupEl !== a) groupEl.text().trim() else ""
            out.add(href + "\t" + a.text().trim() + "\t" + group)
        }
        return out
    }

    /** Última página de la tabla según la paginación de la ficha (digg_pagination). */
    private fun tableMaxPage(document: Document): Int {
        var max = 1
        document.select("div.digg_pagination a[href]").forEach { a ->
            Regex("""[?&]pg=(\d+)""").find(a.attr("href"))?.groupValues?.get(1)
                ?.toIntOrNull()?.let { if (it > max) max = it }
        }
        return max
    }

    /**
     * Id de la serie para `nd_getchapters`. `input#mypostid` ya no está en todas las fichas
     * (desde 2026 desaparece con frecuencia); quedan como alternativas la clase `postid-<id>` del
     * `<body>` y, como último recurso, los enlaces con `sid=<id>`: de entre ellos se toma el sid
     * MÁS REPETIDO, que es el de los enlaces "añadir a la lista de lectura" de ESTA ficha (uno por
     * lista). El PRIMER enlace con sid= podía ser de otra novela y traer su lista de capítulos;
     * por si aun así fallase, [listBelongsToSeries] comprueba el resultado.
     */
    private fun postIdFrom(document: Document): String? {
        document.selectFirst("input#mypostid")?.attr("value")?.trim()
            ?.takeIf { it.isNotBlank() }?.let { return it }
        document.body()?.attr("class")?.let { classes ->
            Regex("""\bpostid-(\d+)\b""").find(classes)?.groupValues?.get(1)?.let { return it }
        }
        val counts = HashMap<String, Int>()
        document.select("a[href*='sid=']").forEach { a ->
            Regex("""[?&]sid=(\d+)""").find(a.attr("href"))?.groupValues?.get(1)
                ?.let { sid -> counts[sid] = (counts[sid] ?: 0) + 1 }
        }
        return counts.maxByOrNull { it.value }?.key
    }

    /** Id /extnu/<id>/ de un href, o null si el enlace no es de un capítulo. */
    private fun extnuIdFrom(href: String): String? =
        Regex("""/extnu/(\d+)""").find(href)?.groupValues?.get(1)

    /**
     * Comprueba que [listHtml] (la lista de `nd_getchapters`) es de la serie de [page]: alguno de
     * sus enlaces /extnu/ tiene que estar también en la tabla pública de la ficha, que solo puede
     * contener capítulos de esta serie. Si la tabla tiene filas y NINGUNO coincide, el id de la
     * petición era de otra novela y la lista entera sería ajena (abrir un capítulo mandaría a una
     * novela cualquiera): se devuelve false para rechazarla y leer la tabla a mano. Con la tabla
     * vacía o sin encontrar no hay nada que contrastar y no se rechaza.
     */
    private fun listBelongsToSeries(page: Document, listHtml: String): Boolean {
        val tableIds = HashSet<String>()
        page.select("table#myTable a").forEach { a ->
            tableIds.add(extnuIdFrom(a.attr("href")) ?: a.attr("data-id").trim().takeIf { it.isNotEmpty() } ?: return@forEach)
        }
        if (tableIds.isEmpty()) return true
        val matches = Regex("""/extnu/(\d+)/""").findAll(listHtml)
        if (matches.none { it.groupValues[1] in tableIds }) {
            dbg("ningún /extnu/ de la lista coincide con la tabla de la ficha")
            return false
        }
        return true
    }

    /**
     * Lista completa de capítulos en UNA petición (`nd_getchapters`, sin `mygrr`: con él responde
     * "0"). Solo la entrega con la sesión iniciada. Devuelve el HTML o null si no trae capítulos.
     */
    private suspend fun postChapters(postId: String, seriesUrl: String): String? {
        return try {
            val body = MainActivity.app.post(
                "$mainUrl/wp-admin/admin-ajax.php",
                // `headers` sustituye a los headers por defecto (User-Agent incluido)
                headers = browserHeaders() + mapOf(
                    "x-requested-with" to "XMLHttpRequest",
                    "origin" to mainUrl,
                    "accept" to "*/*",
                ),
                cookies = CookiesUtils.getAllCookiesForUrl(mainUrl),
                referer = seriesUrl,
                data = mapOf("action" to "nd_getchapters", "mypostid" to postId)
            ).text
            if (body.contains("/extnu/")) body else {
                dbg("la API respondió sin capítulos: ${body.take(40).replace('\n', ' ')}")
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            dbg("la API falló: ${e.message}")
            null
        }
    }

    /** Resultado de leer la lista: capítulos, nº de filas de la tabla y muestra de la primera fila. */
    private class ParsedChapters(
        val chapters: List<ChapterData>,
        val rowCount: Int?,
        val sample: String?
    )

    /**
     * Fila de la tabla de la ficha: enlace del release, código del capítulo ("v1c5") y grupo.
     * [key] es la clave de deduplicación: el código si la fila lo trae y, si no, el propio
     * enlace, para que dos releases sin código nunca se fundan bajo el mismo "Chapter".
     */
    private class ChapterRow(val href: String, val name: String, val group: String, val key: String)

    /**
     * [raw] es la tabla leída por el script (primera línea [ROWS_HEADER], luego
     * `href<TAB>capítulo<TAB>grupo` por fila y, si no hubo filas, una línea `#DIAG<TAB>filas<TAB>muestra`)
     * o, como último recurso, el HTML de la API AJAX.
     *
     * La tabla lista TODOS los releases de TODOS los grupos (el mismo capítulo, una vez por grupo
     * que lo haya traducido): de ahí sale la lista con un grupo distinto colgado de cada título.
     * Aquí se deja UN solo enlace por capítulo y el título limpio, como la lista que entrega la
     * API: para cada código de capítulo se toma el release del grupo con más capítulos en la
     * serie (el grupo "principal"); si ese grupo se saltó el capítulo, el release pasa al
     * siguiente grupo por cantidad, y así hasta haber uno. El nombre del grupo NO se añade al
     * título. Las filas SIN código se deduplican por su propio enlace: nunca se funden entre sí.
     */
    private fun parseChapters(page: Document, raw: String?): ParsedChapters {
        val text = raw?.trim().orEmpty()
        var rowCount: Int? = null
        var sample: String? = null

        if (text.startsWith(ROWS_HEADER)) {
            val rows = text.lineSequence().drop(1).mapNotNull { line ->
                if (line.startsWith("#DIAG\t")) {
                    val parts = line.split('\t')
                    rowCount = parts.getOrNull(1)?.toIntOrNull()
                    sample = parts.getOrNull(2)
                    return@mapNotNull null
                }
                if (line.startsWith("#STILLMISSING\t")) {
                    // Páginas de la tabla que siguen sin cargar incluso tras el pase extra
                    dbg("páginas de la tabla sin poder leer: ${line.split('\t').getOrNull(1)}")
                    return@mapNotNull null
                }
                // Cualquier otra línea de control que se añada en el futuro nunca será un capítulo
                if (line.startsWith("#")) return@mapNotNull null
                val parts = line.split('\t')
                val href = parts.getOrNull(0)?.trim().orEmpty()
                if (href.isBlank()) return@mapNotNull null
                val code = parts.getOrNull(1)?.trim().orEmpty()
                ChapterRow(
                    href = href,
                    name = code.ifBlank { "Chapter" },
                    group = parts.getOrNull(2)?.trim().orEmpty(),
                    key = code.ifBlank { href }
                )
            }.toList()

            // Grupos ordenados por cuántos capítulos tienen en la serie; a igualdad, por nombre,
            // para que la elección sea siempre la misma
            val rankByGroup = rows.groupBy { it.group }
                .map { (group, groupRows) -> group to groupRows.size }
                .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
                .mapIndexed { index, (group, _) -> group to index }
                .toMap()

            // Un release por código de capítulo, prefiriendo el mejor situado en el ranking;
            // del grupo elegido, el release más reciente (la tabla va del más nuevo al más antiguo).
            //
            // Códigos repetidos DENTRO del mismo grupo con enlaces distintos: puede ser un
            // repost (el mismo capítulo re-publicado en otro enlace) o DOS capítulos distintos
            // que el traductor etiquetó igual (visto en el log: "137 capítulos de 138 releases
            // en 1 grupos") — aquí no hay forma de distinguirlos. Fundirlos sin más hacía
            // desaparecer un capítulo real y cruzaba los contenidos: el capítulo fundido
            // apuntaba al release de otro y al abrir uno avanzado aparecía el anterior. Ahora
            // la segunda aparición conserva entrada propia (la clave lleva un sufijo "#2",
            // "#3"... solo para ordenar; el nombre visible no cambia): si era un repost solo
            // añade una entrada redundante inofensiva, y si eran dos capítulos no se pierde
            // ninguno.
            val chosen = LinkedHashMap<String, ChapterRow>()
            for (row in rows) {
                val current = chosen[row.key]
                if (current == null) {
                    chosen[row.key] = row
                    continue
                }
                val rowRank = rankByGroup[row.group] ?: Int.MAX_VALUE
                val currentRank = rankByGroup[current.group] ?: Int.MAX_VALUE
                when {
                    // Grupo mejor clasificado: reemplaza (como siempre)
                    rowRank < currentRank -> chosen[row.key] = row
                    // Mismo grupo, mismo enlace: el mismo capítulo re-posteado; se queda la
                    // fila más reciente (la primera vista, la de arriba). Igual que antes.
                    rowRank == currentRank && current.href == row.href -> Unit
                    // Mismo grupo, MISMO CÓDIGO pero enlace DISTINTO: no se funde.
                    rowRank == currentRank -> {
                        var suffix = 2
                        var k = "${row.key}#$suffix"
                        while (chosen.containsKey(k)) {
                            suffix++
                            k = "${row.key}#$suffix"
                        }
                        chosen[k] = row
                    }
                    // Grupo peor clasificado: como antes, no reemplaza al principal
                    else -> Unit
                }
            }
            dbg("${chosen.size} capítulos de ${rows.size} releases en ${rankByGroup.size} grupos")

            // Orden BASE: por la posición de la última fila de cada capítulo —la de su release
            // más antiguo—, que es la fecha real de su estreno. La tabla va del más nuevo al más
            // antiguo, así que sale la lista del más antiguo al más nuevo; y un re-release
            // reciente de un capítulo viejo no lo coloca por encima de capítulos posteriores.
            // Las entradas con sufijo ("#2", un código repetido que no se funde) se ordenan
            // por la última fila de SU propio enlace, no por la del código base.
            val lastIndexOf = HashMap<String, Int>()
            val lastIndexOfHref = HashMap<String, Int>()
            rows.forEachIndexed { index, row ->
                lastIndexOf[row.key] = index
                lastIndexOfHref[row.href] = index
            }
            val releaseOrdered = chosen.entries
                .sortedByDescending { (key, row) ->
                    val base = key.substringBefore('#')
                    if (base != key && chosen.containsKey(base)) {
                        lastIndexOfHref[row.href] ?: 0
                    } else {
                        lastIndexOf[key] ?: 0
                    }
                }
                .map { newChapterData(name = it.value.name, url = absoluteUrl(it.value.href)) }
            // Encima, orden de LECTURA por número de capítulo ([orderChaptersForReading]): los
            // releases fuera de orden (backfills, extras "c5.5") dejaban un capítulo ANTERIOR en
            // mitad de los más avanzados.
            return ParsedChapters(
                orderChaptersForReading(releaseOrdered) { chapter -> chapter.name },
                rowCount,
                sample
            )
        }

        // HTML de la API AJAX: el enlace /extnu/ puede venir en `href` o en `hid`
        val anchors = Jsoup.parse(text, mainUrl)
            .select("a[href*=/extnu/], a[hid*=/extnu/], a[data-id]")
        if (anchors.isNotEmpty()) return ParsedChapters(parseChapterItems(anchors), null, null)

        val table = page.selectFirst("table#myTable")
        return ParsedChapters(emptyList(), table?.select("> tbody > tr")?.size, null)
    }

    // ---------------------------------------------------------------------------------------------
    // Sesión: NovelUpdates no da los enlaces de capítulo a quien no ha iniciado sesión
    // ---------------------------------------------------------------------------------------------

    /** Cookie de sesión de WordPress; también la ve la parte de WebView de fondo. */
    private fun isLoggedIn(): Boolean =
        CookieManager.getInstance().getCookie(mainUrl)?.contains("wordpress_logged_in") == true

    /**
     * Abre el login una sola vez (la app no ve ni guarda usuario ni contraseña) y espera a que
     * aparezca la cookie de sesión. `wp-login.php` lo redirige a su página de acceso el plugin
     * Theme My Login, sea cual sea el nombre de esa página.
     */
    private suspend fun askLogin(): Boolean =
        LoginWebView.login("$mainUrl/wp-login.php", isDone = { isLoggedIn() })

    private fun absoluteUrl(href: String): String = when {
        href.startsWith("//") -> "https:$href"
        href.startsWith("/") -> mainUrl + href
        else -> href
    }

    // ---------------------------------------------------------------------------------------------
    // Red: cliente normal -> WebView invisible -> WebView visible (verificación de Cloudflare)
    // ---------------------------------------------------------------------------------------------

    /**
     * El User-Agent con el que se piden las páginas: la cookie `cf_clearance` solo vale con el
     * mismo que la obtuvo. La clearance la gana el [BackgroundWebView], cuyo UA ya NO es el del
     * sistema: se le quitaron las marcas de WebView ("; wv" y " Version/4.0") porque con ellas
     * Cloudflare clasifica al WebView como bot y su desafío no se completa nunca (ver
     * [BackgroundWebView.userAgent]). Estas réplicas directas tienen que presentarse con ese
     * MISMO UA chromeizado, o Cloudflare rechaza la clearance recién ganada: la ficha cargaba
     * bien por WebView y el /extnu/ inmediatamente después daba 403 directo.
     */
    private fun browserHeaders(): Map<String, String> {
        val ua = BackgroundWebView.userAgent()
        return MainActivity.app.defaultHeaders + mapOf("user-agent" to ua)
    }

    /**
     * GET con el cliente normal (sin CloudflareKiller). Devuelve el documento solo si es una
     * página REAL de NovelUpdates; null en cualquier otro caso. Los 403/429/503 de Cloudflare —y
     * los 200 que traen el intersticial en vez de la página— penalizan el camino directo con el
     * bloqueo exponencial de [noteDirectFailure]: en el log estos viajes fallan SIEMPRE que
     * Cloudflare está activo, y repetirlos no hace más que gastar tiempo y reputación. Los fallos
     * de red normales no penalizan: pueden ser cosa de un momento.
     */
    private suspend fun directDocument(url: String): Document? {
        if (System.currentTimeMillis() < directBlockedUntil) return null
        return try {
            val response = MainActivity.app.get(
                url,
                headers = browserHeaders(),
                cookies = CookiesUtils.getAllCookiesForUrl(url),
                referer = "$mainUrl/"
            )
            dbg("GET ${url.substringAfter(mainUrl)} -> ${response.code}")
            when (response.code) {
                200 -> {
                    val document = response.document
                    if (isRealPage(document)) {
                        noteDirectSuccess()
                        document
                    } else {
                        // 200 pero con el intersticial de Cloudflare en vez de la página
                        noteDirectFailure()
                        null
                    }
                }
                403, 429, 503 -> {
                    noteDirectFailure()
                    null
                }
                else -> null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /** Una página real de NovelUpdates lleva "Novel Updates" en el título; un desafío no. */
    private fun isRealPage(document: Document): Boolean =
        document.title().contains("Novel Updates", ignoreCase = true)

    /**
     * El motivo ([reason]) entra en el mensaje visible: la pantalla de error pasa a decir en qué
     * paso murió la carga (timeout del WebView, error de red, página no real...) en vez del
     * genérico "no respondió (Cloudflare)", que no distingue un challenge de una red caída.
     */
    private fun blockedError(reason: String? = null) = ErrorLoadingException(
        buildString {
            append("NovelUpdates no respondió (Cloudflare)")
            if (!reason.isNullOrBlank()) append(" — $reason")
            append(". Inténtalo de nuevo en unos segundos")
        }
    )

    /**
     * Carga [url] en un navegador y devuelve lo que entregue el script de [script].
     *
     * Se usa [BackgroundWebView] (WebView montado en la ventana, sin verse): ahí Turnstile se
     * resuelve solo. Sin pantalla disponible se recurre a [WebViewResolver] (WebView desacoplado,
     * que no pasa Turnstile pero sirve para las páginas sin desafío). NO se usa
     * `resolveUsingWebView(url: String)` porque borra las cookies del dominio.
     *
     * [lockTimeoutSeconds] acota la espera por un hueco libre del WebView de fondo (solo hay dos):
     * antes valía lo mismo que el timeout de la página y una ficha larga podía dejar otra carga
     * en cola minutos; ahora, pasado el plazo, la carga falla enseguida con un mensaje claro.
     */
    private suspend fun browserFetch(
        url: String,
        timeoutSeconds: Long,
        lockTimeoutSeconds: Long,
        referer: String? = null,
        polls: Int,
        script: (Int) -> String
    ): String? {
        if (BackgroundWebView.isAvailable()) {
            val html = BackgroundWebView.run(
                url, script(polls), timeoutSeconds, referer, lockTimeoutSeconds,
                // Si hay quien pueda resolver la verificación a mano, no se espera al timeout
                // entero con el desafío atascado: se le cede el turno enseguida
                challengeGiveUpSeconds = if (canVerifyInDialog()) CHALLENGE_GIVE_UP_SECONDS else 0L
            )
            if (html == null) dbg("WebView en ventana falló: ${BackgroundWebView.lastFailureText()}")
            return html
        }
        dbg("sin pantalla: WebView desacoplado (no pasa Turnstile)")
        BackgroundWebView.noteFailure("sin pantalla; se usó el WebView desacoplado, que no pasa Turnstile")
        return WebViewResolver(
            scriptToFinish = script(DETACHED_POLLS),
            useOkhttp = false,
            timeoutSeconds = DETACHED_TIMEOUT_SECONDS
        ).resolveUsingWebView(requestCreator("GET", url)).first as? String
    }

    /** Hay pantalla donde mostrar el diálogo y la persona no lo descartó hace poco. */
    private fun canVerifyInDialog(): Boolean =
        BackgroundWebView.isAvailable() &&
            System.currentTimeMillis() - verifyDismissedAt > VERIFY_COOLDOWN_MS

    /**
     * Expresión para [VerificationWebView]: instala en la página visible el puente
     * `NativeAndroid` que esperan los scripts del WebView de fondo (aquí solo guarda el
     * resultado) y arranca el script UNA vez por documento; devuelve el resultado cuando exista.
     * Así la misma lógica (ranking, ficha + tabla, /extnu/) vale dentro del diálogo.
     */
    private fun dialogExpression(script: String) = """
        (function() {
            if (!window.__nuDialog) {
                window.__nuDialog = true;
                window.__nuResult = null;
                window.NativeAndroid = { onElementFound: function(r) { if (r) { window.__nuResult = r; } } };
                $script
            }
            return window.__nuResult;
        })()
    """.trimIndent()

    /**
     * Nivel 3 de la red. Primero el WebView invisible ([browserFetch]); si no consigue pasar
     * Cloudflare (Turnstile no se resuelve solo en segundo plano en muchos dispositivos) se abre
     * el diálogo VISIBLE ([VerificationWebView]) para que la persona marque la verificación, y
     * dentro del propio diálogo corre el mismo script, así que devuelve lo mismo que
     * [browserFetch]. Antes aquí no había plan B: la carga moría con "NovelUpdates no respondió".
     *
     * Con la verificación superada la cf_clearance queda en las cookies del sistema, se levantan
     * las pausas del camino directo y de /extnu/, y las cargas siguientes ya pasan sin diálogo.
     * Si otra carga la superó hace un momento no se abre un segundo diálogo, solo se reintenta
     * el WebView oculto; si la persona lo cierra, no se le vuelve a abrir durante [VERIFY_COOLDOWN_MS].
     */
    private suspend fun browserFetchVerified(
        url: String,
        timeoutSeconds: Long,
        lockTimeoutSeconds: Long,
        referer: String? = null,
        polls: Int,
        script: (Int) -> String
    ): String? {
        browserFetch(url, timeoutSeconds, lockTimeoutSeconds, referer, polls, script)?.let { return it }
        if (!canVerifyInDialog()) return null

        dbg("el WebView oculto no pasó Cloudflare; se pide la verificación a la persona")
        val fromDialog: String = verifyMutex.withLock {
            val now = System.currentTimeMillis()
            when {
                now - verifyDismissedAt < VERIFY_COOLDOWN_MS -> null
                // Otra carga acaba de superarla: "" = sin resultado propio, solo reintentar
                now - verifiedAt < VERIFY_FRESH_MS -> ""
                else -> {
                    val value = VerificationWebView.open(
                        url, dialogExpression(script(VERIFY_POLLS)), VERIFY_TIMEOUT_SECONDS
                    )
                    if (value == null) {
                        verifyDismissedAt = System.currentTimeMillis()
                    } else {
                        verifiedAt = System.currentTimeMillis()
                        runCatching { CookieManager.getInstance().flush() }
                    }
                    value
                }
            }
        } ?: run {
            BackgroundWebView.noteFailure("verificación manual cancelada o sin completar")
            return null
        }

        // Clearance ganada: Cloudflare está dejando pasar, se levantan las pausas
        directBlockedUntil = 0L
        directFailures = 0
        extnuBlockedUntil = 0L
        if (fromDialog.isNotEmpty()) return fromDialog
        return browserFetch(url, timeoutSeconds, lockTimeoutSeconds, referer, polls, script)
    }

    private suspend fun getDocument(url: String, allowWebView: Boolean = true): Document {
        // [directDocument] ya solo devuelve páginas reales y gestiona el bloqueo exponencial
        directDocument(url)?.let { return it }
        if (!allowWebView) throw blockedError()

        val html = browserFetchVerified(url, LIST_TIMEOUT_SECONDS, LIST_LOCK_SECONDS, polls = LIST_POLLS) { polls ->
            pageScript(polls)
        }
        if (html == null) {
            throw blockedError("WebView: ${BackgroundWebView.lastFailureText().ifBlank { "sin resultado" }}")
        }
        val document = Jsoup.parse(html, url)
        if (!isRealPage(document)) {
            throw blockedError(
                "WebView: la página cargada no es la real (título: \"${document.title().take(80)}\")"
            )
        }
        return document
    }

    /**
     * Respuesta de la API AJAX (el "Chapter Listing" de la web): UN enlace por capítulo. El
     * nombre es el texto visible —el código abreviado ("v1c5"), el MISMO con el que se llama a
     * cada capítulo cuando la lista sale de la tabla pública: la posición de lectura se reanuda
     * por nombre y una novela tiene que llamar igual a sus capítulos venga la lista de donde
     * venga—; el `title` con el nombre completo queda de respaldo si no hubiera texto. Según el
     * formato de la respuesta, el enlace /extnu/ viene en `href` o en `hid`; a falta de ambos,
     * el `data-id` del release identifica el capítulo. Los títulos no llevan el grupo.
     */
    private fun parseChapterItems(anchors: List<org.jsoup.nodes.Element>): List<ChapterData> {
        // La respuesta va del release más nuevo al más antiguo (por eso LNReader también la
        // revierte): revertida queda por fecha de estreno, la base sobre la que
        // [orderChaptersForReading] ordena por número de capítulo.
        val releaseOrdered = anchors.mapNotNull { a ->
            val href = a.attr("href").takeIf { it.contains("/extnu/") }
                ?: a.attr("hid").takeIf { it.contains("/extnu/") }
                ?: a.attr("data-id").takeIf { it.isNotBlank() }?.let { "/extnu/$it/" }
                ?: return@mapNotNull null
            // El texto visible es el código abreviado ("v1c5"), igual que en la tabla pública.
            // El title="Go to chapter page" de los enlaces internos no es el nombre del capítulo.
            val chapterName = a.text().trim().takeIf { it.isNotBlank() && it != "Go to chapter page" }
                ?: listOf(a.attr("title"), a.selectFirst("[title]")?.attr("title"))
                    .firstOrNull { !it.isNullOrBlank() && it != "Go to chapter page" }
                ?: "Chapter"
            newChapterData(name = chapterName, url = absoluteUrl(href))
        }.distinctBy { it.url }.reversed()
        return orderChaptersForReading(releaseOrdered) { chapter -> chapter.name }
    }

    // ---------------------------------------------------------------------------------------------
    // Capítulo: /extnu/<id>/ -> web del traductor
    // ---------------------------------------------------------------------------------------------

    override suspend fun loadHtml(url: String): String? {
        val isExtnu = url.contains("/extnu/")
        val target = if (isExtnu) resolveExternalUrl(url) else url
        val host = hostOf(target) ?: "web externa"

        return try {
            WebLinkProvider.fetchPage(target).html
        } catch (e: ErrorLoadingException) {
            // La redirección recordada puede haber caducado (la web del traductor cambió el
            // capítulo de sitio): se borra para que el próximo intento la resuelva de nuevo
            if (isExtnu) forgetExternalTarget(url)
            throw ErrorLoadingException("No se pudo leer el capítulo en $host: ${e.message}")
        }
    }

    /**
     * `/extnu/<id>/` redirige a la web del traductor. El resultado se recuerda una semana en
     * disco: reabrir el mismo capítulo —o descargar la misma lista— no repite la redirección,
     * que cuando la petición directa está bloqueada cuesta un WebView de decenas de segundos.
     * Si la página destino falla, [loadHtml] borra la entrada para resolverla de nuevo.
     */
    private suspend fun resolveExternalUrl(extnuUrl: String): String {
        cachedExternalTarget(extnuUrl)?.let {
            dbg("extnu resuelto en caché")
            return it
        }
        val target = resolveExternalUrlOnline(extnuUrl)
        // Un /extnu/ que resuelve (directo o WebView) levanta la pausa: Cloudflare está dejando pasar
        extnuBlockedUntil = 0L
        rememberExternalTarget(extnuUrl, target)
        return target
    }

    /**
     * Resuelve [extnuUrl] sin mirar la caché. Se sigue la redirección con una petición
     * normal (como hace LNReader) y se toma la URL final; si seguimos en novelupdates.com, la
     * redirección es por meta refresh o JavaScript y se lee del HTML. Si todo eso falla (bloqueo),
     * un navegador ([browserFetch]) llega hasta la web externa y devuelve su URL.
     */
    private suspend fun resolveExternalUrlOnline(extnuUrl: String): String {
        // Pausa activa: el último /extnu/ agotó su WebView sin pasar el desafío. Reintentar ahora
        // solo repetiría tope tras tope (y retendría los huecos del WebView que necesita la ficha
        // para abrir): se falla al instante con un mensaje claro hasta que un éxito levante la pausa.
        if (System.currentTimeMillis() < extnuBlockedUntil) {
            dbg("extnu en pausa: los últimos intentos no pasaron Cloudflare")
            throw extnuBlockedError()
        }
        val referer = lastSeriesUrl ?: "$mainUrl/"
        // Mismo bloqueo exponencial que las páginas ([directBlockedUntil]): si Cloudflare está
        // rechazando el cliente normal, este /extnu/ no va a ser la excepción —en el log, TODOS
        // los "extnu directo" de la sesión salen 403— y el viaje solo gasta tiempo.
        if (System.currentTimeMillis() >= directBlockedUntil) {
            try {
                // Sin seguir la redirección: basta la cabecera Location y no se descarga la web externa
                val response = MainActivity.app.get(
                    extnuUrl,
                    headers = browserHeaders(),
                    cookies = CookiesUtils.getAllCookiesForUrl(extnuUrl),
                    referer = referer,
                    allowRedirects = false
                )
                val location = response.okhttpResponse.header("Location")
                dbg("extnu directo -> ${response.code} ${location.orEmpty().take(80)}")
                if (response.code == 403 || response.code == 429 || response.code == 503) {
                    noteDirectFailure()
                }
                if (!location.isNullOrBlank()) {
                    val target = absolutize(location, extnuUrl)
                    if (!target.contains("novelupdates.com", ignoreCase = true)) {
                        noteDirectSuccess()
                        return target
                    }
                    dbg("la redirección vuelve a NovelUpdates (¿sesión?): $target")
                }

                // Sin Location: redirección por meta refresh o JavaScript en el HTML. El destino
                // no puede ser otra página de NovelUpdates (sin sesión la redirección cae al login
                // o a una ficha interna): eso no es un capítulo y antes se llegaba a aceptar y a
                // cachear como si lo fuera.
                val html = response.text
                val metaTarget = Jsoup.parse(html, extnuUrl)
                    .selectFirst("meta[http-equiv~=(?i)refresh]")?.attr("content")
                    ?.let { Regex("url\\s*=\\s*['\"]?([^'\"\\s>]+)", RegexOption.IGNORE_CASE).find(it) }
                    ?.groupValues?.get(1)
                    ?.let { absolutize(it, extnuUrl) }
                if (!metaTarget.isNullOrBlank() &&
                    !metaTarget.contains("novelupdates.com", ignoreCase = true)
                ) {
                    noteDirectSuccess()
                    return metaTarget
                }

                val jsTarget = Regex(
                    "(?:window\\.)?location(?:\\.href|\\.replace\\()?\\s*=?\\s*\\(?\\s*['\"](https?:[^'\"]+)['\"]",
                    RegexOption.IGNORE_CASE
                ).find(html)?.groupValues?.get(1)
                if (jsTarget != null && !jsTarget.contains("novelupdates.com", ignoreCase = true)) {
                    noteDirectSuccess()
                    return jsTarget
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                dbg("extnu directo falló: ${e.message}")
            }
        } else {
            dbg("extnu directo omitido (camino directo bloqueado)")
        }

        dbg("extnu por WebView")
        val started = System.currentTimeMillis()
        val href = browserFetchVerified(
            extnuUrl, EXTNU_TIMEOUT_SECONDS, EXTNU_LOCK_SECONDS, referer, polls = EXTNU_POLLS
        ) { polls -> extnuScript(polls) }
        val target = href?.takeIf { it.startsWith("http") && !it.contains("novelupdates.com", true) }
        if (target != null) return target
        // Sólo abre la pausa si el WebView llegó a correr y agotó su plazo: si se quedó sin hueco
        // (tope del lock), el fallo no dice nada de Cloudflare y no debe bloquear a los demás.
        if (System.currentTimeMillis() - started >= (EXTNU_TIMEOUT_SECONDS - 2) * 1000) {
            extnuBlockedUntil = System.currentTimeMillis() + EXTNU_BACKOFF_MS
            dbg("extnu no pasó el desafío; pausa de ${EXTNU_BACKOFF_MS / 1000} s")
        }
        throw extnuBlockedError()
    }

    private fun extnuBlockedError() = ErrorLoadingException(
        "NovelUpdates está reteniendo los enlaces de capítulo (Cloudflare). " +
                "Espera un momento y reinténtalo; si sigue igual, abre la novela de nuevo"
    )

    // Caché persistente de redirecciones /extnu/: "<timestamp>|<url destino>".
    // La clave es la URL completa del /extnu/. Antes se guardaba bajo su hashCode() y DOS
    // /extnu/ distintos podían colisionar (un mismo int para dos cadenas): las entradas se
    // cruzaban y al abrir un capítulo aparecía el contenido de OTRO capítulo —un capítulo
    // avanzado mostraba uno anterior— durante toda la semana de TTL de la entrada.

    private fun cachedExternalTarget(extnuUrl: String): String? {
        val raw = getKey<String>(EXTNU_CACHE_FOLDER, extnuUrl) ?: return null
        val sep = raw.indexOf('|')
        if (sep <= 0) return null
        val at = raw.substring(0, sep).toLongOrNull() ?: return null
        if (System.currentTimeMillis() - at > EXTNU_CACHE_TTL_MS) return null
        return raw.substring(sep + 1).takeIf { it.startsWith("http") }
    }

    private fun rememberExternalTarget(extnuUrl: String, target: String) {
        setKey(EXTNU_CACHE_FOLDER, extnuUrl, "${System.currentTimeMillis()}|$target")
    }

    private fun forgetExternalTarget(extnuUrl: String) {
        removeKey(EXTNU_CACHE_FOLDER, extnuUrl)
    }

    private fun absolutize(location: String, base: String): String {
        return try {
            URI(base).resolve(location).toString()
        } catch (e: Exception) {
            fixUrl(location)
        }
    }

    private fun hostOf(url: String): String? = try {
        URI(url).host?.removePrefix("www.")
    } catch (e: Exception) {
        null
    }

    private companion object {
        /** Valor de `rank` de "Activity (Week)"; si cambia, se descubre en la propia página. */
        const val WEEKLY_RANK = "week"

        /** Páginas del finder que se juntan por búsqueda (la app no pagina los resultados). */
        const val SEARCH_PAGES = 3

        /** Claves que `finderUrl` calcula aparte (orden) en vez de copiarlas tal cual. */
        val HANDLED_APART = setOf("sort", "order", "mgi", "mtgi")

        /** Separa la ficha de la lista de capítulos en lo que devuelve el navegador. */
        const val CHAPTERS_MARKER = "<!--NU_CHAPTERS_MARKER-->"

        /*
         * --- Timeouts del WebView ---
         *
         * Antes: listas 45 s, ficha 150 s y /extnu/ 40 s; si Turnstile no resolvía, la app se
         * quedaba "cargando" hasta el tope y con la ficha eran DOS minutos y medio. Turnstile
         * se resuelve solo en segundos cuando va a resolverse (el WebView de fondo está montado
         * en la ventana): los topes se acortan para fallar pronto con un mensaje claro.
         *
         * La ficha reparte su tope así: margen para Turnstile (hasta ~35 s) + paginación de la
         * tabla (tope propio de 30 s, [TABLE_PAGE_DEADLINE_MS]) + margen.
         */

        /** Ranking y series-finder (portada y búsqueda). */
        const val LIST_TIMEOUT_SECONDS = 30L
        const val LIST_POLLS = 100 // consultas del script cada 300 ms (~30 s)

        /** Ficha de la serie (Turnstile + todas las páginas de la tabla). */
        const val SERIES_TIMEOUT_SECONDS = 70L
        const val SERIES_POLLS = 233 // ~70 s

        /**
         * Resolver /extnu/ (una redirección). Antes el tope eran 15 s con el argumento de que
         * "cuando va a resolver, resuelve en pocos segundos" —el log muestra lo contrario: el
         * Turnstile seguía TRABAJANDO a los 8-10 s (reintentos del widget, que sin WebGPU va a
         * su camino lento en el emulador) y un intento que al final SÍ resolvió tardó ~10 s;
         * los que fallaron murieron a los 15 s con el desafío a medio correr. 35 s dan margen
         * real a un Turnstile lento; la mayoría sigue resolviendo en <10 s.
         */
        const val EXTNU_TIMEOUT_SECONDS = 35L
        const val EXTNU_POLLS = 116 // ~35 s

        /**
         * Pausa tras un /extnu/ que agota su tope sin pasar el desafío (ver [extnuBlockedUntil]).
         * Antes 75 s: con un tope que ahora dura más (35 s), una pausa tan larga dejaba al lector
         * demasiado tiempo fallando al instante —30 s y el reintento llega antes, quizá con el
         * Turnstile ya en mejor momento—.
         */
        const val EXTNU_BACKOFF_MS = 30_000L

        /**
         * Verificación manual ([browserFetchVerified]). El WebView oculto cede el turno si pasados
         * [CHALLENGE_GIVE_UP_SECONDS] sigue en el intersticial; el diálogo espera a la persona
         * [VERIFY_TIMEOUT_SECONDS]; tras superarla no se abre otro durante [VERIFY_FRESH_MS], y
         * si lo cierra no se le insiste durante [VERIFY_COOLDOWN_MS].
         */
        const val CHALLENGE_GIVE_UP_SECONDS = 15L
        const val VERIFY_TIMEOUT_SECONDS = 120L
        const val VERIFY_POLLS = 400 // consultas cada 300 ms (~120 s)
        const val VERIFY_FRESH_MS = 60_000L
        const val VERIFY_COOLDOWN_MS = 3 * 60_000L

        /** Fichas en memoria ([seriesCache]). */
        const val SERIES_CACHE_SIZE = 12

        /**
         * Espera máxima por un hueco libre del WebView de fondo (solo hay dos). Antes valía lo
         * mismo que el timeout de la página y una ficha larga dejaba otra carga en cola minutos;
         * ahora quien espera demasiado recibe null enseguida y falla con su propio respaldo.
         */
        const val LIST_LOCK_SECONDS = 12L
        const val SERIES_LOCK_SECONDS = 20L
        const val EXTNU_LOCK_SECONDS = 12L

        /** Tabla paginada de la ficha (sin sesión): descargas a la vez y tope de tiempo. */
        const val TABLE_WORKERS = 10
        const val TABLE_PAGE_DEADLINE_MS = 30_000

        /** TTL de las cachés en memoria de portada y búsqueda. */
        const val MAIN_CACHE_TTL_MS = 5 * 60_000L

        /** TTL y carpeta de la redirección /extnu/ recordada en disco. */
        const val EXTNU_CACHE_TTL_MS = 7 * 24 * 60 * 60_000L
        const val EXTNU_CACHE_FOLDER = "nu_extnu_redirects"

        /** Ajustes del proveedor en disco (ahora mismo: login cancelado). */
        const val NU_SETTINGS = "nu_settings"
        const val LOGIN_DECLINED_KEY = "login_declined"

        /** Bloqueo del camino directo: base exponencial y tope, en minutos (ver [noteDirectFailure]). */
        const val DIRECT_RETRY_MINUTES = 2
        const val DIRECT_RETRY_MAX_MINUTES = 30

        const val TAG = "NovelUpdates"

        const val LOGIN_REQUIRED_MESSAGE =
            "NovelUpdates solo muestra los enlaces de capítulo con la sesión iniciada. " +
                    "Abre la novela de nuevo e inicia sesión cuando se te pida"

        /** Primera línea de la lista de capítulos que entrega el script */
        const val ROWS_HEADER = "#ROWS"

        /** WebView desacoplado (sin pantalla): sirve solo para páginas sin desafío */
        const val DETACHED_TIMEOUT_SECONDS = 15L
        const val DETACHED_POLLS = 48 // consultas cada 300 ms (~14 s)

        /** Devuelve el HTML renderizado cuando la página ya es la real de NovelUpdates. */
        fun pageScript(maxPolls: Int) = """
            (function() {
                var n = 0;
                var t = setInterval(function() {
                    n++;
                    if (document.title.indexOf('Novel Updates') >= 0 && document.readyState !== 'loading') {
                        clearInterval(t);
                        NativeAndroid.onElementFound(document.documentElement.outerHTML);
                    } else if (n > $maxPolls) { clearInterval(t); }
                }, 300);
            })();
        """.trimIndent()

        /**
         * Espera a que la ficha sea la real y devuelve la ficha + la lista de capítulos:
         *
         *  1. API AJAX `nd_getchapters` (sin `mygrr`; solo funciona con sesión), UNA petición con
         *     la lista completa. Se usa solo si algún /extnu/ de la respuesta está también en la
         *     tabla de la ficha: si el id resultara ajeno, la lista sería de otra novela.
         *  2. Si no, tabla de la ficha (`table#myTable`) + las demás páginas (`?pg=N`),
         *     [TABLE_WORKERS] a la vez con `fetch` del mismo origen y con un tope de tiempo
         *     ([TABLE_PAGE_DEADLINE_MS]). Cada página se emite tras un marcador `#PAGE\t<n>` y el
         *     total se anuncia con `#PAGES\t<n>`: así Kotlin sabe qué páginas faltaron cuando el
         *     tope cortó la paginación y puede pedir un SEGUNDO pase solo con ellas
         *     ([onlyPages], que emite únicamente esas páginas). Kotlin deja luego un solo enlace
         *     por capítulo (el del grupo principal), sin nombres de grupo en los títulos.
         *  3. Si la tabla no da filas, una línea `#DIAG` con el nº de filas y una muestra para depurar.
         */
        fun seriesScript(maxPolls: Int, onlyPages: List<Int>? = null, onlyMax: Int = 0): String {
            val onlyJson = onlyPages?.joinToString(prefix = "[", postfix = "]") ?: "null"
            return """
            (function() {
                var only = $onlyJson;
                var n = 0;
                var t = setInterval(function() {
                    n++;
                    if (document.title.indexOf('Novel Updates') >= 0 && document.readyState !== 'loading') {
                        clearInterval(t);
                        if (window.__nuStarted) return;
                        window.__nuStarted = true;
                        run();
                    } else if (n > $maxPolls) { clearInterval(t); }
                }, 300);

                function rowsFrom(doc) {
                    var out = [];
                    var rows = doc.querySelectorAll('table#myTable > tbody > tr');
                    for (var i = 0; i < rows.length; i++) {
                        var a = rows[i].querySelector('a.chp-release') || rows[i].querySelector('a[data-id]');
                        if (!a) continue;
                        var href = a.getAttribute('href') || '';
                        if (href.indexOf('/extnu/') < 0) {
                            var id = a.getAttribute('data-id');
                            if (!id) continue;
                            href = '/extnu/' + id + '/';
                        }
                        var g = rows[i].querySelector('a');
                        out.push(href + '\t' + (a.textContent || '').trim() + '\t' +
                            ((g && g !== a) ? (g.textContent || '').trim() : ''));
                    }
                    return out;
                }
                function maxPage(doc) {
                    var m = 1;
                    var links = doc.querySelectorAll('div.digg_pagination a[href]');
                    for (var i = 0; i < links.length; i++) {
                        var r = /[?&]pg=(\d+)/.exec(links[i].getAttribute('href') || '');
                        if (r) { var v = parseInt(r[1], 10); if (v > m) m = v; }
                    }
                    return m;
                }
                async function loadPage(p) {
                    for (var attempt = 0; attempt < 2; attempt++) {
                        try {
                            var r = await fetch(location.pathname + '?pg=' + p, { credentials: 'same-origin' });
                            var d = new DOMParser().parseFromString(await r.text(), 'text/html');
                            var rows = rowsFrom(d);
                            if (rows.length > 0) return rows;
                        } catch (e) {}
                        await new Promise(function(res) { setTimeout(res, 400); });
                    }
                    return [];
                }
                function tableIds(doc) {
                    var ids = {};
                    var as = doc.querySelectorAll('table#myTable a');
                    for (var i = 0; i < as.length; i++) {
                        var m = /\/extnu\/(\d+)/.exec(as[i].getAttribute('href') || '');
                        if (m) { ids[m[1]] = 1; continue; }
                        var d = as[i].getAttribute('data-id');
                        if (d) ids[d] = 1;
                    }
                    return ids;
                }
                function novelId() {
                    var el = document.querySelector('input#mypostid');
                    if (el && el.value) return el.value;
                    var m = /\bpostid-(\d+)\b/.exec(document.body.className || '');
                    if (m) return m[1];
                    // Último recurso: el sid MÁS REPETIDO entre los enlaces de la ficha (los de
                    // "añadir a la lista de lectura" repiten el sid de ESTA serie). El primer
                    // enlace con sid= podía ser de otra novela y traer su lista de capítulos.
                    var counts = {}, best = null, bestN = 0;
                    var as = document.querySelectorAll('a[href*="sid="]');
                    for (var i = 0; i < as.length; i++) {
                        var s = /[?&]sid=(\d+)/.exec(as[i].getAttribute('href') || '');
                        if (!s) continue;
                        counts[s[1]] = (counts[s[1]] || 0) + 1;
                        if (counts[s[1]] > bestN) { bestN = counts[s[1]]; best = s[1]; }
                    }
                    return best;
                }
                async function ajaxChapters() {
                    var id = novelId();
                    if (!id) return null;
                    try {
                        var p = new URLSearchParams();
                        p.append('action', 'nd_getchapters');
                        p.append('mypostid', id);
                        var r = await fetch('/wp-admin/admin-ajax.php', {
                            method: 'POST', body: p, credentials: 'same-origin',
                            headers: { 'X-Requested-With': 'XMLHttpRequest' }
                        });
                        var x = await r.text();
                        if (x.indexOf('/extnu/') < 0) return null;
                        // La lista tiene que ser de ESTA serie: alguno de sus /extnu/ ha de
                        // estar también en la tabla de la ficha. Si no, el id era ajeno y la
                        // lista entera sería de otra novela: se rechaza y se lee la tabla.
                        var tids = tableIds(document);
                        for (var k in tids) {
                            var re = /\/extnu\/(\d+)/g, mm, hit = false;
                            while ((mm = re.exec(x)) !== null) { if (tids[mm[1]]) { hit = true; break; } }
                            if (!hit) return null;
                            break;
                        }
                        return x;
                    } catch (e) { return null; }
                }
                async function run() {
                    var page = document.documentElement.outerHTML;
                    try {
                        if (only !== null) {
                            // Pase extra: SOLO las páginas que faltan; Kotlin las fusiona por nº de página
                            NativeAndroid.onElementFound(page + '$CHAPTERS_MARKER' + await fetchOnlyPages(only, $onlyMax));
                            return;
                        }
                        // 1) Una sola petición con la lista completa (solo con sesión iniciada)
                        var chapters = await ajaxChapters();
                        if (chapters === null) {
                            // 2) Tabla de la ficha + las demás páginas, varias a la vez, con tope de tiempo
                            var lines = ['#PAGE\t1'];
                            lines = lines.concat(rowsFrom(document));
                            var max = maxPage(document);
                            var results = {};
                            var next = 2;
                            var deadline = Date.now() + $TABLE_PAGE_DEADLINE_MS;
                            var worker = async function() {
                                while (next <= max && Date.now() < deadline) {
                                    var p = next++;
                                    results[p] = await loadPage(p);
                                }
                            };
                            var workers = [];
                            for (var k = 0; k < $TABLE_WORKERS; k++) workers.push(worker());
                            await Promise.all(workers);
                            for (var q = 2; q <= max; q++) {
                                if (results[q] && results[q].length > 0) {
                                    lines.push('#PAGE\t' + q);
                                    lines = lines.concat(results[q]);
                                }
                            }
                            if (lines.length > 1) {
                                chapters = '$ROWS_HEADER\n#PAGES\t' + max + '\n' + lines.join('\n');
                            } else {
                                var all = document.querySelectorAll('table#myTable > tbody > tr');
                                var sample = all.length > 0 ? all[0].outerHTML.replace(/\s+/g, ' ').slice(0, 400) : '';
                                // -1 = la tabla NO está en la página (desafío de Cloudflare a medias o
                                // cambio de la web); 0 = la tabla está pero sin filas (serie vacía)
                                var nrows = document.querySelector('table#myTable') ? all.length : -1;
                                chapters = '$ROWS_HEADER\n#DIAG\t' + nrows + '\t' + sample;
                            }
                        }
                        NativeAndroid.onElementFound(page + '$CHAPTERS_MARKER' + chapters);
                    } catch (e) {
                        NativeAndroid.onElementFound(page);
                    }
                }
                async function fetchOnlyPages(list, max) {
                    var lines = [];
                    var missing = [];
                    for (var i = 0; i < list.length; i++) {
                        var rows = await loadPage(list[i]);
                        if (rows.length === 0) { missing.push(list[i]); continue; }
                        lines.push('#PAGE\t' + list[i]);
                        lines = lines.concat(rows);
                    }
                    var out = '$ROWS_HEADER\n#PAGES\t' + max + '\n' + lines.join('\n');
                    if (missing.length > 0) out += '\n#STILLMISSING\t' + missing.join(',');
                    return out;
                }
            })();
        """.trimIndent()
        }

        /** En /extnu/ devuelve la URL en cuanto el navegador ya está en la web externa. */
        fun extnuScript(maxPolls: Int) = """
            (function() {
                var n = 0;
                var t = setInterval(function() {
                    n++;
                    if (location.hostname.indexOf('novelupdates.com') < 0 && location.href.indexOf('http') === 0) {
                        clearInterval(t);
                        NativeAndroid.onElementFound(location.href);
                    } else if (n > $maxPolls) { clearInterval(t); }
                }, 300);
            })();
        """.trimIndent()

        @Volatile
        var cachedTags: List<SearchFilterOption>? = null

        /** Una sola descarga de etiquetas aunque «incluir» y «excluir» la pidan a la vez. */
        val tagsMutex = Mutex()

        // "(4.4)"
        val RATING_REGEX = Regex("(\\d+(?:\\.\\d+)?)")

        // "209 Chapters Every 0.9 Day(s) ..."
        val CHAPTERS_REGEX = Regex("(\\d[\\d,]*)\\s+Chapters", RegexOption.IGNORE_CASE)

        // "(4.4 / 5.0, 1234 votes)"
        val VOTES_RATING_REGEX = Regex("(\\d+(?:\\.\\d+)?)\\s*/\\s*5")
        val VOTES_COUNT_REGEX = Regex("(\\d[\\d,]*)\\s+votes", RegexOption.IGNORE_CASE)

        /** Sufijo " [grupo]" con el que las listas antiguas renombraban cada capítulo. */
        val LEGACY_GROUP_SUFFIX = Regex("""\s*\[[^\[\]]*\]$""")

        /** "Volume 2 Chapter 15,5": tomo y capítulo de un nombre completo de la API antigua. */
        val LEGACY_FULL_NAME = Regex(
            """\b(?:volume|vol\.?|tomo)\D*?(\d+)\D*?(?:chapter|chap\.?|chp\.?|cap[ií]tulo)\D*?(\d+(?:[.,]\d+)?)""",
            RegexOption.IGNORE_CASE
        )

        /** "Chapter 15,5" / "Capítulo 15.5": capítulo sin tomo, del nombre completo de la API. */
        val LEGACY_CHAPTER_NAME = Regex(
            """\b(?:chapter|chap\.?|chp\.?|cap[ií]tulo)\D*?(\d+(?:[.,]\d+)?)""",
            RegexOption.IGNORE_CASE
        )
    }
}

// "v1c5" / "vol. 2" / "volume 3": tomo del código de capítulo (tras la "v" viene "olume")
private val CODE_VOLUME = Regex("""^\s*v(?:ol(?:ume)?)?\.?\s*(\d+)""", RegexOption.IGNORE_CASE)

// Resto tras el tomo: "c5", "5", "chapter 5" — anclado al principio del resto
private val CODE_CHAPTER =
    Regex("""^\s*(?:c(?:h(?:ap(?:ter)?)?)?)?\.?\s*(\d+(?:[.,]\d+)?)""", RegexOption.IGNORE_CASE)

// Parte tras el capítulo: "v1c5 part2" / "v1c5 ss1"
private val CODE_PART = Regex("""(?:part|ss)\s*(\d+)""", RegexOption.IGNORE_CASE)

/**
 * (volumen, capítulo, parte) de un código de capítulo: "v1c5" -> (1, 5.0, 0), "v2c10.5" ->
 * (2, 10.5, 0), "c7" -> (0, 7.0, 0), "v1c5 part2" -> (1, 5.0, 2); también los nombres largos
 * ("Volume 2 Chapter 15"). null si no hay número de capítulo (extras, "SS", texto suelto).
 */
internal fun chapterCodeKey(code: String): Triple<Long, Double, Int>? {
    var rest = code.trim()
    if (rest.isEmpty()) return null
    var volume = 0L
    CODE_VOLUME.find(rest)?.let { match ->
        volume = match.groupValues[1].toLongOrNull() ?: return null
        rest = rest.substring(match.range.last + 1)
    }
    val chapterMatch = CODE_CHAPTER.find(rest) ?: return null
    val chapter = chapterMatch.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
    rest = rest.substring(chapterMatch.range.last + 1)
    val part = CODE_PART.find(rest)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
    return Triple(volume, chapter, part.toInt())
}

/**
 * Orden FINAL de la lista de capítulos: por el NÚMERO del capítulo, no por su fecha de estreno.
 *
 * La tabla y la API de NovelUpdates van por estreno, y el sitio publica a veces capítulos fuera
 * de orden (un grupo rellena uno que se saltó, extras "c5.5", una serie que otro grupo retoma):
 * por estreno, ese capítulo ANTERIOR quedaba en mitad de los más avanzados —p. ej. "v1c11" entre
 * "v1c100" y "v1c101"— y el lector lo enseñaba justo al avanzar. Con el código numerable
 * ("v1c5" -> volumen 1, capítulo 5) cada capítulo vuelve a su sitio. Los que no se pueden
 * numerar (extras, "SS") van al final por estreno, y a igualdad de número decide el estreno
 * ([items] ya llega ordenado por estreno). Si casi nada es numerable, el resultado coincide con
 * el orden por estreno de siempre.
 */
internal fun <T> orderChaptersForReading(items: List<T>, codeOf: (T) -> String): List<T> {
    if (items.size < 2) return items
    data class SortKey(val code: Triple<Long, Double, Int>?, val release: Int, val item: T)
    return items.withIndex()
        .map { (release, item) -> SortKey(chapterCodeKey(codeOf(item)), release, item) }
        .sortedWith(
            compareBy(
                { it.code == null },              // numerables primero (false < true); sin número, al final
                { it.code?.first ?: 0L },         // volumen
                { it.code?.second ?: 0.0 },       // capítulo (admite "c5.5")
                { it.code?.third ?: 0 },          // parte ("v1c5 part2")
                { it.release },                   // a igualdad, el estreno
            )
        )
        .map { it.item }
}

/**
 * Nombres alternativos ("Associated Names") del widget de la ficha de NovelUpdates: el
 * contenido de `#editassociated`, con un nombre por `<br>`. Se recorren los nodos en orden
 * —el `.text()` del bloque entero juntaría todos los nombres sin separador— cortando en cada
 * `<br>`, y se recorta y descarta lo que queda vacío. El texto de cada nombre se conserva tal
 * cual (incluidas las aclaraciones que el sitio pega al nombre, p. ej. "(Web Novel)") y se
 * deduplica. Sin widget o vacío devuelve lista vacía.
 */
internal fun novelUpdatesAssociatedNames(document: Document): List<String> {
    val body = document.selectFirst("#editassociated") ?: return emptyList()
    val names = mutableListOf<String>()
    val current = StringBuilder()
    fun flush() {
        val name = current.toString().trim()
        current.setLength(0)
        if (name.isNotEmpty()) names.add(name)
    }
    for (node in body.childNodes()) {
        when (node) {
            is org.jsoup.nodes.TextNode -> current.append(node.text())
            is org.jsoup.nodes.Element ->
                if (node.tagName() == "br") flush() else current.append(node.text())
        }
    }
    flush()
    return names.distinct()
}

/**
 * Caché en memoria con TTL y tamaño máximo (expulsa lo más antiguo), para lo que la app no guarda
 * por su cuenta: la portada del proveedor y los resultados de búsqueda. Con ella, volver a la
 * pestaña o repetir la misma búsqueda dentro del TTL es instantáneo; la [apiName] de las
 * [SearchResponse] no cambia y la UI no muta esos objetos, así que reutilizarlos es seguro.
 */
private class TtlCache<V>(private val ttlMs: Long, private val maxSize: Int = 16) {
    private val map = LinkedHashMap<String, Pair<Long, V>>()

    operator fun get(key: String): V? = synchronized(map) {
        val entry = map[key] ?: return null
        if (System.currentTimeMillis() - entry.first <= ttlMs) {
            map.remove(key)
            map[key] = entry // refresca el orden de expulsión
            entry.second
        } else {
            map.remove(key)
            null
        }
    }

    operator fun set(key: String, value: V) {
        synchronized(map) {
            map.remove(key)
            map[key] = System.currentTimeMillis() to value
            while (map.size > maxSize) {
                map.remove(map.keys.first())
            }
        }
    }
} 
