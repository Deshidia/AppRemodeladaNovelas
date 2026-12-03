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
import com.lagradost.quicknovel.DownloadLink
import com.lagradost.quicknovel.StreamResponse
import com.lagradost.quicknovel.fixUrl
import com.lagradost.quicknovel.newEpubResponse
import com.lagradost.quicknovel.util.Coroutines.ioSafe
import org.jsoup.nodes.Document
import java.util.concurrent.ConcurrentHashMap

/**
 * Proveedor para https://fucknovelpia.com (lectura) y su web hermana
 * https://raw-fucknovelpia.com (descarga de EPUB raw, opción "Raws" del selector).
 *
 * Sitio principal: listado en search.php, fichas con #chapter-list y texto en
 * chapter.php (detrás de un managed challenge de Cloudflare desde dic 2026).
 *
 * Raws: listado en index.php (solo novelas con EPUB disponible), fichas sin
 * lector y descarga en download.php → ZIP con un .epub cifrado dentro
 * (ZipCrypto). El EPUB se descifra al descargar y se guarda en Descargas.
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

    private fun logD(message: String) = Log.d("FuckNovelpia", message)
    private fun logE(message: String, error: Throwable? = null) =
        Log.e("FuckNovelpia", message, error)

    /**
     * Caché en memoria con caducidad: repetir una búsqueda, volver atrás o seguir leyendo sirve
     * las páginas de aquí en vez de repetir peticiones que, con Cloudflare, pueden tardar varios
     * segundos o acabar en un WebView.
     */
    private class TtlCache<T : Any>(private val ttlMs: Long) {
        private val entries = ConcurrentHashMap<String, Pair<Long, T>>()

        fun get(key: String): T? {
            val (savedAt, value) = entries[key] ?: return null
            return value.takeIf { System.currentTimeMillis() - savedAt <= ttlMs }
        }

        fun put(key: String, value: T) {
            entries[key] = System.currentTimeMillis() to value
        }
    }

    private companion object {
        /** Listados (inicio/búsqueda): se reusan un minuto */
        const val LISTING_TTL_MS = 60_000L

        /** Fichas de novela: la lista de capítulos apenas cambia */
        const val DETAIL_TTL_MS = 5 * 60_000L

        /** Texto de capítulos: es inmutable */
        const val CHAPTER_TTL_MS = 30 * 60_000L

        /** Valor del tag "Raws" en el selector de la portada */
        const val RAWS_TAG = "raws"

        /** Web hermana para descargar raws */
        const val RAWS_URL = "https://raw-fucknovelpia.com"

        /** Contraseña ZipCrypto de los ZIP con EPUB raw */
        const val RAW_EPUB_PASSWORD = "taiwanandnorthkorea"

        val listingCache = TtlCache<Document>(LISTING_TTL_MS)
        val detailCache = TtlCache<Document>(DETAIL_TTL_MS)
        val chapterCache = TtlCache<String>(CHAPTER_TTL_MS)
        val rawsListingCache = TtlCache<Document>(LISTING_TTL_MS)
        val rawsDetailCache = TtlCache<Document>(DETAIL_TTL_MS)
    }

    private suspend fun getDocument(url: String, cache: TtlCache<Document>? = null): Document {
        cache?.get(url)?.let {
            logD("caché → $url")
            return it
        }
        val document = fetchDocument(url)
        cache?.put(url, document)
        return document
    }

    private suspend fun fetchDocument(url: String): Document {
        val document = app.get(url).document
        val title = document.title().lowercase()
        val body = document.body()?.text()?.lowercase().orEmpty()
        val plainBody = body.trim()

        val blocked = title.contains("just a moment") ||
            title.contains("attention required") ||
            title.contains("access denied") ||
            title.contains("403 forbidden") ||
            title.contains("429 too many requests") ||
            plainBody == "blocked" ||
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

    private fun listingUrl(query: String, orderBy: String?, page: Int): String {
        val allowedSorts = setOf("newest", "popular", "oldest", "title", "year_desc", "year_asc")
        val sort = orderBy?.takeIf { it in allowedSorts } ?: "newest"
        val builder = Uri.parse("$mainUrl/search.php").buildUpon()
            .appendQueryParameter("q", query)
            .appendQueryParameter("author", "")
            .appendQueryParameter("uploader", "")
            .appendQueryParameter("translator_group", "")
            .appendQueryParameter("country", "")
            .appendQueryParameter("year_from", "")
            .appendQueryParameter("year_to", "")
            .appendQueryParameter("status", "")
            .appendQueryParameter("language", "")
            .appendQueryParameter("read_only", "any")
            .appendQueryParameter("sort", sort)
            .appendQueryParameter("tag_mode", "AND")
            .appendQueryParameter("genre_mode", "AND")

        if (page > 1) builder.appendQueryParameter("page", page.toString())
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
     * Portada del sitio (formato `div.card` actual): el `<a class="card-link">` es un overlay
     * vacío y el contenido (portada, título) son hermanos dentro del contenedor, así que se
     * parsea la tarjeta entera. Excluye las novelas marcadas con el badge de baja calidad de
     * traducción (⚠ Low quality), que el sitio solo renderiza en este listado.
     */
    private fun parseMainCards(document: Document): List<SearchResponse> {
        val seen = mutableSetOf<String>()
        return document.select("div.card").mapNotNull { card ->
            if (card.selectFirst(".translation-quality-warning") != null) return@mapNotNull null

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
                name = title,
                url = url,
                apiName = name,
                posterUrl = poster,
            )
        }.also { logD("parseMainCards → ${it.size} novelas") }
    }

    /**
     * Listado de search.php (formato `card-book`: el contenido está dentro del `<a>`).
     * El chequeo del badge es defensivo: search.php no lo renderiza hoy.
     */
    private fun parseSearchCards(document: Document): List<SearchResponse> {
        val seen = mutableSetOf<String>()
        return document.select(".card-book").mapNotNull { card ->
            if (card.selectFirst(".translation-quality-warning") != null) return@mapNotNull null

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
                name = title,
                url = url,
                apiName = name,
                posterUrl = poster,
            )
        }.also { logD("parseSearchCards → ${it.size} novelas") }
    }

    /** Listado de la web hermana raws: solo incluye novelas con EPUB descargable. */
    private fun rawsListingUrl(query: String, orderBy: String?, page: Int): String {
        val sort = orderBy?.takeIf { it in setOf("newest", "popular", "oldest") } ?: "newest"
        val builder = Uri.parse("$RAWS_URL/index.php").buildUpon()
            .appendQueryParameter("q", query)
            .appendQueryParameter("sort", sort)
        if (page > 1) builder.appendQueryParameter("page", page.toString())
        return builder.build().toString()
    }

    private fun parseRawsNovels(document: Document): List<SearchResponse> {
        val seen = mutableSetOf<String>()
        return document.select("div.card").mapNotNull { card ->
            // Sin enlace de descarga no hay nada que hacer con la novela en raws
            val download = card.selectFirst("a.download[href*='/download.php']")
                ?: return@mapNotNull null

            val link = card.selectFirst("a.card-title-link")
                ?: card.selectFirst("a.card-cover-link")
                ?: return@mapNotNull null
            val href = link.attr("href").trim().ifBlank { return@mapNotNull null }
            val url = fixRawsUrl(href)
            if (!seen.add(url)) return@mapNotNull null

            val image = card.selectFirst("img")
            val title = card.selectFirst("strong.book-title")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: image?.attr("alt")?.trim()?.takeIf { it.isNotBlank() }
                ?: link.text().trim().takeIf { it.isNotBlank() }
                ?: return@mapNotNull null

            val poster = image?.let {
                val imageUrl = it.attr("src").ifBlank { it.attr("data-src") }
                    .ifBlank { it.attr("data-lazy-src") }
                imageUrl.takeIf { value -> value.isNotBlank() }?.let { value -> fixRawsUrl(value) }
            }

            SearchResponse(
                name = title,
                url = url,
                apiName = name,
                posterUrl = poster,
            )
        }.also { logD("parseRawsNovels → ${it.size} novelas") }
    }

    /** URL de la portada: soporta sort (newest/popular/rating/oldest) y paginación. */
    private fun mainPageUrl(orderBy: String?, page: Int): String {
        val sort = orderBy?.takeIf { it in setOf("newest", "popular", "oldest") } ?: "newest"
        val builder = Uri.parse("$mainUrl/index.php").buildUpon()
            .appendQueryParameter("sort", sort)
        if (page > 1) builder.appendQueryParameter("page", page.toString())
        return builder.build().toString()
    }

    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?,
    ): HeadMainPageResponse {
        if (tag == RAWS_TAG) {
            val url = rawsListingUrl(query = "", orderBy = orderBy, page = page)
            logD("loadMainPage(raws) → $url")
            val document = getDocument(url, rawsListingCache)
            return HeadMainPageResponse(url = url, list = parseRawsNovels(document))
        }

        // La portada es el único listado donde el sitio muestra el badge de baja calidad,
        // así que se usa para poder excluir esas novelas.
        val url = mainPageUrl(orderBy = orderBy, page = page)
        logD("loadMainPage → $url")
        val document = getDocument(url, listingCache)
        val novels = parseMainCards(document)
        if (novels.isNotEmpty()) return HeadMainPageResponse(url = url, list = novels)

        // Fallback: search.php (formato antiguo card-book)
        val fallbackUrl = listingUrl(query = "", orderBy = orderBy, page = page)
        val fallback = getDocument(fallbackUrl, listingCache)
        return HeadMainPageResponse(url = fallbackUrl, list = parseSearchCards(fallback))
    }

    override suspend fun search(query: String): List<SearchResponse>? {
        val url = listingUrl(query = query.trim(), orderBy = "newest", page = 1)
        logD("search → $url")
        val document = getDocument(url, listingCache)
        return parseSearchCards(document).ifEmpty { null }
    }

    override suspend fun load(url: String): LoadResponse? {
        if (isRawsUrl(url)) return loadRaws(url)

        logD("load → $url")
        val document = getDocument(url, detailCache)

        val title = document.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("meta[property='og:title']")?.attr("content")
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

        val author = document.selectFirst(".info-list li")?.text()
            ?.replace(Regex("(?i)^author:\\s*"), "")?.trim()?.ifBlank { null }
            ?: document.selectFirst(".author, [rel='author']")?.text()?.trim()?.ifBlank { null }

        val genres = document.select(".genre-pill, a[href*='genres'], a[href*='tags[']")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
            .distinct()

        val chapterEntries = document.select("#chapter-list li").ifEmpty {
            document.select("a[href*='chapter.php']")
        }
        val seenChapterUrls = mutableSetOf<String>()
        val chapters = chapterEntries.mapIndexedNotNull { index, entry ->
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

        if (chapters.isEmpty()) {
            logE("No se encontraron capítulos en $url")
            throw ErrorLoadingException(
                "No se encontraron capítulos en FuckNovelpia. La página puede estar bloqueada " +
                    "o la estructura del sitio puede haber cambiado."
            )
        }

        logD("load → ${chapters.size} capítulos")

        // Desde diciembre de 2026 el sitio sirve el texto solo en chapter.php, detrás de un
        // managed challenge de Cloudflare. Al abrir la ficha ya lanzamos en segundo plano la
        // petición del primer capítulo: el WebView resuelve el challenge mientras el usuario
        // elige capítulo y el clearance queda cacheado para todas las lecturas siguientes.
        chapters.firstOrNull()?.url?.let { warmUpUrl ->
            ioSafe {
                runCatching { fetchDocument(warmUpUrl) }
                    .onFailure { logE("Precalentamiento del clearance falló para $warmUpUrl", it) }
                    .onSuccess { logD("Clearance precalentado con $warmUpUrl") }
            }
        }

        return StreamResponse(
            url = url,
            name = title,
            data = chapters,
            apiName = name,
            posterUrl = poster,
            author = author,
            synopsis = synopsis,
            tags = genres.ifEmpty { null },
            status = status,
        )
    }

    /**
     * Ficha de una novela raw: no tiene capítulos ni lector, todo el contenido está en el
     * EPUB descargable. Se devuelve como EpubResponse para que el flujo de descarga de la
     * app descargue el ZIP, descifre el EPUB interior y lo guarde en Descargas.
     */
    private suspend fun loadRaws(url: String): LoadResponse {
        logD("loadRaws → $url")
        val document = getDocument(url, rawsDetailCache)

        val title = document.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("meta[property='og:title']")?.attr("content")
                ?.removeSuffix(" | RAW Download | FUCKNOVELPIA RAWS")
                ?.removeSuffix(" | FUCKNOVELPIA RAWS")
                ?.trim()
                ?.takeIf { it.isNotBlank() }
            ?: throw ErrorLoadingException("No se encontró el título de la novela en FuckNovelpia Raws.")

        val downloadHref = document.selectFirst("a.novel-download-link[href*='/download.php']")?.attr("href")
            ?: document.selectFirst("a[href*='/download.php?slug=']")?.attr("href")
            ?: throw ErrorLoadingException(
                "Esta novela no tiene EPUB raw disponible para descargar en FuckNovelpia Raws."
            )
        val downloadUrl = fixRawsUrl(downloadHref)

        val poster = document.selectFirst("meta[property='og:image']")?.attr("content")
            ?.trim()?.takeIf { it.isNotBlank() }

        val synopsis = document.selectFirst("meta[name='description']")?.attr("content")
            ?.trim()?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("meta[property='og:description']")?.attr("content")
                ?.trim()?.takeIf { it.isNotBlank() }

        val statusText = document.selectFirst(".status-badge")?.text()?.lowercase()?.trim().orEmpty()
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

        logD("loadRaws → EPUB listo para descargar ($downloadUrl)")
        return newEpubResponse(
            name = title,
            url = url,
            links = listOf(
                DownloadLink(
                    url = downloadUrl,
                    name = title,
                    referer = url,
                    kbPerSec = 500,
                    zipPassword = RAW_EPUB_PASSWORD,
                )
            ),
        ) {
            this.posterUrl = poster
            this.synopsis = synopsis
            this.tags = genres.ifEmpty { null }
            this.status = status
        }
    }

    override suspend fun loadHtml(url: String): String? {
        if (isRawsUrl(url)) {
            throw ErrorLoadingException(
                "Las novelas raw se leen tras descargar su EPUB desde la ficha en Descargas."
            )
        }
        chapterCache.get(url)?.let {
            logD("loadHtml → $url (caché)")
            return it
        }
        val html = fetchChapterHtml(url)
        chapterCache.put(url, html)
        return html
    }

    /** Como [loadHtml] pero descargando de nuevo: "Recargar capítulo" no debe servir la caché. */
    override suspend fun reloadHtml(url: String): String? {
        if (isRawsUrl(url)) {
            throw ErrorLoadingException(
                "Las novelas raw se leen tras descargar su EPUB desde la ficha en Descargas."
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
                "Las novelas raw se leen tras descargar su EPUB desde la ficha en Descargas."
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
