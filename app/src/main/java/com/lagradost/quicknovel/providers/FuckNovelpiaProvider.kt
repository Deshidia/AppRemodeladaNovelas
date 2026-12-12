package com.lagradost.quicknovel.providers

import android.net.Uri
import android.util.Log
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
import com.lagradost.quicknovel.util.Coroutines.ioSafe
import kotlinx.coroutines.CancellationException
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
 * Raws (REDESIGN v2 de la web hermana, medido 2026-12-12): el listado ya no es
 * index.php sino browse.php (index.php redirige 301 ahí), con filas article.row
 * en vez de div.card y URLs /novel/<id-numérico> para las "RAW only" y
 * /novel/<slug> (raw-<hash>, re-subidas -N, q-2, sf-2…) para las traducidas. El
 * orden de la web cambió de vocabulario: new / translated / chapters_en / title
 * / oldest ("newest" ya no existe). La ficha raw ya NO enlaza la novela principal
 * directamente: lleva a /go.php?src=novel_primary&n=<id>, un redirector 302 a
 * fucknovelpia.com/novel/<slug> que OkHttp sigue solo (de ahí salen los capítulos
 * para leer online, comportamiento POR DEFECTO de la ficha, StreamResponse). El
 * artefacto de "Descargar" sigue siendo el ZIP del sitio
 * (download.php?slug=<slug>&token=<hex>, ZIP con un .epub cifrado ZipCrypto que
 * se descifra al descargar y se guarda en Descargas) PERO tras el redesign la
 * descarga exige sesión: sin cuenta el endpoint 302 a /auth/login/ y se bajaría
 * el HTML de login, no el ZIP. El enlace se mantiene por si el sitio relaja el
 * muro; la lectura online (web principal) no se ve afectada. La descarga SIEMPRE
 * es ese EPUB raw —nunca capítulos sueltos de la principal, que serían la versión
 * traducida (guardia en el downloader y sin controles de descarga por capítulo
 * en fichas con EPUB propio).
 *
 * Búsqueda: la pantalla de búsqueda de la app consulta TODOS los proveedores a
 * la vez, así que el apartado de la portada ([lastMainPageTag]) solo es una
 * pista. Por eso además hay un filtro de búsqueda explícito "Origen"
 * ([searchFilters]): el usuario elige "Raws" en el embudo de la pantalla de
 * búsqueda y solo se consulta la web hermana (index.php?q=), nunca la principal.
 * Sin filtro elegido, manda el último apartado visitado.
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

        /** Reintentos ante fallos de red puros (timeout, conexión reiniciada, DNS). */
        const val NETWORK_ATTEMPTS = 3

        /** Pausa base entre reintentos de red: se duplica en cada intento (más jitter). */
        const val NETWORK_RETRY_DELAY_MS = 400L

        /** Rondas ante un challenge de Cloudflare que sobrevive al bypass del interceptor. */
        const val BLOCKED_ROUNDS = 2

        /** Pausa entre rondas tras un challenge: una petición nueva a veces pasa sola. */
        const val BLOCKED_DELAY_MS = 1_500L

        /** Valor del tag "Raws" en el selector de la portada */
        const val RAWS_TAG = "raws"

        /** Valor del filtro de búsqueda "Origen": solo raws / solo traducciones */
        const val SEARCH_ORIGIN_RAWS = "raws"
        const val SEARCH_ORIGIN_MAIN = "main"

        /** Normalización de títulos para el dedupe de re-subidas de raws */
        private val WHITESPACE_REGEX = Regex("\\s+")

        /** Web hermana de raws (rediseño v2 dic 2026: listado en browse.php) */
        const val RAWS_URL = "https://raw-fucknovelpia.com"

        /** Contraseña ZipCrypto de los ZIP con EPUB raw (el sitio la reparte por
         * Telegram/Discord; sin cambios conocidos tras el rediseño v2 de dic 2026) */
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
        val title = document.title().lowercase()
        val body = document.body()?.text()?.lowercase().orEmpty()
        val plainBody = body.trim()

        val blocked = title.contains("just a moment") ||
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

        if (blocked) {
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
     * (medido 2026-12-09): en los listados era
     * `<span class="book__badge book__badge--warn" title="Low-quality translation">`,
     * en las fichas era `<span class="low-tag">` y el antiguo era
     * `.translation-quality-warning`. Tras el rediseño dic-2026 las tarjetas ya NO
     * llevan badge (el filtro quality=standard lo aplica el servidor y las tarjetas
     * actuales no renderizan ningún marcador); los selectores se conservan por si el
     * badge vuelve — si desapareciera una marca real, las novelas afectadas se
     * colarían sin el sufijo, así que conviene revisarlo si el sitio re-añade badges.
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
     * Valor de una fila de `dl.info-dl` (ficha actual): `<dt>Etiqueta</dt><dd>valor</dd>`.
     * Devuelve null si la fila no existe o su valor es el guion "—" que el sitio usa para vacío.
     */
    private fun infoDlValue(document: Document, label: String): String? =
        infoDlValueElement(document, label)?.text()?.trim()?.ifBlank { null }

    /**
     * Igual que [infoDlValue] pero devolviendo el `<dd>` completo, para cuando su contenido
     * importa además del texto (p. ej. el autor va como `<a href="/search.php?author=...">`).
     */
    private fun infoDlValueElement(document: Document, label: String): org.jsoup.nodes.Element? {
        for (dt in document.select(".info-dl dt")) {
            if (dt.text().trim().equals(label, ignoreCase = true)) {
                val dd = dt.nextElementSibling() ?: continue
                val value = dd.text().trim()
                if (value.isNotBlank() && value != "—") return dd
            }
        }
        return null
    }

    /**
     * Valor de una fila de `dl.dl-table` (ficha raw, rediseño v2 2026-12-12):
     * `<div><dt>Etiqueta</dt><dd>valor</dd></div>`. Devuelve null si la fila no
     * existe o su valor es el guion "—" que el sitio usa para vacío.
     */
    private fun dlTableValue(document: Document, label: String): String? {
        for (dt in document.select(".dl-table dt")) {
            if (dt.text().trim().equals(label, ignoreCase = true)) {
                val dd = dt.nextElementSibling() ?: continue
                val value = dd.text().trim()
                if (value.isNotBlank() && value != "—") return value
            }
        }
        return null
    }

    /**
     * Sinopsis de una ficha raw (rediseño v2 2026-12-12). Va en
     * `section.synopsis`; cuando la ficha no la tiene, el sitio mete un
     * `<p class="muted">Synopsis not available in English yet.</p>` que NO es
     * sinopsis y no debe llegar al lector. Las metas description/og:description
     * describen el sitio, no la novela, así que solo cuentan como último recurso
     * en el caso degradado de las fichas antiguas (description-box, sinopsis
     * truncada).
     */
    private fun parseRawsSynopsis(document: Document): String? {
        val placeholder = "Synopsis not available in English yet."
        val section = document.selectFirst("section.synopsis")
        if (section != null) {
            val paragraph = section.select("p").firstOrNull { !it.hasClass("muted") }
                ?.text()?.trim()?.takeIf { it.isNotBlank() }
            if (paragraph != null && !paragraph.equals(placeholder, ignoreCase = true)) {
                return paragraph
            }
            // Sin <p> útil: texto del section quitando el heading "Synopsis".
            val body = section.text().trim().removePrefix("Synopsis").trim()
            if (body.isNotBlank() && !body.equals(placeholder, ignoreCase = true)) {
                return body
            }
        }
        // Fichas antiguas: sinopsis truncada en description-box.
        return document.selectFirst(".description-box .description")?.text()
            ?.trim()?.takeIf { it.isNotBlank() }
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
     * Listado de search.php. Desde el rediseño dic-2026 la tarjeta es `li.book.card-book`
     * con TODO el contenido dentro de un único `<a>`: portada en `div.book__cover`
     * (img SIN alt, con el flag de país `span.book__flag`), título en
     * `h3.book__title.title` y `p.book__sub` con "305 ch · IMG · tags". El badge
     * ⚠ Low quality ya NO se renderiza en las tarjetas (el filtro quality=standard
     * lo aplica el servidor); si volviera, [badgedTitle] lo marcaría con sufijo:
     * nunca se oculta nada en cliente.
     */
    private fun parseSearchCards(document: Document): List<SearchResponse> {
        val seen = mutableSetOf<String>()
        return document.select(".card-book").mapNotNull { card ->
            val anchor = card.selectFirst("a[href]") ?: return@mapNotNull null
            val href = anchor.attr("href").trim().ifBlank { return@mapNotNull null }
            val url = fixUrl(href)
            if (!seen.add(url)) return@mapNotNull null

            val image = card.selectFirst("img")
            // El título va en h3.book__title; desde el rediseño dic-2026 la portada
            // (img) ya NO trae alt con el título (alt=""), así que el elemento manda
            // y el alt pasa a respaldo.
            val title = card.selectFirst("h3.book__title, strong.book-title, .title, .book-title")
                ?.text()?.trim()?.takeIf { it.isNotBlank() }
                ?: image?.attr("alt")?.trim()?.takeIf { it.isNotBlank() }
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
     * Listado de la web hermana raws (rediseño v2, medido 2026-12-12): browse.php con
     * filas article.row; index.php redirige 301 ahí y ya no sirve listado propio.
     *
     * El orden de la app se traduce al vocabulario nuevo del sitio:
     * newest→new (Recently added), popular→chapters_en (Most chapters in English, lo
     * más parecido a "popular" que ofrece la web) y oldest→oldest. Un sort desconocido
     * no da error: el servidor cae a chapters_en (verificado con sort=popular →
     * selecciona chapters_en), pero se mapea igualmente para que el orden elegido sea
     * el real. `q` busca por título EN/ko, autor y tag ("Search 15.847 RAWs"); la
     * página 1 no lleva `page`, igual que en la paginación de la web.
     */
    private fun rawsListingUrl(query: String, orderBy: String?, page: Int): String {
        val rawsSorts = mapOf(
            "newest" to "new",
            "popular" to "chapters_en",
            "oldest" to "oldest",
        )
        val sort = orderBy?.let { rawsSorts[it] } ?: "new"
        val builder = Uri.parse("$RAWS_URL/browse.php").buildUpon()
            .appendQueryParameter("sort", sort)
        if (query.isNotBlank()) builder.appendQueryParameter("q", query)
        if (page > 1) builder.appendQueryParameter("page", page.toString())
        return builder.build().toString()
    }

    /**
     * Listado de la web hermana raws (rediseño v2, medido 2026-12-12): filas
     * `article.row` — título EN o ko en `h2.row__title` (enlace a /novel/<id o slug>),
     * portada en `img.cover__img`, estado en `span.state--en/--wip/--raw` ("In English",
     * "Translating", "RAW only") y acciones con el botón RAW (ficha) o "Read in English"
     * (/go.php?src=browse_row&n=<id> hacia la principal). La fila ya NO trae enlace de
     * descarga (antes se exigía `a.download` por tarjeta): toda novela subida tiene su
     * ZIP en la ficha, así que no se filtra nada por eso.
     *
     * El sitio lista la misma obra varias veces (re-subidas: raw-<hash>-N, q-2, sf-2,
     * 1-74…), con el mismo título visible en las filas ya traducidas. Se agrupa por
     * título y se conserva la subida más nueva ([rawsUploadRank]); en empate gana la
     * primera del listado. Las filas "RAW only" llevan el ID de novelpia pegado al
     * título (p. ej. "버려진 성녀 … 471656"), así que no colisionan entre sí.
     */
    private fun parseRawsNovels(document: Document): List<SearchResponse> {
        val seenUrls = mutableSetOf<String>()
        val best = LinkedHashMap<String, Pair<Long, SearchResponse>>()
        document.select("article.row").forEach { row ->
            val link = row.selectFirst("h2.row__title a[href]")
                ?: row.selectFirst("a[href*='/novel/']")
                ?: return@forEach
            val href = link.attr("href").trim().ifBlank { return@forEach }
            val url = fixRawsUrl(href)
            if (!seenUrls.add(url)) return@forEach

            val image = row.selectFirst("img.cover__img") ?: row.selectFirst("img")
            val title = row.selectFirst("h2.row__title")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: row.selectFirst(".row__ko, .cover__ko")?.text()?.trim()
                    ?.takeIf { it.isNotBlank() }
                ?: link.text().trim().takeIf { it.isNotBlank() }
                // Sin título ni alternativas: fila fantasma; se descarta para no pintar
                // huecos en la lista.
                ?: return@forEach

            val poster = image?.let {
                val imageUrl = it.attr("src").ifBlank { it.attr("data-src") }
                    .ifBlank { it.attr("data-lazy-src") }
                imageUrl.takeIf { value -> value.isNotBlank() }?.let { value -> fixRawsUrl(value) }
            }

            val novel = SearchResponse(
                name = badgedTitle(row, title),
                url = url,
                apiName = name,
                posterUrl = poster,
            )
            // La dedupe agrupa por título SIN el sufijo del badge.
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
     * Ranking de subida de una novela raws por su slug, para elegir entre re-subidas
     * con el mismo título: `raw-<hash>-N` es la subida N (la mayor gana); en el resto
     * (q-2, sf-2, 1-74…) el número final crece con las subidas nuevas. Sin número, 0.
     * Tras el rediseño v2 (dic 2026) también hay slugs con el ID numérico de novelpia
     * (/novel/471656): rank alto, pero llevan el ID pegado al título visible, así que
     * no colisionan en la dedupe por título. Verificado descifrando los EPUB: la
     * subida -2 de un par es la de 2026, la base la de 2025, mismo contenido por dentro.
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
        chapterCache.put(url, fetchChapterHtml(url))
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

        val poster = document.selectFirst("meta[property='og:image']")?.attr("content")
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
            posterUrl = poster,
            author = author,
            authorUrl = authorUrl,
            synopsis = synopsis,
            tags = genres.ifEmpty { null },
            status = status,
        )
    }

    /**
     * Ficha de una novela raw. El comportamiento POR DEFECTO es la lectura
     * online: la ficha raw enlaza su novela equivalente de la web principal
     * mediante el redirector /go.php?src=novel_primary&n=<id> (302 a
     * fucknovelpia.com/novel/<slug>; OkHttp lo sigue) y de ahí salen los
     * capítulos; se devuelve un [StreamResponse] con
     * [StreamResponse.epubDownloadLink] relleno, así el lector muestra los
     * capítulos y "Descargar" baja el EPUB del sitio (ZIP con ZipCrypto en
     * [DownloadLink.zipPassword]) a Descargas.
     *
     * Desde el rediseño v2 (dic 2026) las novelas "RAW only" (sin traducción en
     * la principal) no llevan enlace novel_primary y caen al flujo de solo
     * descarga (EpubResponse); la descarga, además, exige sesión en la web —
     * sin cuenta el endpoint 302 a /auth/login/ y el ZIP no llega. Si el enlace
     * novel_primary está y falla la carga (red/Cloudflare), el error se PROPAGA
     * en vez de degradar: abrir de nuevo la ficha lo reintenta; degradar a solo
     * descarga escondería la lectura online, que es justo lo que la ficha debe
     * ofrecer.
     */
    private suspend fun loadRaws(url: String): LoadResponse {
        logD("loadRaws → $url")
        val document = getDocument(url, rawsDetailCache)

        val title = document.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("meta[property='og:title']")?.attr("content")
                // Formato actual (rediseño v2, 2026-12-12):
                // "<Título> RAW — Korean web novel | Fucknovelpia RAWS"; los otros dos
                // son de versiones anteriores, se quedan por si el sitio retrocede.
                ?.removeSuffix(" RAW — Korean web novel | Fucknovelpia RAWS")
                ?.removeSuffix(" | RAW Download | FUCKNOVELPIA RAWS")
                ?.removeSuffix(" | FUCKNOVELPIA RAWS")
                ?.trim()
                ?.takeIf { it.isNotBlank() }
            ?: throw ErrorLoadingException("No se encontró el título de la novela en FuckNovelpia Raws.")

        // El botón "Download RAW" abre el diálogo #dl-dialog, cuyo enlace es la forma
        // canónica actual: /download.php?slug=<slug>&token=<hex> (el token va en la
        // propia página; sin él el endpoint responde 403 de nginx). El antiguo
        // a.novel-download-link y el anchor de <noscript> se quedan como respaldo.
        // OJO (rediseño v2, dic 2026): la descarga exige SESIÓN en la web; sin cuenta
        // el endpoint 302 a /auth/login/ y se bajaría su HTML, no el ZIP. El enlace
        // se mantiene por si el sitio relaja el muro; la lectura online no depende
        // de esto.
        val downloadHref = document.selectFirst("#dl-dialog a[href*='/download.php']")?.attr("href")
            ?: document.selectFirst("a[href*='/download.php?slug=']")?.attr("href")
            ?: document.selectFirst("a.novel-download-link[href*='/download.php']")?.attr("href")
            ?: throw ErrorLoadingException(
                "Esta novela no tiene EPUB raw disponible para descargar en FuckNovelpia Raws."
            )
        val downloadUrl = fixRawsUrl(downloadHref)

        // Rediseño v2: la portada va en la cabecera (img.cover__img, con
        // data-full-cover a resolución completa); cuando la ficha NO tiene portada
        // (p. ej. fichas "In English" sin img en el hero), el og:image es el LOGO del
        // sitio (/assets/raw-v2/raw-mark.png), no la novela: se descarta.
        val poster = document.selectFirst(".novel-hero img.cover__img")?.let {
            it.attr("data-full-cover").ifBlank { it.attr("src") }
                .trim().takeIf { value -> value.isNotBlank() }?.let(::fixRawsUrl)
        } ?: document.selectFirst("meta[property='og:image']")?.attr("content")
            ?.trim()
            ?.takeIf {
                it.isNotBlank() && !it.contains("raw-mark") && !it.contains("fnp-mark")
            }?.let(::fixRawsUrl)

        // Rediseño v2 (medido 2026-12-12): la sinopsis va en section.synopsis como
        // <p> normal; cuando la ficha no la tiene, el sitio mete un <p class="muted">
        // "Synopsis not available in English yet." que NO es sinopsis. Las metas
        // description/og:description describen el sitio ("… — Korean web novel RAW.
        // Download the Korean RAW ZIP…"), no la novela, así que se ignoran salvo en
        // el caso degradado de las fichas antiguas (description-box).
        val synopsis = parseRawsSynopsis(document)

        // El estado ya no va en .status-badge sino en la tabla dl.dl-table
        // (<dt>Status</dt><dd>Ongoing</dd>); respaldos: el segundo span de la cabecera
        // ("by <b>…</b> Ongoing Korean") y el antiguo .status-badge.
        val statusText = (
                dlTableValue(document, "Status")
                    ?: document.selectFirst(".novel-hero__meta span:nth-child(2)")?.text()
                        ?.trim()?.takeIf { it.isNotBlank() }
                    ?: document.selectFirst(".status-badge")?.text()?.trim()
                )?.lowercase()?.trim().orEmpty()
        val status: ReleaseStatus? = when {
            statusText.contains("completed") -> ReleaseStatus.Completed
            statusText.contains("ongoing") -> ReleaseStatus.Ongoing
            statusText.contains("hiatus") -> ReleaseStatus.Paused
            statusText.contains("dropped") -> ReleaseStatus.Dropped
            else -> null
        }

        // Rediseño v2: géneros como chips en la cabecera (.chips.genres, enlaces a
        // /browse.php?g[]=N; el breadcrumb repite los mismos enlaces arriba) y
        // etiquetas de usuario en la sección "Tags" (a.tag, enlaces a
        // /browse.php?q=<tag>). El viejo a[href*='genre'] se queda por si el sitio
        // retrocede. distinct limpia las repeticiones del breadcrumb.
        val genres = (
                document.select(".chips.genres a.chip") +
                        document.select(".tags a.tag") +
                        document.select("a[href*='g[]=']") +
                        document.select("a[href*='genre']")
                )
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
            .distinct()

        // Rediseño v2: el autor va en la tabla dl.dl-table (<dt>Author</dt><dd>…</dd>,
        // a veces "Unknown") y en la cabecera como "by <b>Nombre</b>"; el antiguo
        // ul.info-list se queda como respaldo. La web de raws no tiene búsqueda por
        // autor, así que el enlace apunta a la búsqueda del mismo proveedor en la web
        // principal ([authorSearchUrl]); "Unknown" no se enlaza.
        val author = dlTableValue(document, "Author")
            ?.takeIf { !it.equals("Unknown", ignoreCase = true) }
            ?: document.selectFirst(".novel-hero__meta b")?.text()?.trim()
                ?.takeIf { it.isNotBlank() && !it.equals("Unknown", ignoreCase = true) }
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

        // Lectura online (por defecto). Rediseño v2: la ficha raw ya NO enlaza la
        // novela principal directamente; el botón "Read in English" (y la fila
        // "English" de la tabla de detalles) llevan a
        // /go.php?src=novel_primary&n=<id>, un redirector 302 a
        // fucknovelpia.com/novel/<slug> — OkHttp sigue la redirección, así que basta
        // con pedir esa URL y parsear el documento final. Solo valen los enlaces
        // novel_primary: el de las novelas sin traducir (novel_rawonly) lleva a la
        // cola de traducción, no a una novela. La web de raws no tiene lector de
        // capítulos, solo EPUB.
        val mainNovelUrl = document.selectFirst("a[href*='/go.php?src=novel_primary']")?.attr("href")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?.let(::fixRawsUrl)

        if (mainNovelUrl == null) {
            logD("loadRaws → sin enlace novel_primary (¿RAW only?); solo descarga")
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
                    this.posterUrl = poster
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
            this.posterUrl = poster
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
        val html = fetchChapterHtml(url)
        chapterCache.put(url, html)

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

    private suspend fun fetchChapterHtml(url: String): String {
        logD("loadHtml → $url")
        if (isRawsUrl(url)) {
            throw ErrorLoadingException(
                "Los raws se leen desde la web principal (fucknovelpia.com); esta URL no es un capítulo de lectura."
            )
        }
        val document = getDocument(url)
        val reader = document.selectFirst(".reader, #chapter-content, .chapter-content")
            ?: throw ErrorLoadingException(
                "No se encontró el texto del capítulo en FuckNovelpia. " +
                        "La página puede estar bloqueada o el lector puede haber cambiado."
            )

        reader.select(".reader-nav, script, style").remove()
        val html = reader.html().trim()
        if (html.isBlank()) {
            throw ErrorLoadingException("FuckNovelpia devolvió un capítulo vacío.")
        }
        return html
    }
}