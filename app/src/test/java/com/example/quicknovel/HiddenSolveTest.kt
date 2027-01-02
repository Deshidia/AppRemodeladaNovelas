package com.example.quicknovel

import com.lagradost.quicknovel.network.HiddenSolve
import com.lagradost.quicknovel.network.HiddenSolve.Action
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * La política de la resolución oculta de Cloudflare ([HiddenSolve]): nunca espera en vano, nunca
 * recarga un desafío que está a punto de pasar y siempre hay un techo.
 */
class HiddenSolveTest {
    private val plain = HiddenSolve.Info()

    @Test
    fun aChallengeThatIsProgressingIsGivenItsWholeAttempt() {
        // En pantalla desde hace menos del presupuesto: se espera, sin recargar
        assertEquals(Action.WAIT, HiddenSolve.decide(foreground = true, attempt = 0, stuckMs = 24_999, loops = 0, info = plain))
        assertEquals(Action.WAIT, HiddenSolve.decide(foreground = false, attempt = 0, stuckMs = 14_999, loops = 0, info = plain))
        assertEquals(Action.WAIT, HiddenSolve.decide(foreground = true, attempt = 2, stuckMs = 9_999, loops = 0, info = plain))
    }

    /** Un desafío que exige marcar la casilla de Turnstile no lo supera ningún navegador oculto: ni un segundo. */
    @Test
    fun anInteractiveChallengeIsGivenUpAtOnce() {
        val info = HiddenSolve.Info(interactive = true)
        assertEquals(Action.GIVE_UP, HiddenSolve.decide(true, 0, 0, 0, info))
        assertEquals(Action.GIVE_UP, HiddenSolve.decide(false, 1, 3_000, 0, info))
    }

    /** El sitio vuelve a servir el desafío justo después de superarlo: se aguarda una vez, no más. */
    @Test
    fun aChallengeTheSiteKeepsRepeatingIsGivenUpAfterOneMoreRound() {
        assertEquals(Action.WAIT, HiddenSolve.decide(true, 0, stuckMs = 2_000, loops = 1, info = plain))
        assertEquals(Action.GIVE_UP, HiddenSolve.decide(true, 0, stuckMs = 2_000, loops = 2, info = plain))
    }

    /** Con el token ya en el widget, la redirección está al caer: nunca se recarga entonces. */
    @Test
    fun aWidgetWithItsTokenIsNeverReloaded() {
        val info = HiddenSolve.Info(tokenReady = true)
        val budget = HiddenSolve.FIRST_ATTEMPT_MS
        assertEquals(Action.RELOAD, HiddenSolve.decide(true, 0, budget + 1, 0, plain))
        assertEquals(Action.WAIT, HiddenSolve.decide(true, 0, budget + 1, 0, info))
        assertEquals(Action.WAIT, HiddenSolve.decide(true, 0, budget + HiddenSolve.TOKEN_GRACE_MS - 1, 0, info))
        // ...pero si tampoco llega, el margen se acaba
        assertEquals(Action.RELOAD, HiddenSolve.decide(true, 0, budget + HiddenSolve.TOKEN_GRACE_MS + 1, 0, info))
    }

    /** Un desafío que no avanza se recarga (otro, limpio) antes de rendirse; hay un número cerrado de recargas. */
    @Test
    fun aStuckChallengeIsReloadedAFewTimesThenGivenUp() {
        val first = HiddenSolve.FIRST_ATTEMPT_MS
        val retry = HiddenSolve.RETRY_ATTEMPT_MS
        assertEquals(Action.RELOAD, HiddenSolve.decide(true, 0, first, 0, plain))
        assertEquals(Action.WAIT, HiddenSolve.decide(true, 1, retry - 1, 0, plain))
        assertEquals(Action.RELOAD, HiddenSolve.decide(true, 1, retry, 0, plain))
        assertEquals(Action.WAIT, HiddenSolve.decide(true, 2, retry - 1, 0, plain))
        assertEquals(Action.GIVE_UP, HiddenSolve.decide(true, 2, retry, 0, plain))
    }

    /** De las que nadie espera (biblioteca, descargas): menos margen y una sola recarga. */
    @Test
    fun backgroundRequestsGetLessMargin() {
        val first = HiddenSolve.BACKGROUND_FIRST_ATTEMPT_MS
        assertTrue(first < HiddenSolve.FIRST_ATTEMPT_MS)
        assertEquals(Action.RELOAD, HiddenSolve.decide(false, 0, first, 0, plain))
        assertEquals(Action.GIVE_UP, HiddenSolve.decide(false, 1, HiddenSolve.RETRY_ATTEMPT_MS, 0, plain))
    }

    /** El techo total: lo máximo que alguien espera ante un desafío que no va a pasar. */
    @Test
    fun theWorstCaseIsBounded() {
        val foreground = HiddenSolve.FIRST_ATTEMPT_MS + HiddenSolve.MAX_RELOADS * (HiddenSolve.RELOAD_DELAY_MS + HiddenSolve.RETRY_ATTEMPT_MS)
        val background = HiddenSolve.BACKGROUND_FIRST_ATTEMPT_MS + HiddenSolve.BACKGROUND_MAX_RELOADS * (HiddenSolve.RELOAD_DELAY_MS + HiddenSolve.RETRY_ATTEMPT_MS)
        // Menos de un minuto con alguien delante; menos de media hora sin nadie (el antiguo daba 40 s sin más)
        assertTrue(foreground <= 60_000L)
        assertTrue(background <= foreground)
    }

    // ------------------------------------------------------------------ secuencias completas ([HiddenSolve.Tracker])

    /** Un desafío que avanza: se espera todo lo que necesite y nunca se recarga. */
    @Test
    fun aProgressingChallengeIsNeverReloaded() {
        val t = HiddenSolve.Tracker()
        var t0 = 1_000L
        // 24 s de evaluación (una red lenta): dentro del primer intento
        while (t0 < 1_000L + HiddenSolve.FIRST_ATTEMPT_MS - 250) {
            assertEquals(Action.WAIT, t.onChallenge(t0, foreground = true, info = plain))
            t0 += 250
        }
        // Se supera: la página real llega
        t.onPage()
        assertFalse(t.inChallenge)
        assertEquals(0, t.attempt)
        assertEquals(0, t.loops)
    }

    /** Un desafío clavado: recarga dos veces y se rinde; cada recarga es un intento nuevo y limpio. */
    @Test
    fun aStuckChallengeReloadsTwiceThenGivesUp() {
        val t = HiddenSolve.Tracker()
        var now = 0L
        var reloads = 0
        var last: Action = Action.WAIT
        // 2 minutos de reloj, sondeando cada 250 ms, con el desafío siempre en pantalla
        while (now < 120_000L) {
            last = t.onChallenge(now, foreground = true, info = HiddenSolve.Info(newDocument = false))
            if (last == Action.GIVE_UP) break
            now += 250
            if (last == Action.RELOAD) {
                // El reposo de la recarga no es tiempo de evaluación
                reloads++
                t.onReloaded()
                assertEquals(0, t.loops)
                now += HiddenSolve.RELOAD_DELAY_MS
            }
        }
        assertEquals(2, reloads)
        assertEquals(Action.GIVE_UP, last)
        assertEquals(2, t.attempt)
        // No esperó nada de más: los tres intentos, los dos reposos de recarga, y como mucho un
        // sondeo de margen por cada uno (el que sigue a cada recarga, y el que detecta el final)
        val ceiling = HiddenSolve.FIRST_ATTEMPT_MS + 2 * HiddenSolve.RETRY_ATTEMPT_MS + 2 * HiddenSolve.RELOAD_DELAY_MS
        assertTrue("rinde a los $now ms", now <= ceiling + (reloads + 1) * 250)
    }

    /** El sitio repite el desafío tras superarlo: la primera repetición se aguarda, la segunda no. */
    @Test
    fun repeatedChallengesAreCountedAndThenGivenUp() {
        val t = HiddenSolve.Tracker()
        // Primer documento: el intento empieza
        assertEquals(Action.WAIT, t.onChallenge(0L, foreground = true, info = HiddenSolve.Info(newDocument = true)))
        // Mismo documento durante 5 s
        assertEquals(Action.WAIT, t.onChallenge(5_000L, foreground = true, info = plain))
        // Se superó y el sitio sirvió otro desafío: repetición 1, con su margen desde cero
        assertEquals(Action.WAIT, t.onChallenge(6_000L, foreground = true, info = HiddenSolve.Info(newDocument = true)))
        assertEquals(1, t.loops)
        assertEquals(6_000L, t.challengeAt)
        assertTrue(t.inChallenge)
        assertEquals(Action.WAIT, t.onChallenge(6_000L + HiddenSolve.FIRST_ATTEMPT_MS - 1, foreground = true, info = plain))
        // Y otra vez: repetición 2, se abandona en el acto (incluso recién llegada)
        assertEquals(Action.GIVE_UP, t.onChallenge(7_000L, foreground = true, info = HiddenSolve.Info(newDocument = true)))
        assertEquals(2, t.loops)
    }

    /** Una recarga tras un desafío clavado empieza de cero: la repetición siguiente vuelve a contar desde una. */
    @Test
    fun aReloadResetsTheRepetitionCount() {
        val t = HiddenSolve.Tracker()
        t.onChallenge(0L, foreground = true, info = HiddenSolve.Info(newDocument = true))
        assertEquals(Action.RELOAD, t.onChallenge(HiddenSolve.FIRST_ATTEMPT_MS, foreground = true, info = plain))
        t.onReloaded()
        assertEquals(0, t.loops)
        assertEquals(1, t.attempt)
        // El documento nuevo es el del intento nuevo: no es una repetición
        assertEquals(Action.WAIT, t.onChallenge(50_000L, foreground = true, info = HiddenSolve.Info(newDocument = true)))
        assertEquals(0, t.loops)
        assertEquals(50_000L, t.challengeAt)
    }

    /** Si en cuanto llega ya se sabe que exige una persona, no se espera nada: ni el primer sondeo. */
    @Test
    fun anInteractiveChallengeIsGivenUpOnTheVeryFirstPoll() {
        val t = HiddenSolve.Tracker()
        assertEquals(
            Action.GIVE_UP,
            t.onChallenge(0L, foreground = true, info = HiddenSolve.Info(newDocument = true, interactive = true))
        )
    }

    /** El reloj puede valer 0 en el primer sondeo: no puede confundirse con "no hay desafío". */
    @Test
    fun aClockStartingAtZeroIsNotMistakenForNoChallenge() {
        val t = HiddenSolve.Tracker()
        assertEquals(Action.WAIT, t.onChallenge(0L, foreground = true, info = HiddenSolve.Info(newDocument = true)))
        assertTrue(t.inChallenge)
        assertEquals(0L, t.challengeAt)
        assertEquals(Action.RELOAD, t.onChallenge(HiddenSolve.FIRST_ATTEMPT_MS, foreground = true, info = plain))
    }

    private fun assertTrue(message: String, value: Boolean) = org.junit.Assert.assertTrue(message, value)
    private fun assertTrue(value: Boolean) = org.junit.Assert.assertTrue(value)
    private fun assertFalse(value: Boolean) = org.junit.Assert.assertFalse(value)
}
