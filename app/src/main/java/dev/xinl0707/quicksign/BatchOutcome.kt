package dev.xinl0707.quicksign

/** Only an explicit rejection or a known incomplete keyboard entry can be retried. */
internal enum class BatchOutcome(val recordStatus: Int, val retryable: Boolean = false) {
    SUCCESS(SignRecord.STATUS_SUCCESS),
    REJECTED(SignRecord.STATUS_REJECTED, true),
    INCOMPLETE(SignRecord.STATUS_INJECT_FAIL, true),
    UNKNOWN(SignRecord.STATUS_INVALID);

    companion object {
        fun resolve(detail: String, failure: String, elapsed: Long, previouslyUnknown: Boolean): BatchOutcome? {
            if (Attendance.confirmed(detail) != null) return SUCCESS
            if (Attendance.rejected(detail)) return REJECTED
            if (previouslyUnknown) return null
            // A count mismatch can mean that the form disappeared after submission.
            if (failure.startsWith("no-key:") || failure == "not-empty") return INCOMPLETE
            return if (elapsed >= 20_000) UNKNOWN else null
        }
    }
}

internal fun retryTargets(results: Map<String, BatchOutcome?>): Set<String> =
    results.filterValues { it?.retryable == true }.keys.toSet()
