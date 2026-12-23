package dev.xinl0707.quicksign

internal data class RecordGroup(val rows: List<RecordSummary>) {
    val id = rows.first().id
    val time = rows.maxOf { it.tsSubmit }
    val course = rows.firstOrNull { it.courseName.isNotBlank() }?.courseName ?: "课堂签到"
    val successes = rows.count { it.status == SignRecord.STATUS_SUCCESS }
    val unknown = rows.count { it.status == SignRecord.STATUS_INVALID }
}

/** Work on display summaries only. Per-student receipts, late updates and export retain their IDs. */
internal fun groupRecords(records: List<RecordSummary>): List<RecordGroup> {
    val result = mutableListOf<RecordGroup>()
    val legacy = mutableListOf<MutableList<RecordSummary>>()
    for ((batch, rows) in records.groupBy { it.batchId to it.code }) {
        if (batch.first.isNotEmpty()) {
            val names = rows.map { it.courseName.trim() }.filter { it.isNotEmpty() }.distinct()
            // An unconfirmed student can lack course data. Never combine conflicting course names.
            if (names.size <= 1) result += RecordGroup(rows)
            else rows.groupBy { it.courseName.trim() }.values.forEach { result += RecordGroup(it) }
            continue
        }
        // Earlier builds submitted accounts consecutively without a batch ID.
        var last: MutableList<RecordSummary>? = null
        for (row in rows) {
            if (row.account.isBlank() || row.code.isBlank()) {
                result += RecordGroup(listOf(row))
                last = null
                continue
            }
            val group = last
            if (group != null && group.first().courseName == row.courseName &&
                group.first().tsSubmit - row.tsSubmit in 0L..(if (row.courseName.isBlank()) 100L else 1000L) &&
                group.none { it.account == row.account }) {
                group.add(row)
            } else {
                last = mutableListOf(row)
                legacy.add(last)
            }
        }
    }
    result.addAll(legacy.map(::RecordGroup))
    return result.sortedWith(compareByDescending<RecordGroup> { it.time }.thenByDescending { it.id })
}
