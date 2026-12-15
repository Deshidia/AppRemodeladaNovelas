package com.lagradost.quicknovel.providers

import com.lagradost.quicknovel.HeadMainPageResponse
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.fixUrlNull
import com.lagradost.quicknovel.newSearchResponse
import com.lagradost.quicknovel.newStreamResponse
import com.lagradost.quicknovel.setStatus
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.quicknovel.ErrorLoadingException
import com.lagradost.quicknovel.mvvm.logError
import com.lagradost.quicknovel.UserReview
import com.lagradost.quicknovel.network.WebViewResolver
import com.lagradost.quicknovel.newChapterData
import com.lagradost.quicknovel.newReview
import org.jsoup.Jsoup
import kotlin.collections.map

object FenrirRealProvider : MainAPI() {
    override val name = "FenrirRealm"
    override val mainUrl = "https://fenrirealm.com"
    override val iconId = R.drawable.icon_fenrirealm
    override val hasMainPage = true

    //I don't know why, but this fixes the timeout issue for this provider
    override val rateLimitTime = 3000L
    override val hasReviews = true
    override val usesCloudFlareKiller = true

    override val mainCategories = listOf(
        "All" to "any",
        "Completed" to "completed",
        "Ongoing" to "on-going"
    )
    override val orderBys =
        listOf(
            "Popular" to "popular",
            "Latest" to "latest",
            "Updated" to "updated"
        )
    override val tags = listOf(
        "All" to "0",
        "Action" to "1",
        "Adult" to "2",
        "Adventure" to "3",
        "Comedy" to "4",
        "Drama" to "5",
        "Ecchi" to "6",
        "Fantasy" to "7",
        "Gender Bender" to "8",
        "Harem" to "9",
        "Historical" to "10",
        "Horror" to "11",
        "Josei" to "12",
        "Martial Arts" to "13",
        "Mature" to "14",
        "Mecha" to "15",
        "Mystery" to "16",
        "Psychological" to "17",
        "Romance" to "18",
        "School Life" to "19",
        "Sci-fi" to "20",
        "Seinen" to "21",
        "Shoujo" to "22",
        "Shoujo Ai" to "23",
        "Shounen" to "24",
        "Shounen Ai" to "25",
        "Slice of Life" to "26",
        "Smut" to "27",
        "Sports" to "28",
        "Supernatural" to "29",
        "Tragedy" to "30",
        "Wuxia" to "31",
        "Xianxia" to "32",
        "Xuanhuan" to "33",
        "Yaoi" to "34",
        "Yuri" to "35",
    )

    fun String.getSlugFromUrl() = this.substringAfterLast("/series/")

    override suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?
    ): HeadMainPageResponse {
        val url =
            if (tag != "0") "$mainUrl/api/new/v2/series?page=$page&per_page=12&status=$mainCategory&sort=$orderBy&tags%5B%5D=$tag"
            else "$mainUrl/api/new/v2/series?page=$page&per_page=24&status=$mainCategory&sort=$orderBy"
        val document = app.get(url).parsed<FenrirMainPageResponse>()
        val returnValue = document.data.map { novel ->
            newSearchResponse(
                name = novel.title,
                url = mainUrl + "/series/" + novel.slug
            ) {
                posterUrl = fixUrlNull(novel.cover)
            }

        }
        return HeadMainPageResponse(url, returnValue)
    }

    suspend fun getRelated(url: String): List<SearchResponse> {
        val name = url.substringAfter("/series/").removeSuffix("/")
        val url = "$mainUrl/api/new/v2/series/$name/recommendations?limit=10"
        val document = app.get(url).parsed<FenrirMainPageResponse>()
        return document.data.map { element ->
            val href = "$mainUrl/series/${element.slug}"
            val title = element.title
            newSearchResponse(
                name = title,
                url = href
            ) {
                posterUrl = fixUrlNull(
                    element.cover
                )
            }
        }
    }

    override suspend fun load(url: String): LoadResponse {
        val document = app.get(url).document
        document.select("style, iframe, svg, noscript").remove()//avoid out of memory
        val infoDiv = document.select("div#series-info")
        val slug = url.removeSuffix("/").substringAfterLast("/")
        val chapters = app
            .get("$mainUrl/api/new/v2/series/${url.getSlugFromUrl()}/chapters")
            .parsed<Array<ChapterInf>>()
            .mapNotNull { ch ->
                if (ch.locked.price > 0) null
                else newChapterData(
                    "${ch.name} ${if (ch.title.isNullOrEmpty()) "" else "- ${ch.title}"}",
                    "$mainUrl/series/$slug/${ch.slug}"
                ) {
                    dateOfRelease = ch.updatedAt.split("T")[0]
                }
            }

        val title = infoDiv.selectFirst("h1")?.text() ?: throw Exception("Title not found")
        val script =
            document.select("script").find { it.html().contains("seriesData") }?.html() ?: ""

        return newStreamResponse(title, url, chapters) {
            infoDiv.select(" > div").forEachIndexed { index, inf ->
                when (index) {
                    1 -> {
                        setStatus(inf.selectFirst("span")?.text())
                    }

                    2 -> {
                        this.author = inf.selectFirst("a")?.text()
                    }

                    3 -> {
                        this.tags = infoDiv.select("a").mapNotNull {
                            it.text().trim().takeIf { text -> text.isNotEmpty() }
                        }
                    }
                }
            }
            this.synopsis = document.selectFirst("div.synopsis")?.text()
            this.posterUrl = document.selectFirst("meta[property=og:image]")?.attr("content")
            related = getRelated(url)
            reviewData = Regex("""seriesData:\{id:(\d+)""").find(script)?.groupValues?.get(1)
        }
    }


    override suspend fun loadReviews(url: String, page: Int, data: String?): List<UserReview> {
        val libraryId = data ?: return emptyList()

        val realUrl = "$mainUrl/api/new/v2/comments/series/$libraryId?page=$page&sort=latest"
        val res = app.get(realUrl).parsed<CommentsResponse>()
        return res.data.map { comment ->
            newReview(comment.content) {
                username = comment.user.username
                date = comment.createdAt.split("T").firstOrNull()
                avatarUrl = comment.user.avatar
            }
        }
    }

    /**
     * Script que espera a que el lector web tenga el capítulo real.
     *
     * El sitio desencripta el contenido en el navegador tras una verificación de acceso
     * ("Verifying access…", con read-token por capítulo), parte el texto en fragmentos
     * (content_scheme "fragmented-v2") y coloca bloques de anuncio ENTRE los fragmentos,
     * dentro de div[id^='reader-area-']. Por eso el antiguo selector
     * "div[id^='reader-area-'] > p:nth-child(7)" dejaba de cuadrar en cuanto el séptimo hijo
     * era un anuncio, una ilustración o una nota, y el lector de la app se quedaba vacío
     * o con "Can't load chapter".
     *
     * La lógica replica los estados que vigila el parser oficial de WebToEpub para este
     * sitio: mientras haya reto de Cloudflare, "Verifying access…", "Confirm you're human"
     * o un panel de desbloqueo (data-testid="unlock-*", turnstile) sigue esperando; en cuanto
     * hay contenido real (p/img/blockquote/pre fuera de anuncios y notas al pie, o texto
     * largo sin marcadores de verificación), entrega el HTML interno del lector por
     * NativeAndroid.onElementFound.
     */
    private val CHAPTER_READY_SCRIPT = """
        (function() {
            if (window.__cfHandled) return;
            window.__cfHandled = true;
            var isCloudflarePage = document.querySelector('#challenge-form') ||
                                   document.querySelector('#challenge-running') ||
                                   document.querySelector('#cf-challenge-running') ||
                                   (document.title && document.title.toLowerCase().indexOf('just a moment') >= 0);
            if (!isCloudflarePage) return;
            var cfToken = document.querySelector('[name="cf-turnstile-response"]')?.value
                          || document.querySelector('#cf-chl-widget-multi-token')?.value;
            var submitButton = document.querySelector('#challenge-form button[type="submit"], .antibot-btn-success')
                               || document.querySelector('#challenge-form input[type="submit"]');
            if (cfToken && submitButton) {
                submitButton.click();
                return;
            }
            try {
                if (window.sessionStorage.getItem('__cfReloaded') === '1') return;
            } catch (e) { return; }
            setTimeout(function() {
                var stillChallenged = document.title && document.title.toLowerCase().indexOf('just a moment') >= 0;
                if (!stillChallenged) return;
                try { window.sessionStorage.setItem('__cfReloaded', '1'); } catch (e) { return; }
                location.reload();
            }, 20000);
        })();
        (function() {
            clearInterval(window.__fenrirCheck);
            window.__fenrirCheck = setInterval(function() {
                try {
                    var reader = document.querySelector("div[id^='reader-area-']");
                    if (!reader) return;
                    var text = reader.textContent || '';
                    if (text.indexOf('Verifying access') !== -1) return;
                    if (text.indexOf("Confirm you're human") !== -1) return;
                    if (reader.querySelector("[data-testid^='unlock-'], [data-testid='turnstile-widget']")) return;
                    if (document.querySelector("[role='dialog'][data-state='open'] [data-testid='turnstile-widget']")) return;
                    // Anuncios y notas al pie del sitio no cuentan como contenido del capítulo
                    var inExcluded = function(el) {
                        var node = el;
                        while (node && node !== reader) {
                            var cls = node.className ? String(node.className) : '';
                            if (cls.indexOf('footnotes') !== -1 || cls.indexOf('adsbygoogle') !== -1) return true;
                            if (node.getAttribute) {
                                if (node.getAttribute('role') === 'complementary') return true;
                                if (node.getAttribute('aria-label') === 'Advertisement') return true;
                            }
                            node = node.parentNode;
                        }
                        return false;
                    };
                    var candidates = reader.querySelectorAll('p, img, blockquote, pre');
                    var hasContent = false;
                    for (var i = 0; i < candidates.length; i++) {
                        var el = candidates[i];
                        if (el.getAttribute && el.getAttribute('aria-hidden') === 'true') continue;
                        if (inExcluded(el)) continue;
                        hasContent = true;
                        break;
                    }
                    // Capítulos en texto plano sin etiquetas: suficiente texto también vale
                    if (!hasContent && text.trim().length < 200) return;
                    clearInterval(window.__fenrirCheck);
                    NativeAndroid.onElementFound(reader.innerHTML);
                } catch (e) {}
            }, 1000);
            setTimeout(function() { clearInterval(window.__fenrirCheck); }, 70000);
        })();
    """.trimIndent()

    /**
     * Limpia el HTML del lector: basura técnica, señuelos aria-hidden, paneles de desbloqueo
     * y los bloques de anuncio propios del sitio (bg-ssp) con su envoltorio .my-10.
     */
    private fun cleanChapterHtml(response: String): String? {
        val chapterHtml = Jsoup.parse(response)
        // El script entrega el contenido interno del lector, pero se acepta también el div
        // completo (outerHTML) por si cambia el formato del mensaje en el futuro.
        val reader = chapterHtml.selectFirst("div[id^='reader-area-']") ?: chapterHtml.body()
        reader.select("script, style, iframe, svg, noscript").remove()
        reader.select("[aria-hidden=\"true\"], [aria-label='Advertisement'], [role='complementary']").remove()
        reader.select("[data-testid^='unlock-']").remove()
        reader.select("div.my-10").forEach { wrapper ->
            if (wrapper.select("[id^='bg-ssp']").isNotEmpty()) wrapper.remove()
        }
        reader.select("[id^='bg-ssp']").remove()
        return reader.html().trim().takeIf { it.isNotBlank() }
    }

    override suspend fun loadHtml(url: String): String? {
        //WebView is mandatory because the chapter content is decrypted client-side (dynamic read
        //token per chapter) and requires a real browser environment instead of a plain OkHttp request
        repeat(2) {
            try {
                val response = WebViewResolver(
                    scriptToFinish = CHAPTER_READY_SCRIPT,
                    // Margen extra para la verificación de acceso: puede tardar más de los 30 s
                    // que duraba el sondeo del selector antiguo.
                    timeoutSeconds = 80,
                    // Presentar el WebView como Chrome: cf_clearance la gana CloudflareKiller con un
                    // UA chromeificado y queda ligada a él; con el UA de WebView (marcadores "; wv")
                    // el managed challenge entra en bucle y el capítulo nunca llega a cargar.
                    useChromeUserAgent = true,
                ).getHtml(url)
                return cleanChapterHtml(response ?: throw ErrorLoadingException("Can't load chapter"))
                    ?: throw ErrorLoadingException("Can't load chapter")
            } catch (e: Exception) {
                logError(e)
                // getHtml no borra cookies: entre intentos se conservan cf_clearance y el
                // read-token, así que el segundo intento suele cargar mucho más rápido.
            }
        }
        return null
    }


    override suspend fun search(query: String): List<SearchResponse> {
        val url = "$mainUrl/api/new/v2/series?page=1&per_page=5&search=$query"
        val document = app.get(url).parsed<FenrirMainPageResponse>()

        return document.data.map { novel ->
            val title = novel.title
            val novelUrl = mainUrl + "/series/" + novel.slug
            newSearchResponse(title, novelUrl) {
                posterUrl = fixUrlNull(novel.cover)
            }
        }
    }


    data class FenrirMainPageResponse(
        @JsonProperty("data")
        val data: List<Daum>,
    )

    data class Daum(
        // Novel inf
        @JsonProperty("title")
        val title: String,
        @JsonProperty("slug")
        val slug: String,
        @JsonProperty("cover")
        val cover: String,
    )

    data class ChapterInf(
        @JsonProperty("slug")
        val slug: String,
        @JsonProperty("name")
        val name: String,
        @JsonProperty("title")
        val title: String?,
        @JsonProperty("updated_at")
        val updatedAt: String,
        @JsonProperty("locked")
        val locked: Locked,
    )

    data class Locked(
        @JsonProperty("price")
        val price: Int,
    )

    data class CommentsResponse(
        @JsonProperty("data")
        val data: List<CommentData>
    )

    data class CommentData(
        @JsonProperty("content")
        val content: String,
        @JsonProperty("created_at")
        val createdAt: String,
        @JsonProperty("user")
        val user: CommentUser
    )

    data class CommentUser(
        @JsonProperty("username")
        val username: String,
        @JsonProperty("avatar")
        val avatar: String?
    )

    data class ChapterResponse(
        @JsonProperty("content")
        val content: Any?
    )


}