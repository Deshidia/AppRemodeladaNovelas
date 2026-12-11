package com.lagradost.quicknovel.util

import java.io.ByteArrayOutputStream
import java.util.zip.Inflater

/**
 * Extractor minimalista para archivos ZIP tradicionales con cifrado ZipCrypto
 * (PKWARE "traditional encryption"), que java.util.zip no soporta.
 *
 * Lo usan los EPUB raw de FuckNovelpia: el sitio publica la descarga como un ZIP
 * que contiene un único `.epub` cifrado por contraseña.
 *
 * Algoritmo validado byte a byte contra la implementación de referencia
 * (CPython `zipfile._ZipDecrypter`, idéntica a la de Info-ZIP): las claves se
 * actualizan con el byte EN CLARO (tras el XOR), y el byte de comprobación del
 * encabezado cifrado de 12 bytes se valida contra el byte alto del CRC o, si el
 * entry usa data descriptor, contra el byte alto de la hora de modificación.
 */
object EpubZipExtractor {

    private val CRC_TABLE: IntArray = IntArray(256).also { table ->
        for (i in 0 until 256) {
            var c = i
            repeat(8) {
                c = if (c and 1 != 0) 0xEDB88320.toInt() xor (c ushr 1) else c ushr 1
            }
            table[i] = c
        }
    }

    private fun crc32Byte(old: Int, byte: Int): Int =
        (old ushr 8) xor CRC_TABLE[(old xor byte) and 0xFF]

    /** Estado de claves del ZipCrypto; inicializado con la contraseña. */
    private class ZipCryptoState(password: ByteArray) {
        var key0 = 0x12345678
        var key1 = 0x23456789
        var key2 = 0x34567890

        init {
            // ByteArray itera como Byte: hay que normalizar a Int sin signo (0..255).
            password.forEach { update(it.toInt() and 0xFF) }
        }

        /** Actualiza las claves con el byte dado (en claro al descifrar). */
        fun update(byte: Int) {
            key0 = crc32Byte(key0, byte)
            key1 = key1 + (key0 and 0xFF)
            key1 = key1 * 134775813 + 1
            key2 = crc32Byte(key2, key1 ushr 24)
        }

        /** Byte de la secuencia pseudoaleatoria de descifrado. */
        fun decryptByte(): Int {
            val temp = (key2 or 2) and 0xFFFF
            return ((temp * (temp xor 1)) ushr 8) and 0xFF
        }
    }

    private class ZipEntryInfo(
        val name: String,
        val method: Int,
        val modTime: Int,
        val crc: Int,
        val compressedSize: Int,
        val dataStart: Int,
    )

    /**
     * Devuelve el EPUB contenido en [bytes] (ZIP con cifrado ZipCrypto) descifrado
     * con [password], o `null` si no es un ZIP válido, no contiene un EPUB o la
     * contraseña es incorrecta.
     */
    fun extractEpubFromZip(bytes: ByteArray, password: String): ByteArray? = try {
        val entries = parseEntries(bytes)
        val target = entries.firstOrNull { it.name.endsWith(".epub", ignoreCase = true) }
            ?: entries.singleOrNull()
            ?: return null
        decryptEntry(bytes, target, password.toByteArray(Charsets.UTF_8))
    } catch (t: Throwable) {
        t.printStackTrace()
        null
    }

    /**
     * Descifra un entry ZipCrypto: XOR con la secuencia pseudoaleatoria, descarta
     * el encabezado cifrado de 12 bytes y descomprime si el entry está deflated.
     */
    private fun decryptEntry(data: ByteArray, entry: ZipEntryInfo, password: ByteArray): ByteArray {
        if (entry.compressedSize <= 12 || entry.dataStart + entry.compressedSize > data.size) {
            throw IllegalStateException("ZIP entry con tamaño inválido")
        }
        val state = ZipCryptoState(password)
        val out = ByteArray(entry.compressedSize)
        for (i in 0 until entry.compressedSize) {
            val cipher = data[entry.dataStart + i].toInt() and 0xFF
            val plain = cipher xor state.decryptByte()
            state.update(plain)
            out[i] = plain.toByte()
        }

        // Los bytes 0..11 son el encabezado de cifrado; el último debe coincidir con
        // el byte alto del CRC (o de la hora si el entry usa data descriptor).
        val check = out[11].toInt() and 0xFF
        val crcOk = check == ((entry.crc ushr 24) and 0xFF)
        val timeOk = check == ((entry.modTime shr 8) and 0xFF)
        if (!crcOk && !timeOk) {
            throw IllegalStateException("Contraseña ZipCrypto incorrecta")
        }

        val body = out.copyOfRange(12, out.size)
        // Verificación del CRC completo sobre los datos ya descomprimidos: el
        // check-byte de 12 bytes solo cubre 8 bits del CRC, y sin esta comprobación
        // un entry corrupto (pero descifrable) se guardaría como EPUB "válido" y el
        // lector fallaría de forma oscura. El CRC del central directory es el
        // autoritativo (también lo verifica zipfile de referencia).
        val plain = if (entry.method == 8) inflateRaw(body) else body
        val crc = java.util.zip.CRC32()
        crc.update(plain)
        if (crc.value.toInt() != entry.crc) {
            throw IllegalStateException(
                "CRC del entry descifrado no coincide (leído=${crc.value.toInt()} esperado=${entry.crc})"
            )
        }
        return plain
    }

    private fun inflateRaw(data: ByteArray): ByteArray {
        val inflater = Inflater(true)
        return try {
            inflater.setInput(data)
            val output = ByteArrayOutputStream(maxOf(data.size, 64))
            val buffer = ByteArray(8192)
            while (!inflater.finished()) {
                val n = inflater.inflate(buffer)
                if (n == 0) {
                    // Sin progreso y sin terminar = stream corrupto/truncado;
                    // si siguiéramos el bucle giraría infinito.
                    throw IllegalStateException("Stream deflate truncado")
                } else {
                    output.write(buffer, 0, n)
                }
            }
            output.toByteArray()
        } finally {
            inflater.end()
        }
    }

    /** Parser mínimo del central directory (EOCD + entries + cabeceras locales). */
    private fun parseEntries(data: ByteArray): List<ZipEntryInfo> {
        fun u16(off: Int): Int =
            (data[off].toInt() and 0xFF) or ((data[off + 1].toInt() and 0xFF) shl 8)

        fun u32(off: Int): Int =
            (u16(off) and 0xFFFF) or ((u16(off + 2) and 0xFFFF) shl 16)

        // Buscar el End Of Central Directory ("PK\005\006"), como mucho 64 KB de comentario.
        var eocd = -1
        val minPos = maxOf(0, data.size - 22 - 65557)
        var i = data.size - 22
        while (i >= minPos) {
            if (data[i] == 0x50.toByte() && data[i + 1] == 0x4B.toByte() &&
                data[i + 2] == 0x05.toByte() && data[i + 3] == 0x06.toByte()
            ) {
                eocd = i
                break
            }
            i--
        }
        if (eocd < 0) throw IllegalStateException("No es un ZIP válido (sin EOCD)")

        val total = u16(eocd + 10)
        var pos = u32(eocd + 16)
        val entries = mutableListOf<ZipEntryInfo>()
        repeat(total) {
            if (u32(pos) != 0x02014B50) throw IllegalStateException("Central directory corrupto")
            val method = u16(pos + 10)
            val modTime = u16(pos + 12)
            val crc = u32(pos + 16)
            val compressedSize = u32(pos + 20)
            val nameLen = u16(pos + 28)
            val extraLen = u16(pos + 30)
            val commentLen = u16(pos + 32)
            val localOffset = u32(pos + 42)
            val name = String(data, pos + 46, nameLen, Charsets.UTF_8)

            // La cabecera local tiene sus propias longitudes de nombre y extra.
            val localNameLen = u16(localOffset + 26)
            val localExtraLen = u16(localOffset + 28)
            val dataStart = localOffset + 30 + localNameLen + localExtraLen

            entries.add(ZipEntryInfo(name, method, modTime, crc, compressedSize, dataStart))
            pos += 46 + nameLen + extraLen + commentLen
        }
        return entries
    }
}
