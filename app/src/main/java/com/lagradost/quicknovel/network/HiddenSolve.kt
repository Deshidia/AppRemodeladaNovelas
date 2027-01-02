package com.lagradost.quicknovel.network

/**
 * Decisiones de la resolución oculta de un desafío de Cloudflare ([CloudflareBrowser]): cuánto
 * esperar, cuándo recargar y cuándo dejarlo. Sin dependencias de Android, para poder probarla en
 * la JVM.
 *
 * Todo se resuelve sin que nadie tenga que hacer nada: no hay ventana. Un desafío que avanza se
 * supera solo en pocos segundos; lo que no avanza no se arregla esperando, sino distinguiendo
 * por qué no avanza:
 *
 * - Cloudflare sirve un desafío `interactive` (exige marcar la casilla de Turnstile): ningún
 *   navegador oculto lo supera. Se abandona en el acto en vez de esperar en vano.
 * - El desafío se supera y el sitio vuelve a servir otro: la verificación no cuaja para esta
 *   conexión. Se aguarda una vez más y se abandona.
 * - El widget ya obtuvo su token: la redirección a la página real está al caer; nunca se
 *   recarga entonces.
 * - El resto del tiempo se está cargando o evaluando: se espera el presupuesto del intento, y
 *   si agota, se recarga la página (otro desafío, limpio) antes de rendirse.
 */
object HiddenSolve {
    /**
     * Primer intento: el WebView puede estar frío, y hay que cargar la página del desafío, su
     * widget y la redirección final. Medido en un Chromium real (2026-01): el widget tarda menos
     * de 3 s en montarse; el resto es la evaluación.
     */
    const val FIRST_ATTEMPT_MS = 25_000L

    /** Recargas: el WebView ya está caliente y el desafío recién cargado; si avanza, tarda poco. */
    const val RETRY_ATTEMPT_MS = 10_000L

    /** De las que nadie espera (biblioteca, descargas, precargas): un poco menos de margen. */
    const val BACKGROUND_FIRST_ATTEMPT_MS = 15_000L
    const val BACKGROUND_MAX_RELOADS = 1
    const val MAX_RELOADS = 2

    /** Veces que se tolera que el sitio vuelva a servir el desafío justo después de superarlo. */
    const val MAX_LOOPS = 1

    /** Reposo antes de recargar: arrancar otro Turnstile sin margen suele repetir el resultado. */
    const val RELOAD_DELAY_MS = 1_500L

    /** Con el token ya en el widget, cuánto más se aguarda la redirección antes de sospechar. */
    const val TOKEN_GRACE_MS = 5_000L

    enum class Action { WAIT, RELOAD, GIVE_UP }

    /** Lo que dice la página del desafío (ver [CloudflareBrowser] `Page.challengeInfo`). */
    data class Info(
        /**
         * Es OTRO documento desde la última vez: el desafío se superó y el sitio respondió con
         * otro. La primera vez de cada intento no cuenta como repetición.
         */
        val newDocument: Boolean = false,
        /** `window._cf_chl_opt.cType == "interactive"`: hace falta una persona. */
        val interactive: Boolean = false,
        /** El widget de Turnstile ya recibió su token: la redirección es inminente. */
        val tokenReady: Boolean = false
    )

    /**
     * Lleva la cuenta de un desafío mientras está en pantalla, para que [navigate] (en
     * [CloudflareBrowser]) solo tenga que preguntar qué hacer.
     *
     * Se le avisa con [onChallenge] en cada sondeo con el desafío en pantalla; [onPage] cuando la
     * página ya no es un desafío (se superó); y [onReloaded] tras recargar.
     */
    class Tracker {
        /** Desde cuándo está en pantalla el desafío actual ([-1] si no lo hay). */
        var challengeAt = -1L
            private set

        /** ¿Hay un desafío en pantalla ahora mismo? */
        val inChallenge: Boolean get() = challengeAt >= 0

        /** Intentos empezados: 0 el primero, uno más por cada recarga. */
        var attempt = 0
            private set

        /** Veces que el sitio volvió a servir el desafío justo después de superarlo. */
        var loops = 0
            private set

        /** El desafío sigue en pantalla ([Info.newDocument]: la página cambió desde la última vez). */
        fun onChallenge(now: Long, foreground: Boolean, info: Info): Action {
            if (!inChallenge) {
                challengeAt = now
            } else if (info.newDocument) {
                loops++
                challengeAt = now
            }
            return decide(foreground, attempt, now - challengeAt, loops, info)
        }

        /** La página ya no es un desafío. */
        fun onPage() {
            challengeAt = -1L
        }

        /** Se recargó la página: el próximo desafío es un intento nuevo. */
        fun onReloaded() {
            attempt++
            loops = 0
            challengeAt = -1L
        }
    }

    fun attemptMs(foreground: Boolean, attempt: Int): Long = when {
        attempt <= 0 -> if (foreground) FIRST_ATTEMPT_MS else BACKGROUND_FIRST_ATTEMPT_MS
        else -> RETRY_ATTEMPT_MS
    }

    fun maxReloads(foreground: Boolean): Int = if (foreground) MAX_RELOADS else BACKGROUND_MAX_RELOADS

    /**
     * Qué hacer con un desafío que sigue en pantalla.
     *
     * @param foreground alguien está esperando esta página (ficha, búsqueda, capítulo del lector)
     * @param attempt intentos empezados: 0 el primero, y uno más por cada recarga
     * @param stuckMs cuánto lleva el desafío actual sin superarse
     * @param loops veces que el sitio volvió a servir el desafío tras superarlo
     */
    fun decide(foreground: Boolean, attempt: Int, stuckMs: Long, loops: Int, info: Info): Action {
        if (info.interactive) return Action.GIVE_UP
        if (loops > MAX_LOOPS) return Action.GIVE_UP
        val budget = attemptMs(foreground, attempt)
        if (info.tokenReady && stuckMs < budget + TOKEN_GRACE_MS) return Action.WAIT
        if (stuckMs < budget) return Action.WAIT
        if (attempt < maxReloads(foreground)) return Action.RELOAD
        return Action.GIVE_UP
    }
}
