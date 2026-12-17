package com.lagradost.quicknovel.providers

import android.net.Uri
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.quicknovel.ChapterData
import com.lagradost.quicknovel.CloudflareBlockedException
import com.lagradost.quicknovel.ErrorLoadingException
import com.lagradost.quicknovel.HeadMainPageResponse
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.Score
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.UserReview
import com.lagradost.quicknovel.fixUrl
import com.lagradost.quicknovel.fixUrlNull
import com.lagradost.quicknovel.mvvm.logError
import com.lagradost.quicknovel.newChapterData
import com.lagradost.quicknovel.newReview
import com.lagradost.quicknovel.newSearchResponse
import com.lagradost.quicknovel.newStreamResponse
import com.lagradost.quicknovel.setStatus
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

object NovelFireProvider : NovelFireAPI()

open class NovelFireAPI : MainAPI() {
    override val name = "NovelFire"
    override val mainUrl = "https://novelfire.net"
    override val iconId = R.drawable.icon_novelfire
    override val rateLimitTime = 800L
    override val usesCloudFlareKiller = true
    override val hasMainPage = true
    override val hasReviews = true

    //novel phoenix uses novel instead of book
    open val sectionUrl = "book"

    /**
     * Web "hermana" de la misma plataforma y con la misma biblioteca
     * (novelfire.net <-> novelphoenix.com). Se usa como respaldo cuando la propia
     * está caída o cambia el contenido: las fichas que no cargan se reintentan en el
     * espejo y los capítulos se leen preferentemente del espejo si el propio falla.
     * null = sin espejo.
     */
    open val mirrorUrl: String? = "https://novelphoenix.com"

    /** Sección de las URLs de novela en el espejo ("book" en novelfire, "novel" en phoenix). */
    open val mirrorSectionUrl: String? = "novel"

    override val mainCategories = listOf(
        "All" to "status-all",
        "Completed" to "status-completed",
        "Ongoing" to "status-ongoing"
    )
    override val orderBys =
        listOf("Popular" to "sort-popular", "New" to "sort-new", "Updates" to "sort-latest-release")

    override val tags = listOf(
        "All" to "all",
        "Action" to "action",
        "Adult" to "adult",
        "Adventure" to "adventure",
        "Anime" to "anime",
        "Arts" to "arts",
        "Comedy" to "comedy",
        "Drama" to "drama",
        "Eastern" to "eastern",
        "Ecchi" to "ecchi",
        "Fan-fiction" to "fan-fiction",
        "Fantasy" to "fantasy",
        "Game" to "game",
        "Gender-bender" to "gender-bender",
        "Harem" to "harem",
        "Historical" to "historical",
        "Horror" to "horror",
        "Isekai" to "isekai",
        "Josei" to "josei",
        "Lgbt" to "lgbt",
        "Magic" to "magic",
        "Magical-realism" to "magical-realism",
        "Manhua" to "manhua",
        "Martial-arts" to "martial-arts",
        "Mature" to "mature",
        "Mecha" to "mecha",
        "Military" to "military",
        "Modern-life" to "modern-life",
        "Movies" to "movies",
        "Mystery" to "mystery",
        "Other" to "other",
        "Psychological" to "psychological",
        "Realistic-fiction" to "realistic-fiction",
        "Reincarnation" to "reincarnation",
        "Romance" to "romance",
        "School-life" to "school-life",
        "Sci-fi" to "sci-fi",
        "Seinen" to "seinen",
        "Shoujo" to "shoujo",
        "Shoujo-ai" to "shoujo-ai",
        "Shounen" to "shounen",
        "Shounen-ai" to "shounen-ai",
        "Slice-of-life" to "slice-of-life",
        "Smut" to "smut",
        "Sports" to "sports",
        "Supernatural" to "supernatural",
        "System" to "system",
        "Tragedy" to "tragedy",
        "Urban" to "urban",
        "Urban-life" to "urban-life",
        "Video-games" to "video-games",
        "War" to "war",
        "Wuxia" to "wuxia",
        "Xianxia" to "xianxia",
        "Xuanhuan" to "xuanhuan",
        "Yaoi" to "yaoi",
        "Yuri" to "yuri"
    )

    // ------------------------------------------------------------------
    // Utilidades de URL (el dominio y la sección se derivan de la propia URL
    // para que todo siga funcionando aunque la ficha venga del espejo)
    // ------------------------------------------------------------------

    private fun baseUrlOf(url: String): String {
        if (!url.startsWith("http")) return mainUrl
        return runCatching {
            val uri = Uri.parse(url)
            "${uri.scheme ?: "https"}://${uri.host}"
        }.getOrDefault(mainUrl)
    }

    private fun sectionOf(url: String): String =
        url.trimEnd('/').substringBeforeLast('/').substringAfterLast('/')

    private fun bookSlugOf(url: String): String =
        url.trimEnd('/').substringAfterLast('/')

    /**
     * Misma página (ficha o capítulo) en la web espejo. Devuelve null si [url]
     * no pertenece al dominio/sección propio o si no hay espejo configurado.
     */
    open fun mirrorNovelUrl(url: String): String? {
        val mirror = mirrorUrl ?: return null
        val mirrorSection = mirrorSectionUrl ?: return null
        if (mirror == mainUrl) return null
        val ownPrefix = "$mainUrl/$sectionUrl/"
        if (!url.startsWith(ownPrefix)) return null
        return "$mirror/$mirrorSection/${url.substring(ownPrefix.length)}"
    }

    // ------------------------------------------------------------------
    // Portada
    // ------------------------------------------------------------------

    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?
    ): HeadMainPageResponse {
        val url = "$mainUrl/genre-${tag}/${orderBy}/${mainCategory}/all-novel?page=$page"
        val document = app.get(url).document

        val returnValue = document.select("li.novel-item").mapNotNull { select ->
            val node = select.selectFirst("a[title]") ?: return@mapNotNull null
            val href = node.attr("href")
            val title =
                node.attr("title").takeIf { !it.isEmpty() } ?: node.selectFirst("h4.novel-title")
                    ?.text() ?: return@mapNotNull null

            newSearchResponse(
                name = title,
                url = href
            ) {
                posterUrl = fixUrlNull(
                    select.selectFirst("img")?.attr("data-src")
                        ?: select.selectFirst("img")?.attr("src")
                )
            }

        }
        return HeadMainPageResponse(url, returnValue)
    }

    // ------------------------------------------------------------------
    // Ficha de la novela
    // ------------------------------------------------------------------

    override suspend fun load(url: String): LoadResponse {
        // novelfire.net lleva sufriendo caídas temporales: si la ficha no se
        // puede descargar (o no trae la información de la novela), se reintenta
        // contra el espejo (novelphoenix.com, misma plataforma y biblioteca).
        var doc: Document? = null
        try {
            doc = app.get(url).document
        } catch (t: Throwable) {
            logError(t)
        }

        var usedMirror = false
        var effectiveUrl = url
        if (doc == null || doc.selectFirst("div.novel-info h1.novel-title") == null) {
            val mirror = mirrorNovelUrl(url)
            if (mirror != null && mirror != url) {
                try {
                    val mirrorDoc = app.get(mirror).document
                    if (mirrorDoc.selectFirst("div.novel-info h1.novel-title") != null) {
                        doc = mirrorDoc
                        usedMirror = true
                        effectiveUrl = mirror
                    }
                } catch (t: Throwable) {
                    logError(t)
                }
            }
        }

        val document = doc ?: throw ErrorLoadingException("The page could not be loaded")
        val infoDiv = document.select("div.novel-info")

        val title = infoDiv.selectFirst("h1.novel-title")?.text()
            ?: throw ErrorLoadingException("Title not found")
        // El id ya no es imprescindible: sin él se cae al listado HTML paginado.
        val id = document.selectFirst("a#novel-report")?.attr("report-post_id")
        val chapters = getChapters(effectiveUrl, id, document)
        if (chapters.isEmpty()) throw ErrorLoadingException("No chapters found")

        return newStreamResponse(title, fixUrl(url), chapters) {
            this.author = infoDiv.selectFirst("div.author > a")?.text()
            this.posterUrl = fixUrlNull(document.selectFirst("figure.cover img")?.attr("src"))
            this.synopsis =
                document.selectFirst("meta[itemprop=description]")?.attr("content")
                    ?: document.selectFirst("div.summary > div")?.html() ?: ""

            this.tags = infoDiv.select("div.categories ul li").mapNotNull {
                it.text().trim().takeIf { text -> text.isNotEmpty() }
            }

            infoDiv.select("div.header-stats span").forEach { span ->
                if (span.text().contains("Status")) {
                    setStatus(span.selectFirst("strong")?.text())
                } else if (span.text().contains("Views")) {
                    this.views = span.selectFirst("strong")?.ownText()?.trim()?.let {
                        if (it.contains("k", true)) it.replace("k", "", true).toFloatOrNull()
                            ?.times(1000)?.roundToInt()
                        else if (it.contains("m", true)) it.replace("m", "", true).toFloatOrNull()
                            ?.times(1000000)?.roundToInt()
                        else it.toIntOrNull()
                    }
                }
            }

            this.peopleVoted =
                document.selectFirst("div.novel-body.container a.grdbtn.reviews-latest-container p.latest.text1row")
                    ?.text()
                    ?.replace(Regex("[^0-9]"), "")
                    ?.trim()
                    ?.toIntOrNull() ?: 0
            score = Score.from5(document.selectFirst("div.rating strong.nub")?.text())

            // Con la ficha leída del espejo el id pertenece a otra base de datos:
            // reseñas y sugerencias solo se piden en el dominio propio.
            related = if (usedMirror || id == null) {
                emptyList()
            } else {
                try {
                    getRelated(id)
                } catch (t: Throwable) {
                    logError(t)
                    emptyList()
                }
            }
            reviewData = if (usedMirror) null else id
        }
    }

    // ------------------------------------------------------------------
    // Listado de capítulos
    //
    // La web alterna el formato: durante 2026 llegó a paginar el índice de 20 en
    // 20 sin el endpoint AJAX y luego volvió al "Table of Contents" completo
    // (dteviot/WebToEpub#2364). La cadena de estrategias cubre todos los estados:
    //   1. AJAX DataTables con los parámetros actuales (el camino que funciona hoy).
    //   2. URL del AJAX leída del <script> de la página de capítulos (si la web
    //      cambia el endpoint o sus parámetros, esto sigue funcionando).
    //   3. Índice HTML paginado (/chapters): numeración normal (novelfire) o el
    //      desplegable "Chapter range" (novelphoenix, dteviot/WebToEpub#3080).
    // ------------------------------------------------------------------

    open suspend fun getChapters(
        url: String,
        id: String?,
        document: Document? = null
    ): List<ChapterData> {
        val base = baseUrlOf(url)

        // 1) AJAX DataTables con post_id (camino habitual de novelfire)
        if (id != null) {
            try {
                val chapters = chaptersFromAjax(base, url, id)
                if (chapters.isNotEmpty()) return chapters
            } catch (t: Throwable) {
                logError(t)
            }
        }

        // 2/3) Página de capítulos: sirve para localizar el AJAX del <script> y
        // como índice paginado si el AJAX ha desaparecido.
        val chaptersDoc: Document? = try {
            app.get("${url.trimEnd('/')}/chapters").document
        } catch (t: Throwable) {
            logError(t)
            null
        }

        if (chaptersDoc != null) {
            // 2) URL del AJAX extraída del <script> de la página
            try {
                val ajaxUrl = ajaxUrlFromScript(chaptersDoc, base)
                    ?: document?.let { ajaxUrlFromScript(it, base) }
                if (ajaxUrl != null) {
                    val chapters = chaptersFromAjaxUrl(base, url, ajaxUrl)
                    if (chapters.isNotEmpty()) return chapters
                }
            } catch (t: Throwable) {
                logError(t)
            }

            // 3) Índice HTML paginado
            try {
                val chapters = chaptersFromToc(url, chaptersDoc)
                if (chapters.isNotEmpty()) return chapters
            } catch (t: Throwable) {
                logError(t)
            }
        }

        return emptyList()
    }

    private suspend fun chaptersFromAjax(
        base: String,
        url: String,
        id: String
    ): List<ChapterData> {
        val response = app.get(
            "$base/ajax/listChapterDataAjax", params = mapOf(
                "draw" to "1",
                "columns[0][data]" to "n_sort",
                "columns[0][name]" to "cmm_posts_detail.n_sort",
                "columns[0][searchable]" to "true",
                "columns[0][orderable]" to "true",
                "columns[0][search][value]" to "",
                "columns[0][search][regex]" to "false",
                "columns[1][data]" to "bookmark_created_at",
                "columns[1][name]" to "bookmark_chapters.created_at",
                "columns[1][searchable]" to "false",
                "columns[1][orderable]" to "true",
                "columns[1][search][value]" to "",
                "columns[1][search][regex]" to "false",
                "order[0][column]" to "0",
                "order[0][dir]" to "asc",
                "order[0][name]" to "cmm_posts_detail.n_sort",
                "start" to "0",
                "length" to "-1",
                "search[value]" to "",
                "search[regex]" to "false",
                "post_id" to id,
                "only_bookmark" to "false"
            )
        ).parsed<AjaxChapterRoot>()

        return ajaxChapters(response, base, sectionOf(url), bookSlugOf(url))
    }

    private suspend fun chaptersFromAjaxUrl(
        base: String,
        url: String,
        ajaxUrl: String
    ): List<ChapterData> {
        val response = app.get(ajaxUrl).parsed<AjaxChapterRoot>()
        return ajaxChapters(response, base, sectionOf(url), bookSlugOf(url))
    }

    private fun ajaxChapters(
        response: AjaxChapterRoot,
        base: String,
        section: String,
        bookSlug: String
    ): List<ChapterData> {
        return response.data?.mapNotNull { item ->
            val nSort = item.nSort ?: return@mapNotNull null

            val itemTitle = item.title?.trim().orEmpty()
            val rawTitle =
                if (itemTitle.isEmpty()) "Chapter $nSort" else "Ch $nSort. $itemTitle"
            val chapterUrl = "$base/$section/$bookSlug/chapter-$nSort"
            newChapterData(rawTitle, chapterUrl) {
                this.dateOfRelease = item.createdAt ?: item.createdAtBookmark
            }
        } ?: emptyList()
    }

    /**
     * Extrae del <script> de la página la URL real de listChapterDataAjax y le
     * añade los parámetros DataTables estándar (mismo criterio que
     * WebToEpub: no confía en parámetros fijos, sino en los que trae la web).
     */
    private fun ajaxUrlFromScript(document: Document, base: String): String? {
        for (script in document.select("script")) {
            val data = script.data()
            val idx = data.indexOf("listChapterDataAjax")
            if (idx < 0) continue

            // "listChapterDataAjax" empieza en el nombre del endpoint: se retrocede
            // hasta el inicio de la ruta completa ("/ajax/listChapterDataAjax...", o
            // una URL absoluta) buscando el primer delimitador previo.
            var start = idx
            var k = idx
            while (k > 0) {
                val c = data[k - 1]
                if (c.isWhitespace() || c == '"' || c == '\'' || c == '(' ||
                    c == '=' || c == '>' || c == ',' || c == ';' || c == '+'
                ) break
                start = k - 1
                k--
            }
            val ends = listOf(
                data.indexOf('"', start),
                data.indexOf('\'', start),
                data.indexOf(')', start),
            ).filter { it > start }
            val end = ends.minOrNull() ?: data.length
            val fragment = data.substring(start, end.coerceAtMost(data.length)).trim()
            if (fragment.isBlank()) continue

            val full = when {
                fragment.startsWith("http") -> fragment
                fragment.startsWith("/") -> "$base$fragment"
                else -> "$base/$fragment"
            }
            val joiner = if (full.contains('?')) "&" else "?"
            return "$full$joiner$CHAPTER_AJAX_PARAMS"
        }
        return null
    }

    private suspend fun chaptersFromToc(
        bookUrl: String,
        tocDoc: Document
    ): List<ChapterData> {
        val base = baseUrlOf(bookUrl)
        val chapters = parseTocChapters(tocDoc, base).toMutableList()
        val tocUrl = "${bookUrl.trimEnd('/')}/chapters"

        for (pageNumber in tocPageNumbers(tocDoc)) {
            val pageUrl = Uri.parse(tocUrl).buildUpon()
                .appendQueryParameter("page", pageNumber.toString())
                .build().toString()
            try {
                chapters.addAll(parseTocChapters(app.get(pageUrl).document, base))
            } catch (t: Throwable) {
                logError(t)
            }
        }
        return chapters.distinctBy { it.url }
    }

    private fun parseTocChapters(document: Document, base: String): List<ChapterData> {
        return document.select("ul.chapter-list a").mapNotNull { a ->
            val href = a.attr("href")
            if (href.isBlank()) return@mapNotNull null

            val title = a.selectFirst(".chapter-title")?.text()?.trim()
                ?: a.selectFirst("h4")?.text()?.trim()
                ?: a.text().trim().ifBlank { null }
                ?: return@mapNotNull null
            val chapterNo = a.selectFirst(".chapter-no")?.text()?.trim().orEmpty()
            val name = if (chapterNo.isNotEmpty() && !title.lowercase().contains("chapter"))
                "$chapterNo: $title" else title

            // El href suele venir relativo: se resuelve contra el dominio de la
            // página visitada (propio o espejo), no contra mainUrl.
            val absolute = when {
                href.startsWith("http") -> href
                href.startsWith("/") -> "$base$href"
                else -> "$base/$href"
            }
            newChapterData(name, absolute)
        }
    }

    /**
     * Números de página (2..N) del índice: numeración clásica de novelfire
     * (ul.pagination) o el desplegable "Chapter range" de phoenix (100 por página).
     */
    private fun tocPageNumbers(tocDoc: Document): List<Int> {
        val numbers = sortedSetOf<Int>()

        var candidates = tocDoc.select("select[aria-label='Chapter range'] > option")
            .map { it.attr("value") }
        candidates += tocDoc.select("ul.pagination li a").map { it.attr("href") }

        if (candidates.none { it.isNotBlank() }) {
            // Desplegable de rangos con otro aria-label: opciones cuyo value trae ?page=
            candidates = tocDoc.select("option[value*=page]").map { it.attr("value") }
        }

        candidates.forEach { raw ->
            pageNumberFrom(raw)?.let { if (it > 1) numbers.add(it) }
        }
        return numbers.toList()
    }

    private fun pageNumberFrom(raw: String): Int? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        value.toIntOrNull()?.let { return it }
        return runCatching {
            Uri.parse(value).getQueryParameter("page")?.toIntOrNull()
        }.getOrNull()
    }

    suspend fun getRelated(id: String): List<SearchResponse> {
        val url = "$mainUrl/ajax/novelYouMayLike?post_id=$id"
        val document = app.get(url).parsed<RelatedResponse>()
        return Jsoup.parse(document.html).select("li.novel-item").mapNotNull { element ->
            val href = element.selectFirst("a")?.attr("href") ?: return@mapNotNull null
            val title = element.selectFirst("h5")?.text() ?: return@mapNotNull null
            newSearchResponse(
                name = title,
                url = href
            ) {
                posterUrl = fixUrlNull(
                    element.selectFirst("img")?.attr("data-src")
                        ?: element.selectFirst("img")?.attr("src")
                )
            }
        }
    }

    // ------------------------------------------------------------------
    // Contenido del capítulo
    // ------------------------------------------------------------------

    /**
     * URLs donde probar el contenido de un capítulo, por orden de preferencia.
     * Por defecto: primero el espejo (novelfire.net bloquea el contenido con más
     * ganas) y luego el propio dominio como respaldo.
     */
    open fun chapterContentCandidates(url: String): List<String> =
        listOfNotNull(mirrorNovelUrl(url), url).distinct()

    override suspend fun loadHtml(url: String): String? {
        var sawCloudflare = false

        for (candidate in chapterContentCandidates(url)) {
            try {
                val document = app.get(candidate).document
                val content = extractChapterHtml(document)
                if (content != null) return content
                if (looksLikeChallenge(document)) sawCloudflare = true
            } catch (t: Throwable) {
                logError(t)
            }
        }

        if (sawCloudflare) {
            throw CloudflareBlockedException(
                "Cloudflare blocked the chapter on $name. Solve the verification from a page of this provider and try again."
            )
        }
        return null
    }

    private fun looksLikeChallenge(document: Document): Boolean {
        val title = document.title().lowercase()
        return title.contains("just a moment") ||
                title.contains("attention required") ||
                title.contains("checking your browser") ||
                title.contains("un momento")
    }

    private fun extractChapterHtml(document: Document): String? {
        var title = document.selectFirst("span.chapter-title")?.text() ?: ""
        val contentElement = (
                document.selectFirst("div#content")
                    ?: document.selectFirst("div.chapter-content")
                )?.apply {
                    selectFirst("p")?.let { p ->
                        if (normalize(p.text()) == normalize(title)) title = ""
                    }
                    select("img[src*=disable-blocker.jpg]").forEach { it.remove() }
                    // Marcas de agua de la plataforma (reglas de WebToEpub para esta
                    // misma familia de webs): párrafos con clase, <strong> anidado y
                    // bloques <dl> de publicidad.
                    select("p[class]").forEach { p ->
                        if (p.className().isNotBlank()) p.remove()
                    }
                    select("strong").filter { e ->
                        e.parent()?.tagName() == "strong"
                    }.forEach { e -> e.parent()?.remove() }
                    select("div > dl > dt").forEach { dt ->
                        dt.parent()?.parent()?.remove()
                    }
                } ?: return null

        return if (title.isEmpty())
            contentElement.html()
        else
            "<p>$title</p><br>${contentElement.html()}"
    }

    // ------------------------------------------------------------------
    // Reseñas
    // ------------------------------------------------------------------

    companion object {
        /** Dirty, but otherwise we have to update the mainapi too much */
        private val reviewCursor: ConcurrentHashMap<Pair<String, Int>, String> = ConcurrentHashMap()

        /**
         * Parámetros DataTables que WebToEup concatena a la URL del AJAX extraída
         * de la página: pide TODOS los capítulos (length=-1) ordenados por n_sort.
         */
        private const val CHAPTER_AJAX_PARAMS =
            "draw=1&columns[0][data]=title&columns[0][name]=&columns[0][searchable]=true&columns[0][orderable]=false&columns[0][search][value]=&columns[0][search][regex]=false" +
                    "&columns[1][data]=created_at&columns[1][name]=&columns[1][searchable]=true&columns[1][orderable]=true&columns[1][search][value]=&columns[1][search][regex]=false" +
                    "&columns[2][data]=n_sort&columns[2][name]=&columns[2][searchable]=false&columns[2][orderable]=true&columns[2][search][value]=&columns[2][search][regex]=false" +
                    "&order[0][column]=2&order[0][dir]=asc&start=0&length=-1&search[value]=&search[regex]=false"
    }

    override suspend fun loadReviews(url: String, page: Int, data: String?): List<UserReview> {
        val id = data ?: return emptyList()
        val cursor = if (page == 1) {
            ""
        } else {
            reviewCursor[id to page] ?: return emptyList()
        }

        val realUrl = "$mainUrl/comment/show?post_id=$id&chapter_id=&order_by=newest&cursor=$cursor"
        val res = app.get(realUrl).parsed<PostsResponse>()

        if (res.nextCursor.isNotBlank())
            reviewCursor[id to (page + 1)] = res.nextCursor

        val reviews = Jsoup.parse(res.html).select("li:has(.comment-item)")

        return reviews.mapNotNull { r ->
            val header = r.selectFirst("div.comment-header")
            val body = r.selectFirst("div.comment-body")

            val reviewContent = body?.selectFirst(".comment-text")
            val isSpoiler = reviewContent?.attr("data-spoiler") == "1"
            val reviewTxt = reviewContent?.html()

            newReview(reviewTxt ?: return@mapNotNull null) {
                username = header?.selectFirst(".username")?.text()
                date = header?.selectFirst(".post-date")?.text() // Ej: "11h", "1d"
                avatarUrl = fixUrlNull(header?.selectFirst("img.avatar")?.attr("src"))
                containsSpoilers = isSpoiler
            }
        }
    }

    fun normalize(text: String): String {
        return text
            .lowercase()
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace(Regex("[^a-z0-9]"), "")
    }

    // ------------------------------------------------------------------
    // Búsqueda
    // ------------------------------------------------------------------

    override suspend fun search(query: String): List<SearchResponse> {
        val url = "$mainUrl/search/?keyword=${Uri.encode(query.trim()).replace("%20", "+")}&page=1"
        val document = app.get(url).document

        return document.select("ul.novel-list.horizontal.col2.chapters li.novel-item")
            .mapNotNull { element ->
                val a = element.selectFirst("a") ?: return@mapNotNull null
                val title = a.attr("title").takeIf { it.isNotBlank() }?.trim()
                    ?: a.selectFirst("h4")?.text() ?: ""
                val novelUrl = a.attr("href")
                val coverUrl = fixUrlNull(a.selectFirst("img")?.attr("src"))
                newSearchResponse(title, novelUrl) {
                    posterUrl = coverUrl
                }
            }
    }

    // ------------------------------------------------------------------
    // Modelos
    // ------------------------------------------------------------------

    data class RelatedResponse(
        @JsonProperty("html")
        val html: String
    )

    data class PostsResponse(
        @JsonProperty("has_more_pages")
        val hasMore: Boolean,
        @JsonProperty("html")
        val html: String,
        @JsonProperty("next_cursor")
        val nextCursor: String,
    )

    data class AjaxChapterRoot(
        @JsonProperty("data") val data: List<AjaxChapterItem>? = null
    )

    data class AjaxChapterItem(
        @JsonProperty("n_sort") val nSort: Int? = null,
        @JsonProperty("title") val title: String? = null,
        // El AJAX propio devuelve bookmark_created_at; el extraído del script, created_at
        @JsonProperty("created_at") val createdAt: String? = null,
        @JsonProperty("bookmark_created_at") val createdAtBookmark: String? = null
    )
}
