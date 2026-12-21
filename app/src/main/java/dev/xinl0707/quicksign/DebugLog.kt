package dev.xinl0707.quicksign

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.ArrayDeque
import java.util.Locale

/** Only retain a bounded in-memory log. Exports operate on one immutable snapshot. */
object DebugLog {
    data class Entry(val time: Long, val level: Char, val tag: String, val message: String)
    private val entries = ArrayDeque<Entry>()
    private val starts = ArrayDeque<Long>()
    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.CHINA)
    private val secret = Regex("""(?i)(cookie|sessionid|token|authorization|password|api[_ -]?key|密码|学号|识别依据|https?://|bearer\s)""")
    private val digits = Regex("""\d{4,}""")

    fun time(value: Long): String = stamp.format(Instant.ofEpochMilli(value).atZone(ZoneId.systemDefault()))

    @Synchronized
    fun markSessionStart() {
        val now = System.currentTimeMillis()
        if (starts.isNotEmpty() && now - starts.last < 1500) return
        starts.addLast(now)
        if (starts.size > 6) starts.removeFirst()
    }

    @Synchronized
    fun sessionStarts() = starts.toList()

    @Synchronized
    fun append(line: String, level: Char = 'I', tag: String = "系统") {
        val safe = when {
            secret.containsMatchIn(line) -> "已省略可能包含敏感信息的内容"
            else -> digits.replace(line.take(400), "••••").replace('\n', ' ').replace('\r', ' ')
        }
        entries.addLast(Entry(System.currentTimeMillis(), level, tag, safe))
        if (entries.size > 1000) entries.removeFirst()
    }

    fun info(tag: String, msg: String) = append(msg, 'I', tag)
    fun warn(tag: String, msg: String) = append(msg, 'W', tag)
    fun error(tag: String, msg: String) = append(msg, 'E', tag)

    @Synchronized
    fun dump() = entries.toList().takeLast(150).joinToString("\n") {
        "${time(it.time).substring(11)} [${it.level}][${it.tag}] ${it.message}"
    }

    @Synchronized
    fun snapshot(start: Long = 0, end: Long = Long.MAX_VALUE, loginOnly: Boolean = false) =
        entries.filter { it.time in start..end && (!loginOnly || it.tag == "登录") }

    @Synchronized
    fun forRecord(record: SignRecord): List<Entry> {
        val end = record.tsResult.takeIf { it > 0 } ?: record.tsSubmit
        val anchor = record.tsSubmit.takeIf { it in 1..end } ?: end
        val start = starts.lastOrNull { it <= anchor }
        val events = if (start == null) emptyList() else snapshot(start, end)
        val outcome = when (record.status) {
            SignRecord.STATUS_SUCCESS -> "签到成功"
            SignRecord.STATUS_REJECTED -> "签到失败"
            SignRecord.STATUS_INVALID -> "未收到签到确认"
            else -> "网页未确认输入"
        }
        val method = if (record.method == SignRecord.METHOD_VOICE) "语音" else "手动"
        return events + Entry(end, 'I', "签到摘要", "$method · $outcome")
    }

    @Synchronized
    fun clear() {
        entries.clear()
        starts.clear()
        markSessionStart()
    }
}

internal data class LogReport(val scope: String, val events: List<DebugLog.Entry>) {
    private fun quote(value: String): String {
        val safe = if (value.trimStart().firstOrNull() in listOf('=', '+', '-', '@')) "'$value" else value
        return "\"" + safe.replace("\"", "\"\"") + "\""
    }

    fun render(csv: Boolean, version: String, sdk: Int) = buildString {
        if (csv) {
            append("\uFEFF时间,级别,分类,内容,范围,应用版本,Android API\r\n")
        } else {
            appendLine("上课啦  /  $scope")
            appendLine("版本 $version    Android API $sdk    ${ZoneId.systemDefault()}")
            appendLine("${DebugLog.time(events.first().time)} 至 ${DebugLog.time(events.last().time)}")
            appendLine("共 ${events.size} 条 · 警告 ${events.count { it.level == 'W' }} · 错误 ${events.count { it.level == 'E' }}")
            appendLine("仅含所选范围内仍可用的记录，时间为设备本地时间。")
            appendLine()
        }
        for (e in events) {
            val time = DebugLog.time(e.time)
            if (csv) {
                append(listOf(time, e.level.toString(), e.tag, e.message, scope, version, sdk.toString())
                    .joinToString(",", transform = ::quote)).append("\r\n")
            } else appendLine("$time  [${e.level}] [${e.tag}]  ${e.message}")
        }
    }
}
