package com.lagradost.quicknovel.util

import com.fasterxml.jackson.annotation.JsonFormat
import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.lagradost.quicknovel.ErrorLoadingException
import com.lagradost.quicknovel.MainActivity
import kotlin.math.pow
import android.net.Uri
import com.lagradost.quicknovel.mvvm.logError
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

@JsonIgnoreProperties(ignoreUnknown = true)
@JsonFormat(shape = JsonFormat.Shape.ARRAY)
data class GoogleTranslationResponse(
    val sentences: List<GoogleSentence>,
    val extra: Any? = null,
    val language: String? = null
)

@JsonIgnoreProperties(ignoreUnknown = true)
@JsonFormat(shape = JsonFormat.Shape.ARRAY)
data class GoogleSentence(
    val trans: String,
    val orig: String,
    val translit: String? = null,
    val srcTranslit: String? = null
)

object GoogleTranslateOnline {

    private const val baseUrl = "https://translate.googleapis.com/translate_a/single?client=gtx&sl="
    private const val paragraphsSeparator = "\nXQZX\n"
    private const val charsLimit = 2000
    private val paragraphsSeparatorRegex = Regex("\\n?XQZX\\n?")

    /**
     * @param parallelism número máximo de peticiones simultáneas. Con 1 (por defecto) los trozos se
     * traducen uno tras otro, como siempre; con más, se lanzan a la vez y el orden del resultado
     * se conserva. Útil para listas largas (p. ej. los nombres de miles de capítulos).
     */
    suspend fun onlineTranslate(
        paragraphs: List<String>,
        from: String,
        to: String,
        parallelism: Int = 1,
        loading: suspend (Int, Int) -> Unit = { _, _ -> }
    ): List<String> {
        if (paragraphs.isEmpty()) return emptyList()

        val chunks = paragraphs.chunkByLimit()
        val translatedChunks = if (parallelism <= 1 || chunks.size == 1) {
            chunks.mapIndexed { i, chunk ->
                loading.invoke(i, chunks.size)
                translateChunk(chunk, from, to)
            }
        } else {
            val permits = Semaphore(parallelism)
            coroutineScope {
                chunks.mapIndexed { i, chunk ->
                    async {
                        permits.withPermit {
                            loading.invoke(i, chunks.size)
                            translateChunk(chunk, from, to)
                        }
                    }
                }.awaitAll()
            }
        }

        return translatedChunks.flatMap { it.split(paragraphsSeparatorRegex) }
    }

    private suspend fun callGoogleTranslateApi(
        text: String,
        from: String,
        to: String
    ): GoogleTranslationResponse {
        val response = MainActivity
            .app
            .get("$baseUrl$from&tl=$to&dt=t&q=${Uri.encode(text)}")
        // Google responde "Error 400 (Bad Request)!!1" (una página HTML) a las peticiones que no
        // acepta: antes se intentaba parsear esa página como JSON y el fallo real (una pila de
        // JsonParseException) no decía nada de lo que pasaba.
        if (response.code !in 200..299) {
            throw ErrorLoadingException(
                "El traductor de Google rechazó la petición (HTTP ${response.code}). " +
                        "Reinténtalo en unos segundos"
            )
        }
        return response.parsed()
    }



    private suspend fun translateChunk(
        text: String,
        from: String,
        to: String,
        retry: Boolean = false
    ): String {

        var retryNumber = 0
        val maxRetry = 3

        while (retryNumber < maxRetry) {
            try {
                val response = callGoogleTranslateApi(text, from, to)
                val translatedSentences = response.sentences.map { sentence ->

                    val trans = sentence.trans
                    val orig = sentence.orig

                    val failed = trans == orig &&
                            orig.any { it.isLetter() } &&
                            orig.split(" ").size >= 3

                    if (failed && !retry) {
                        translateChunk(orig, from, to, true)
                    } else {
                        trans
                    }
                }

                return translatedSentences.joinToString("")

            } catch (t: Throwable) {
                logError(t)

                if (t is java.net.UnknownHostException) throw t

                // Un 400/414 es casi siempre una URL demasiado larga (el texto va en la query,
                // y el URI.encode triplica el tamaño del chino/japonés): se parte el trozo por
                // la mitad —en un salto de párrafo si lo hay cerca del medio— y se traduce cada
                // parte. Al unirlas se conserva el separador para que [onlineTranslate] siga
                // reconstruyendo los párrafos igual.
                if (text.length > 400) {
                    val cut = text.indexOf(paragraphsSeparator, text.length / 2)
                        .takeIf { it >= 0 }
                        ?: text.lastIndexOf(paragraphsSeparator).takeIf { it > 0 }
                        ?: text.length / 2
                    if (cut > 0 && cut + paragraphsSeparator.length < text.length) {
                        val head = text.substring(0, cut)
                        val tail = text.substring(cut + paragraphsSeparator.length)
                        return listOf(head, tail).map { translateChunk(it, from, to) }
                            .joinToString(paragraphsSeparator)
                    }
                }

                retryNumber++

                if (retryNumber >= maxRetry) throw t

                delay(500L * (2.0.pow(retryNumber).toLong()))
            }
        }

        return "" //this never happens
    }

    private fun List<String>.chunkByLimit(): List<String> {
        if (this.isEmpty()) return emptyList()
        val combinedChunks = mutableListOf<String>()
        var currentChunk = StringBuilder()

        for (t in this) {
            val text = t.trim().ifBlank { " " }.let {
                it + paragraphsSeparator
            }

            if (text.length > charsLimit) {
                if (currentChunk.isNotEmpty()) {
                    combinedChunks.add(currentChunk.toString().removeSuffix(paragraphsSeparator))
                    currentChunk = StringBuilder()
                }
                combinedChunks.add(text.removeSuffix(paragraphsSeparator))
                continue
            }

            if (currentChunk.length + text.length > charsLimit) {
                combinedChunks.add(currentChunk.toString().removeSuffix(paragraphsSeparator))
                currentChunk = StringBuilder()
            }
            currentChunk.append(text)
        }

        if (currentChunk.isNotEmpty()) {
            combinedChunks.add(currentChunk.toString().removeSuffix(paragraphsSeparator))
        }
        return combinedChunks
    }
}