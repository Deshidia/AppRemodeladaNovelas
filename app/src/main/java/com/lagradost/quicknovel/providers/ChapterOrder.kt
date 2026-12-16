package com.lagradost.quicknovel.providers

/**
 * Orden de lectura por CÓDIGO de capítulo para NovelUpdates.
 *
 * NovelUpdates publica a veces capítulos fuera de orden (backfills, extras, re-posts):
 * ordenar por fecha de estreno colocaba un capítulo anterior en mitad de los más avanzados
 * y el lector lo enseñaba justo al avanzar. Aquí se ordena por el NÚMERO que codifica el
 * nombre ("v1c5", "c7", "Volume 2 Chapter 15"...), dejando los nombres que no se pueden
 * parsear (extras, omakes, "SS"...) al final, en su orden de estreno original.
 *
 * Estas funciones son de uso general (top-level en el paquete providers) y tienen tests
 * propios: app/src/test/.../NovelUpdatesChapterOrderTest.kt
 */

/** Volumen: "v1", "vol 2", "vol. 3", "Volume 4" (al principio del nombre ya depurado). */
private val volumeRegex =
    Regex("^(?:vol(?:ume)?|v)\\.?\\s*(\\d+)", RegexOption.IGNORE_CASE)

/**
 * Capítulo con token: "c5", "ch5", "chap 6", "chapter 15", "c10.5", "c10,5"
 * (coma decimal española incluida).
 */
private val chapterTokenRegex =
    Regex("^(?:chap(?:ter)?|ch|c)\\.?\\s*(\\d+(?:[.,]\\d+)?)", RegexOption.IGNORE_CASE)

/** Capítulo como número suelto, sin token: "15" (nombre que es sólo el número). */
private val bareNumberRegex = Regex("^(\\d+(?:[.,]\\d+)?)$")

/** Parte: "part2", "part 2", "ss1" — va DETRÁS del capítulo entero y antes del siguiente. */
private val partRegex =
    Regex("(?:^|\\s)(?:part|ss)\\.?\\s*(\\d+)", RegexOption.IGNORE_CASE)

/**
 * Código de un nombre de capítulo como [Triple<(volumen, capítulo, parte)>] comparable,
 * o null si el nombre no codifica un número de capítulo ("SS", "Extra", "v1", "": null).
 *
 * - Volumen ausente = 0 ("c7", "15"), parte ausente = 0.
 * - La coma se acepta como separador decimal ("v2c10,5" = 10.5).
 */
fun chapterCodeKey(name: String): Triple<Long, Double, Int>? {
    var rest = name.trim()

    // 1) Parte ("part2" / "ss1"): se extrae primero para que no ensucie el resto.
    var part = 0
    partRegex.find(rest)?.let { m ->
        part = m.groupValues[1].toIntOrNull() ?: 0
        rest = rest.removeRange(m.range).trim()
    }

    // 2) Volumen ("v1" / "Volume 2").
    var volume = 0L
    volumeRegex.find(rest)?.let { m ->
        volume = m.groupValues[1].toLongOrNull() ?: 0L
        rest = rest.removeRange(m.range).trim()
    }

    // 3) Capítulo: con token ("c5") o número suelto ("15").
    val chapterText = chapterTokenRegex.find(rest)?.let { it.groupValues[1] }
        ?: bareNumberRegex.find(rest)?.let { it.groupValues[1] }
        ?: return null
    val chapter = chapterText.replace(',', '.').toDoubleOrNull() ?: return null

    return Triple(volume, chapter, part)
}

/**
 * Orden final de lectura: los capítulos con código numérico van primero, ordenados por
 * (volumen, capítulo, parte); los que no se pueden parsear van al FINAL conservando su
 * orden original. [nameOf] extrae el nombre por el que se parsea cada elemento.
 *
 * El orden es ESTABLE: dos capítulos con el mismo código (dos releases del mismo
 * capítulo, por ejemplo) conservan su orden relativo original.
 */
fun <T> orderChaptersForReading(chapters: List<T>, nameOf: (T) -> String): List<T> {
    if (chapters.size <= 1) return chapters
    val keyed = chapters.withIndex().map { (index, item) ->
        Keyed(index, chapterCodeKey(nameOf(item)), item)
    }
    // compareBy con "segundo == null" como primera clave: los parseables (false) delante
    // y ordenados por su código; los no parseables (true) detrás. sortedWith es estable,
    // así que dentro de cada grupo se conserva el orden de estreno original.
    return keyed.sortedWith(
        compareBy(
            { it.key == null },
            { it.key?.first ?: 0L },
            { it.key?.second ?: 0.0 },
            { it.key?.third ?: 0 },
        )
    ).map { it.item }
}

/** Entrada anotada con su posición original, para no perder el orden de estreno. */
private data class Keyed<T>(val index: Int, val key: Triple<Long, Double, Int>?, val item: T)
