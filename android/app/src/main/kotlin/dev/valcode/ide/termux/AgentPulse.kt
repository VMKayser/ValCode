package dev.valcode.ide.termux

import android.os.SystemClock

/**
 * Cuándo toca comprobar si el agente de Termux sigue contestando.
 *
 * Algunos sistemas congelan a Termux sin cerrar la conexión, incluso segundos después de volver a
 * ValCode: nada falla, solo deja de contestar.
 */
class AgentPulse(private val now: () -> Long = SystemClock::elapsedRealtime) {
    private var checkAtMs = 0L
    private var isWaiting = false

    /** Se empieza a escuchar, por ejemplo al volver de otra app. */
    @Synchronized
    fun start() {
        isWaiting = false
        checkAtMs = now() + FIRST_CHECK_MS
    }

    /** Llegó algo del agente. */
    @Synchronized
    fun heard() {
        isWaiting = false
        checkAtMs = now() + HEARTBEAT_MS
    }

    /** Se le mandó algo que suele tener respuesta. `true` si con ello se adelanta la comprobación. */
    @Synchronized
    fun sent(): Boolean {
        if (isWaiting) return false
        isWaiting = true
        val answerBy = now() + ANSWER_MS
        if (answerBy >= checkAtMs) return false
        checkAtMs = answerBy
        return true
    }

    /** Cuánto falta para comprobarlo; 0 si ya toca. */
    @Synchronized
    fun msUntilCheck(): Long = (checkAtMs - now()).coerceAtLeast(0L)

    companion object {
        const val HEARTBEAT_MS = 15_000L
        const val FIRST_CHECK_MS = 4_000L
        const val ANSWER_MS = 1_000L
    }
}
