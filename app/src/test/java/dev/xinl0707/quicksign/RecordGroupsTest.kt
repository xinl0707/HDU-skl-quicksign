package dev.xinl0707.quicksign

import org.junit.Assert.assertEquals
import org.junit.Test

class RecordGroupsTest {
    private val first = RecordSummary(2, 0, "高等数学", 0, 0, "0123", "manual", 5000, "", "主", 2000, "batch")
    private val second = first.copy(id = 1, account = "副")

    @Test fun sameBatchKeepsSeparateReceipts() {
        val grouped = groupRecords(listOf(first, second.copy(status = SignRecord.STATUS_INVALID, courseName = ""))).single()
        assertEquals(listOf(2L, 1L), grouped.rows.map { it.id })
        assertEquals(1, grouped.successes)
        assertEquals(1, grouped.unknown)
        assertEquals("高等数学", grouped.course)
    }

    @Test fun differentCoursesCodesAndRoundsStaySeparate() {
        for (other in listOf(second.copy(courseName = "大学英语"), second.copy(code = "0022"),
                second.copy(batchId = "retry"))) {
            assertEquals(2, groupRecords(listOf(first, other)).size)
        }
    }

    @Test fun legacyMergeNeedsDifferentAccountsAndNearSimultaneousSubmissions() {
        val main = first.copy(batchId = "")
        val sub = second.copy(batchId = "", tsSubmit = 1990)
        assertEquals(1, groupRecords(listOf(main, sub)).size)
        for (other in listOf(sub.copy(account = ""), sub.copy(tsSubmit = 500), sub.copy(account = "主"),
                sub.copy(courseName = "大学英语"))) {
            assertEquals(2, groupRecords(listOf(main, other)).size)
        }
    }

    @Test fun batchSurvivesLateConfirmation() {
        val attempt = SignAttempt("0123", "manual", 400, 0, batchId = "same")
        for (status in listOf(SignRecord.STATUS_INVALID, SignRecord.STATUS_SUCCESS)) {
            assertEquals("same", attempt.record(status, 500L, "4.0.0").batchId)
        }
    }
}
