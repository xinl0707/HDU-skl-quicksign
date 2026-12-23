package dev.xinl0707.quicksign

internal data class AccountMember(val id: String, val user: String, val name: String = "") {
    val role get() = if (id.isEmpty()) "主" else "副"
    val title get() = name.ifBlank { user.ifBlank { "未设置" } }
    val label get() = "$role · $title" + if (name.isBlank()) "" else " · $user"
    // Records can be exported. Keep the complete student number in the account UI only.
    val recordLabel get() = "$role · " + (if (name.isBlank()) "" else "$name · ") + "••••" + user.takeLast(4)
}

// Never carry an existing secret to a different login, even after the user changes back.
internal fun passwordAfterUserEdit(previous: String, next: String, password: String): String =
    if (previous.trim() == next.trim()) password else ""
