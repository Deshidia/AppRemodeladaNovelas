package com.lagradost.quicknovel.providers

import android.net.Uri
import android.util.Log
import android.webkit.CookieManager
import com.lagradost.quicknovel.ChapterData
import com.lagradost.quicknovel.ErrorLoadingException
import com.lagradost.quicknovel.HeadMainPageResponse
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.ReleaseStatus
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.SearchFilter
import com.lagradost.quicknovel.SearchFilterOption
import com.lagradost.quicknovel.SearchFilterType
import com.lagradost.quicknovel.SiteRejectedException
import com.lagradost.quicknovel.DownloadLink
import com.lagradost.quicknovel.StreamResponse
import com.lagradost.quicknovel.fixUrl
import com.lagradost.quicknovel.newEpubResponse
import com.lagradost.quicknovel.newStreamResponse
import com.lagradost.quicknovel.network.BrowserIdentity
import com.lagradost.quicknovel.network.CloudflareBrowser
import com.lagradost.quicknovel.network.CloudflareDetector
import com.lagradost.quicknovel.network.CloudflareKiller
import com.lagradost.quicknovel.network.CloudflareVerdict
import com.lagradost.quicknovel.network.LoginWebView
import com.lagradost.quicknovel.BaseApplication.Companion.getKey
import com.lagradost.quicknovel.BaseApplication.Companion.setKey
import com.lagradost.quicknovel.network.utils.CookiesUtils
import com.lagradost.quicknovel.util.CommonHeaders
import com.lagradost.quicknovel.util.PosterUrlRepair
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * Proveedor para https://fucknovelpia.com (lectura) y su web hermana
 * https://raw-fucknovelpia.com (EPUB raw, opción "Raws" del selector).
 *
 * Sitio principal: listados en search.php (el orden `sort` de search.php coincide
 * 1:1 con el de la portada `?page=N`; medido el 2026-12-04 alineando las 24
 * primeras tarjetas), fichas con #chapter-list y texto en chapter.php.
 *
 * Cloudflare: cualquier página puede llegar con verificación. Todas pasan por [fetchPage], que
 * va por el interceptor general ([CloudflareKiller]) como el proveedor Nova: OkHttp primero;
 * si Cloudflare desafía, lo resuelve el navegador real (oculto y, si la verificación pide
 * intervención, un diálogo visible donde la completa la persona) y desde entonces las páginas
 * de este host salen de su pestaña con fetch(), sin volver a pedir la verificación en cada
 * capítulo. Así no hay ni el re-desafío de cada carga ni el bloqueo de IP por «automated
 * chapter scraping».
 *
 * BLOQUEO DE IP (medido 2026-12-26): el sitio responde "403 — IP Address Restricted" —"Anti
 * scraping", "Automated Scraping / Bulk Content Extraction"— a una IP desde la que ha visto
 * descargas masivas o a una VPN compartida. Va detrás de Cloudflare pero NO es un desafío: lo
 * recibe igual cualquier navegador. Se reconoce en [requestPage] y se dice claro en el acto,
 * sin WebView, sin ventana y sin reintentos hasta que cambia la red.
 *
 * CAMBIO DE LA WEB (medido 2026-12-11): el listado canónico ahora es
 * `search.php?quality=standard&sort=newest&page=1`. Es la forma EXACTA con la que
 * la propia web pagina (sus enlaces "Next"/"2"/"3" llevan
 * quality=standard&sort=...&page=N) y su formulario trae radios
 * quality= all / standard / low. Con `quality=standard` el SERVIDOR oculta las
 * novelas de traducción de baja calidad (33.201 → 27.873 resultados), así que el
 * listado de la app coincide con la vista "Hide low quality" de la web y no hay
 * que filtrar nada en cliente.
 *
 * Sobre el badge "⚠ Low quality": alguna tarjeta puede colarse igualmente del
 * filtro del servidor, así que NO se oculta nada en cliente y [badgedTitle]
 * añade un sufijo visible en el título de las marcadas. Ocultarlas en cliente
 * fue la causa de portadas del proveedor con solo 4 novelas y de búsquedas que
 * devolvían "no encontrado" para títulos que sí están en la web: el usuario lo
 * percibía como fallos sin motivo.
 *
 * Raws: listado en browse.php (desde el rediseño v2 de la web hermana, dic 2026,
 * index.php solo redirige; medido 2026-12-13: el 301 conserva la query pero el
 * HTML es otro). La ficha raw (/novel/<ID>) traía un enlace a la novela equivalente
 * de la web principal ("Read on Fucknovelpia") del que salían los capítulos para
 * leer online; el rediseño lo retiró, así que las fichas nuevas caen al flujo de
 * solo descarga: el artefacto de "Descargar" es el EPUB del sitio:
 * download.php → ZIP con un .epub cifrado dentro (ZipCrypto). El EPUB se
 * descifra al descargar y se guarda en Descargas. La descarga SIEMPRE es ese
 * EPUB raw —nunca capítulos sueltos de la principal, que serían la versión
 * traducida (guardia en el downloader y sin controles de descarga por capítulo
 * en fichas con EPUB propio).
 *
 * LOGIN DE RAWS (medido 2026-12-17): el sitio estrenó SSO de NovelFinder
 * (authentik, auth.novelfinder.net) y download.php exige sesión: sin cookie
 * responde 403 Forbidden (nginx) y la descarga en la ficha fallaba sin motivo.
 * Con sesión (PHPSESSID o fnp_remember_v1, cada una basta) + Referer de la
 * ficha, download.php responde 302 a la CDN de assets. Además la CDN sirve el
 * ZIP SIN sesión en books/raw/<HASH>/raw.zip, donde <HASH> es el mismo hash
 * que trae la portada de la ficha (og:image → covers/<HASH>/cover.*): ese
 * enlace directo es el principal y el login ([askRawLogin], patrón de
 * NovelUpdates) queda para las fichas sin hash accesible. La contraseña
 * ZipCrypto sigue siendo la de [RAW_EPUB_PASSWORD] (verificado con el ZIP de
 * 471656: 382 KB → EPUB de 384 KB).
 *
 * Búsqueda: la pantalla de búsqueda de la app consulta TODOS los proveedores a
 * la vez, así que el apartado de la portada ([lastMainPageTag]) solo es una
 * pista. El filtro "Origen" ([searchFilters]) quedó sin entrada en la pantalla
 * de búsqueda (ahí no se filtra por proveedor); sin filtro elegido, manda el
 * último apartado visitado.
 */
class FuckNovelpiaProvider : MainAPI() {

    override val name = "FuckNovelpia"
    override val mainUrl = "https://fucknovelpia.com"
    override val lang = "en"
    override val hasMainPage = true
    override val usesCloudFlareKiller = true
    // Bloquea la IP ante una ráfaga de capítulos («IP Address Restricted · anti-scraping»)
    override val restrictsBulkChapterRequests = true

    override val iconId = R.drawable.icon_fucknovelpia
    override val iconBackgroundId = R.color.subColorBg

    override val orderBys: List<Pair<String, String>> = listOf(
        "Newest" to "newest",
        "Popular" to "popular",
        "Oldest" to "oldest",
    )

    override val tags: List<Pair<String, String>> = listOf(
        "Any" to "",
        "Raws" to RAWS_TAG,
    )

    /**
     * Filtro "Origen" del diálogo de búsqueda (embudo): la pantalla de búsqueda
     * de la app busca en TODOS los proveedores y no sabe en qué apartado de la
     * portada está el usuario, así que aquí se elige explícitamente si la
     * búsqueda de este proveedor va contra la web principal (traducciones) o
     * contra la de raws. Sin elección, se usa el último apartado visitado.
     */
    override val searchFilters: List<SearchFilter> = listOf(
        SearchFilter(
            key = "origin",
            label = "Origen",
            type = SearchFilterType.SINGLE,
            options = listOf(
                SearchFilterOption("Raws (EPUB original)", SEARCH_ORIGIN_RAWS),
                SearchFilterOption("Traducciones (lectura online)", SEARCH_ORIGIN_MAIN),
            ),
        )
    )

    /**
     * Este proveedor NO usa `CloudflareKiller.browserSessionHosts`: pasa por el interceptor
     * general, igual que el proveedor Nova. Así CloudflareKiller resuelve el desafío UNA vez
     * (oculto y, si la web pide una persona, con su ventana) y desde entonces sirve las páginas
     * de este host desde la pestaña del navegador con fetch(), con su sesión y su huella, sin
     * volver a pedir la verificación en cada capítulo. El flujo anterior (petición directa +
     * WebView del proveedor) re-desafiaba con cada carga, tardaba segundos y acababa con el
     * bloqueo de IP por «automated chapter scraping».
     */

    /** La persona ha abierto este proveedor: sus búsquedas pueden pedirle la verificación. */
    @Volatile
    private var userBrowsing = false

    /**
     * Ficha de la novela abierta: es el `Referer` natural de sus capítulos, como cuando se
     * navega con un navegador. Un capítulo pedido sin él es una señal más de "no es un navegador".
     */
    @Volatile
    private var lastDetailUrl: String? = null

    /**
     * Hasta cuándo no se vuelve a pedir nada a la web. Después de un 429 o de un rechazo, la
     * siguiente precarga del lector llegaba dos segundos después y alargaba el bloqueo.
     */
    @Volatile
    private var cooldownUntil = 0L

    /**
     * Una petición a la web cada [READ_GAP_MS] ([DOWNLOAD_GAP_MS] en descargas y comprobaciones de
     * fondo). Sin separación, abrir una novela y pasar de capítulo mandaba ocho páginas en dos
     * segundos, y el sitio responde con su bloqueo de IP por «automated chapter scraping».
     */
    private val paceMutex = Mutex()
    private var lastRequestAt = 0L

    private suspend fun pace() {
        paceMutex.withLock {
            val background = CloudflareKiller.inBackground()
            // El jitter rompe el ritmo exacto de "una petición cada N ms", que es una huella
            // tan clara como la ráfaga: un navegador real nunca pide con reloj.
            val gap = if (background) DOWNLOAD_GAP_MS else READ_GAP_MS
            val jitter = if (background) Random.nextLong(DOWNLOAD_JITTER_MS)
            else Random.nextLong(READ_JITTER_MS)
            val wait = lastRequestAt + gap + jitter - System.currentTimeMillis()
            if (wait > 0) delay(wait)
            lastRequestAt = System.currentTimeMillis()
        }
    }

    private fun logD(message: String) = Log.d("FuckNovelpia", message)
    private fun logE(message: String, error: Throwable? = null) =
        Log.e("FuckNovelpia", message, error)

    /**
     * Último tag elegido en la portada ("raws" cuando se entra al apartado Raws). La
     * pantalla de búsqueda no pasa el apartado actual a [search], así que se recuerda
     * aquí: buscando dentro de Raws solo se devuelve lo de la web hermana de raws,
     * nunca resultados de la principal (traducciones).
     */
    @Volatile
    private var lastMainPageTag: String? = null

    /**
     * Caché en memoria con caducidad Y tope de tamaño. Repetir una búsqueda, volver atrás
     * o seguir leyendo sirve las páginas de aquí en vez de repetir peticiones que, con
     * Cloudflare, pueden tardar varios segundos o acabar en un WebView.
     *
     * El tope importa: las fichas pesan más de 1 MB y los capítulos decenas de KB, y antes
     * las entradas caducadas NO se borraban nunca (solo se ignoraban al leer), así que una
     * sesión larga con varias novelas hinchaba el proceso hasta que el sistema lo mataba o
     * el GC lo ralentizaba: fallos "sin motivo" a mitad de lectura. Al superar el tope se
     * purgan las caducadas y, si aún sobran, las más viejas.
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

    private companion object {
        /** Listados (inicio/búsqueda): se reusan un minuto */
        const val LISTING_TTL_MS = 60_000L

        /** Fichas de novela: la lista de capítulos apenas cambia y la ficha pesa más
         * de 1 MB (Jsoup la parsea entera), así que se reusa un cuarto de hora. */
        const val DETAIL_TTL_MS = 15 * 60_000L

        /** Texto de capítulos: es inmutable */
        const val CHAPTER_TTL_MS = 30 * 60_000L

        /** Lector de un capítulo: el texto está dentro de uno de estos elementos. */
        const val READER_SELECTOR = ".reader, #chapter-content, .chapter-content"

        /** Una sola petición de página a la vez (la caché se relee dentro del mutex). */
        val pageMutex = Mutex()

        /** Separación entre peticiones leyendo o navegando (el lector solo pide el capítulo y el siguiente) */
        const val READ_GAP_MS = 2_000L

        /** La misma en descargas y comprobaciones de fondo: un centenar de capítulos en un minuto es
         * justo el «bulk extraction» por el que el sitio bloquea la IP */
        const val DOWNLOAD_GAP_MS = 5_000L

        /** Jitter que se suma a cada espera: el ritmo exacto delata una máquina. */
        const val READ_JITTER_MS = 800L
        const val DOWNLOAD_JITTER_MS = 1_500L

        const val CHAPTER_LIST_FOLDER = "fnp_chapter_lists"

        /** Tras un 429 o un rechazo, no se vuelve a pedir nada durante este tiempo. */
        const val RATE_LIMIT_COOLDOWN_MS = 60_000L
        const val REJECT_COOLDOWN_MS = 2 * 60_000L


        /** Reintentos ante fallos de red puros (timeout, conexión reiniciada, DNS). */
        const val NETWORK_ATTEMPTS = 3

        /** Pausa base entre reintentos de red: se duplica en cada intento (más jitter). */
        const val NETWORK_RETRY_DELAY_MS = 400L

        /**
         * Las páginas de challenge/WAF de Cloudflare son diminutas. Por encima de este
         * tamaño (fichas de >1 MB, listados) NO se recorre el DOM entero con body().text()
         * solo para buscar marcadores de bloqueo: eso copiaba y pasaba a minúsculas
         * megabytes de texto en CADA petición.
         */
        const val SMALL_PAGE_CHARS = 30_000

        /** El bloqueo de IP lo firma el sitio entero: se recuerda por su host principal. */
        const val RESTRICTED_HOST = "fucknovelpia.com"

        /** Valor del tag "Raws" en el selector de la portada */
        const val RAWS_TAG = "raws"

        /** Valor del filtro de búsqueda "Origen": solo raws / solo traducciones */
        const val SEARCH_ORIGIN_RAWS = "raws"
        const val SEARCH_ORIGIN_MAIN = "main"

        /** Normalización de títulos para el dedupe de re-subidas de raws */
        private val WHITESPACE_REGEX = Regex("\\s+")

        /** ID numérico de Novelpia que la web de raws pega al final de los títulos
         * (fichas y filas del listado, medido 2026-12-13: «버려진 성녀… 471656»). */
        private val NOVELPIA_ID_SUFFIX = Regex("\\s+\\d+$")

        /** Web hermana para descargar raws */
        const val RAWS_URL = "https://raw-fucknovelpia.com"

        /** CDN de assets de la web hermana (portadas y ZIP de raws) */
        const val RAWS_ASSETS_URL = "https://assets.raw-fucknovelpia.com"

        /** Contraseña ZipCrypto de los ZIP con EPUB raw */
        const val RAW_EPUB_PASSWORD = "taiwanandnorthkorea"

        /**
         * Hash del libro en la CDN de assets, visible en la URL de la portada de la
         * ficha: covers/<HASH>/cover.jpg|png ↔ books/raw/<HASH>/raw.zip (mismo HASH).
         * Sin exigir host: og:image trae URL absoluta de assets.raw-fucknovelpia.com
         * pero la img de cabecera puede traer src relativo (/covers/<HASH>/...).
         */
        val RAWS_COVER_HASH_REGEX = Regex("""covers/([0-9a-f]{16,})/""")

        val listingCache = TtlCache<Document>(LISTING_TTL_MS, maxEntries = 20)
        // Fichas de más de 1 MB: tope bajo para que la memoria no crezca sin control
        val detailCache = TtlCache<Document>(DETAIL_TTL_MS, maxEntries = 8)
        val chapterCache = TtlCache<String>(CHAPTER_TTL_MS, maxEntries = 60)
        val rawsListingCache = TtlCache<Document>(LISTING_TTL_MS, maxEntries = 20)
        val rawsDetailCache = TtlCache<Document>(DETAIL_TTL_MS, maxEntries = 8)

        /**
         * URLs ya servidas por listado ("main:orden" / "raws:orden"). El orden
         * "newest" es por última actualización y el catálogo se mueve con cada
         * tanda de actualizaciones del sitio: si una novela se actualiza entre dos
         * cargas de páginas, la ventana del servidor se desplaza y la página
         * siguiente puede repetir tarjetas de la anterior (medido en vivo: 2
         * novelas repetidas entre la página 1 y la 2). Se recuerda lo ya servido
         * por contexto y se filtra; la memoria se reinicia al pedir la página 1
         * (entrada al listado, cambio de orden/tag o refresh).
         */
        val listingSeenUrls = ConcurrentHashMap<String, MutableSet<String>>()

    }

    /**
     * Reintenta [block] ante fallos de red puros (timeout, conexión reiniciada,
     * DNS) con retardo exponencial y jitter.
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
                logE("$tag → intento ${attempt + 1}/$NETWORK_ATTEMPTS falló: ${e.message}")
                if (attempt + 1 < NETWORK_ATTEMPTS) {
                    delay(NETWORK_RETRY_DELAY_MS * (1L shl attempt) + Random.nextLong(200))
                }
            }
        }
        throw lastError ?: IllegalStateException("$tag falló sin excepción")
    }

    /**
     * Quita de [novels] las que ya se sirvieron antes en este listado ([context]),
     * para que las tandas de actualizaciones del sitio no metan repetidos al
     * hacer scroll. Al pedir la página 1 se reinicia la memoria del listado.
     */
    private fun sinRepetidos(
        context: String,
        page: Int,
        novels: List<SearchResponse>,
    ): List<SearchResponse> {
        val seen = if (page <= 1) {
            val fresh = ConcurrentHashMap.newKeySet<String>()
            listingSeenUrls[context] = fresh
            fresh
        } else {
            listingSeenUrls.getOrPut(context) { ConcurrentHashMap.newKeySet<String>() }
        }
        return novels.filter { seen.add(it.url) }
    }

    /**
     * Punto único de descarga de páginas. Todo pasa por [CloudflareKiller], igual que el
     * proveedor Nova: OkHttp primero; si Cloudflare desafía, lo resuelve el navegador real
     * (oculto y, si la web pide una persona, con su ventana) y desde entonces las páginas de
     * este host salen de SU pestaña con fetch(), con la misma sesión y huella que un navegador,
     * sin volver a pedir la verificación en cada capítulo. La caché se vuelve a mirar dentro
     * del mutex para que la precarga y el lector no descarguen dos veces la misma página.
     *
     * No hay un segundo WebView del proveedor para "terminar de cargar" una página: esa segunda
     * navegación era la que re-desafiaba y enseñaba el captcha en cada carga. Si una página llega
     * sin su contenido, es un error claro, no una ventana.
     */
    private suspend fun <T : Any> fetchPage(
        url: String,
        cache: TtlCache<T>,
        useCache: Boolean = true,
        interactive: Boolean = true,
        extract: (Document) -> T,
    ): T {
        if (useCache) cache.get(url)?.let { return it }
        return pageMutex.withLock {
            (if (useCache) cache.get(url) else null)
                ?: extract(requestPage(url, interactive)).also { cache.put(url, it) }
        }
    }

    private suspend fun getDocument(
        url: String,
        cache: TtlCache<Document>,
        interactive: Boolean = true,
    ): Document = fetchPage(url, cache, interactive = interactive) { it }

    /**
     * Una petición a la web. CloudflareKiller resuelve el desafío una vez y luego sirve las
     * páginas de este host por la pestaña del navegador; si el sitio rechaza esta red con su
     * página propia ("IP Address Restricted"), se dice en el acto y no se vuelve a insistir.
     */
    private suspend fun requestPage(url: String, interactive: Boolean): Document {
        if (CloudflareKiller.isRejected(RESTRICTED_HOST)) throw ipRestrictedError()
        val now = System.currentTimeMillis()
        if (cooldownUntil > now) {
            throw ErrorLoadingException(
                "FuckNovelpia acaba de limitar las peticiones; espera " +
                    "${((cooldownUntil - now) / 1000) + 1} s antes de volver."
            )
        }
        val referer = refererFor(url)
        // Un capítulo se carga como NAVEGACIÓN real, no con fetch(): el anti-scraping del sitio
        // bloquea las peticiones programáticas ("automated chapter scraping") y las navegaciones
        // de un navegador no. La cabecera del selector hace que CloudflareKiller navegue en vez de
        // hacer fetch desde la página; "body" existe en cualquier página.
        val navigate = url.contains("chapter.php")
        val headers = pageHeaders(referer).let {
            if (interactive) CloudflareKiller.backgroundHeaders(it)
            else it + (CommonHeaders.cloudflareKillerBackgroundHeader to "1")
        } + if (navigate) {
            // En una página de capítulo el bloqueo es ligero: corre el JavaScript del sitio (como
            // al navegar a mano) y no se descarga publicidad ni imágenes
            mapOf(
                CommonHeaders.cloudflareKillerLiteHeader to "1",
                CommonHeaders.cloudflareKillerWaitSelectorHeader to "body",
            )
        } else {
            // En listados y fichas, NO: el JavaScript de la ficha recorta su lista de capítulos
            // (muestra los primeros 100 y "cargar más"), y con él corriendo la foto de la página
            // traía 100 capítulos en vez de toda la lista. Sin JavaScript llega entera del servidor.
            emptyMap()
        }
        // El ritmo se respeta en cada intento, no solo en el primero: un reintento inmediato
        // tras un timeout es otra petición más para el sitio.
        val response = withNetworkRetries("GET $url") {
            pace()
            app.get(
                url,
                headers = headers,
                cookies = CookiesUtils.getAllCookiesForUrl(url),
                referer = referer,
            )
        }
        val code = response.code
        val raw = response.okhttpResponse
        // El cuerpo se lee entero y la respuesta se cierra: lo que se necesita ya está en `text`
        val text = try {
            response.text
        } finally {
            raw.close()
        }
        val verdict = CloudflareDetector.classify(
            code,
            raw.header("server"),
            raw.header("cf-ray"),
            raw.header("cf-mitigated"),
            raw.header("location"),
            text.take(64 * 1024)
        )
        if (verdict == CloudflareVerdict.REJECTED) {
            logE("El sitio rechaza esta dirección IP (HTTP $code): $url")
            cooldownUntil = now + REJECT_COOLDOWN_MS
            CloudflareKiller.reject(RESTRICTED_HOST)
            throw ipRestrictedError()
        }
        if (code !in 200..299) {
            CloudflareDetector.errorCode(text)?.let { cfError ->
                logE("Cloudflare rechazó la petición (error $cfError, HTTP $code): $url")
                throw ErrorLoadingException(CloudflareDetector.explainError(cfError, "FuckNovelpia"))
            }
        }
        if (verdict == CloudflareVerdict.CHALLENGE) {
            // El interceptor ya intentó el navegador y no pudo (o no había ventana): su causa
            throw browserFailure(url)
        }
        if (code == 429) {
            cooldownUntil = now + RATE_LIMIT_COOLDOWN_MS
            throw ErrorLoadingException("FuckNovelpia recibió demasiadas peticiones. Espera unos minutos.")
        }
        if (code !in 200..299) {
            throw ErrorLoadingException(
                if (code == 403) "FuckNovelpia rechazó esta petición (HTTP 403). Si usas VPN, cambia " +
                    "de servidor o desconéctalo; en una red distinta suele volver a responder"
                else "FuckNovelpia devolvió HTTP $code. Prueba de nuevo en unos minutos."
            )
        }
        val document = Jsoup.parse(text, url)
        if (isBlockedPage(document, text)) {
            if (CloudflareKiller.isRejected(RESTRICTED_HOST)) throw ipRestrictedError()
            throw ErrorLoadingException("FuckNovelpia ha bloqueado esta petición. Prueba más tarde.")
        }
        return document
    }

    /** Cabeceras de una navegación real; el interceptor no las copia al navegador. */
    private fun pageHeaders(referer: String): Map<String, String> = mapOf(
        // El MISMO UA con el que navega el WebView: si la petición directa de OkHttp se presenta
        // con otro UA, el sitio ve dos clientes distintos desde la misma IP.
        "user-agent" to BrowserIdentity.userAgent(),
        "accept" to "text/html,application/xhtml+xml,application/xml;q=0.9," +
            "image/avif,image/webp,*/*;q=0.8",
        // La misma lengua que envía el navegador (y que sus propios scripts enviarán): una
        // petición con el UA del navegador y otra lengua es un segundo cliente tras la misma IP
        "accept-language" to BrowserIdentity.acceptLanguage(),
        "sec-fetch-dest" to "document",
        "sec-fetch-mode" to "navigate",
        "sec-fetch-site" to if (referer.startsWith(mainUrl) || referer.startsWith(RAWS_URL)) "same-origin" else "none",
        "sec-fetch-user" to "?1",
        "upgrade-insecure-requests" to "1",
    )

    /** El `Referer` natural: la ficha abierta para un capítulo, la web para el resto. */
    private fun refererFor(url: String): String = when {
        isRawsUrl(url) -> "$RAWS_URL/"
        url.contains("chapter.php") -> lastDetailUrl ?: "$mainUrl/"
        else -> "$mainUrl/"
    }

    /** El sitio no quiere peticiones de esta red; nada de la app puede cambiarlo. */
    private fun ipRestrictedError() = SiteRejectedException(
        "FuckNovelpia bloquea esta conexión por su dirección IP («IP Address Restricted»: " +
            "peticiones automáticas o VPN compartido). La app no puede quitar ese bloqueo: " +
            "desconecta el VPN o el proxy, cambia de red (Wi-Fi ↔ datos) y vuelve a intentarlo."
    )

    /** Por qué el navegador no consiguió la página, dicho para quien lo lee. */
    private fun browserFailure(url: String): ErrorLoadingException {
        // El sitio rechazó también al navegador: mismo bloqueo que en [requestPage]
        if (CloudflareKiller.isRejected(RESTRICTED_HOST)) return ipRestrictedError()
        return when (CloudflareBrowser.lastFailure(url)) {
            CloudflareDetector.NEEDS_PERSON -> ErrorLoadingException(
                "FuckNovelpia pide una verificación de Cloudflare que solo puede completar una " +
                    "persona, y la app no puede superarla por ti. Cambia de red o desconecta el VPN " +
                    "y vuelve a intentarlo."
            )
            CloudflareDetector.UNSOLVED -> ErrorLoadingException(
                "FuckNovelpia no superó la verificación de Cloudflare en segundo plano. Vuelve a " +
                    "intentarlo en unos segundos; si sigue igual, cambia de red o desconecta el VPN."
            )
            else -> ErrorLoadingException("No se completó la verificación de FuckNovelpia. Vuelve a intentarlo.")
        }
    }

    /**
     * Marcadores de página de bloqueo de Cloudflare/WAF (challenge intersticial, "Blocked",
     * error 1020/1015) y del bloqueo de IP propio del sitio. Solo se recorre el cuerpo si la
     * página es pequeña ([SMALL_PAGE_CHARS]).
     */
    private fun isBlockedPage(document: Document, responseText: String): Boolean {
        val title = document.title().lowercase()
        val body = if (responseText.length < SMALL_PAGE_CHARS) {
            document.body()?.text()?.lowercase().orEmpty()
        } else {
            ""
        }
        val plainBody = body.trim()

        return title.contains("just a moment") ||
            title.contains("attention required") ||
            title.contains("access denied") ||
            title.contains("ip address restricted") ||
            title.contains("403 forbidden") ||
            title.contains("429 too many requests") ||
            plainBody == "blocked" ||
            // Páginas de error en texto plano del WAF/límite de Cloudflare, sin <title>:
            // sin esta comprobación llegarían al parser y fallarían "sin motivo".
            plainBody.startsWith("error code: 1020") ||
            plainBody.startsWith("error code: 1015") ||
            body.contains("enable javascript and cookies to continue") ||
            body.contains("request blocked") ||
            (body.contains("cloudflare") && body.contains("ray id"))
    }

    /**
     * Listado canónico de la web (formato nuevo, medido 2026-12-11):
     * `search.php?quality=standard&sort=<sort>&page=<N>` — la misma forma EXACTA
     * que usan los enlaces de paginación del propio sitio ("Next", "2", "3"...),
     * que siempre llevan quality=standard&sort=...&page=N. `quality=standard`
     * ("Hide low quality") oculta en el SERVIDOR las novelas de traducción de
     * baja calidad (33.201 → 27.873 resultados), igual que la vista de la web con
     * ese filtro activo. El parámetro `page` va SIEMPRE (también en la página 1),
     * como en la web.
     *
     * En búsquedas se añade solo `q`. El resto de filtros del formulario
     * (author/uploader/read_only/tag_mode/genre_mode...) NO se envían: vacíos no
     * cambian el resultado (verificado en vivo) y menos parámetros es menos
     * superficie si la web vuelve a cambiar. Verificado en vivo con esta forma
     * exacta: páginas 1/2/3 devuelven 24 tarjetas distintas cada una, `q=healer`
     * devuelve resultados y el `sort` se respeta.
     */
    private fun listingUrl(query: String, orderBy: String?, page: Int): String {
        val allowedSorts = setOf("newest", "popular", "oldest", "title", "year_desc", "year_asc")
        val sort = orderBy?.takeIf { it in allowedSorts } ?: "newest"
        val safePage = if (page < 1) 1 else page
        val builder = Uri.parse("$mainUrl/search.php").buildUpon()
            .appendQueryParameter("quality", "standard")
            .appendQueryParameter("sort", sort)
            .appendQueryParameter("page", safePage.toString())

        val trimmedQuery = query.trim()
        if (trimmedQuery.isNotBlank()) builder.appendQueryParameter("q", trimmedQuery)
        return builder.build().toString()
    }

    /** URL absoluta en la web hermana de raws (fixUrl usaría mainUrl, que es la web principal). */
    private fun fixRawsUrl(href: String): String {
        val trimmed = href.trim()
        return when {
            trimmed.startsWith("http") -> trimmed
            trimmed.startsWith("/") -> RAWS_URL + trimmed
            else -> "$RAWS_URL/$trimmed"
        }
    }

    private fun isRawsUrl(url: String): Boolean = url.contains("raw-fucknovelpia.com")

    /**
     * Badge "⚠ Low quality" de traducción. El marcador cambió de formato en el sitio
     * (medido 2026-12-09): en los listados actuales es
     * `<span class="book__badge book__badge--warn" title="Low-quality translation">`,
     * en las fichas es `<span class="low-tag">` y el antiguo era
     * `.translation-quality-warning`. Se cubren los tres; si no, las novelas de baja
     * calidad se cuelan en el listado.
     */
    private fun hasLowQualityBadge(card: org.jsoup.nodes.Element): Boolean =
        card.selectFirst(".translation-quality-warning") != null ||
            card.selectFirst(".book__badge--warn") != null ||
            card.selectFirst(".book__badge[title^='Low']") != null ||
            card.selectFirst(".low-tag") != null

    /**
     * Título para el listado, con aviso visible si el sitio señala la novela con el badge
     * "⚠ Low quality". Antes estas novelas se OCULTABAN del listado; desde el rediseño v2 del
     * sitio (dic 2026) el badge marca a casi todas las novedades (20 de las 24 primeras de
     * "Newest"), así que ocultarlas dejaba la portada del proveedor con 4 tarjetas y las
     * búsquedas devolviendo "no encontrado" para títulos que sí están en la web: el usuario
     * lo percibía como fallos sin motivo. Ahora se muestran todas y el sufijo avisa para
     * que decida el usuario.
     */
    private fun badgedTitle(card: org.jsoup.nodes.Element, title: String): String =
        if (hasLowQualityBadge(card)) "$title [low quality]" else title

    /**
     * Valor de una fila de `dl.info-dl` (ficha de la web principal) o `dl.dl-table`
     * (ficha raw rediseñada, dic 2026): `<dt>Etiqueta</dt><dd>valor</dd>`.
     * Devuelve null si la fila no existe o su valor es el guion "—" que el sitio usa para vacío.
     */
    private fun infoDlValue(document: Document, label: String): String? =
        infoDlValueElement(document, label)?.text()?.trim()?.ifBlank { null }

    /**
     * Igual que [infoDlValue] pero devolviendo el `<dd>` completo, para cuando su contenido
     * importa además del texto (p. ej. el autor va como `<a href="/search.php?author=...">`).
     * Recorre los `dt` de CUALQUIER `dl` de la ficha (`.info-dl` en la principal y
     * `.dl-table` en raws comparten el formato dt/dd).
     */
    private fun infoDlValueElement(document: Document, label: String): org.jsoup.nodes.Element? {
        for (dt in document.select("dl dt")) {
            if (dt.text().trim().equals(label, ignoreCase = true)) {
                val dd = dt.nextElementSibling() ?: continue
                val value = dd.text().trim()
                if (value.isNotBlank() && value != "—") return dd
            }
        }
        return null
    }

    /**
     * URL de búsqueda por autor dentro del proveedor a partir del nombre: la búsqueda de
     * search.php es por coincidencia parcial (medido: `author=Daoist` devuelve novelas de
     * autores Grand_Void_Daoist, DaoistEnigma...), así que vale tanto para el nombre exacto
     * como para el texto plano de fichas antiguas. Se usa solo como respaldo cuando la ficha
     * no trae el enlace del autor.
     */
    private fun authorSearchUrl(author: String): String =
        "$mainUrl/search.php?author=${Uri.encode(author.trim())}"

    /**
     * Portada del sitio (formato `div.card` antiguo; hoy solo quedaría si el sitio recuperase
     * su portada propia en vez de redirigir a search.php). Las novelas con badge "⚠ Low quality"
     * NO se excluyen: se muestran marcadas ([badgedTitle]).
     */
    private fun parseMainCards(document: Document): List<SearchResponse> {
        val seen = mutableSetOf<String>()
        return document.select("div.card").mapNotNull { card ->
            val anchor = card.selectFirst("a.card-link")
                ?: card.selectFirst("a[href*='/novel/']")
                ?: return@mapNotNull null
            val href = anchor.attr("href").trim().ifBlank { return@mapNotNull null }
            val url = fixUrl(href)
            if (!seen.add(url)) return@mapNotNull null

            val image = card.selectFirst("img")
            val title = card.selectFirst("strong.book-title")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: image?.attr("alt")?.trim()?.takeIf { it.isNotBlank() }
                ?: card.selectFirst(".info")?.text()?.trim()?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null

            val poster = image?.let {
                val imageUrl = it.attr("src").ifBlank { it.attr("data-src") }
                    .ifBlank { it.attr("data-lazy-src") }
                imageUrl.takeIf { value -> value.isNotBlank() }?.let { value -> fixUrl(value) }
            }

            SearchResponse(
                name = badgedTitle(card, title),
                url = url,
                apiName = name,
                posterUrl = poster,
            )
        }.also { logD("parseMainCards → ${it.size} novelas") }
    }

    /**
     * Listado de search.php (formato `card-book`: el contenido está dentro del `<a>`, título en
     * `h3.book__title.title`). El badge ⚠ Low quality sí se renderiza aquí, ahora como
     * `span.book__badge--warn` con title="Low-quality translation", y desde el rediseño v2 del
     * sitio (dic 2026) marca a la mayoría de las novedades (20 de 24 en "Newest"): NO se ocultan,
     * se muestran con sufijo ([badgedTitle]); ocultarlas vaciaba la portada y las búsquedas.
     */
    private fun parseSearchCards(document: Document): List<SearchResponse> {
        val seen = mutableSetOf<String>()
        return document.select(".card-book").mapNotNull { card ->
            val anchor = card.selectFirst("a[href]") ?: return@mapNotNull null
            val href = anchor.attr("href").trim().ifBlank { return@mapNotNull null }
            val url = fixUrl(href)
            if (!seen.add(url)) return@mapNotNull null

            val image = card.selectFirst("img")
            val title = image?.attr("alt")?.trim()?.takeIf { it.isNotBlank() }
                ?: card.selectFirst("strong.book-title, .title, .book-title")?.text()?.trim()
                    ?.takeIf { it.isNotBlank() }
                ?: anchor.text().trim().takeIf { it.isNotBlank() }
                ?: return@mapNotNull null

            val poster = image?.let {
                val imageUrl = it.attr("src").ifBlank { it.attr("data-src") }
                    .ifBlank { it.attr("data-lazy-src") }
                imageUrl.takeIf { value -> value.isNotBlank() }?.let { value -> fixUrl(value) }
            }

            SearchResponse(
                name = badgedTitle(card, title),
                url = url,
                apiName = name,
                posterUrl = poster,
            )
        }.also { logD("parseSearchCards → ${it.size} novelas") }
    }

    /**
     * Listado de la web hermana raws: `browse.php` desde el rediseño v2 (medido
     * 2026-12-13): index.php ya no lista, solo redirige (301) a browse.php
     * conservando la query; el sitio solo ofrece sort=new (popular/oldest ya no
     * existen en sus enlaces) y pagina con page=N (24 filas por página).
     */
    private fun rawsListingUrl(query: String, orderBy: String?, page: Int): String {
        val builder = Uri.parse("$RAWS_URL/browse.php").buildUpon()
            .appendQueryParameter("q", query)
            .appendQueryParameter("sort", "new")
        if (page > 1) builder.appendQueryParameter("page", page.toString())
        return builder.build().toString()
    }

    /**
     * Listado de la web hermana raws (formato v2 medido 2026-12-13: filas `article.row`
     * con el título en `h2.row__title > a[href='/novel/<ID>']` y la portada en
     * `img.cover__img`; la fila ya NO trae el enlace de descarga, la ficha es la que
     * lo tiene). El sitio pega el ID numérico de Novelpia al final del título: se
     * quita para mostrar y para el dedupe (una misma novela puede re-subirse con
     * otro ID; gana el ID más alto, [rawsUploadRank]).
     */
    private fun parseRawsNovels(document: Document): List<SearchResponse> {
        val seenUrls = mutableSetOf<String>()
        val best = LinkedHashMap<String, Pair<Long, SearchResponse>>()
        document.select("article.row").forEach { row ->
            val link = row.selectFirst("h2.row__title a[href]")
                ?: row.selectFirst("a[href^='/novel/']")
                ?: return@forEach
            val href = link.attr("href").trim().ifBlank { return@forEach }
            val url = fixRawsUrl(href)
            if (!seenUrls.add(url)) return@forEach

            val rawTitle = link.text().trim().takeIf { it.isNotBlank() }
                ?: row.selectFirst(".cover__ko")?.text()?.trim()
                    ?.takeIf { it.isNotBlank() }
                // Sin título ni alternativas: fila fantasma (portada sin texto); se
                // descarta para no pintar huecos en la lista.
                ?: return@forEach
            val title = rawTitle.replace(NOVELPIA_ID_SUFFIX, "").trim().ifBlank { rawTitle }

            val poster = row.selectFirst("img.cover__img")?.attr("src")?.trim()
                ?.takeIf { it.isNotBlank() && !it.startsWith("data:") }?.let { fixRawsUrl(it) }

            val novel = SearchResponse(
                name = title,
                url = url,
                apiName = name,
                posterUrl = poster,
            )
            val key = title.lowercase().replace(WHITESPACE_REGEX, " ").trim()
            val rank = rawsUploadRank(url)
            val current = best[key]
            if (current == null || rank > current.first) {
                best[key] = rank to novel
            }
        }
        return best.values.map { it.second }
            .also { logD("parseRawsNovels → ${it.size} novelas (dedupe por título)") }
    }

    /**
     * Ranking de subida de una novela raws por su URL, para elegir entre re-subidas
     * con el mismo título. Desde el rediseño v2 (dic 2026) las fichas son
     * `/novel/<ID>`: el ID de Novelpia crece con las altas nuevas, así que el número
     * final sigue valiendo de rank. Los antiguos `raw-<hash>-N` quedan por si el
     * sitio los reutiliza en fichas sin rediseñar.
     */
    private fun rawsUploadRank(url: String): Long {
        val slug = url.substringAfterLast('/')
        Regex("^raw-[0-9a-f]{8,}-(\\d+)$").find(slug)?.let {
            return 1_000_000L + (it.groupValues[1].toLongOrNull() ?: 0L)
        }
        // Subida BASE raw-<hash> (sin -N): el hash es hexadecimal y suele terminar en
        // dígitos; sin esta regla heredaría un rank alto (raw-457aad1ba784 → 784) que
        // podía ganarle a re-subidas más nuevas tipo ts-719.
        if (Regex("^raw-[0-9a-f]{8,}$").matches(slug)) return 0L
        return Regex("(\\d+)$").find(slug)?.groupValues[1]?.toLongOrNull() ?: 0L
    }

    /**
     * URL de la portada. Hoy index.php redirige a la página de búsqueda (24 tarjetas por
     * página, igual que search.php), así que [homePage] coincide con la página del listado
     * de la app; si el sitio volviera a servir su portada propia, seguiría siendo una
     * página 1:1 (ver [loadMainPage]).
     */
    private fun mainPageUrl(sort: String, homePage: Int): String {
        val builder = Uri.parse("$mainUrl/index.php").buildUpon()
            .appendQueryParameter("sort", sort)
        if (homePage > 1) builder.appendQueryParameter("page", homePage.toString())
        return builder.build().toString()
    }

    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?,
    ): HeadMainPageResponse {
        lastMainPageTag = tag
        userBrowsing = true

        if (tag == RAWS_TAG) {
            val url = rawsListingUrl(query = "", orderBy = orderBy, page = page)
            logD("loadMainPage(raws) → $url")
            val document = getDocument(url, rawsListingCache)
            val novels = sinRepetidos("raws:$orderBy", page, parseRawsNovels(document))
            return HeadMainPageResponse(url = url, list = novels)
        }

        // El listado principal es la URL canónica nueva de la web:
        // search.php?quality=standard&sort=...&page=N (ver [listingUrl]). El
        // servidor oculta las de baja calidad; las marcadas con badge que se
        // cuelan se muestran con sufijo [low quality], nunca se ocultan.
        val url = listingUrl(query = "", orderBy = orderBy, page = page)
        logD("loadMainPage → $url")
        var searchError: Throwable? = null
        val novels = try {
            parseSearchCards(getDocument(url, listingCache))
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            searchError = t
            logE("search.php falló ($url); usando la portada como respaldo", t)
            emptyList()
        }
        if (novels.isNotEmpty()) {
            return HeadMainPageResponse(url = url, list = sinRepetidos("main:$orderBy", page, novels))
        }

        // Fallback: portada del sitio por si search.php cambia o falla. Desde dic 2026
        // index.php redirige a la página de búsqueda (mismo formato card-book y la misma
        // paginación de 24 por página), así que la página N de la app es la página N de la
        // portada. Se parsea con el formato nuevo y, por si el sitio vuelve a servir una
        // portada propia de div.card, también con el antiguo. (La vieja compensación
        // 2N-1/2N correspondía a la portada antigua de 12 tarjetas, que ya no existe; con
        // la redirección actual crearía huecos entre páginas.)
        val sort = orderBy?.takeIf { it in setOf("newest", "popular", "oldest") } ?: "newest"
        val portada = mainPageUrl(sort = sort, homePage = page)
        val fallbackDoc = try {
            getDocument(portada, listingCache)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            logE("portada $portada falló en el respaldo", t)
            null
        }
        val fallback = fallbackDoc?.let { parseSearchCards(it).ifEmpty { parseMainCards(it) } }
            ?: emptyList()
        if (fallback.isNotEmpty()) {
            return HeadMainPageResponse(url = portada, list = sinRepetidos("main:$orderBy", page, fallback))
        }

        // Search y portada fallaron las dos: propagar el error original de
        // search.php (el motivo real) en vez de devolver una página vacía que
        // el usuario percibiría como "no hay novelas".
        throw searchError ?: ErrorLoadingException(
            "FuckNovelpia no devolvió novelas ni por search.php ni por la portada. " +
                "Suele ser temporal (Cloudflare): reintenta en un minuto."
        )
    }

    override suspend fun search(query: String): List<SearchResponse>? =
        search(query, emptyMap())

    override suspend fun search(
        query: String,
        filters: Map<String, List<String>>
    ): List<SearchResponse>? {
        val trimmed = query.trim()

        // 1) Lo que el usuario eligió en el embudo de la pantalla de búsqueda manda:
        //    "Raws" busca solo en la web hermana, "Traducciones" solo en la principal.
        // 2) Sin filtro elegido, se sigue el último apartado de la portada
        //    ([lastMainPageTag]): buscando desde Raws, solo resultados raw.
        val origin = filters["origin"]?.firstOrNull()?.lowercase()
        val rawsOnly = when (origin) {
            SEARCH_ORIGIN_RAWS -> true
            SEARCH_ORIGIN_MAIN -> false
            else -> lastMainPageTag == RAWS_TAG
        }
        val scope = if (rawsOnly) "raws" else "main"
        logD("search($scope, origen=${origin ?: "automático"})")

        return if (rawsOnly) {
            val rawsUrl = rawsListingUrl(query = trimmed, orderBy = "newest", page = 1)
            logD("search(raws) → $rawsUrl")
            val rawsDocument = getDocument(rawsUrl, rawsListingCache, userBrowsing || origin != null)
            parseRawsNovels(rawsDocument).ifEmpty { null }
        } else {
            val url = listingUrl(query = trimmed, orderBy = "newest", page = 1)
            logD("search → $url")
            val document = getDocument(url, listingCache, userBrowsing || origin != null)
            parseSearchCards(document).ifEmpty { null }
        }
    }

    /**
     * Obras de un autor dentro del proveedor. [authorUrl] es la búsqueda de autor que el
     * propio sitio enlaza en la ficha (`search.php?author=...`); por seguridad solo se
     * aceptan URLs de ese formulario (con la query sin importa el valor). Sin filtro de
     * calidad a propósito, igual que el listado: el badge se quita en [parseSearchCards].
     */
    override suspend fun searchByAuthor(authorUrl: String): List<SearchResponse>? {
        if (!authorUrl.startsWith("$mainUrl/search.php") ||
            !authorUrl.contains("author=")
        ) {
            logE("searchByAuthor → URL de autor no válida: $authorUrl")
            return null
        }
        logD("searchByAuthor → $authorUrl")
        val document = getDocument(authorUrl, listingCache)
        return parseSearchCards(document)
    }

    /**
     * Lista de capítulos de una ficha de la web principal (`#chapter-list li`, con
     * fallback a enlaces directos a chapter.php). La comparten la ficha normal y la
     * ficha raw (que lee los capítulos de su novela equivalente en la web principal).
     */
    private fun parseChapters(document: Document): List<ChapterData> {
        val chapterEntries = document.select("#chapter-list li").ifEmpty {
            document.select("a[href*='chapter.php']")
        }
        val seenChapterUrls = mutableSetOf<String>()
        val parsed = chapterEntries.mapIndexedNotNull { index, entry ->
            val link = if (entry.tagName() == "a") entry else entry.selectFirst("a[href]")
                ?: return@mapIndexedNotNull null
            val href = link.attr("href").trim().ifBlank { return@mapIndexedNotNull null }
            val chapterUrl = fixUrl(href)
            if (!seenChapterUrls.add(chapterUrl)) return@mapIndexedNotNull null

            val chapterTitle = entry.selectFirst(".chapter-item-main")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: link.text().trim().ifBlank { "Chapter ${index + 1}" }
            val imageMarker = if (entry.selectFirst(".chapter-item-flag") != null) " [IMG]" else ""
            ChapterData(name = chapterTitle + imageMarker, url = chapterUrl)
        }
        return parsed
    }

    override suspend fun load(url: String): LoadResponse? {
        if (isRawsUrl(url)) return loadRaws(url)

        logD("load → $url")
        val document = getDocument(url, detailCache)
        // El Referer de sus capítulos: como un navegador que abre un capítulo desde la ficha
        lastDetailUrl = url

        val title = document.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("meta[property='og:title']")?.attr("content")
                // Formatos vistos en el sitio: " · Read on FUCKNOVELPIA",
                // " — Read in English · FUCKNOVELPIA" y el genérico " · FUCKNOVELPIA"
                ?.removeSuffix(" — Read in English · FUCKNOVELPIA")
                ?.removeSuffix(" · Read on FUCKNOVELPIA")
                ?.removeSuffix(" · FUCKNOVELPIA")
                ?.trim()
                ?.takeIf { it.isNotBlank() }
            ?: throw ErrorLoadingException("No se encontró el título de la novela en FuckNovelpia.")

        // Medido 2026-12-13 en fichas reales: og:image apunta a covers/<hash>/cover.webp
        // (404), mientras que la imagen de cabecera de la propia web ya sirve
        // covers/<hash>/cover_thumb.jpg. La imagen que pinta la web manda; og:image
        // (reparado) queda de respaldo.
        val heroPoster = document.selectFirst("img.cover__img, img[alt\$=' cover']")
            ?.let { img -> img.attr("src").ifBlank { img.attr("data-src") }.trim() }
            ?.takeIf { it.isNotBlank() && !it.startsWith("data:") }
            ?.let { fixUrl(it) }
        val poster = heroPoster
            ?: document.selectFirst("meta[property='og:image']")?.attr("content")
                ?.trim()?.takeIf { it.isNotBlank() }
            ?: document.selectFirst(".cover img, .hero-cover img, .novel-cover img")?.let {
                val imageUrl = it.attr("src").ifBlank { it.attr("data-src") }
                    .ifBlank { it.attr("data-lazy-src") }
                imageUrl.takeIf { value -> value.isNotBlank() }?.let { value -> fixUrl(value) }
            }

        val synopsis = document.selectFirst(".hero-summary, .description, .summary, .synopsis, section#description")
            ?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("meta[name='description']")?.attr("content")
                ?.trim()?.takeIf { it.isNotBlank() }

        val statusText = document.selectFirst(".status-badge, .status, .novel-status")
            ?.text()?.lowercase()?.trim().orEmpty()
        val status: ReleaseStatus? = when {
            statusText.contains("completed") -> ReleaseStatus.Completed
            statusText.contains("ongoing") -> ReleaseStatus.Ongoing
            statusText.contains("hiatus") -> ReleaseStatus.Paused
            statusText.contains("dropped") -> ReleaseStatus.Dropped
            else -> null
        }

        // La ficha actual mete los datos en dl.info-dl (fila "Author"); los selectores
        // antiguos se quedan como respaldo por si el sitio retrocede.
        val authorDd = infoDlValueElement(document, "Author")
        val author = authorDd?.text()?.trim()?.ifBlank { null }
            ?: document.selectFirst(".info-list li")?.text()
                ?.replace(Regex("(?i)^author:\\s*"), "")?.trim()?.ifBlank { null }
            ?: document.selectFirst(".author, [rel='author']")?.text()?.trim()?.ifBlank { null }

        // El sitio enlaza el autor a SU búsqueda por autor
        // (<dd><a href="/search.php?author=...">Nombre</a></dd>): esa URL exacta es la que
        // lista sus obras; sin enlace se construye la búsqueda a partir del nombre.
        val authorUrl = authorDd?.selectFirst("a[href]")?.attr("href")
            ?.trim()?.ifBlank { null }?.let(::fixUrl)
            ?: author?.let(::authorSearchUrl)

        // Géneros como a.tag-genre (ficha actual); selectores antiguos de respaldo.
        val genres = document.select("a.tag-genre, .genre-pill, a[href*='genres'], a[href*='tags[']")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
            .distinct()

        var chapters = parseChapters(document)

        if (chapters.isEmpty()) {
            logE("No se encontraron capítulos en $url")
            throw ErrorLoadingException(
                "No se encontraron capítulos en FuckNovelpia. La página puede estar bloqueada " +
                    "o la estructura del sitio puede haber cambiado."
            )
        }

        // La lista no puede salir más corta que la última completa que se vio de esta novela
        chapters = completeChapters(url, chapters)

        logD("load → ${chapters.size} capítulos")
        return StreamResponse(
            url = url,
            name = title,
            data = chapters,
            apiName = name,
            // og:image sigue apuntando a covers/<hash>/cover.webp (404 desde la migración
            // de la CDN, dic 2026); PosterUrlRepair lo reescribe al cover_thumb.jpg vivo.
            posterUrl = PosterUrlRepair.repair(poster),
            author = author,
            authorUrl = authorUrl,
            synopsis = synopsis,
            tags = genres.ifEmpty { null },
            status = status,
        )
    }

    // Última lista completa de cada novela, en disco: "<instante>\n<url>\t<nombre>..." por capítulo.
    private fun rememberedChapters(url: String): Pair<Long, List<ChapterData>>? {
        val raw = getKey<String>(CHAPTER_LIST_FOLDER, url) ?: return null
        val newline = raw.indexOf('\n')
        val at = (if (newline < 0) raw else raw.substring(0, newline)).trim().toLongOrNull() ?: return null
        if (System.currentTimeMillis() - at > CHAPTER_LIST_MAX_AGE_MS) return null
        val chapters = (if (newline < 0) "" else raw.substring(newline + 1)).lineSequence()
            .filter { it.contains("chapter.php") }
            .map { ChapterData(name = it.substringAfter('\t'), url = it.substringBefore('\t')) }
            .toList()
        return if (chapters.isEmpty()) null else at to chapters
    }

    private fun rememberChapters(url: String, chapters: List<ChapterData>) {
        setKey(
            CHAPTER_LIST_FOLDER, url,
            "${System.currentTimeMillis()}\n" + chapters.joinToString("\n") { "${it.url}\t${it.name}" }
        )
    }

    /**
     * La lista de la ficha, sin que un recorte la acorte ([chaptersToUse]): si la leída cabe
     * entera en la última lista completa de esta novela y tiene menos capítulos, se entrega la
     * recordada. Lo que se entrega se vuelve a recordar.
     */
    private fun completeChapters(url: String, fresh: List<ChapterData>): List<ChapterData> {
        val memory = rememberedChapters(url)
        val final = chaptersToUse(
            fresh, memory?.second.orEmpty(), System.currentTimeMillis() - (memory?.first ?: 0L)
        )
        runCatching { rememberChapters(url, final) }
        return final
    }

    /**
     * Sesión en la web hermana de raws. Desde dic 2026 el sitio exige iniciar sesión
     * (SSO de NovelFinder vía authentik) para usar download.php: sin cookie de sesión
     * responde 403 Forbidden (nginx) y la descarga de la ficha falla. La cookie
     * `fnp_remember_v1` (JWT de larga duración) y `PHPSESSID` valen cada una por sí
     * sola (verificado 2026-12-17), así que basta con que exista cualquiera.
     */
    private fun hasRawSession(): Boolean {
        val cookie = CookieManager.getInstance().getCookie(RAWS_URL) ?: return false
        return cookie.contains("PHPSESSID=") || cookie.contains("fnp_remember_v1=")
    }

    /**
     * Cookies de la sesión de raws como mapa. El enlace de descarga se baja con el
     * cliente GENERAL ([DownloadLink.get] usa `MainActivity.app`, sin CloudflareKiller),
     * así que las cookies del CookieManager NO se adjuntan solas — al contrario que
     * en las peticiones de páginas del provider — y hay que llevarlas explícitas.
     */
    private fun rawsSessionCookies(): Map<String, String> =
        CookieManager.getInstance().getCookie(RAWS_URL)
            ?.split(";")
            ?.mapNotNull { part ->
                val pair = part.trim()
                val sep = pair.indexOf('=')
                if (sep <= 0) null else pair.substring(0, sep) to pair.substring(sep + 1)
            }
            ?.toMap()
            .orEmpty()

    /**
     * Login en la web hermana de raws: diálogo WebView sobre su página de acceso
     * (el SSO de NovelFinder puede pedir el paso a auth.novelfinder.net y captchas,
     * que la persona resuelve ahí). La app no ve usuario ni contraseña; la sesión
     * queda en las cookies del sistema y [hasRawSession] la detecta.
     * Mismo patrón que el login de NovelUpdates (novelupdates.com/wp-login.php).
     */
    private suspend fun askRawLogin(): Boolean =
        LoginWebView.login("$RAWS_URL/auth/login/", isDone = { hasRawSession() })

    /**
     * URL del ZIP del libro en la CDN de assets. El hash del libro es el mismo que
     * el de la portada de la ficha (medido 2026-12-17): og:image e img de cabecera
     * apuntan a covers/<HASH>/cover.* y la CDN sirve el ZIP equivalente en
     * books/raw/<HASH>/raw.zip SIN sesión (application/zip; probado en las novelas
     * 471656 y 463929). Esta vía no necesita login, así que es el enlace principal;
     * download.php queda como respaldo con la sesión del CookieManager.
     */
    private fun rawsCdnZipUrl(document: Document, ogImage: String?): String? {
        val sources = sequenceOf(
            ogImage,
            document.selectFirst("img.cover__img")?.attr("src")?.trim()?.ifBlank { null },
        )
        for (source in sources) {
            val hash = source?.let { RAWS_COVER_HASH_REGEX.find(it)?.groupValues[1] }
            if (hash != null) return "$RAWS_ASSETS_URL/books/raw/$hash/raw.zip"
        }
        return null
    }

    /**
     * Ficha de una novela raw. Con el rediseño v2 (dic 2026) el enlace de descarga
     * sigue siendo `download.php?slug=<ID>&token=<hex>` (va dentro de un <noscript>
     * que Jsoup parsea igual) y la ficha ya NO enlaza a la web principal, así que el
     * flujo de las fichas nuevas es la descarga del EPUB del sitio (ZIP con ZipCrypto
     * en [DownloadLink.zipPassword]) a Descargas.
     *
     * Las fichas que aún conserven el enlace "Read on Fucknovelpia" mantienen la
     * lectura online: capítulos de la web principal en un [StreamResponse] con
     * [StreamResponse.epubDownloadLink] relleno. Si el enlace está y falla la carga
     * (red/Cloudflare), el error se PROPAGA en vez de degradar: abrir de nuevo la
     * ficha lo reintenta.
     */
    private suspend fun loadRaws(url: String): LoadResponse {
        logD("loadRaws → $url")
        val document = getDocument(url, rawsDetailCache)

        val rawTitle = document.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("meta[property='og:title']")?.attr("content")
                ?.removeSuffix(" | RAW Download | FUCKNOVELPIA RAWS")
                ?.removeSuffix(" | FUCKNOVELPIA RAWS")
                ?.trim()
                ?.takeIf { it.isNotBlank() }
            ?: throw ErrorLoadingException("No se encontró el título de la novela en FuckNovelpia Raws.")
        // El título trae el ID de Novelpia pegado al final («… 471656», medido 2026-12-13
        // en listado y ficha); no es parte del nombre.
        val title = rawTitle.replace(NOVELPIA_ID_SUFFIX, "").trim().ifBlank { rawTitle }

        val downloadHref = document.selectFirst("a.novel-download-link[href*='/download.php']")?.attr("href")
            ?: document.selectFirst("a[href*='/download.php?slug=']")?.attr("href")
            ?: throw ErrorLoadingException(
                "Esta novela no tiene EPUB raw disponible para descargar en FuckNovelpia Raws."
            )
        val downloadUrl = fixRawsUrl(downloadHref)

        val poster = document.selectFirst("meta[property='og:image']")?.attr("content")
            ?.trim()?.takeIf { it.isNotBlank() }

        // Sinopsis: `section.synopsis` de la ficha v2 (dic 2026). Cuando la novela no
        // tiene sinopsis EN, la web pone el placeholder "Synopsis not available…": se
        // ignora y se cae a los respaldos (el bloque antiguo `.description-box` o las
        // metas, truncadas a ~165 caracteres). Se cae a la meta solo si el sitio
        // retirase el bloque.
        val synopsis = document.selectFirst("section.synopsis p")?.text()
            ?.trim()?.takeIf { it.isNotBlank() && !it.contains("not available", ignoreCase = true) }
            ?: document.selectFirst(".description-box .description")?.text()
                ?.trim()?.takeIf { it.isNotBlank() }
            ?: document.selectFirst(".description-box")?.text()
                ?.trim()?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("meta[name='description']")?.attr("content")
                ?.trim()?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("meta[property='og:description']")?.attr("content")
                ?.trim()?.takeIf { it.isNotBlank() }

        // Estado: badge antiguo o fila Status del dl-table v2 (recorrido por
        // [infoDlValue], que mira los dt de CUALQUIER dl de la ficha).
        val statusText = (document.selectFirst(".status-badge")?.text()
            ?: infoDlValue(document, "Status"))
            .orEmpty().lowercase().trim()
        val status: ReleaseStatus? = when {
            statusText.contains("completed") -> ReleaseStatus.Completed
            statusText.contains("ongoing") -> ReleaseStatus.Ongoing
            statusText.contains("hiatus") -> ReleaseStatus.Paused
            statusText.contains("dropped") -> ReleaseStatus.Dropped
            else -> null
        }

        val genres = document.select("a[href*='genre']")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
            .distinct()

        // Autor: ficha v2 → dl.dl-table (dt "Author", dd "Unknown" cuando el sitio no
        // lo sabe → null); respaldo del bloque antiguo ul.info-list para fichas sin
        // rediseñar.
        val author = infoDlValueElement(document, "Author")?.text()?.trim()?.ifBlank { null }
            ?.takeUnless { it.equals("unknown", ignoreCase = true) }
            ?: document.select(".info-list li").firstOrNull { li ->
                li.selectFirst("strong")?.text()?.trim()
                    ?.equals("Author", ignoreCase = true) == true ||
                    li.text().trim().startsWith("Author:", ignoreCase = true)
            }?.let { li ->
                li.text().trim().replace(Regex("(?i)^author:\\s*"), "").trim().ifBlank { null }
            }
        val authorUrl = author?.let(::authorSearchUrl)

        // Enlaces del EPUB raw, en el orden en que el downloader los prueba
        // (los ordena por kbPerSec descendente y pasa al siguiente si uno falla):
        // 1) CDN de assets SIN sesión: el hash del libro sale de la portada de la
        //    ficha ([rawsCdnZipUrl]) y sirve el mismo ZIP que reparte download.php.
        // 2) download.php CON la sesión del CookieManager ([rawsSessionCookies]);
        //    sin sesión responde 403 Forbidden (nginx) — el fallo clásico de la
        //    descarga en la ficha desde que el sitio exige login (dic 2026).
        val epubLinks = mutableListOf<DownloadLink>()

        fun downloadPhpLink(session: Boolean) = DownloadLink(
            url = downloadUrl,
            name = title,
            referer = url,
            kbPerSec = 500,
            cookies = if (session) rawsSessionCookies() else emptyMap(),
            zipPassword = RAW_EPUB_PASSWORD,
        )

        rawsCdnZipUrl(document, poster)?.let { cdnUrl ->
            logD("loadRaws → ZIP directo por CDN: $cdnUrl")
            epubLinks += DownloadLink(
                url = cdnUrl,
                name = title,
                referer = url,
                kbPerSec = 900,
                zipPassword = RAW_EPUB_PASSWORD,
            )
        }
        when {
            hasRawSession() -> epubLinks += downloadPhpLink(session = true)
            epubLinks.isNotEmpty() -> Unit
            else -> {
                // Ni hash de CDN ni sesión: la única vía es download.php, que exige
                // login. Se pide una vez (diálogo WebView, patrón de NovelUpdates);
                // la sesión queda en las cookies del sistema para las siguientes. Si
                // la persona no inicia sesión, queda el enlace sin cookies para que
                // el error del sitio (403) sea visible en vez de colapsar la ficha.
                // Una descarga o una actualización en segundo plano no pide contraseñas:
                // el diálogo solo sale con alguien delante.
                if (!CloudflareKiller.inBackground() && askRawLogin()) {
                    epubLinks += downloadPhpLink(session = true)
                } else {
                    epubLinks += downloadPhpLink(session = false)
                }
            }
        }
        val epubLink = epubLinks.first()

        // Enlace a la novela equivalente de la web principal ("Read on Fucknovelpia").
        // El rediseño v2 (dic 2026) lo retiró: el "More on FNP" actual va a la portada
        // de la principal, no a la novela, así que solo fichas sin rediseñar pueden
        // traer lectura online; el resto cae al flujo de solo-EPUB de más abajo.
        val mainNovelUrl = document.selectFirst("a[href^='https://fucknovelpia.com/novel/']")?.attr("href")
            ?.substringBefore('?')
            ?.trim()
            ?.takeIf { it.isNotBlank() }

        if (mainNovelUrl == null) {
            logD("loadRaws → sin enlace a la web principal; solo descarga")
        } else {
            // Sin runCatching: si esto falla (red/Cloudflare) el error sube y la
            // ficha se puede reabrir para reintentar.
            val mainDocument = getDocument(mainNovelUrl, detailCache)
            lastDetailUrl = mainNovelUrl
            val chapters = completeChapters(mainNovelUrl, parseChapters(mainDocument))
            if (chapters.isEmpty()) {
                logD("loadRaws → sin capítulos en la web principal; solo descarga")
            } else {
                logD("loadRaws → ${chapters.size} capítulos online desde $mainNovelUrl")
                return newStreamResponse(
                    name = title,
                    url = url,
                    data = chapters,
                ) {
                    this.posterUrl = PosterUrlRepair.repair(poster)
                    this.author = author
                    this.authorUrl = authorUrl
                    this.synopsis = synopsis
                    this.tags = genres.ifEmpty { null }
                    this.status = status
                    this.epubDownloadLink = epubLink
                }
            }
        }

        logD("loadRaws → ${epubLinks.size} enlace(s) de EPUB listos")
        return newEpubResponse(
            name = title,
            url = url,
            links = epubLinks,
        ) {
            this.posterUrl = PosterUrlRepair.repair(poster)
            this.author = author
            this.authorUrl = authorUrl
            this.synopsis = synopsis
            this.tags = genres.ifEmpty { null }
            this.status = status
        }
    }

    /**
     * Una petición por capítulo, cuando la persona lo lee ([MainAPI.restrictsBulkChapterRequests]):
     * el lector carga el actual y pide el siguiente al llegar a su final. Antes, con las precargas
     * del lector y una por cada capítulo cargado, una novela abierta disparaba hasta ocho
     * capítulos en dos segundos y el sitio respondía con su bloqueo de IP.
     */
    override suspend fun loadHtml(url: String): String? = fetchChapter(url)

    /** Como [loadHtml] pero descargando de nuevo: "Recargar capítulo" no debe servir la caché. */
    override suspend fun reloadHtml(url: String): String? = fetchChapter(url, useCache = false)

    private suspend fun fetchChapter(
        url: String,
        useCache: Boolean = true,
        interactive: Boolean = true,
    ): String {
        if (isRawsUrl(url)) {
            throw ErrorLoadingException(
                "Los raws se leen desde la web principal (fucknovelpia.com); esta URL no es un capítulo de lectura."
            )
        }
        return fetchPage(url, chapterCache, useCache, interactive) { document ->
            readerHtmlFrom(document) ?: throw ErrorLoadingException(
                "No se encontró el texto del capítulo en FuckNovelpia. El lector puede haber cambiado."
            )
        }
    }

    /** HTML limpio del lector de un capítulo (null si la página no trae lector). */
    private fun readerHtmlFrom(document: Document): String? {
        val reader = document.selectFirst(READER_SELECTOR) ?: return null
        reader.select(".reader-nav, script, style").remove()
        val html = reader.html().trim()
        return html.takeIf { it.isNotBlank() }
    }
}

/**
 * Cuánto sirve la última lista completa recordada de una novela ([chaptersToUse]). Un mes: una
 * entrada vieja sólo echa de menos los capítulos publicados después, y la lista leída la
 * sustituye en cuanto es más larga.
 */
internal const val CHAPTER_LIST_MAX_AGE_MS = 30 * 24 * 60 * 60_000L

/**
 * La lista de capítulos de una ficha de FuckNovelpia que se entrega a la app.
 *
 * La ficha recorta su lista por JavaScript (los primeros 100 capítulos y "cargar más"): si una
 * foto de la página se toma con ese JavaScript corriente, trae 100 capítulos de una novela de
 * 207, y el lector —con la posición de lectura fuera de rango— saltaba al "último" capítulo.
 *
 * [fresh] es la lista recién leída y [remembered] la última lista completa de la misma novela,
 * leída hace [rememberedAgeMs]. Si la leída cabe entera en la recordada (todo lo leído ya estaba)
 * y es más corta, se entrega la recordada. En cualquier otro caso, la leída: una lista con
 * capítulos que no estaban es la lista buena con novedades, y una más larga también. Lo
 * recordado sólo sirve durante [FuckNovelpiaProvider.CHAPTER_LIST_MAX_AGE_MS].
 */
internal fun chaptersToUse(
    fresh: List<ChapterData>,
    remembered: List<ChapterData>,
    rememberedAgeMs: Long
): List<ChapterData> {
    if (remembered.isEmpty() || rememberedAgeMs > CHAPTER_LIST_MAX_AGE_MS) return fresh
    val rememberedUrls = remembered.map { it.url }.toHashSet()
    val freshUrls = fresh.map { it.url }
    if (freshUrls.size >= rememberedUrls.size) return fresh
    return if (rememberedUrls.containsAll(freshUrls)) remembered else fresh
}
