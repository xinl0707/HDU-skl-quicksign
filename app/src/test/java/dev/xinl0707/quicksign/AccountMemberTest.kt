package dev.xinl0707.quicksign

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class AccountMemberTest {
    @Test fun passwordNeverFollowsAnEditedStudentNumber() {
        assertEquals("saved", passwordAfterUserEdit("1001", "1001 ", "saved"))
        val cleared = passwordAfterUserEdit("1001", "1002", "saved")
        assertEquals("", cleared)
        assertEquals("", passwordAfterUserEdit("1002", "1001", cleared))
        assertEquals("", passwordAfterUserEdit("", "1001", ""))
    }

    @Test fun rejectionAndTimeoutAreDifferentOutcomes() {
        for (text in listOf("签到码不存在，不要玩我！", "签到码不存在, 不要玩我", "签到码不存在")) {
            assertEquals(BatchOutcome.REJECTED, BatchOutcome.resolve(text, "count:0:4", 500, false))
            assertEquals(null, Attendance.confirmed("签到完成\n$text"))
        }
        assertEquals(null, BatchOutcome.resolve("网络连接超时", "", 500, false))
        assertEquals(BatchOutcome.UNKNOWN, BatchOutcome.resolve("网络连接超时", "", 20000, false))
    }
    private val main = AccountMember("", "10001234")
    private val first = AccountMember("abcd1-001", "20001234")
    private val second = AccountMember("abcd2-002", "30001234")

    @Test fun completeNumbersDistinguishSameSuffixInAccountUi() {
        assertEquals("主 · 10001234", main.label)
        assertEquals("副 · 20001234", first.label)
        assertEquals("副 · 小林 · 30001234", second.copy(name = "小林").label)
        assertFalse(first.recordLabel.contains(first.user))
        assertEquals("主 · 未设置", AccountMember("", "").label)
    }

    @Test fun refreshIsBoundedPerAccount() {
        val recovery = LoginRecovery()
        val other = LoginRecovery()
        val attempts = (1L..120L).count { recovery.shouldReload(it * 1000, true, false) }
        assertEquals(3, attempts)
        assertEquals(0, other.attempts)
    }

    @Test fun manualInterventionOrRecoveryCancelsPendingRefresh() {
        val recovery = LoginRecovery()
        assertFalse(recovery.shouldReload(0, true, false))
        assertFalse(recovery.shouldReload(2000, true, true))
        assertFalse(recovery.shouldReload(3000, true, false))
        assertFalse(recovery.shouldReload(5000, false, false))
        assertFalse(recovery.shouldReload(6000, true, false))
        assertEquals(0, recovery.attempts)
    }
}
