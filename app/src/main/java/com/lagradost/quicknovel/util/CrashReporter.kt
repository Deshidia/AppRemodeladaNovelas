package com.lagradost.quicknovel.util

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Captura el stack trace de cualquier crash no controlado (incluidos los de la UI Compose,
 * que suben como excepciones de composición/measure) y lo guarda en un archivo.
 *
 * Por qué existe: los crasheos al abrir el lector y al abrir fichas de algunos proveedores
 * no se reproducen en el entorno de desarrollo y sin un logcat no se pueden localizar
 * revisando el código a ciegas. Con esto, tras un crash el archivo queda en
 * `Android/data/com.lagradost.quicknovel/files/crash_log.txt` y, además, la siguiente vez
 * que se abre la app [MainActivity] ofrece un diálogo para COPIAR el informe entero al
 * portapapeles con un toque (sin necesidad de adb ni ordenador).
 *
 * El handler original se restaura al final: la app sigue crasheando exactamente igual que
 * antes (Android muestra el mismo "la app se detuvo"), sólo que antes dejamos el informe.
 */
object CrashReporter {

    private const val FILE_NAME = "crash_log.txt"

    fun crashFile(context: Context): File {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        return File(dir, FILE_NAME)
    }

    /** Instala el capturador global. Llamar una única vez desde BaseApplication.onCreate. */
    fun install(context: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val appContext = context.applicationContext
                crashFile(appContext).writeText(
                    buildString {
                        appendLine(
                            "Fecha: " + SimpleDateFormat(
                                "yyyy-MM-dd HH:mm:ss",
                                Locale.getDefault()
                            ).format(Date())
                        )
                        appendLine("Hilo: " + thread.name)
                        appendLine("Version de la app: " + versionName(appContext))
                        appendLine()
                        append(Log.getStackTraceString(throwable))
                    }
                )
            }
            // el crash sigue su curso normal (mismo comportamiento que sin capturador)
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun versionName(context: Context): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
    } catch (_: Exception) {
        "?"
    }

    /** Informe pendiente de un crash anterior, o null si no lo hay. */
    fun readPendingCrash(context: Context): String? {
        val file = crashFile(context)
        if (!file.isFile) return null
        return runCatching { file.readText() }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    /** Borra el informe tras mostrarlo/copiarlo. */
    fun clear(context: Context) {
        runCatching { crashFile(context).delete() }
    }

    /** Copia el informe al portapapeles (botón "Copiar" del diálogo). */
    fun copyToClipboard(context: Context, text: String, label: String = "Informe de error") {
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText(label, text))
        }
    }
}
