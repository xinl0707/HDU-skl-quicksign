package dev.xinl0707.quicksign

import org.junit.Assert.*
import org.junit.Test

class LoginCycleTest {
    @Test fun guideSaveWhileActivityIsAlreadyActive() {
        val cycle = LoginCycle(0, false)
        assertFalse(cycle.matches(1, true))
        cycle.restart(1, true)
        assertTrue(cycle.matches(1, true))
        assertFalse(cycle.matches(0, true))
    }

    @Test fun resetWithSameCredentialsAllowsAnotherAttempt() {
        val cycle = LoginCycle(4, true)
        cycle.submitted = true
        cycle.manualOnly = true
        cycle.restart(4, true)
        assertTrue(cycle.matches(4, true))
        assertFalse(cycle.manualOnly)
        assertFalse(cycle.submitted)
    }

    @Test fun disabledAutoLoginInvalidatesPendingFill() {
        assertFalse(LoginCycle(2, true).matches(2, false))
    }
}
