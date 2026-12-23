package dev.xinl0707.quicksign

import org.junit.Assert.*
import org.junit.Test

class DomainTest {
    private val attempt = SignAttempt("0123", "voice", 123456L, 100L, "原文")

    @Test fun elapsedTimeIsIndependentOfWallClock() {
        assertEquals(SignAttempt.Step.WAIT, attempt.step(5099, false, false))
        assertEquals(SignAttempt.Step.WARN, attempt.step(5100, false, false))
        assertEquals(SignAttempt.Step.WAIT, attempt.step(6200, false, true))
        assertEquals(SignAttempt.Step.TIMEOUT, attempt.step(8100, false, true))
        assertEquals(SignAttempt.Step.CHECK_DETAIL, attempt.step(8100, true, true))
    }

    @Test fun detailPageIsNotProof() {
        listOf("", "课堂签到统计", "签到完成\n正在验证中", "签到完成\n签到失败", "未签到完成").forEach {
            assertNull(Attendance.confirmed(it))
        }
    }

    @Test fun parseAttendanceAndKeepSubmission() {
        val data = Attendance.confirmed("签到完成\n数学\n旷课学时 1 / 课程总学时 10\n10%\n正常 4\n请假 3\n迟到 2\n旷课 1")!!
        val saved = attempt.record(SignRecord.STATUS_SUCCESS, 123490, "test", data)
        assertEquals(123456L, saved.tsSubmit)
        assertEquals("数学", saved.courseName)
        assertEquals("10%", saved.ratioText)
        assertEquals("0123", saved.code)
        assertTrue(saved.statsText.contains("正常 4"))
        assertEquals("原文", saved.asrText)
    }

    @Test fun noInventedAttendance() {
        val data = Attendance.confirmed("签到完成\n课堂签到统计\n旷课学时 0 / 课程总学时 0")!!
        assertEquals(Attendance("", "", "", ""), data)
    }

    @Test fun spokenCodes() {
        listOf("零幺二三", "〇壹贰叁", "洞 幺 两 仨", "zero one two three", "０１２３", "0123012").forEach {
            assertEquals(it, "0123", SpeechCode.extract(it))
        }
        assertEquals("2588", SpeechCode.extract("两千五百八十八"))
    }

    @Test fun ambiguousSpeechDoesNotSubmit() {
        listOf("", "012", "123456789", "1234下一组5678", "someone 234").forEach {
            assertNull(it, SpeechCode.extract(it))
        }
    }

    private fun event(start: String, end: String, title: String = "数学") =
        "BEGIN:VEVENT\r\nSUMMARY:$title\r\nDTSTART$start\r\nDTEND$end\r\nDESCRIPTION:授课老师：张老师\\n备注\r\nEND:VEVENT\r\n"

    @Test fun foldedSummaryTimezoneAndOrdering() {
        val first = event(":20261201T010000Z", ":20261201T020000Z", "计算机:导论\\,\r\n 实验")
        val late = event(";TZID=Asia/Shanghai:20261201T1100", ":20261201T1200")
        val courses = ScheduleParser.parse(late + first + first)
        assertEquals(2, courses.size)
        val course = courses.first()
        assertEquals("计算机:导论,实验", course.name)
        assertEquals("张老师", course.teacher)
        assertEquals("09:00-10:00", ScheduleParser.timeRange(course.start, course.end))
        assertEquals("11:00", ScheduleParser.nextTime(courses.last().start, course.start))
    }

    @Test fun badDatesAndCancelledEvents() {
        val good = event(":20261201T080000", ":20261201T090000")
        val bad = good.replace("1201", "0231") + good.replace("090000", "070000") +
            good.replace("SUMMARY", "STATUS:CANCELLED\nSUMMARY") + good.substringBefore("END:VEVENT")
        assertTrue(ScheduleParser.parse(bad).isEmpty())
    }

    @Test fun nextCourseWinsOverGracePeriod() {
        val a = ScheduleParser.Course(0, 100, "A", "", "")
        val b = a.copy(start = 100, end = 200, name = "B")
        assertEquals(b, ScheduleParser.current(listOf(a, b), 100))
        assertEquals(a, ScheduleParser.current(listOf(a), 101))
        assertNull(ScheduleParser.current(listOf(a), 400000))
    }
}
