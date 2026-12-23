package dev.xinl0707.quicksign

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

/** Timed VEVENTs from exported timetables. Floating times use the campus time zone. */
object ScheduleParser {
    private val campus = ZoneId.of("Asia/Shanghai")
    private val time = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmm[ss]").withResolverStyle(ResolverStyle.STRICT)
    private val clock = DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA).withZone(campus)
    private val day = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.CHINA).withZone(campus)
    private val folded = Regex("\\r?\\n[ \\t]")
    private val escaped = Regex("""\\([nN,;\\])""")
    private val teacher = Regex("""授课老师[：:]\s*([^\r\n]+)""")

    data class Course(val start: Long, val end: Long, val name: String, val location: String, val teacher: String)

    private fun decode(value: String) = escaped.replace(value) {
        if (it.groupValues[1].equals("n", true)) "\n" else it.groupValues[1]
    }.trim()

    private fun timestamp(key: String, value: String): Long? = try {
        val zone = key.split(';').firstOrNull { it.startsWith("TZID=", true) }
            ?.substringAfter('=')?.trim('"')
        val tz = when {
            value.endsWith('Z') -> ZoneOffset.UTC
            zone != null -> ZoneId.of(zone)
            else -> campus
        }
        LocalDateTime.parse(value.removeSuffix("Z"), time).atZone(tz).toInstant().toEpochMilli()
    } catch (_: java.time.DateTimeException) { null }

    fun parse(text: String): List<Course> {
        val result = mutableListOf<Course>()
        val fields = mutableMapOf<String, String>()
        var inside = false
        var start: Long? = null
        var end: Long? = null
        for (raw in folded.replace(text, "").lineSequence()) {
            val line = raw.trim().removePrefix("\uFEFF")
            when {
                line.equals("BEGIN:VEVENT", true) -> {
                    inside = true
                    fields.clear()
                    start = null
                    end = null
                }
                !inside -> continue
                line.equals("END:VEVENT", true) -> {
                    inside = false
                    val name = fields["SUMMARY"]?.replace('\n', ' ').orEmpty()
                    if (start == null || end == null || end <= start || name.isBlank() ||
                        fields["STATUS"].equals("CANCELLED", true)) continue
                    val instructor = teacher.find(fields["DESCRIPTION"].orEmpty())?.groupValues?.get(1).orEmpty()
                    result.add(Course(start, end, name, fields["LOCATION"].orEmpty().replace('\n', ' '), instructor))
                }
                ':' in line -> {
                    val key = line.substringBefore(':')
                    val value = line.substringAfter(':').trim()
                    when (val field = key.substringBefore(';').uppercase(Locale.ROOT)) {
                        "DTSTART" -> start = timestamp(key, value)
                        "DTEND" -> end = timestamp(key, value)
                        "SUMMARY", "DESCRIPTION", "LOCATION", "STATUS" -> fields[field] = decode(value)
                    }
                }
            }
        }
        return result.distinct().sortedBy { it.start }
    }

    fun current(courses: List<Course>, now: Long): Course? =
        courses.lastOrNull { now >= it.start && now < it.end }
            ?: courses.lastOrNull { now >= it.end && now - it.end <= 300000 }

    fun timeRange(start: Long, end: Long) =
        "${clock.format(Instant.ofEpochMilli(start))}-${clock.format(Instant.ofEpochMilli(end))}"

    fun nextTime(start: Long, now: Long): String {
        val next = Instant.ofEpochMilli(start)
        val sameDay = next.atZone(campus).toLocalDate() == Instant.ofEpochMilli(now).atZone(campus).toLocalDate()
        return (if (sameDay) clock else day).format(next)
    }
}
