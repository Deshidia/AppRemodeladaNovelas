package com.lagradost.quicknovel

import com.lagradost.quicknovel.mvvm.Resource
import com.lagradost.quicknovel.mvvm.logError
import com.lagradost.quicknovel.mvvm.safeApiCall
import com.lagradost.quicknovel.util.Coroutines.threadSafeListOf
import com.lagradost.quicknovel.util.GoogleTranslateOnline
import com.lagradost.quicknovel.util.NovelTitleCache
import com.lagradost.quicknovel.util.chooseStableTitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jsoup.Jsoup

data class OnGoingSearch(
    val apiName: String,
    val data: Resource<List<SearchResponse>>
)

// This function is somewhat like preParseHtml
private fun String?.removeAds(): String? {
    if (this.isNullOrBlank()) return null
    return try {
        val document = Jsoup.parse(this)
        //document.select("style").remove() // Style might be good, but is removed in the internal reader
        document.select("small.ads-title").remove()
        document.select("script").remove()
        document.select("iframe").remove()
        document.select(".adsbygoogle").remove()

        // Remove aside https://html.spec.whatwg.org/multipage/sections.html#the-aside-element?
        // https://stackoverflow.com/questions/14384431/html-element-for-ad

        document.html()
    } catch (t : Throwable) {
        logError(t)
        this
    }
}

class APIRepository(val api: MainAPI) {
    val unixTime: Long
        get() = System.currentTimeMillis() / 1000L

    companion object {
        var providersActive = HashSet<String>()

        data class SavedLoadResponse(
            val unixTime: Long,
            val response: LoadResponse,
            val hash: Pair<String, String>
        )

        private val cache = threadSafeListOf<SavedLoadResponse>()
        private var cacheIndex: Int = 0
        const val cacheSize = 20

        // 10min cache time should be plenty per session without fucking up anything for the user with outdated data
        const val cacheTimeSec: Int = 60 * 10

        // Peticiones simultáneas a Google Translate. Los metadatos son 1-2 trozos; los nombres de
        // capítulo pueden ser decenas, por eso se hacen en paralelo (y fuera de la ficha).
        private const val METADATA_TRANSLATION_PARALLELISM = 3

        // Tope de espera para traducir sinopsis y etiquetas al abrir una ficha.
        private const val METADATA_TRANSLATION_TIMEOUT_MS = 8_000L
        private const val CHAPTER_TRANSLATION_PARALLELISM = 4

        // Scope de aplicación: la traducción de capítulos sigue aunque se cierre la ficha, así
        // queda ya traducida en la caché si se vuelve a abrir.
        private val translationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    val name: String get() = api.name
    val mainUrl: String get() = api.mainUrl
    val hasReviews: Boolean get() = api.hasReviews
    val rateLimitTime: Long get() = api.rateLimitTime
    val hasMainPage: Boolean get() = api.hasMainPage

    val iconId: Int? get() = api.iconId
    val iconBackgroundId: Int get() = api.iconBackgroundId
    val mainCategories: List<Pair<String, String>> get() = api.mainCategories
    val orderBys: List<Pair<String, String>> get() = api.orderBys
    val tags: List<Pair<String, String>> get() = api.tags
    val pageFilterGroups: List<PageFilterGroup> get() = api.pageFilterGroups


    /**
     * @param awaitChapterTranslation si es `false`, no se espera a que se traduzcan los nombres de
     * capítulo: la ficha se devuelve en cuanto está lista y la traducción continúa en segundo plano
     * (ver [StreamResponse.chapterNamesTranslation]). Con `true` (por defecto) el resultado ya
     * trae los capítulos traducidos, como antes.
     */
    suspend fun load(
        url: String,
        allowCache: Boolean = true,
        awaitChapterTranslation: Boolean = true,
    ): Resource<LoadResponse> {
        val result = safeApiCall {
            val fixedUrl = api.fixUrl(url)
            val lookingForHash = api.name to fixedUrl

            // La caché se mira ANTES del rate limit: lo ya cargado no tiene que hacer cola
            if (allowCache) {
                synchronized(cache) {
                    for (item in cache) {
                        // 10 min save
                        if (item.hash == lookingForHash && (unixTime - item.unixTime) < cacheTimeSec) {
                            return@safeApiCall item.response
                        }
                    }
                }
            }

            // Fuera del try: si se cancela mientras espera, no debe liberar un mutex ajeno
            if (api.hasRateLimit) {
                api.rateLimitMutex.lock()
            }
            try {
                api.load(fixedUrl)?.also { response ->
                    // Título, sinopsis y etiquetas: una petición pequeña y necesaria ya, porque el
                    // título traducido forma parte del id de la novela.
                    translateMetadata(response, fixedUrl)

                    // Los nombres de capítulo pueden ser miles: se traducen aparte, sin bloquear.
                    (response as? StreamResponse)?.let { stream ->
                        stream.chapterNamesTranslation = startChapterTranslation(stream)
                    }

                    // Remove all blank tags as early as possible
                    val add = SavedLoadResponse(unixTime, response, lookingForHash)
                    if (allowCache) {
                        synchronized(cache) {
                            if (cache.size > cacheSize) {
                                cache[cacheIndex] = add // rolling cache
                                cacheIndex = (cacheIndex + 1) % cacheSize
                            } else {
                                cache.add(add)
                            }
                        }
                    }
                } ?: throw ErrorLoadingException("No data")
            } finally {
                if (api.hasRateLimit) {
                    api.rateLimitMutex.unlock()
                }
            }
        }

        if (awaitChapterTranslation && result is Resource.Success) {
            (result.value as? StreamResponse)?.chapterNamesTranslation?.await()
        }
        return result
    }

    /**
     * Traduce título, sinopsis y etiquetas al español (si la fuente no está ya en español).
     *
     * El título NO se re-traduce en cada carga: la primera vez que se traduce se congela en
     * [NovelTitleCache] y a partir de entonces se reutiliza siempre. El nombre de la novela es la
     * clave de todo su estado (progreso de lectura, reglas "Sustituir", subrayado, id, fichero
     * EPUB de descargas...): si la llamada a Google fallara un día (rate limit, red...), volver al
     * título original cambiaría esa identidad y el usuario vería su novela "reiniciada" (capítulo
     * antiguo y "Sustituir" vacío) hasta que la traducción volviera a funcionar.
     */
    private suspend fun translateMetadata(response: LoadResponse, fixedUrl: String) {
        if (api.lang == "es") return

        // El título traducido forma parte del id de la novela y es lo que se muestra, pero para
        // buscarla en otros proveedores hace falta el original: se guarda antes de pisarlo.
        if (response.originalName == null) {
            response.originalName = response.name
        }

        // ===== Título: identidad de la novela =====
        val cachedTitle = NovelTitleCache.get(api.name, fixedUrl)
        if (cachedTitle != null) {
            response.name = cachedTitle
        } else {
            val translatedTitle = try {
                GoogleTranslateOnline.onlineTranslate(
                    listOf(response.name),
                    api.lang,
                    "es"
                ).firstOrNull()?.takeIf { it.isNotBlank() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logError(e)
                null
            }

            // Nombre con el que la novela ya está guardada en biblioteca/descargas/historial:
            // la primera carga tras actualizar prefiere ese nombre para no mover los datos.
            val storedCardTitle = NovelTitleCache.storedCardName(api.name, fixedUrl, response.url)

            val chosen = chooseStableTitle(
                cachedTitle = null,
                storedCardTitle = storedCardTitle,
                storedCardHasData = storedCardTitle != null && NovelTitleCache.hasReaderData(storedCardTitle),
                translatedTitle = translatedTitle,
                translatedHasData = translatedTitle != null && NovelTitleCache.hasReaderData(translatedTitle),
                fallbackHasData = NovelTitleCache.hasReaderData(response.name),
                fallback = response.name,
            )
            if (chosen != null) {
                response.name = chosen
                NovelTitleCache.set(api.name, fixedUrl, chosen)
            }
            // si chosen == null no hay nada decidible: se conserva el título original sin
            // congelarlo, para que una carga futura con traducción disponible pueda fijarlo.
        }

        // ===== Sinopsis y etiquetas: solo estética, no afectan a la identidad =====
        try {
            val toTranslate = mutableListOf<String>()
            response.synopsis?.let { toTranslate.add(it) }
            val tags = response.tags
            if (tags != null) toTranslate.addAll(tags)
            if (toTranslate.isEmpty()) return

            // Sinopsis y etiquetas son solo estética: si Google Translate va lento o está
            // bloqueado (3 reintentos con timeouts de 15-30 s cada uno) la ficha NO debe
            // quedarse esperando; se muestra el texto original.
            val translated = withTimeoutOrNull(METADATA_TRANSLATION_TIMEOUT_MS) {
                GoogleTranslateOnline.onlineTranslate(
                    toTranslate,
                    api.lang,
                    "es",
                    parallelism = METADATA_TRANSLATION_PARALLELISM
                )
            } ?: return

            if (translated.size == toTranslate.size) {
                var index = 0
                if (response.synopsis != null) {
                    response.synopsis = translated[index++]
                }
                if (tags != null) {
                    val newTags = mutableListOf<String>()
                    repeat(tags.size) {
                        newTags.add(translated[index++])
                    }
                    response.tags = newTags
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logError(e)
        }
    }

    /**
     * Lanza en segundo plano la traducción de los nombres de capítulo al español.
     *
     * Los nombres se aplican en el hilo principal, que es donde la ficha usa esa lista, de una vez
     * y solo si se tradujeron todos (si no, se queda el original). Devuelve null si no hay nada
     * que traducir.
     *
     * Los enlaces abiertos desde la web conservan lang="es" para no cambiar el nombre de la ficha
     * ni romper la clave usada por el historial; sus capítulos se traducen aparte con detección
     * automática del idioma (chapterLang = "auto").
     */
    private fun startChapterTranslation(response: StreamResponse): Deferred<Boolean>? {
        val chapterLang = api.chapterLang ?: return null
        val chapters = response.data
        if (chapters.isEmpty()) return null
        val names = chapters.map { it.name }

        return translationScope.async {
            try {
                val translated = GoogleTranslateOnline.onlineTranslate(
                    names,
                    chapterLang,
                    "es",
                    parallelism = CHAPTER_TRANSLATION_PARALLELISM
                )
                if (translated.size != chapters.size) return@async false

                withContext(Dispatchers.Main) {
                    chapters.forEachIndexed { index, chapter ->
                        chapter.name = translated[index]
                    }
                }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logError(e)
                false
            }
        }
    }

    suspend fun search(
        query: String,
        filters: Map<String, List<String>> = emptyMap()
    ): Resource<List<SearchResponse>> {
        return safeApiCall {
            val result = if (filters.isEmpty()) api.search(query) else api.search(query, filters)
            result ?: throw ErrorLoadingException("No data")
        }
    }

    /**
     * Obras de un autor dentro del proveedor, con la URL que el propio proveedor puso en
     * [LoadResponse.authorUrl]. Lista vacía = el autor no tiene (más) obras; error = fallo
     * de red/bloqueo; el proveedor sin soporte no llega a llamarse (authorUrl es null).
     */
    suspend fun searchByAuthor(authorUrl: String): Resource<List<SearchResponse>> {
        return safeApiCall {
            api.searchByAuthor(authorUrl) ?: throw ErrorLoadingException("No data")
        }
    }

    /**
     * Automatically strips adsbygoogle
     * */
    suspend fun loadHtml(url: String, forceReload: Boolean = false): String? {
        return try {
            loadHtmlDetailed(url, forceReload)
        } catch (e: CloudflareBlockedException) {
            // Bloqueo de Cloudflare: no es un fallo transitorio (reintentar en segundos no cambia
            // nada) y el mensaje específico es el que tiene que ver la persona en el lector.
            throw e
        } catch (e: SiteRejectedException) {
            // El sitio rechaza esta IP: tampoco cambia en segundos, y la causa tiene que llegar al lector
            throw e
        } catch (e: Exception) {
            logError(e)
            null
        }
    }

    /**
     * Igual que [loadHtml] pero sin tragarse los errores del proveedor. La usa el lector online, que
     * los convierte en un mensaje claro en el acto; [loadHtml] los convierte en `null` para las
     * descargas, que los reintentan.
     */
    suspend fun loadHtmlDetailed(url: String, forceReload: Boolean = false): String? {
        val fixed = api.fixUrl(url)
        return (if (forceReload) api.reloadHtml(fixed) else api.loadHtml(fixed))?.removeAds()
    }

    suspend fun loadReviews(
        url: String,
        page: Int,
        showSpoilers: Boolean = false,
        data: String? = null
    ): Resource<List<UserReview>> {
        return safeApiCall {
            // Desde 3.8.0 los proveedores devuelven todas las reseñas marcando `containsSpoilers`
            val reviews = api.loadReviews(url, page, data)
            if (showSpoilers) reviews else reviews.filterNot { it.containsSpoilers }
        }
    }

    suspend fun loadMainPage(
        page: Int,
        mainCategory: String?,
        orderBy: String?,
        tag: String?,
    ): Resource<HeadMainPageResponse> {
        return safeApiCall {
            api.loadMainPage(page, mainCategory, orderBy, tag)
        }
    }

    /**
     * Página de inicio con los desplegables del proveedor ([MainAPI.pageFilterGroups]);
     * solo se llama con algún valor elegido.
     */
    suspend fun loadMainPage(
        page: Int,
        filters: Map<String, List<String>>,
    ): Resource<HeadMainPageResponse> {
        return safeApiCall {
            api.loadMainPage(page, filters)
        }
    }

}