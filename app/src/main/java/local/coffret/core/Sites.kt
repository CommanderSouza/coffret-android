package local.coffret.core

import java.net.IDN

/** Which logins belong to a website or an app, by Bitwarden's rules. [suffixes] is the Public Suffix List. */
class Sites(suffixes: Sequence<String>) {
    private val rules = suffixes.filter { it.isNotBlank() && !it.startsWith("//") }.map(::ascii).toHashSet()

    /** The part of [host] someone registered: `example.co.uk` for `www.example.co.uk`. Null for a bare suffix such as `co.uk`. */
    fun domainOf(host: String): String? {
        if (isAddress(host)) return host
        val labels = host.split('.')
        if (labels.any { it.isEmpty() }) return null
        if (labels.size == 1) return host // a machine at home
        // The longest rule wins; without any, the last label is the suffix
        val suffix = labels.indices.firstNotNullOfOrNull { i ->
            val name = labels.drop(i).joinToString(".")
            when {
                "!$name" in rules -> labels.size - i - 1
                name in rules || i + 1 < labels.size && "*." + labels.drop(i + 1).joinToString(".") in rules -> labels.size - i
                else -> null
            }
        } ?: 1
        return if (labels.size > suffix) labels.takeLast(suffix + 1).joinToString(".") else null
    }

    /** True when a login saved for [saved] may be offered at [target], both addresses. [match] is Bitwarden's number. */
    fun matches(saved: String, match: Int?, target: String): Boolean {
        if (saved.isBlank()) return false
        return when (match ?: DOMAIN) {
            DOMAIN -> {
                if (isApp(saved) || isApp(target)) return saved.trim().equals(target, true)
                val a = hostOf(saved)?.let(::domainOf)
                a != null && a == hostOf(target)?.let(::domainOf)
            }
            HOST -> authority(saved) != null && authority(saved) == authority(target)
            STARTS_WITH -> target.startsWith(saved.trim())
            EXACT -> target == saved.trim()
            REGEX -> runCatching { Regex(saved, RegexOption.IGNORE_CASE).containsMatchIn(target) }.getOrDefault(false)
            else -> false // Never
        }
    }

    companion object {
        const val DOMAIN = 0
        const val HOST = 1
        const val STARTS_WITH = 2
        const val EXACT = 3
        const val REGEX = 4
        const val NEVER = 5

        fun isApp(uri: String) = uri.trim().startsWith("androidapp://", true)

        /** Browsers tell the encoded name (`xn--...`), people save the readable one. */
        private fun ascii(host: String) = if (host.all { it.code < 128 }) host else runCatching { IDN.toASCII(host, IDN.ALLOW_UNASSIGNED) }.getOrDefault(host)

        private fun isAddress(host: String) = host.startsWith("[") || host.all { it.isDigit() || it == '.' }

        /** Host and port of a web address, with or without its scheme. */
        private fun authority(uri: String): String? {
            val u = uri.trim()
            val rest = when {
                "://" !in u -> u
                u.startsWith("http://", true) || u.startsWith("https://", true) -> u.substringAfter("://")
                else -> return null
            }
            return ascii(rest.split('/', '?', '#', '\\').first().substringAfterLast('@').lowercase().trimEnd('.')).takeIf { a ->
                a.isNotEmpty() && a.none { it.isWhitespace() }
            }
        }

        fun hostOf(uri: String): String? = authority(uri)?.let { if (it.startsWith("[")) it.substringBefore(']') + "]" else it.substringBefore(':') }?.trimEnd('.')?.takeIf { it.isNotEmpty() }

        /** The host to ask an icon for: one with a dot, as the desktop does. */
        fun iconHost(uri: String): String? = hostOf(uri)?.takeIf { h -> '.' in h && !isAddress(h) && h.all { it.isLetterOrDigit() || it == '.' || it == '-' } }
    }
}
