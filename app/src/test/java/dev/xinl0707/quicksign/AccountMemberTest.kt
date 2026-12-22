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

    @Test fun sameSuffixAndSameUuidPrefixStayDistinct() {
        val accounts = distinguishAccounts(listOf(main, first, second))
        assertEquals(3, accounts.map { it.label }.distinct().size)
        assertEquals("主账号 · ••••1234", accounts.first().label)
        assertEquals("账号 #abcd1 · ••••1234", accounts[1].label)
        accounts.forEach { assertFalse(it.label.contains(it.user)) }
    }

    @Test fun reorderDoesNotSwapLabels() {
        val input = listOf(first, second)
        assertEquals(distinguishAccounts(input), distinguishAccounts(input.reversed()).reversed())
    }

    @Test fun removingCollisionRestoresShortLabel() {
        val accounts = distinguishAccounts(listOf(main, first, second))
        assertEquals(listOf(main, first), distinguishAccounts(accounts.dropLast(1)))
        assertEquals("主账号 · 未设置", AccountMember("", "").label)
    }
}
