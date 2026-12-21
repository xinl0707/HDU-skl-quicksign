package dev.xinl0707.quicksign

import org.junit.Assert.*
import org.junit.Test

class SubmissionTest {
    @Test fun slowResponseStillAllowsSuccess() {
        val attempt = SignAttempt("0021", SignRecord.METHOD_MANUAL, 5L, 0L)
        assertEquals(SignAttempt.Step.WARN, attempt.step(5000, false, false))
        assertEquals(SignAttempt.Step.WAIT, attempt.step(6300, false, true))
        assertEquals(SignAttempt.Step.CHECK_DETAIL, attempt.step(7600, true, true))
        assertNotNull(Attendance.confirmed("签到完成\n高等数学"))
    }

    @Test fun explicitFailureRequiresAnUnambiguousLine() {
        for (message in listOf("签到失败", "签到码无效", "签到码错误")) {
            assertTrue(Attendance.rejected("考勤\n $message "))
            assertFalse(Attendance.rejected("正在验证\n$message"))
            assertFalse(Attendance.rejected("如何处理$message？"))
            assertNull(Attendance.confirmed("签到完成\n$message"))
        }
        assertFalse(Attendance.rejected(""))
    }

    @Test fun recordExportDistinguishesTimeoutAndRejection() {
        fun summary(value: Int) = DebugLog.forRecord(SignRecord(status = value, tsSubmit = 1, tsResult = 2)).last().message
        assertTrue(summary(SignRecord.STATUS_REJECTED).contains("签到失败"))
        assertTrue(summary(SignRecord.STATUS_INVALID).contains("未收到签到确认"))
    }
}
