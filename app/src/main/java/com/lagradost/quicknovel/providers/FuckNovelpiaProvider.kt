package com.lagradost.quicknovel.providers

import android.net.Uri
import android.util.Log
import android.webkit.WebSettings
import com.lagradost.quicknovel.BaseApplication.Companion.context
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
import com.lagradost.quicknovel.DownloadLink
import com.lagradost.quicknovel.StreamResponse
import com.lagradost.quicknovel.fixUrl
import com.lagradost.quicknovel.newEpubResponse
import com.lagradost.quicknovel.newStreamResponse
import com.lagradost.quicknovel.network.BackgroundWebView
import com.lagradost.quicknovel.network.CloudflareKiller
import com.lagradost.quicknovel.util.CommonHeaders
import com.lagradost.quicknovel.util.Coroutines.ioSafe
import com.lagradost.quicknovel.util.PosterUrlRepair
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import org.jsoup.nodes.Document
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * Proveedor para https://fucknovelpia.com (lectura) y su web hermana
 * https://raw-fucknovelpia.com (EPUB raw, opción "Raws" del selector).
 *
 * Sitio principal: listados en search.php (el orden `sort` de search.php coincide
 * 1:1 con el de la portada `?page=N`; medido el 2026-12-04 alineando las 24
 * primeras tarjetas), fichas con #chapter-list y texto en chapter.php (detrás de
 * un managed challenge de Cloudflare desde dic 2026).
 *
 * Capítulos (chapter.php): el endpoint ENTERO está tras el managed challenge
 * (403 + cf-mitigated en todas las peticiones, medido 2026-12-13) mientras que
 * listados y fichas sirven 200 sin desafío. Por eso los capítulos usan la
 * estrategia en tres pasos de [fetchChapterHtml]: sonda OkHttp sin bypass →
 * WebView montado en ventana (donde Turnstile sí se completa) → bypass
 * desacoplado de CloudflareKiller como último recurso.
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

        /** Segundos de página del WebView en ventana para un capítulo: el challenge de
         * Cloudflare suele completarse en pocos segundos una vez el WebView está montado
         * en la ventana (en el desacoplado no se completa nunca y expira a los 60 s). */
        const val CHAPTER_WEBVIEW_TIMEOUT_S = 40L

        /** Segundos máximos de espera por un hueco libre del WebView en ventana (solo hay dos). */
        const val CHAPTER_WEBVIEW_LOCK_S = 15L

        /** Reintentos ante fallos de red puros (timeout, conexión reiniciada, DNS). */
        const val NETWORK_ATTEMPTS = 3

        /** Pausa base entre reintentos de red: se duplica en cada intento (más jitter). */
        const val NETWORK_RETRY_DELAY_MS = 400L

        /** Rondas ante un challenge de Cloudflare que sobrevive al bypass del interceptor. */
        const val BLOCKED_ROUNDS = 2

        /** Pausa entre rondas tras un challenge: una petición nueva a veces pasa sola. */
        const val BLOCKED_DELAY_MS = 1_500L

        /**
         * Las páginas de challenge/WAF de Cloudflare son diminutas. Por encima de este
         * tamaño (fichas de >1 MB, listados) NO se recorre el DOM entero con body().text()
         * solo para buscar marcadores de bloqueo: eso copiaba y pasaba a minúsculas
         * megabytes de texto en CADA petición.
         */
        const val SMALL_PAGE_CHARS = 30_000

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

        /**
         * Script del WebView en ventana para chapter.php: el desafío de Cloudflare puede
         * redirigir un par de veces antes de servir la página real, así que se sondea el
         * contenedor del lector (los mismos selectores que la ruta OkHttp). Al aparecer, se
         * limpia (navegación, scripts, estilos — igual que Jsoup en [readerHtmlFrom]) y se
         * entrega su innerHTML por NativeAndroid.onElementFound.
         */
        val CHAPTER_EXTRACT_SCRIPT = """
            (function () {
                function deliver(el) {
                    var junk = el.querySelectorAll('.reader-nav, script, style');
                    for (var i = 0; i < junk.length; i++) {
                        if (junk[i].parentNode) junk[i].parentNode.removeChild(junk[i]);
                    }
                    var html = el.innerHTML;
                    if (html && html.trim()) NativeAndroid.onElementFound(html);
                }
                if (window.__fnpReaderPoll) return;
                window.__fnpReaderPoll = setInterval(function () {
                    var el = document.querySelector('.reader, #chapter-content, .chapter-content');
                    if (el) {
                        clearInterval(window.__fnpReaderPoll);
                        window.__fnpReaderPoll = null;
                        deliver(el);
                    }
                }, 400);
                setTimeout(function () {
                    if (window.__fnpReaderPoll) {
                        clearInterval(window.__fnpReaderPoll);
                        window.__fnpReaderPoll = null;
                    }
                }, 40000);
            })();
        """.trimIndent()

        /** Web hermana para descargar raws */
        const val RAWS_URL = "https://raw-fucknovelpia.com"

        /** Contraseña ZipCrypto de los ZIP con EPUB raw */
        const val RAW_EPUB_PASSWORD = "taiwanandnorthkorea"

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

        /**
         * Capítulo → capítulo siguiente, rellenado al parsear fichas. Sirve para
         * precargar el siguiente capítulo mientras se lee (ver [loadHtml]).
         */
        val nextChapterUrl = ConcurrentHashMap<String, String>()

        /**
         * Capítulos en descarga ahora mismo (URL → petición compartida). Sin esto, la
         * precarga y la petición del usuario por el MISMO capítulo corrían dos veces: con el
         * challenge de Cloudflare de chapter.php eso eran dos bypass por WebView seguidos
         * (cada uno con mutex global y hasta 60 s), y el usuario esperaba a ambos.
         */
        val inflightChapters = ConcurrentHashMap<String, Deferred<String>>()

        /** Ámbito propio: si quien pidió el capítulo se cancela, la descarga compartida sigue. */
        val inflightScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    /**
     * Reintenta [block] ante fallos de red puros (timeout, conexión reiniciada,
     * DNS) con retardo exponencial y jitter. Un [ErrorLoadingException] (los
     * challenges de Cloudflare detectados en [fetchDocument]) NO se reintenta
     * aquí: lo gestiona [getDocument] con pausas más largas, porque cada
     * reintento puede arrancar otro bypass por WebView (caro, con mutex global).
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
     * GET con reintentos y caché opcional. Dos capas:
     * 1. Fallos de red: hasta [NETWORK_ATTEMPTS] intentos rápidos ([withNetworkRetries]).
     * 2. Respuesta bloqueada (challenge que sobrevivió al bypass del interceptor):
     *    hasta [BLOCKED_ROUNDS] rondas con pausa de [BLOCKED_DELAY_MS]; el clearance
     *    a veces llega justo después del primer intento fallido.
     */
    private suspend fun getDocument(url: String, cache: TtlCache<Document>? = null): Document {
        cache?.get(url)?.let {
            logD("caché → $url")
            return it
        }
        var lastError: Throwable? = null
        repeat(BLOCKED_ROUNDS) { round ->
            try {
                val document = withNetworkRetries("GET $url") { fetchDocument(url) }
                cache?.put(url, document)
                return document
            } catch (e: CancellationException) {
                throw e
            } catch (e: ErrorLoadingException) {
                lastError = e
                if (round + 1 < BLOCKED_ROUNDS) {
                    logE(
                        "GET $url sigue bloqueado por Cloudflare; pausa de ${BLOCKED_DELAY_MS}ms y " +
                            "reintentamos (ronda ${round + 1}/$BLOCKED_ROUNDS)"
                    )
                    delay(BLOCKED_DELAY_MS)
                }
            }
        }
        throw lastError ?: IllegalStateException("GET $url falló sin excepción")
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

    private suspend fun fetchDocument(url: String): Document {
        val response = app.get(url)

        // El código HTTP se comprueba ANTES de parsear: sin esto, una página de error
        // (5xx de Cloudflare/origen, WAF 1020, límite 1015...) llega al parser y muere
        // con errores crípticos tipo "No se encontró el título", que el usuario percibe
        // como fallos sin motivo.
        val code = response.code
        if (code !in 200..299) {
            val cfHeaders = response.okhttpResponse.header("cf-mitigated") != null ||
                response.okhttpResponse.header("server")?.contains("cloudflare", ignoreCase = true) == true
            logE("HTTP $code al solicitar $url (cfHeaders=$cfHeaders)")
            if (code in listOf(403, 429, 503) && cfHeaders) {
                // Challenge o límite del lado de Cloudflare: es el caso que gestiona
                // getDocument con sus rondas y pausas.
                throw ErrorLoadingException(
                    "FuckNovelpia puso los capítulos tras una comprobación de Cloudflare y no se ha podido " +
                        "resolver. La app lo reintenta automáticamente: vuelve a abrir el capítulo en un " +
                        "minuto. Mantener actualizado \"Android System WebView\" desde Play Store ayuda a " +
                        "que la comprobación pase."
                )
            }
            throw ErrorLoadingException(
                "FuckNovelpia devolvió HTTP $code${if (code in 500..599) " (error del servidor, suele ser temporal)" else ""}. " +
                    "La app lo reintenta automáticamente; si persiste, prueba de nuevo en unos minutos."
            )
        }

        val document = response.document
        if (isBlockedPage(document, response.text)) {
            logE("Página de bloqueo al solicitar $url (título: ${document.title()})")
            throw ErrorLoadingException(
                "FuckNovelpia puso los capítulos tras una comprobación de Cloudflare y no se ha podido " +
                    "resolver. La app lo reintenta automáticamente: vuelve a abrir el capítulo en un " +
                    "minuto. Mantener actualizado \"Android System WebView\" desde Play Store ayuda a " +
                    "que la comprobación pase."
            )
        }

        return document
    }

    /**
     * Marcadores de página de bloqueo de Cloudflare/WAF (challenge intersticial, "Blocked",
     * error 1020/1015). Lo comparten [fetchDocument] (GET general) y la sonda de capítulos
     * ([probeChapterViaOkHttp]) para distinguir "Cloudflare desafía" de "estructura cambiada".
     * Solo se recorre el cuerpo si la página es pequeña ([SMALL_PAGE_CHARS]).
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
            val rawsDocument = getDocument(rawsUrl, rawsListingCache)
            parseRawsNovels(rawsDocument).ifEmpty { null }
        } else {
            val url = listingUrl(query = trimmed, orderBy = "newest", page = 1)
            logD("search → $url")
            val document = getDocument(url, listingCache)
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
        // Cada capítulo recuerda cuál es el siguiente, para precargarlo al leer.
        parsed.zipWithNext().forEach { (actual, siguiente) ->
            nextChapterUrl[actual.url] = siguiente.url
        }
        return parsed
    }

    /** Precarga el primer capítulo en segundo plano: clearance de Cloudflare listo y capítulo 1 en caché. */
    private fun warmUpClearance(chapters: List<ChapterData>) {
        // Desde diciembre de 2026 el sitio sirve el texto solo en chapter.php, detrás de un
        // managed challenge de Cloudflare. Al abrir la ficha lanzamos en segundo plano la
        // carga del primer capítulo: el WebView resuelve el challenge mientras el usuario
        // elige capítulo y, además, el HTML del primer capítulo queda en [chapterCache],
        // así que abrirlo es instantáneo.
        chapters.firstOrNull()?.url?.let { firstUrl ->
            ioSafe {
                runCatching { prefetchChapter(firstUrl) }
                    .onFailure { logE("Precarga del capítulo inicial falló para $firstUrl", it) }
                    .onSuccess { logD("Capítulo inicial en caché y clearance listo: $firstUrl") }
            }
        }
    }

    /** Descarga y extrae un capítulo guardándolo en [chapterCache]; para precargas silenciosas. */
    private suspend fun prefetchChapter(url: String) {
        if (chapterCache.get(url) != null) return
        fetchChapterHtmlShared(url)
    }

    /**
     * Descarga un capítulo compartiendo la petición en curso si ya hay una para la misma
     * URL (precarga + lector). El resultado se guarda en [chapterCache] dentro de la propia
     * descarga, así que no se pierde aunque quien la lanzó ya se haya cancelado.
     */
    private suspend fun fetchChapterHtmlShared(url: String): String {
        val created = inflightScope.async(start = CoroutineStart.LAZY) {
            fetchChapterHtml(url).also { chapterCache.put(url, it) }
        }
        val existing = inflightChapters.putIfAbsent(url, created)
        if (existing != null) {
            created.cancel()
            return existing.await()
        }
        created.invokeOnCompletion { inflightChapters.remove(url, created) }
        created.start()
        return created.await()
    }

    override suspend fun load(url: String): LoadResponse? {
        if (isRawsUrl(url)) return loadRaws(url)

        logD("load → $url")
        val document = getDocument(url, detailCache)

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

        val chapters = parseChapters(document)

        if (chapters.isEmpty()) {
            logE("No se encontraron capítulos en $url")
            throw ErrorLoadingException(
                "No se encontraron capítulos en FuckNovelpia. La página puede estar bloqueada " +
                    "o la estructura del sitio puede haber cambiado."
            )
        }

        logD("load → ${chapters.size} capítulos")
        warmUpClearance(chapters)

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

        val epubLink = DownloadLink(
            url = downloadUrl,
            name = title,
            referer = url,
            kbPerSec = 500,
            zipPassword = RAW_EPUB_PASSWORD,
        )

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
            val chapters = parseChapters(mainDocument)
            if (chapters.isEmpty()) {
                logD("loadRaws → sin capítulos en la web principal; solo descarga")
            } else {
                logD("loadRaws → ${chapters.size} capítulos online desde $mainNovelUrl")
                warmUpClearance(chapters)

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

        logD("loadRaws → EPUB listo para descargar ($downloadUrl)")
        return newEpubResponse(
            name = title,
            url = url,
            links = listOf(epubLink),
        ) {
            this.posterUrl = PosterUrlRepair.repair(poster)
            this.author = author
            this.authorUrl = authorUrl
            this.synopsis = synopsis
            this.tags = genres.ifEmpty { null }
            this.status = status
        }
    }

    override suspend fun loadHtml(url: String): String? {
        if (isRawsUrl(url)) {
            throw ErrorLoadingException(
                "Los raws se leen desde la web principal (fucknovelpia.com); esta URL no es un capítulo de lectura."
            )
        }
        chapterCache.get(url)?.let {
            logD("loadHtml → $url (caché)")
            return it
        }
        val html = fetchChapterHtmlShared(url)

        // Precarga del siguiente capítulo en segundo plano: al pulsar "siguiente"
        // ya está en [chapterCache] y abre al instante. Silenciosa a propósito: si
        // falla (challenge/red), el lector lo pedirá de forma normal y nada cambia.
        nextChapterUrl[url]?.let { siguiente ->
            ioSafe {
                runCatching { prefetchChapter(siguiente) }
                    .onFailure { logD("Precarga del siguiente capítulo falló (se ignora): $siguiente") }
            }
        }
        return html
    }

    /** Como [loadHtml] pero descargando de nuevo: "Recargar capítulo" no debe servir la caché. */
    override suspend fun reloadHtml(url: String): String? {
        if (isRawsUrl(url)) {
            throw ErrorLoadingException(
                "Los raws se leen desde la web principal (fucknovelpia.com); esta URL no es un capítulo de lectura."
            )
        }
        val html = fetchChapterHtml(url)
        chapterCache.put(url, html)
        return html
    }

    /**
     * Descarga el texto de un capítulo de chapter.php. Ese endpoint está tras el managed
     * challenge de Cloudflare (403 + cf-mitigated SIEMPRE, medido 2026-12-13; listados y
     * fichas sirven 200 sin desafío), en tres pasos:
     *
     * 1. Sonda OkHttp con el bypass del interceptor apagado
     *    ([CommonHeaders.cloudflareKillerNoBypassHeader]): pasa en ~1 s si hay una
     *    cf_clearance válida que Cloudflare acepta para la réplica; si llega un challenge,
     *    vuelve al instante en vez de arrancar el WebView desacoplado de CloudflareKiller
     *    (60 s por intento, con Turnstile atascado porque ese WebView nunca se monta en la
     *    ventana — así eran las esperas largas "hasta que sí").
     * 2. WebView montado en la ventana ([BackgroundWebView]): Turnstile SÍ se completa ahí
     *    y el capítulo se descarga con la MISMA sesión de Chromium que resolvió el desafío:
     *    sin réplica de OkHttp con otra huella TLS, que Cloudflare vuelve a desafiar aunque
     *    la clearance sea válida. La clearance queda en el CookieManager del sistema y su
     *    UA se registra ([rememberChapterClearance]) para que la sonda del paso 1 pase.
     * 3. Flujo original completo (rondas de [getDocument] + bypass desacoplado): último
     *    recurso cuando no hay pantalla (descargas en segundo plano sin actividad) o el
     *    paso 2 agotó su plazo.
     */
    private suspend fun fetchChapterHtml(url: String): String {
        logD("loadHtml → $url")
        if (isRawsUrl(url)) {
            throw ErrorLoadingException(
                "Los raws se leen desde la web principal (fucknovelpia.com); esta URL no es un capítulo de lectura."
            )
        }

        // 1) Ruta rápida por OkHttp.
        try {
            probeChapterViaOkHttp(url)?.let { return it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ErrorLoadingException) {
            // 200 sin lector: la estructura del sitio cambió; el WebView no lo arregla.
            throw e
        } catch (t: Throwable) {
            logE("Sonda OkHttp de $url falló (${t.message}); se pasa al WebView en ventana", t)
        }

        // 2) WebView montado en la ventana: resuelve el challenge y descarga el capítulo
        //    en la misma sesión de Chromium.
        if (BackgroundWebView.isAvailable()) {
            try {
                val html = BackgroundWebView.run(
                    url = url,
                    script = CHAPTER_EXTRACT_SCRIPT,
                    timeoutSeconds = CHAPTER_WEBVIEW_TIMEOUT_S,
                    lockTimeoutSeconds = CHAPTER_WEBVIEW_LOCK_S,
                )
                if (!html.isNullOrBlank()) {
                    rememberChapterClearance(url)
                    logD("Capítulo servido por el WebView en ventana: $url")
                    return html
                }
                logE("El WebView en ventana no entregó el capítulo $url (plazo agotado o sin lector)")
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                logE("El WebView en ventana falló para $url", t)
            }
        } else {
            logD("No hay pantalla para el WebView en ventana; se pasa al bypass desacoplado")
        }

        // 3) Último recurso: el flujo original con el bypass desacoplado de CloudflareKiller.
        val document = getDocument(url)
        return readerHtmlFrom(document)
            ?: throw ErrorLoadingException(
                "No se encontró el texto del capítulo en FuckNovelpia. " +
                    "La página puede estar bloqueada o el lector puede haber cambiado."
            )
    }

    /** HTML limpio del lector de un capítulo (null si la página no trae lector). */
    private fun readerHtmlFrom(document: Document): String? {
        val reader = document.selectFirst(".reader, #chapter-content, .chapter-content") ?: return null
        reader.select(".reader-nav, script, style").remove()
        val html = reader.html().trim()
        return html.takeIf { it.isNotBlank() }
    }

    /**
     * Sonda rápida de un capítulo por OkHttp con el bypass del interceptor DESACTIVADO:
     * devuelve el HTML del lector si la petición pasa con las cookies actuales (clearance
     * válida aceptada para la réplica) y null si Cloudflare la desafía, para que el llamador
     * pase al WebView en ventana sin perder segundos en el bypass desacoplado.
     *
     * Lanza [ErrorLoadingException] si la página carga bien pero no trae lector (la
     * estructura cambió: eso no lo arregla ningún WebView).
     */
    private suspend fun probeChapterViaOkHttp(url: String): String? {
        val response = app.get(
            url,
            headers = mapOf(CommonHeaders.cloudflareKillerNoBypassHeader to "true")
        )
        if (response.code !in 200..299) {
            logD("Sonda de capítulo → HTTP ${response.code} (challenge o límite); al WebView")
            return null
        }
        val document = response.document
        if (isBlockedPage(document, response.text)) {
            logD("Sonda de capítulo → página de bloqueo; al WebView")
            return null
        }
        return readerHtmlFrom(document)
            ?: throw ErrorLoadingException(
                "No se encontró el texto del capítulo en FuckNovelpia. " +
                    "La página puede estar bloqueada o el lector puede haber cambiado."
            )
    }

    /**
     * Tras ganar un capítulo con el WebView en ventana, registra en
     * [CloudflareKiller.hostUserAgent] el User-Agent con el que se ganó la cf_clearance
     * (el que el WebView usa por defecto, sin tocar): Cloudflare liga la clearance al UA,
     * y así la réplica OkHttp de la sonda usa exactamente el mismo y la ruta rápida del
     * paso 1 puede empezar a pasar en los capítulos siguientes.
     */
    private fun rememberChapterClearance(url: String) {
        val host = Uri.parse(url).host?.lowercase() ?: return
        val ctx = context ?: return
        runCatching { WebSettings.getDefaultUserAgent(ctx) }
            .onSuccess { ua -> CloudflareKiller.hostUserAgent[host] = ua }
            .onFailure { logE("No se pudo registrar el UA de la clearance de $host", it) }
    }
}
