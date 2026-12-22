package dev.xinl0707.quicksign

internal data class AccountMember(val id: String, val user: String, val tag: String = "") {
    val label: String
        get() {
            val title = when {
                id.isEmpty() -> "主账号"
                tag.isEmpty() -> "账号"
                else -> "账号 #$tag"
            }
            return "$title · " + if (user.isEmpty()) "未设置" else "••••" + user.takeLast(4)
        }
}

// Resolve collisions before filtering the selection. The tag comes from the local
// profile UUID, never from additional digits of the student's login.
internal fun distinguishAccounts(members: List<AccountMember>): List<AccountMember> {
    val groups = members.filter { it.id.isNotEmpty() }.groupBy { it.user.takeLast(4) }
    return members.map { member ->
        val peers = groups[member.user.takeLast(4)].orEmpty()
        if (member.id.isEmpty() || peers.size < 2) return@map member.copy(tag = "")
        var length = 4
        while (length < member.id.length && peers.any {
            it.id != member.id && it.id.startsWith(member.id.take(length))
        }) length++
        member.copy(tag = member.id.take(length))
    }
}

// Never carry an existing secret to a different login, even after the user changes back.
internal fun passwordAfterUserEdit(previous: String, next: String, password: String): String =
    if (previous.trim() == next.trim()) password else ""
