package com.lagradost.quicknovel.util

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.core.content.edit
import com.lagradost.quicknovel.BaseApplication.Companion.setKey
import com.lagradost.quicknovel.BookDownloader2Helper
import com.lagradost.quicknovel.DataStore.containsKey
import com.lagradost.quicknovel.DataStore.getFolderName
import com.lagradost.quicknovel.DataStore.getSharedPrefs
import com.lagradost.quicknovel.DataStore.mapper
import com.lagradost.quicknovel.DOWNLOAD_FOLDER
import com.lagradost.quicknovel.DOWNLOAD_TOTAL
import com.lagradost.quicknovel.EPUB_CURRENT_POSITION
import com.lagradost.quicknovel.EPUB_CURRENT_POSITION_CHAPTER
import com.lagradost.quicknovel.EPUB_CURRENT_POSITION_READ_AT
import com.lagradost.quicknovel.EPUB_CURRENT_POSITION_SCROLL
import com.lagradost.quicknovel.EPUB_CURRENT_POSITION_SCROLL_CHAR
import com.lagradost.quicknovel.RESULT_BOOKMARK
import com.lagradost.quicknovel.RESULT_BOOKMARK_STATE
import com.lagradost.quicknovel.ui.LibraryListManager
import com.lagradost.quicknovel.ui.LibraryRepair
import com.lagradost.quicknovel.ui.ReadType
import com.lagradost.quicknovel.ui.download.DownloadFragment

/**
 * Trae a la biblioteca de este fork las novelas guardadas en una copia de seguridad de
 * QuickNovel (la app oficial o el propio fork: las dos escriben el mismo archivo JSON,
 * [BackupUtils.BackupFile]) sin tocar nada de lo que ya existe aquí.
 *
 * Lo que hace y lo que no:
 *
 *  - NO restaura la copia (eso es "Restaurar datos desde copia de seguridad", que
 *    sobrescribe todos los ajustes y datos). Aquí sólo se leen las novelas del archivo:
 *    las guardadas en su biblioteca (`result_bookmarked`) y las que tenía descargadas
 *    (`downloads_data`); de estas últimas se recupera su ficha para tenerlas en las listas
 *    (los capítulos descargados no van dentro de la copia, así que habrá que volver a
 *    descargarlos).
 *  - Cada novela se guarda con el id que ESTA app le asigna ([BookDownloader2Helper.generateId]),
 *    no con el del archivo, y se comprueba que no exista ya (por id, por descarga o por
 *    proveedor + URL de origen). Las que ya existen se dejan intactas: su lista, su
 *    progreso y su tarjeta no se sobrescriben, así que no hay duplicados ni choques de id.
 *  - Se conserva la lista en la que estaba en QuickNovel (los ids de las listas 1-5 son
 *    los mismos en las dos apps); si el valor no corresponde a ninguna lista de este fork,
 *    la novela va a "Leyendo".
 *  - Se copia la posición de lectura de cada novela importada para continuar donde se
 *    dejó; nunca se sobrescribe la de una novela que ya existiera.
 *  - Los epub/pdf importados en QuickNovel se saltan: son archivos locales que no van en
 *    la copia de seguridad.
 */
object QuickNovelImport {

    /** Resultado de una importación, para el aviso final. */
    data class Summary(
        /** Novelas nuevas añadidas a la biblioteca. */
        val imported: Int,
        /** Novelas del archivo que ya estaban en esta biblioteca (no se han tocado). */
        val alreadyPresent: Int,
        /** Entradas del archivo que no se han podido usar (epub/pdf locales, datos ilegibles). */
        val skipped: Int,
    )

    /** Una novela del archivo: su ficha y, si estaba en la biblioteca de QuickNovel, el id
     *  de su lista allí. */
    private class Novel(val card: ResultCached, val state: Int?)

    /** Datos de progreso que QuickNovel guarda con el TÍTULO de la novela como clave. Sólo
     *  se copian los enteros, idénticos en las dos apps (capítulo actual y posiciones). */
    private val progressFolders = listOf(
        EPUB_CURRENT_POSITION,
        EPUB_CURRENT_POSITION_CHAPTER,
        EPUB_CURRENT_POSITION_READ_AT,
        EPUB_CURRENT_POSITION_SCROLL,
        EPUB_CURRENT_POSITION_SCROLL_CHAR,
    )

    /**
     * Lee la copia de seguridad de [uri] y añade sus novelas a la biblioteca.
     * Lanza una excepción si el archivo no es una copia de QuickNovel válida.
     * Llamar fuera del hilo principal: lee el archivo y escribe preferencias.
     */
    fun import(context: Context, uri: Uri): Summary {
        val backup = context.contentResolver.openInputStream(uri)?.use { input ->
            mapper.readValue(input, BackupUtils.BackupFile::class.java)
        } ?: throw IllegalStateException("No se pudo abrir el archivo")

        val strings = backup.datastore._String.orEmpty()
        val ints = backup.datastore._Int.orEmpty()
        // Con la barra final: "result_bookmarked" es prefijo de "result_bookmarked_state".
        val bookmarkPrefix = "$RESULT_BOOKMARK/"
        val statePrefix = "$RESULT_BOOKMARK_STATE/"
        val downloadPrefix = "$DOWNLOAD_FOLDER/"
        val totalPrefix = "$DOWNLOAD_TOTAL/"

        // Id de ESTA app -> novela. Las guardadas en la biblioteca de QuickNovel mandan sobre
        // las descargadas: traen la sinopsis y la lista en la que estaban.
        val novels = LinkedHashMap<Int, Novel>()
        var skipped = 0

        for ((key, json) in strings) {
            var fromLibrary = false
            val novel: Novel? = when {
                key.startsWith(bookmarkPrefix) -> {
                    fromLibrary = true
                    val card = readResultCached(json)
                    if (card == null) {
                        skipped++
                        null
                    } else {
                        val backupId = key.removePrefix(bookmarkPrefix)
                        Novel(card, readInt(strings, ints, statePrefix + backupId))
                    }
                }

                key.startsWith(downloadPrefix) -> {
                    val backupId = key.removePrefix(downloadPrefix)
                    readDownloadedCard(json, readInt(strings, ints, totalPrefix + backupId))
                        ?: run {
                            skipped++
                            null
                        }
                }

                else -> null
            }
            if (novel == null) continue
            val card = novel.card
            if (isLocalImport(card.apiName)) {
                skipped++
                continue
            }
            // El id lo decide esta app, no el archivo: es el que usan sus descargas, su
            // historial y sus listas, y el que LibraryRepair daría por bueno.
            val id = BookDownloader2Helper.generateId(card.apiName, card.author, card.name)
            // Las guardadas en la biblioteca prevalecen sobre las descargadas aunque el
            // archivo las liste después (traen la lista y la sinopsis).
            if (fromLibrary || !novels.containsKey(id)) {
                novels[id] = Novel(card.copy(id = id), novel.state)
            }
        }

        // Las listas de este fork las edita el usuario (puede borrar o renombrar las que
        // vienen de serie), así que el id de QuickNovel sólo sirve si aquí sigue existiendo
        // esa lista. Si no, la novela va a "Leyendo" y, si tampoco existe esa, a la primera.
        // Sin esta comprobación setNovelLists descartaría el id y la tarjeta quedaría
        // guardada sin lista: huérfana, invisible en la biblioteca.
        val validLists = LibraryListManager.getLists().map { it.id }
        val fallbackList = ReadType.READING.prefValue.takeIf { it in validLists } ?: validLists.firstOrNull()
        val prefs = context.getSharedPrefs()
        var imported = 0
        var alreadyPresent = 0

        for ((id, novel) in novels) {
            val card = novel.card
            if (alreadyInLibrary(context, id, card)) {
                alreadyPresent++
                continue
            }
            val listId = novel.state?.takeIf { it in validLists } ?: fallbackList ?: run {
                skipped++
                continue
            }
            setKey(RESULT_BOOKMARK, id.toString(), card)
            // Escribe result_bookmarked_state y library_novel_lists en una sola transacción
            // (misma ruta que al categorizar una novela a mano).
            LibraryListManager.setNovelLists(id, listOf(listId))
            copyProgress(prefs, strings, card.name)
            imported++
        }

        return Summary(imported, alreadyPresent, skipped)
    }

    private fun isLocalImport(apiName: String): Boolean =
        apiName == BookDownloader2Helper.IMPORT_SOURCE || apiName == BookDownloader2Helper.IMPORT_SOURCE_PDF

    /** ¿Ya está esta novela en esta biblioteca (guardada, descargada o guardada bajo otro id)? */
    private fun alreadyInLibrary(context: Context, id: Int, card: ResultCached): Boolean {
        if (context.containsKey(RESULT_BOOKMARK, id.toString())) return true
        if (context.containsKey(DOWNLOAD_FOLDER, id.toString())) return true
        // Mismo proveedor y misma URL bajo otro id (el título o el autor cambiaron en la web
        // y generateId devuelve otro hash): es la misma novela, no se duplica.
        return LibraryRepair.findEntry(card.apiName, card.source) != null
    }

    private fun readResultCached(json: String): ResultCached? {
        val card = runCatching { mapper.readValue(json, ResultCached::class.java) }.getOrNull()
            ?: return null
        return card.takeIf { it.apiName.isNotBlank() && it.source.isNotBlank() && it.name.isNotBlank() }
    }

    /** Ficha de una novela que QuickNovel sólo tenía descargada (sin guardar en su biblioteca). */
    private fun readDownloadedCard(json: String, totalChapters: Int?): Novel? {
        val data = runCatching {
            mapper.readValue(json, DownloadFragment.DownloadData::class.java)
        }.getOrNull() ?: return null
        if (data.apiName.isBlank() || data.source.isBlank() || data.name.isBlank()) return null
        return Novel(
            ResultCached(
                source = data.source,
                name = data.name,
                apiName = data.apiName,
                id = 0,
                author = data.author,
                poster = data.posterUrl,
                tags = data.tags,
                rating = data.rating,
                totalChapters = totalChapters ?: 0,
                cachedTime = data.lastDownloaded ?: data.lastUpdated ?: System.currentTimeMillis(),
                synopsis = data.synopsis,
            ),
            state = null,
        )
    }

    /** Entero guardado en la copia como texto JSON ("n", como escribe setKey) o como entero. */
    private fun readInt(strings: Map<String, String>, ints: Map<String, Int>, key: String): Int? {
        strings[key]?.trim()?.toLongOrNull()?.let { return it.toInt() }
        return ints[key]
    }

    /** Copia el progreso de lectura de [title] si esta app aún no lo tiene. Los valores se
     *  guardan tal cual (el mismo texto JSON que escribe setKey), y sólo si son enteros: un
     *  formato distinto al de esta app no podría leerse. */
    private fun copyProgress(prefs: SharedPreferences, backup: Map<String, String>, title: String) {
        if (title.isBlank()) return
        prefs.edit {
            for (folder in progressFolders) {
                val key = getFolderName(folder, title)
                val json = backup[key]?.trim() ?: continue
                json.toLongOrNull() ?: continue
                if (!prefs.contains(key)) putString(key, json)
            }
        }
    }
}
