package dev.xinl0707.quicksign

/** One immutable submission. Wall clock belongs in the record, elapsed time drives deadlines. */
internal data class SignAttempt(
    val code: String,
    val method: String,
    val submittedAt: Long,
    val elapsedStart: Long,
    val transcript: String = "",
    val note: String = ""
) {
    enum class Step { WAIT, WARN, TIMEOUT, CHECK_DETAIL }

    fun step(now: Long, detail: Boolean, warned: Boolean): Step = when {
        detail -> Step.CHECK_DETAIL
        now - elapsedStart >= 8000 -> Step.TIMEOUT
        !warned && now - elapsedStart >= 5000 -> Step.WARN
        else -> Step.WAIT
    }

    fun record(status: Int, time: Long, version: String, result: Attendance? = null,
               course: ScheduleParser.Course? = null) = SignRecord(
        status = status, code = code, method = method, tsSubmit = submittedAt, tsResult = time,
        asrText = transcript, note = note, appVersion = version,
        courseName = result?.course.orEmpty().ifBlank { course?.name.orEmpty() },
        courseStart = course?.start ?: 0, courseEnd = course?.end ?: 0,
        hoursText = result?.hours.orEmpty(), statsText = result?.stats.orEmpty(),
        ratioText = result?.ratio.orEmpty()
    )
}

internal data class Attendance(val course: String, val hours: String, val ratio: String, val stats: String) {
    companion object {
        private val hoursPattern = Regex("""旷课学时\s*(\d+)\s*/\s*课程总学时\s*(\d+)""")
        private val percent = Regex("""\d+(?:\.\d+)?%""")
        private val counts = Regex("""正常\s*(\d+).*?请假\s*(\d+).*?迟到\s*(\d+).*?旷课\s*(\d+)""",
            RegexOption.DOT_MATCHES_ALL)

        private val failureLines = setOf("签到失败", "签到码无效", "签到码错误")
        fun rejected(text: String): Boolean = "正在验证" !in text && text.lineSequence().any {
            it.trim() in failureLines
        }

        fun confirmed(text: String): Attendance? {
            if ("正在验证" in text || "签到码错误" in text || "签到失败" in text || "签到码无效" in text) return null
            val lines = text.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
            val index = lines.indexOf("签到完成")
            if (index < 0) return null
            val name = lines.getOrNull(index + 1)?.takeUnless {
                it.contains("考勤统计") || it.contains("签到统计") || it.startsWith("旷课学时") || it.endsWith("%")
            }.orEmpty()
            val hours = hoursPattern.find(text)?.let {
                val (missed, total) = it.destructured
                if (total.toIntOrNull() == 0) "" else "旷课学时 $missed / 课程总学时 $total"
            }.orEmpty()
            val stats = counts.find(text)?.let {
                val (normal, leave, late, absent) = it.destructured
                "正常 $normal    请假 $leave    迟到 $late    旷课 $absent"
            }.orEmpty()
            return Attendance(name, hours, percent.find(text)?.value.orEmpty(), stats)
        }
    }
}
