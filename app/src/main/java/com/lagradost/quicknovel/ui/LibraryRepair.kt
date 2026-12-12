package com.lagradost.quicknovel.ui

import android.util.Log
import com.lagradost.quicknovel.BaseApplication.Companion.context
import com.lagradost.quicknovel.BaseApplication.Companion.getKey
import com.lagradost.quicknovel.BaseApplication.Companion.getKeys
import com.lagradost.quicknovel.BaseApplication.Companion.setKey
import com.lagradost.quicknovel.DataStore.getFolderName
import com.lagradost.quicknovel.DataStore.getSharedPrefs
import com.lagradost.quicknovel.EPUB_CURRENT_POSITION
import com.lagradost.quicknovel.LIBRARY_NOVEL_LISTS
import com.lagradost.quicknovel.RESULT_BOOKMARK
import com.lagradost.quicknovel.RESULT_BOOKMARK_STATE
import com.lagradost.quicknovel.mvvm.logError
import com.lagradost.quicknovel.ui.result.NovelMigration
import com.lagradost.quicknovel.util.PosterUrlRepair
import com.lagradost.quicknovel.util.ResultCached

/**
 * Sanea y mantiene coherente el emparejamiento entre las claves que definen una novela de la
 * biblioteca:
 *
 *  - result_bookmarked/<id>        -> tarjeta (ResultCached) con los datos que se muestran
 *  - result_bookmarked_state/<id>  -> primera lista (formato antiguo; identifica "está en la biblioteca")
 *  - library_novel_lists/<id>      -> todas las listas a las que pertenece
 *
 * Los síntomas que corrige (y que el resto de arreglos evita que vuelvan a aparecer):
 *
 *  - "Categorizo una novela pero no se traslada por completo a esa": la tarjeta guardaba el id
 *    viejo dentro del JSON tras una migración de id, así que categorizarla escribía bajo un id
 *    distinto del que tenía su pertenencia a listas.
 *  - "Se queda y se duplica": la misma novela existía bajo dos ids (el título o el autor
 *    cambiaron en la web y generateId devuelve otro hash) con pertenencias distintas, y
 *    aparecía en las dos categorías o dos veces en la misma.
 *  - Pertenencia o tarjeta huérfanas tras una escritura/migración interrumpida.
 *
 * [repairOnce] es idempotente y se ejecuta una vez por proceso (al arrancar, y la biblioteca
 * además lo espera antes de pintar).
 */
object LibraryRepair {

    private const val TAG = "LibraryRepair"

    /** Una novela de la biblioteca: su id, las listas válidas a las que pertenece y su tarjeta. */
    data class Entry(val id: Int, val lists: Set<Int>, val card: ResultCached?)

    @Volatile
    private var repaired = false

    /**
     * Busca la entrada de biblioteca de esta novela (mismo proveedor y misma URL de origen),
     * excluyendo [excludeId]. Null si no está en la biblioteca bajo otro id.
     *
     * Se llama desde el historial al pintar cada fila, así que primero se descarta por el JSON
     * crudo (búsqueda de subcadena, sin parsear) y solo se parsea el candidato.
     */
    fun findEntry(apiName: String, source: String, excludeId: Int = -1): Entry? {
        val prefs = context?.getSharedPrefs() ?: return null
        val statePrefix = "$RESULT_BOOKMARK_STATE/"
        for (key in getKeys(RESULT_BOOKMARK_STATE).orEmpty()) {
            if (!key.startsWith(statePrefix)) continue
            val id = key.removePrefix(statePrefix).toIntOrNull() ?: continue
            if (id == excludeId) continue
            if (LibraryListManager.getNovelLists(id).isEmpty()) continue
            val json = prefs.getString(getFolderName(RESULT_BOOKMARK, id.toString()), null) ?: continue
            // Prefiltro barato: si la URL o el proveedor no aparecen en el JSON, no es la novela.
            if (!json.contains("\"$source\"") || !json.contains("\"$apiName\"")) continue
            val card = getKey<ResultCached>(RESULT_BOOKMARK, id.toString()) ?: continue
            if (card.apiName == apiName && card.source == source) {
                return Entry(id, LibraryListManager.getNovelLists(id), card)
            }
        }
        return null
    }

    /** Repara los datos una sola vez por proceso; cualquier llamada posterior no hace nada. */
    fun repairOnce() {
        if (repaired) return
        synchronized(this) {
            if (repaired) return
            try {
                repair()
            } catch (e: Throwable) {
                // Una reparación fallida nunca debe impedir arrancar la app.
                logError(e)
            }
            repaired = true
        }
    }

    /** Todas las novelas de la biblioteca según result_bookmarked_state (con la barra: getKeys
     * filtra por prefijo y "result_bookmarked" es prefijo de "result_bookmarked_state"). */
    private fun libraryEntries(): List<Entry> {
        val prefix = "$RESULT_BOOKMARK_STATE/"
        val out = ArrayList<Entry>()
        for (key in getKeys(RESULT_BOOKMARK_STATE).orEmpty()) {
            if (!key.startsWith(prefix)) continue
            val id = key.removePrefix(prefix).toIntOrNull() ?: continue
            out.add(
                Entry(
                    id,
                    LibraryListManager.getNovelLists(id),
                    getKey<ResultCached>(RESULT_BOOKMARK, id.toString())
                )
            )
        }
        return out
    }

    private fun repair() {
        var changes = 0

        // 1) Novelas que apuntan a listas que ya no existen: salen de la biblioteca.
        //    (getNovelLists filtra las listas borradas; si no queda ninguna, las claves se
        //    quedaban ahí para siempre y la novela era invisible en todas las pestañas.)
        for (entry in libraryEntries()) {
            if (entry.lists.isEmpty()) {
                LibraryListManager.setNovelLists(entry.id, emptySet())
                changes++
            }
        }

        // 2) Pertenencia sin tarjeta: para la biblioteca la novela es invisible (loadAllData lee
        //    la tarjeta). Solo puede pasar si una escritura quedó a medias, así que se limpia.
        val membershipPrefix = "$LIBRARY_NOVEL_LISTS/"
        for (key in getKeys(LIBRARY_NOVEL_LISTS).orEmpty()) {
            if (!key.startsWith(membershipPrefix)) continue
            val id = key.removePrefix(membershipPrefix).toIntOrNull() ?: continue
            if (getKey<ResultCached>(RESULT_BOOKMARK, id.toString()) == null) {
                LibraryListManager.setNovelLists(id, emptySet())
                changes++
            }
        }

        // 3) Fusionar duplicados: la misma novela (proveedor + URL) bajo dos ids porque el
        //    título o el autor cambiaron en la web. Se queda una sola entrada con TODAS las
        //    listas de las copias; el progreso de lectura de la copia eliminada se hereda si la
        //    que se queda no tenía ninguno.
        val groups = HashMap<String, MutableList<Entry>>()
        for (entry in libraryEntries()) {
            val card = entry.card ?: continue
            groups.getOrPut("${card.apiName}|${card.source}") { ArrayList() }.add(entry)
        }
        for (group in groups.values) {
            if (group.size <= 1) continue

            // Gana la entrada coherente (el id de la tarjeta coincide con su clave) y, a igualdad,
            // la tarjeta más reciente.
            val winner = group.maxByOrNull {
                (if (it.card?.id == it.id) Long.MAX_VALUE / 2 else 0L) + (it.card?.cachedTime ?: 0L)
            } ?: continue

            val lists = HashSet(winner.lists)
            for (loser in group) {
                if (loser.id == winner.id) continue
                lists += loser.lists

                val winnerName = winner.card?.name
                val loserName = loser.card?.name
                if (winnerName != null && loserName != null && winnerName != loserName &&
                    getKey<Int>(EPUB_CURRENT_POSITION, winnerName) == null &&
                    getKey<Int>(EPUB_CURRENT_POSITION, loserName) != null
                ) {
                    // Mismo mecanismo que la migración entre proveedores: capítulo, marcas de
                    // "leído" y reglas "Sustituir" (el progreso está indexado por nombre).
                    NovelMigration.copyProgress(loserName, winnerName)
                }

                LibraryListManager.removeNovel(loser.id)
                changes++
            }

            LibraryListManager.setNovelLists(winner.id, lists)
            winner.card?.let { card ->
                val fixed = card.copy(
                    id = winner.id,
                    originalName = card.originalName
                        ?: group.mapNotNull { it.card?.originalName }.firstOrNull()
                )
                if (fixed != card) {
                    setKey(RESULT_BOOKMARK, winner.id.toString(), fixed)
                }
            }
        }

        // 4) Tarjetas cuyo id interno no coincide con su clave: el síntoma clásico de la
        //    migración antigua. Al abrir la novela desde la biblioteca, la ficha usaba el id
        //    viejo y categorizarla escribía bajo él en vez de bajo la entrada real.
        for (entry in libraryEntries()) {
            val card = entry.card ?: continue
            if (card.id != entry.id) {
                setKey(RESULT_BOOKMARK, entry.id.toString(), card.copy(id = entry.id))
                changes++
            }
        }

        // 5) Portadas guardadas durante la migración de la CDN de FuckNovelpia (dic 2026):
        //    toda tarjeta abierta o categorizada en esa ventana guardó en su campo poster
        //    el `covers/<hash>/cover.webp` que la CDN dejó de servir (404). Los listados
        //    ya lo disimulan reparando al pintar (ResultCached.image y AnyAdapter), pero
        //    aquí se cura el DATO en disco: la biblioteca deja de depender de la
        //    reparación en caliente y cualquier pantalla futura hereda la URL viva.
        //    PosterUrlRepair solo reescribe el patrón muerto de esa CDN; una tarjeta con
        //    otra URL (thumb vivo, otro proveedor, portada local) se devuelve intacta y
        //    `fixed != card` evita reescribir claves sin cambios.
        for (entry in libraryEntries()) {
            val card = entry.card ?: continue
            val fixed = card.copy(poster = PosterUrlRepair.repair(card.poster))
            if (fixed != card) {
                setKey(RESULT_BOOKMARK, entry.id.toString(), fixed)
                changes++
            }
        }

        if (changes > 0) {
            Log.i(TAG, "Biblioteca reparada: $changes correcciones")
        }
    }
}
