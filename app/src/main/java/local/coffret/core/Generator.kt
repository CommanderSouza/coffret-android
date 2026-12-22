package local.coffret.core

import java.security.SecureRandom

/** What to generate: a password, or a passphrase from [Generator]'s word list. */
data class Recipe(
    val words: Boolean = false,
    val length: Int = 20,
    val upper: Boolean = true,
    val lower: Boolean = true,
    val digits: Boolean = true,
    val symbols: Boolean = true,
    val wordCount: Int = 5,
    val separator: String = "-",
    val capitals: Boolean = false,
    val number: Boolean = false,
)

class Generator(private val wordList: () -> List<String>) {
    private val random = SecureRandom()

    fun make(r: Recipe) = if (r.words) passphrase(r) else password(r)

    /** At least one character of each chosen kind, without the ones that look alike (I, l, 1, O, 0). */
    private fun password(r: Recipe): String {
        val kinds = listOfNotNull(
            "ABCDEFGHJKLMNPQRSTUVWXYZ".takeIf { r.upper }, "abcdefghijkmnopqrstuvwxyz".takeIf { r.lower },
            "23456789".takeIf { r.digits }, "!@#$%^&*".takeIf { r.symbols },
        ).ifEmpty { listOf("abcdefghijkmnopqrstuvwxyz") }
        val all = kinds.joinToString("")
        val out = (kinds.map { pick(it) } + List((r.length - kinds.size).coerceAtLeast(0)) { pick(all) }).toMutableList()
        out.shuffle(random)
        return out.joinToString("")
    }

    private fun passphrase(r: Recipe): String {
        val list = wordList()
        val out = MutableList(r.wordCount) { list[random.nextInt(list.size)].let { if (r.capitals) it.replaceFirstChar(Char::uppercase) else it } }
        if (r.number) random.nextInt(out.size).let { out[it] += random.nextInt(10) }
        return out.joinToString(r.separator)
    }

    private fun pick(from: String) = from[random.nextInt(from.length)]
}
