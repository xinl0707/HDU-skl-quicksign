package dev.xinl0707.quicksign

/** One budget per account per round. Navigation and manual refresh do not refill it. */
internal class LoginRecovery {
    var attempts = 0
        private set
    private var due = 0L
    val exhausted get() = attempts >= 3
    fun cancel() { due = 0L }
    fun shouldReload(now: Long, stalled: Boolean, paused: Boolean): Boolean {
        if (!stalled || paused || exhausted) {
            cancel()
            return false
        }
        if (due == 0L) due = now + (1500L shl attempts)
        if (now < due) return false
        attempts++
        cancel()
        return true
    }
}
