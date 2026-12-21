package dev.xinl0707.quicksign

/** Accept a single unambiguous four-digit sequence or a repeated reading. */
internal object SpeechCode {
    private val digits = buildMap<Char, Char> {
        listOf("零〇洞", "一壹幺", "二贰两俩", "三叁仨", "四肆", "五伍", "六陆", "七柒", "八捌", "九玖")
            .forEachIndexed { n, chars -> chars.forEach { put(it, n.digitToChar()) } }
    }
    private val words = listOf("zero","one","two","three","four","five","six","seven","eight","nine","ten")
    private val english = Regex("(?i)(?<![a-z])(?:(?:${words.joinToString("|")}))+(?![a-z])")
    private val word = Regex(words.joinToString("|"))
    private val filler = Regex("[\\p{P}\\s啊呀吧呢啦哦嗯哎唉喂嘿哈哼呃噢喔哇嘛么呐嗷唔嗨哟哩咧喽呗哒嘞嗳诶呸嘻吓呼呵啐哏唷嗬]")
    private val thousands = Regex("([0-9])[千仟]([0-9])[百佰]([0-9])[十拾]([0-9])")

    fun extract(text: String): String? {
        val translated = english.replace(text) { group ->
            word.replace(group.value.lowercase()) { words.indexOf(it.value).toString() }
        }
        val compact = buildString {
            for (c in filler.replace(translated, "")) {
                append(c.digitToIntOrNull()?.digitToChar() ?: digits[c] ?: c)
            }
        }
        val normalized = thousands.replace(compact) { it.groupValues.drop(1).joinToString("") }
            .replace("十", "10").replace("拾", "10")
        val segments = normalized.split(Regex("[^0-9]{2,}")).map { it.filter(Char::isDigit) }
        val length = segments.maxOfOrNull { it.length } ?: return null
        if (length < 4) return null
        val longest = segments.filter { it.length == length }.distinct().singleOrNull() ?: return null
        val code = longest.take(4)
        return code.takeIf {
            longest.indices.all { i -> longest[i] == code[i % 4] } || longest.indexOf(code, 1) >= 0
        }
    }
}
