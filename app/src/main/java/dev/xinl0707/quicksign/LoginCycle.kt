package dev.xinl0707.quicksign

/** No account values here. A newly saved credential or an explicit reset starts a fresh cycle. */
internal class LoginCycle(private var revision: Long, private var enabled: Boolean) {
    var manualOnly = false
    var submitted = false

    fun matches(current: Long, auto: Boolean) = revision == current && enabled == auto

    fun restart(current: Long, auto: Boolean) {
        revision = current
        enabled = auto
        manualOnly = false
        submitted = false
    }
}
