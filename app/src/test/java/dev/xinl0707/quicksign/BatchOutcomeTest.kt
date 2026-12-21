package dev.xinl0707.quicksign

import org.junit.Assert.*
import org.junit.Test

class BatchOutcomeTest {
    private fun result(text: String = "", error: String = "", time: Long = 2000, late: Boolean = false) =
        BatchOutcome.resolve(text, error, time, late)

    @Test fun rejectsOnlyConfirmedFailures() {
        assertEquals(BatchOutcome.REJECTED, result("签到码错误"))
        assertNull(result("正在验证\n签到失败"))
        assertNull(result("签到成功率 100%"))
        assertNull(result("签到完成\n正在验证"))
    }
    @Test fun formDisappearingIsNotFailure() {
        assertNull(result(error = "count:0:4"))
        assertEquals(BatchOutcome.INCOMPLETE, result(error = "no-key:0"))
        assertEquals(BatchOutcome.INCOMPLETE, result(error = "not-empty"))
        assertEquals(BatchOutcome.SUCCESS, result("签到完成\n数学", "count:0:4", 20500))
    }
    @Test fun unresolvedResultsAllowOnlyDefinitiveUpdates() {
        assertNull(result(time = 19999))
        assertEquals(BatchOutcome.UNKNOWN, result(time = 20000))
        assertNull(result("", "no-key:7", 24000, true))
        assertEquals(BatchOutcome.SUCCESS, result("签到完成", time = 23000, late = true))
        assertEquals(BatchOutcome.REJECTED, result("签到失败", time = 32000, late = true))
    }
    @Test fun mixedRoundNeverReplaysSuccessOrUnknown() {
        val retry = retryTargets(mapOf("" to BatchOutcome.SUCCESS, "b" to BatchOutcome.UNKNOWN,
            "c" to BatchOutcome.REJECTED, "d" to BatchOutcome.INCOMPLETE, "unused" to null))
        assertEquals(setOf("c", "d"), retry)
        val gate = BatchGate(retry.toList())
        assertFalse(gate.claim("1234", setOf("c")))
        assertTrue(gate.claim("0123", retry))
        assertFalse(gate.claim("0123", retry))
    }
}
