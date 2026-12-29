package com.lagradost.quicknovel

import androidx.annotation.StringRes
import androidx.annotation.WorkerThread
import com.fasterxml.jackson.annotation.JsonAutoDetect
import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.nicehttp.NiceResponse
import com.lagradost.quicknovel.BookDownloader2Helper.IMPORT_SOURCE
import com.lagradost.quicknovel.BookDownloader2Helper.IMPORT_SOURCE_PDF
import com.lagradost.quicknovel.CommonActivity.activity
import com.lagradost.quicknovel.MainActivity.Companion.app
import com.lagradost.quicknovel.mvvm.logError
import com.lagradost.quicknovel.ui.UiImage
import com.lagradost.quicknovel.ui.img
import com.lagradost.quicknovel.util.CommonHeaders
import com.lagradost.quicknovel.util.DefaultImagesHeaders
import kotlin.math.absoluteValue
import kotlin.math.roundToInt
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import org.jsoup.Jsoup

const val USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/90.0.4430.93 Safari/537.36"

abstract class MainAPI {
    open val name = "NONE"
    open val mainUrl = "NONE"

    open val lang = "en" // ISO_639_1 check SubtitleHelper
    open val chapterLang: String? get() = lang.takeIf { it != "es" }

    open val usesCloudFlareKiller = false
    val app get() = if(!usesCloudFlareKiller) MainActivity.app else MainActivity.appWithInterceptor

    fun fixPosterHeaders(headers: Map<String, String>?): Map<String, String>? {
        return if (usesCloudFlareKiller) (headers ?: emptyMap()) + DefaultImagesHeaders.useCloudflareKillerHeader else headers
    }

    // --- Portado del oficial QuickNovel (actualizacion de providers) ---
    fun cloudflareHeaders(
        waitSelector: String? = null,
        headers: Map<String, String>? = null
    ): Map<String, String> {
        val map = mutableMapOf<String, String>()
        if (headers != null) {
            map.putAll(headers)
        }
        if (usesCloudFlareKiller && map[CommonHeaders.useCloudflareKillerHeader] == null) {
            map[CommonHeaders.useCloudflareKillerHeader] = "true"
        }
        if (waitSelector != null) {
            map[CommonHeaders.cloudflareKillerWaitSelectorHeader] = waitSelector
        }
        return map
    }

    open val rateLimitTime: Long = 0
    val hasRateLimit: Boolean get() = rateLimitTime > 0L
    val rateLimitMutex: Mutex = Mutex()

    /** Instante de la última petición de este proveedor que respetó [rateLimitMutex] ([rateLimitTurn]). */
    private val rateLimitLastAt = java.util.concurrent.atomic.AtomicLong(0L)

    /**
     * (Con [rateLimitMutex] tomado) Espera a que hayan pasado [rateLimitTime] desde la última
     * petición y reserva el turno. La espera va ANTES de la petición: puesta después, el capítulo
     * que alguien está esperando tardaba rateLimitTime de más en aparecer.
     */
    suspend fun rateLimitTurn(now: Long = System.currentTimeMillis()) {
        val wait = rateLimitLastAt.get() + rateLimitTime - now
        if (wait > 0) delay(wait)
        rateLimitLastAt.set(now + wait.coerceAtLeast(0L))
    }

    /**
     * El sitio banea la IP si le llegan varios capítulos seguidos en pocos segundos (FuckNovelpia:
     * «IP Address Restricted · anti-scraping») o limita las peticiones (NovelUpdates, error 1015).
     * El lector entonces sólo descarga el capítulo actual, y el vecino se pide cuando la persona
     * llega al borde del que lee: una petición por capítulo, al ritmo de la lectura.
     */
    open val restrictsBulkChapterRequests: Boolean = false

    // DECLARE HAS ACCESS TO MAIN PAGE INFORMATION
    open val hasMainPage = false

    open val mainCategories: List<Pair<String, String>> = listOf()
    open val orderBys: List<Pair<String, String>> = listOf()
    open val tags: List<Pair<String, String>> = listOf()

    open val iconId: Int? = null
    open val iconBackgroundId: Int = R.color.primaryGrayBackground

    open suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?,
    ): HeadMainPageResponse {
        throw NotImplementedError()
    }

    open val hasReviews: Boolean = false
    open suspend fun loadReviews(
        url: String,
        page: Int,
        data: String?,
    ): List<UserReview> {
        throw NotImplementedError()
    }

    open suspend fun search(query: String): List<SearchResponse>? {
        throw NotImplementedError()
    }

    /**
     * Filtros de búsqueda que ofrece el proveedor (género, orden...), usados por sus propios
     * desplegables ([pageFilterGroups]) y por [search] (con filtros) como `clave -> valores`.
     * La pantalla de búsqueda no muestra filtros por proveedor: no están estandarizados entre
     * ellos, y ahí se piden todos los resultados.
     */
    open val searchFilters: List<SearchFilter> = emptyList()

    /**
     * Opciones de un filtro con [SearchFilter.lazyOptions] (listas largas que se descargan de la web,
     * p. ej. las etiquetas). Por defecto devuelve las opciones fijas del filtro.
     */
    open suspend fun loadSearchFilterOptions(filter: SearchFilter): List<SearchFilterOption> =
        filter.options

    /**
     * Búsqueda con filtros. [query] puede estar vacío (solo filtros). Los proveedores sin filtros
     * ignoran [filters] y se comportan como [search].
     */
    open suspend fun search(
        query: String,
        filters: Map<String, List<String>>
    ): List<SearchResponse>? = search(query)

    /**
     * Desplegables de la pestaña de inicio del proveedor, como los de [mainCategories]/
     * [orderBys]/[tags], pero para filtros que no caben en esos tres (varios valores, incluir
     * y excluir...). Cada [PageFilterGroup] es un desplegable; al cambiarlo se recarga la
     * pestaña con [loadMainPage] (con filtros) y la búsqueda de la pestaña los pasa a
     * [search] (con filtros). Vacío = la pestaña no enseña desplegables nuevos.
     */
    open val pageFilterGroups: List<PageFilterGroup> = emptyList()

    /**
     * Página de inicio con los valores de [pageFilterGroups] (`clave -> valores`). Solo se
     * llama con algún valor elegido; sin filtros se usa la [loadMainPage] de siempre. El
     * valor por defecto ignora los filtros (proveedores que no los soportan).
     */
    open suspend fun loadMainPage(
        page: Int,
        filters: Map<String, List<String>>
    ): HeadMainPageResponse = loadMainPage(page, null, null, null)

    /**
     * Obras de un autor dentro del proveedor. [authorUrl] es la URL que el propio
     * proveedor puso en [LoadResponse.authorUrl] (la página/búsqueda de autor de su web);
     * solo se llama con URLs que el proveedor entregó, nunca construidas desde fuera.
     * null = el proveedor no sabe listar las obras de un autor.
     */
    open suspend fun searchByAuthor(authorUrl: String): List<SearchResponse>? = null

    open suspend fun load(url: String): LoadResponse? {
        throw NotImplementedError()
    }

    open suspend fun loadHtml(url: String): String? {
        throw NotImplementedError()
    }

    /**
     * Igual que [loadHtml], pero garantizando que la página se descarga de nuevo (el usuario ha
     * pulsado "Recargar capítulo"). Los proveedores que guardan páginas en caché deben
     * sobrescribirla para saltarse esa caché; el resto no necesita hacer nada.
     */
    open suspend fun reloadHtml(url: String): String? = loadHtml(url)

    /*open suspend fun loadEpub(link: DownloadLinkType): ByteArray {
        if (link is DownloadLink) {
            return MainActivity.app.get(
                link.link,
                headers = link.headers,
                referer = link.referer,
                params = link.params,
                cookies = link.cookies
            ).body.byteStream().readBytes()
        } else {
            throw NotImplementedError()
        }
    }*/
}

enum class SearchFilterType {
    /** Una opción de una lista (o ninguna). */
    SINGLE,

    /** Varias opciones de una lista. */
    MULTI,

    /** Un número (admite decimales), opcionalmente con operador mín./máx. */
    NUMBER,

    /** Una fecha en texto (mm/dd/aaaa), opcionalmente con operador mín./máx. */
    DATE,
}

data class SearchFilterOption(val label: String, val value: String)

/**
 * @param key clave con la que se entrega el valor a [MainAPI.search]
 * @param operatorKey (solo NUMBER/DATE) clave en la que se entrega el operador "min" o "max"
 * @param defaultOperator operador que se usa si el usuario no elige ninguno
 * @param lazyOptions las opciones se piden con [MainAPI.loadSearchFilterOptions]
 * @param emptyLabel texto de "sin elegir" si no debe ser el genérico (p. ej. "And (por defecto)")
 * @param defaultValue valor que el proveedor aplica cuando el filtro no se ha elegido
 * (p. ej. Ranobes: «month» en el rango y «views» en el orden); quien pinta los filtros lo
 * usa para marcar como activo el item que de verdad está viéndose, no el primero de la lista.
 */
data class SearchFilter(
    val key: String,
    val label: String,
    val type: SearchFilterType,
    val options: List<SearchFilterOption> = emptyList(),
    val operatorKey: String? = null,
    val defaultOperator: String = "min",
    val lazyOptions: Boolean = false,
    val emptyLabel: String? = null,
    val defaultValue: String? = null,
)

/**
 * Un desplegable de la pestaña de inicio. Agrupa uno o varios [SearchFilter] relacionados
 * bajo una etiqueta: p. ej. un desplegable "Géneros" que maneja incluir, excluir y cómo
 * combinar. Con un solo filtro es un desplegable simple como los de siempre.
 */
data class PageFilterGroup(
    val label: String,
    val filters: List<SearchFilter>,
)

open class ErrorLoadingException(message: String? = null) : Exception(message)

/**
 * Bloqueo duro de Cloudflare: reintentar en segundos no cambia el resultado (la petición directa
 * sigue rechazada y el desafío del WebView sigue sin resolverse) y el mensaje específico es el
 * que tiene que ver la persona en el lector, en lugar del genérico "Error loading chapter".
 * [APIRepository.loadHtml] la relanza en vez de convertirla en `null`, que es como se pierde
 * la causa hoy; el lector la muestra tal cual vía `safeApiCall`.
 */
class CloudflareBlockedException(message: String) : ErrorLoadingException(message)

/**
 * El SITIO rechaza a esta conexión con una página suya (el "403 — IP Address Restricted" de
 * FuckNovelpia, por uso automatizado o VPN compartido). No es un desafío de Cloudflare: ni el
 * navegador ni una ventana lo quitan, y reintentar en segundos tampoco. Como
 * [CloudflareBlockedException], [APIRepository.loadHtml] la relanza para que el lector enseñe la
 * causa en vez del genérico "Error loading chapter".
 */
class SiteRejectedException(message: String) : ErrorLoadingException(message)

fun MainAPI.fixUrlNull(url: String?): String? {
    if (url.isNullOrEmpty()) {
        return null
    }
    return fixUrl(url)
}

fun MainAPI.fixUrl(url: String): String {
    if (url.startsWith("http")) {
        return url
    }

    val startsWithNoHttp = url.startsWith("//")
    if (startsWithNoHttp) {
        return "https:$url"
    } else {
        if (url.startsWith('/')) {
            return mainUrl + url
        }
        return "$mainUrl/$url"
    }
}

//\.([A-z]) instead of \.([^-\s]) to preserve numbers like 17.4
val String?.textClean: String?
    get() = (this
        ?.replace(
            "\\.([A-z]|\\+)".toRegex(),
            "$1"
        ) //\.([^-\s]) BECAUSE + COMES AFTER YOU HAVE TO ADD \+ for stuff like shapes.h.i.+fted
        ?.replace("\\+([A-z])".toRegex(), "$1") //\+([^-\s])
            )

fun stripHtml(
    txt: String,
    chapterName: String? = null,
    chapterIndex: Int? = null,
    stripAuthorNotes: Boolean
): String {
    val document = Jsoup.parse(txt)
    try {
        if(stripAuthorNotes) {
            document.select("div.qnauthornotecontainer").remove()
        }
        if (chapterName != null && chapterIndex != null) {
            for (a in document.allElements) {
                if (a != null && a.hasText() &&
                    (a.text() == chapterName || (a.tagName() == "h3" && a.text()
                        .startsWith("Chapter ${chapterIndex + 1}")))
                ) { // IDK, SOME MIGHT PREFER THIS SETTING??
                    a.remove() // THIS REMOVES THE TITLE
                    break
                }
            }
        }
    } catch (e: Exception) {
        logError(e)
    }

    return document.html()
        .replace(
            "<p>.*<strong>Translator:.*?Editor:.*>".toRegex(),
            ""
        ) // FUCK THIS, LEGIT IN EVERY CHAPTER
        .replace("<.*?Translator:.*?Editor:.*?>".toRegex(), "") // FUCK THIS, LEGIT IN EVERY CHAPTER

}

data class HomePageList(
    val name: String,
    val list: List<SearchResponse>
)

data class HeadMainPageResponse(
    val url: String,
    val list: List<SearchResponse>,
)

data class UserReview(
    var review: String,
    var title: String? = null,
    var username: String? = null,
    var avatarUrl: String? = null,
    var rating: Int? = null,
    var ratings: List<Pair<Int, String>>? = null,
    var date: String? = null,
    var avatarHeaders: Map<String, String>? = null,
    var containsSpoilers: Boolean = false,
) {
    // Alias para el código antiguo (ReviewAdapter del fork)
    val reviewTitle: String? get() = title
    val reviewDate: String? get() = date

    // --- Portado del oficial QuickNovel (actualizacion de providers) ---
    var score get() = Score.fromOld(this.rating)
        set(value) {
            this.rating = value?.toOld()
        }
    var scores get() = ratings?.map { (score, text) -> Score.fromOld(score) to text }
        set(value) { ratings = value?.map { (score, text) -> score!!.toOld() to text } }
}
/*
data class MainPageResponse(
    val name: String,
    val url: String,
    val posterUrl: String?,
    val rating: Int?,
    val latestChapter: String?,
    val apiName: String,
    val tags: ArrayList<String>,
)*/

data class SearchResponse(
    val name: String,
    val url: String,
    var posterUrl: String? = null,
    var rating: Int? = null,
    var latestChapter: String? = null,
    val apiName: String,
    var posterHeaders: Map<String, String>? = null
) {
    val image get() = img(posterUrl, posterHeaders)

    // --- Portado del oficial QuickNovel (actualizacion de providers) ---
    var synopsis: String? = null
    var slopStatus: SlopStatus? = null
    var genre: List<String>? = null
    var tags: List<String>? = null
    var contentWarnings: List<String>? = null

    var score get() = Score.fromOld(this.rating)
        set(value) {
            this.rating = value?.toOld()
        }
}

fun MainAPI.newSearchResponse(
    name: String,
    url: String,
    fix: Boolean = true,
    initializer: SearchResponse.() -> Unit = { },
): SearchResponse {
    val builder = SearchResponse(
        name = name,
        url = if (fix) fixUrl(url) else url,
        apiName = this.name
    )
    builder.initializer()
    builder.posterHeaders = fixPosterHeaders(builder.posterHeaders)
    return builder
}

fun MainAPI.newReview(
    content: String,
    fix: Boolean = true,
    initializer: UserReview.() -> Unit = { },
): UserReview {
    val builder = UserReview(
        review = content
    )
    builder.initializer()
    if (fix) {
        builder.avatarUrl = fixUrlNull(builder.avatarUrl)
    }
    builder.avatarHeaders = fixPosterHeaders(builder.avatarHeaders)
    return builder
}

enum class ReleaseStatus(@StringRes val resource: Int) {
    Ongoing(R.string.ongoing),
    Completed(R.string.completed),
    Paused(R.string.paused),
    Dropped(R.string.dropped),
    Stubbed(R.string.stubbed),
}

fun LoadResponse.setStatus(status: String?): Boolean {
    if (status == null) {
        return false
    }
    this.status = when (status.lowercase().trim()) {
        "ongoing", "on-going", "on_going", "releasing" -> ReleaseStatus.Ongoing
        "completed", "complete", "done" -> ReleaseStatus.Completed
        "hiatus", "paused", "pause" -> ReleaseStatus.Paused
        "dropped", "drop" -> ReleaseStatus.Dropped
        "stub", "stubbed" -> ReleaseStatus.Stubbed
        else -> return false
    }
    return true
}

interface LoadResponse {
    val url: String
    var name: String

    /**
     * Título tal y como lo publica la fuente, guardado por [APIRepository] justo antes de
     * traducir [name] al español. Es null si no se tradujo (la fuente ya está en español o la
     * traducción falló); en ese caso [name] ya es el título original. Usa [untranslatedName].
     */
    var originalName: String?
    var author: String?

    /**
     * URL dentro del proveedor con las obras del autor ([author]): la página de autor
     * o la búsqueda por autor que el propio sitio enlaza en su ficha. Null si la fuente
     * no da ese enlace; en ese caso la línea de autor de la ficha no es clicable.
     * Se resuelve con [MainAPI.searchByAuthor].
     */
    var authorUrl: String?

    /**
     * Nombres alternativos de la novela que la propia fuente publica en su ficha (los
     * "Associated Names" de NovelUpdates). Null o vacío = la fuente no los da; en ese
     * caso la ficha no muestra nada y "Autor:" no se puede pulsar para enseñarlos.
     */
    var alternativeNames: List<String>?
    var posterUrl: String?

    //RATING IS FROM 0-1000
    var rating: Int?
    var peopleVoted: Int?
    var views: Int?
    var synopsis: String?
    var tags: List<String>?
    var status: ReleaseStatus? // 0 = null - implemented but not found, 1 = Ongoing, 2 = Complete, 3 = Pause/HIATUS, 4 = Dropped
    var posterHeaders: Map<String, String>?

    val image: UiImage? get() = img(url = posterUrl, headers = posterHeaders)
    val apiName: String
    var related: List<SearchResponse>?
    var reviewData: String?

    val isImported: Boolean get() = (apiName == IMPORT_SOURCE || apiName == IMPORT_SOURCE_PDF)

    // --- Portado del oficial QuickNovel (actualizacion de providers) ---
    var genre: List<String>?
    var contentWarnings: List<String>?
    var slopStatus: SlopStatus?

    var score get() = Score.fromOld(this.rating)
        set(value) {
            this.rating = value?.toOld()
        }

    fun downloadImage(): UiImage? {
        val act = activity
        val bitmap = BookDownloader2Helper.getCachedBitmap(act, apiName, author, name)

        return if (bitmap == null) {
            img(url = posterUrl, headers = posterHeaders)
        } else {
            UiImage.Bitmap(bitmap)
        }
    }
}

/** Título sin traducir (el de la fuente). Si no se tradujo, es simplemente [LoadResponse.name]. */
val LoadResponse.untranslatedName: String
    get() = originalName?.takeIf { it.isNotBlank() } ?: name

data class StreamResponse(
    override val url: String,
    override var name: String,
    val data: List<ChapterData>,
    override val apiName: String,
    override var author: String? = null,
    override var authorUrl: String? = null,
    override var alternativeNames: List<String>? = null,
    override var posterUrl: String? = null,
    override var rating: Int? = null,
    override var peopleVoted: Int? = null,
    override var views: Int? = null,
    override var synopsis: String? = null,
    override var tags: List<String>? = null,
    override var status: ReleaseStatus? = null,
    override var posterHeaders: Map<String, String>? = null,
    var nextChapter: ChapterData? = null,
    override var related: List<SearchResponse>? = null,
    override var reviewData: String? = null,
    /**
     * EPUB que el propio sitio ofrece para esta novela (fichas raw de FuckNovelpia).
     * Si no es null, "Descargar" baja ese EPUB (descifrando el ZIP si trae
     * contraseña) en vez de descargar capítulo a capítulo; leer online sigue
     * usando [data]. Genera el mismo id de descarga que la ficha (el id depende
     * de apiName+autor+título, no del tipo de respuesta).
     */
    var epubDownloadLink: DownloadLink? = null,
    override var genre: List<String>? = null,
    override var contentWarnings: List<String>? = null,
    override var slopStatus: SlopStatus? = null,
) : LoadResponse {
    /**
     * Traducción de los nombres de capítulo, que [APIRepository.load] hace en segundo plano
     * (modificando `ChapterData.name` en el hilo principal). Vale `true` al terminar si se tradujo.
     * Null si no hay nada que traducir.
     */
    @get:JsonIgnore
    var chapterNamesTranslation: Deferred<Boolean>? = null

    override var originalName: String? = null
}

suspend fun MainAPI.newStreamResponse(
    name: String,
    url: String,
    data: List<ChapterData>,
    fix: Boolean = true,
    initializer: suspend StreamResponse.() -> Unit = { },
): StreamResponse {
    val builder = StreamResponse(
        name = name,
        url = if (fix) fixUrl(url) else url,
        apiName = this.name,
        data = data
    )
    builder.initializer()
    builder.posterHeaders = fixPosterHeaders(builder.posterHeaders)

    return builder
}

data class DownloadLink(
    override val url: String,
    override val name: String,
    val referer: String? = null,
    val headers: Map<String, String> = mapOf(),
    val params: Map<String, String> = mapOf(),
    val cookies: Map<String, String> = mapOf(),
    /// used for sorting, here you input the approx download speed in kb/s
    val kbPerSec: Long = 1,
    /** Si la descarga es un ZIP que contiene un EPUB cifrado (ZipCrypto), la
     * contraseña para descifrarlo: el archivo guardado en Descargas será el EPUB
     * ya descifrado. Null para descargas normales. */
    val zipPassword: String? = null,
) : DownloadLinkType

data class DownloadExtractLink(
    override val url: String,
    override val name: String,
    val referer: String? = null,
    val headers: Map<String, String> = mapOf(),
    val params: Map<String, String> = mapOf(),
    val cookies: Map<String, String> = mapOf(),
) : DownloadLinkType

fun makeLinkSafe(url: String): String {
    return url.replace("http://", "https://")
}

@WorkerThread
suspend fun DownloadExtractLink.get(): NiceResponse {
    return app.get(makeLinkSafe(url), headers, referer, params, cookies)
}

@WorkerThread
suspend fun DownloadLink.get(): NiceResponse {
    return app.get(makeLinkSafe(url), headers, referer, params, cookies)
}

interface DownloadLinkType {
    val url: String
    val name: String
}

data class EpubResponse(
    override val url: String,
    override var name: String,
    override var author: String? = null,
    override var authorUrl: String? = null,
    override var alternativeNames: List<String>? = null,
    override var posterUrl: String? = null,
    override var rating: Int? = null,
    override var peopleVoted: Int? = null,
    override var views: Int? = null,
    override var synopsis: String? = null,
    override var tags: List<String>? = null,
    override var status: ReleaseStatus? = null,
    override var posterHeaders: Map<String, String>? = null,
    var downloadLinks: List<DownloadLink>,
    var downloadExtractLinks: List<DownloadExtractLink>,
    override val apiName: String,
    override var related: List<SearchResponse>? = null,
    override var reviewData: String? = null,
    override var genre: List<String>? = null,
    override var contentWarnings: List<String>? = null,
    override var slopStatus: SlopStatus? = null
) : LoadResponse {
    override var originalName: String? = null
}

suspend fun MainAPI.newEpubResponse(
    name: String,
    url: String,
    links: List<DownloadLinkType>,
    fix: Boolean = true,
    initializer: suspend EpubResponse.() -> Unit = { },
): EpubResponse {
    val builder = EpubResponse(
        name = name,
        url = if (fix) fixUrl(url) else url,
        apiName = this.name,
        downloadLinks = links.filterIsInstance<DownloadLink>().toList(),
        downloadExtractLinks = links.filterIsInstance<DownloadExtractLink>().toList()
    )
    builder.initializer()
    builder.posterHeaders = fixPosterHeaders(builder.posterHeaders)

    return builder
}

data class ChapterData(
    var name: String,
    val url: String,
    var dateOfRelease: String? = null,
    val views: Int? = null,
    //val regerer: String? = null
    //val index : Int,
)


fun MainAPI.newChapterData(
    name: String,
    url: String,
    fix: Boolean = true,
    initializer: ChapterData.() -> Unit = { },
): ChapterData {
    val builder = ChapterData(name = name, url = if (fix) fixUrl(url) else url)
    builder.initializer()

    return builder
}

// ==== Portado del oficial QuickNovel (actualizacion de providers) ====

enum class SlopStatus {
    Human,
    AiAssisted,
    AiGenerated,
}

/**
 * This is the primary way to store score/rating. Use Score.from or Score.from10 to parse the score
 * as it does not have a public constructor. Use toInt/toFloat to get back the score.
 *
 * Internally it stores it as an int up to 10^9 to represent up to 10 significant digits. So think
 * of this as a decimal class specifically for ratings.
 * */
@JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.ANY)
@JvmInline
@Suppress("UNUSED")
value class Score private constructor(
    /** Decimal between [0, 10^9] representing the min score and max score respectively */
    @JsonProperty("data") private val data: Int,
) {
    /*@Deprecated(
        "toOld() is deprecated. Use other Score methods instead.",
        level = DeprecationLevel.ERROR
    )*/
    fun toOld(): Int = toInt(1000)

    fun toByte(maxScore: Int): Byte = toLong(maxScore).toByte()

    fun toInt(maxScore: Int = 10): Int = toLong(maxScore).toInt()

    fun toLong(maxScore: Int = 10): Long = (data.toLong() * maxScore.toLong()) / MAX.toLong()

    fun toFloat(maxScore: Int = 10): Float =
        (data.toFloat() / MAX.toFloat()) * maxScore.toFloat()

    fun toDouble(maxScore: Int = 10): Double =
        (data.toDouble() / MAX.toDouble()) * maxScore.toDouble()

    override fun toString(): String = this.toString(10)

    /** Formats the rating to a human-readable format (with no rounding)
     *
     * However, it may also return null if the score is less than the minimum score,
     * this is to avoid 0.0/10.0 in case of default = 0
     * */
    @Throws(IllegalArgumentException::class)
    fun toStringNull(
        minScore: Double,
        maxScore: Int,
        decimals: Int = 1,
        removeTrailingZeros: Boolean = true,
        decimalChar: Char = '.'
    ): String? {
        if (toDouble() < minScore) return null
        return toString(maxScore, decimals, removeTrailingZeros, decimalChar)
    }

    /** Formats the rating to a human-readable format (with no rounding) */
    @Throws(IllegalArgumentException::class)
    fun toString(
        maxScore: Int,
        decimals: Int = 1,
        removeTrailingZeros: Boolean = true,
        decimalChar: Char = '.'
    ): String {
        require(maxScore in 1..1000) {
            "maxScore ∈ [1,1000]"
        }
        require(decimals in 0..MAX_ZEROS) {
            "decimals ∈ [0,$MAX_ZEROS]"
        }
        var number = data.toLong() * maxScore.toLong()
        val chars = CharArray(MAX_ZEROS + 6)

        for (i in chars.indices) {
            chars[i] = (number % 10L).toInt().digitToChar()
            number /= 10L
        }

        var trailingZeros = MAX_ZEROS - decimals
        for (i in (MAX_ZEROS - decimals) until chars.size) {
            if (chars[i] != '0') {
                break
            }
            trailingZeros += 1
        }

        var leadingZeros = 0
        for (i in chars.indices.reversed()) {
            if (chars[i] != '0') {
                break
            }
            leadingZeros += 1
        }

        val stringBuilder = StringBuilder()
        for (i in maxOf(MAX_ZEROS, (chars.size - leadingZeros - 1)) downTo MAX_ZEROS) {
            stringBuilder.append(chars[i])
        }

        val end = if (removeTrailingZeros) {
            maxOf(MAX_ZEROS - decimals, trailingZeros)
        } else {
            MAX_ZEROS - decimals
        }

        if (end <= MAX_ZEROS - 1) {
            stringBuilder.append(decimalChar)
            for (i in MAX_ZEROS - 1 downTo end) {
                stringBuilder.append(chars[i])
            }
        }

        return stringBuilder.toString()
    }

    companion object {
        const val MAX: Int = 1000_000_000
        //const val MIN: Int = 0
        const val MAX_ZEROS: Int = 9
        //private const val TAG: String = "Score"

        /*@Deprecated(
            "Score.fromOld is deprecated. Use other Score.from* methods instead.",
            level = DeprecationLevel.ERROR
        )*/
        fun fromOld(value: Int?): Score? {
            if (value == null) return null
            if (value !in 0..1000) {
                //Log.w(TAG, "old: $value ∉ [0, 1000]")
                return null
            }
            return Score(value * 1_000_000)
        }

        /** `value ∈ [0, maxScore]` */
        fun from(value: Int?, maxScore: Int): Score? {
            if (value == null) {
                return null
            }
            if (value !in 0..maxScore) {
                //Log.w(TAG, "fromInt: $value ∉ [0, $maxScore]")
                return null
            }
            return Score((MAX / maxScore) * value)
        }

        /** `value ∈ [0.0, maxScore]` */
        fun from(value: Double?, maxScore: Int): Score? {
            if (value == null) {
                return null
            }
            if (value < 0.0 || value > maxScore) {
                //Log.w(TAG, "fromDouble: $value ∉ [0.0, $maxScore]")
                return null
            }
            return Score(((MAX / maxScore).toDouble() * value).roundToInt())
        }

        /** `value ∈ [0.0f, maxScore]` */
        fun from(value: Float?, maxScore: Int): Score? {
            if (value == null) {
                return null
            }
            if (value < 0.0 || value > maxScore) {
                //Log.w(TAG, "fromFloat: $value ∉ [0.0f, $maxScore]")
                return null
            }
            return Score(((MAX / maxScore).toFloat() * value).roundToInt())
        }

        /** `value ∈ ["0.0", maxScore]` */
        fun from(value: String?, maxScore: Int): Score? =
            from(value?.trim()?.toDoubleOrNull()?.absoluteValue, maxScore)

        /** `value ∈ [0, 5]` */
        fun from5(value: Int?): Score? = from(value, 5)

        /** `value ∈ [0, 10]` */
        fun from10(value: Int?): Score? = from(value, 10)

        /** `value ∈ [0, 100]` */
        fun from100(value: Int?): Score? = from(value, 100)

        /** `value ∈ [0.0, 5.0]` */
        fun from5(value: Double?): Score? = from(value, 5)

        /** `value ∈ [0.0, 10.0]` */
        fun from10(value: Double?): Score? = from(value, 10)

        /** `value ∈ [0.0, 100.0]` */
        fun from100(value: Double?): Score? = from(value, 100)

        /** `value ∈ [0.0f, 5.0f]` */
        fun from5(value: Float?): Score? = from(value, 5)

        /** `value ∈ [0.0f, 10.0f]` */
        fun from10(value: Float?): Score? = from(value, 10)

        /** `value ∈ [0.0f, 100.0f]` */
        fun from100(value: Float?): Score? = from(value, 100)

        /** `value ∈ ["0.0", "5.0"]` */
        fun from5(value: String?): Score? = from(value, 5)

        /** `value ∈ ["0.0", "10.0"]` */
        fun from10(value: String?): Score? = from(value, 10)

        /** `value ∈ ["0.0", "100.0"]` */
        fun from100(value: String?): Score? = from(value, 100)
    }
}
