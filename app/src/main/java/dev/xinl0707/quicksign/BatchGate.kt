package dev.xinl0707.quicksign

/** A round owns a fixed selection. Never queue input for a later login. */
internal class BatchGate(ids: List<String>) {
    val members = ids.toSet()
    private var used = false
    init { require(members.isNotEmpty() && members.size == ids.size) }

    fun claim(code: String, ready: Set<String>): Boolean {
        if (used || ready != members || !Regex("[0-9]{4}").matches(code)) return false
        used = true
        return true
    }
}
