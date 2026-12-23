package dev.valcode.ide

import dev.valcode.ide.termux.AgentPulse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentPulseTest {
    private var now = 1_000L
    private val pulse = AgentPulse { now }

    @Test
    fun checksSoonAfterStartingAndThenOnlyWhenIdle() {
        pulse.start()
        assertEquals(AgentPulse.FIRST_CHECK_MS, pulse.msUntilCheck())

        now += 1_000L
        pulse.heard()
        assertEquals(AgentPulse.HEARTBEAT_MS, pulse.msUntilCheck())

        now += AgentPulse.HEARTBEAT_MS + 5L
        assertEquals(0L, pulse.msUntilCheck())
    }

    @Test
    fun somethingUnansweredBringsTheCheckForwardOnce() {
        pulse.start()
        pulse.heard()
        assertTrue(pulse.sent())
        assertEquals(AgentPulse.ANSWER_MS, pulse.msUntilCheck())

        // Seguir escribiendo no la aplaza.
        now += 600L
        assertFalse(pulse.sent())
        assertEquals(AgentPulse.ANSWER_MS - 600L, pulse.msUntilCheck())

        pulse.heard()
        assertEquals(AgentPulse.HEARTBEAT_MS, pulse.msUntilCheck())
        assertTrue(pulse.sent())
    }

    @Test
    fun sendingNeverDelaysACheckThatIsAlreadyDue() {
        pulse.start()
        now += AgentPulse.FIRST_CHECK_MS - 200L
        assertFalse(pulse.sent())
        assertEquals(200L, pulse.msUntilCheck())
    }
}
