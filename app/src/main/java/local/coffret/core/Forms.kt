package local.coffret.core

enum class Role { User, Password, NewPassword, Code }

/** What Android tells about one text field: autofill hints, the web page's attributes, and the names around it. */
data class FieldInfo(
    val hints: List<String> = emptyList(),
    /** `type`, `autocomplete`, `name` and `id` of an HTML input. */
    val html: Map<String, String> = emptyMap(),
    val idName: String = "",
    val label: String = "",
    val passwordInput: Boolean = false,
    val emailInput: Boolean = false,
)

/** Finds the fields of a login form. */
object Forms {
    private val passwordWords = listOf("password", "passwd", "passwort", "senha", "contrasena", "contraseña")
    private val userWords = listOf("username", "userid", "user_name", "user-name", "login", "email", "e-mail", "usuario", "usuário", "cpf", "account")
    private val codeWords = listOf("otp", "totp", "2fa", "mfa", "onetime", "one-time", "one_time", "authenticator", "verification code", "código de verificação")
    private val otherWords = listOf("search", "busca", "pesquis", "captcha", "coupon", "cupom")

    /** The role of each field, or null for one that has nothing to do with logging in. */
    fun roles(fields: List<FieldInfo>): List<Role?> {
        val roles = fields.map(::role).toMutableList()
        // Without a named user field, it is the plain one right before the password
        val password = roles.indexOfFirst { it == Role.Password || it == Role.NewPassword }
        if (password > 0 && Role.User !in roles && roles[password - 1] == null && !fields[password - 1].names().hasAny(otherWords)) roles[password - 1] = Role.User
        return roles
    }

    private fun FieldInfo.names() = listOf(html["name"], html["id"], idName, label).joinToString(" ") { it.orEmpty().lowercase() }
    private fun String.hasAny(words: List<String>) = words.any { it in this }

    private fun role(f: FieldInfo): Role? {
        val hints = f.hints.map { it.lowercase() } + f.html["autocomplete"].orEmpty().lowercase().split(' ')
        if (hints.any { it == "one-time-code" || "otp" in it }) return Role.Code
        if (hints.any { it == "new-password" || it == "newpassword" }) return Role.NewPassword
        if (hints.any { it == "current-password" || it == "password" }) return Role.Password
        if (hints.any { it == "username" || it == "email" || it == "emailaddress" }) return Role.User
        val type = f.html["type"].orEmpty().lowercase()
        val names = f.names()
        if (type == "search" || names.hasAny(otherWords)) return null
        // A code is often typed in a hidden field, so its names come first
        if (names.hasAny(codeWords)) return Role.Code
        if (type == "password" || f.passwordInput) return Role.Password
        if (type.isNotEmpty() && type !in listOf("text", "email", "tel", "number")) return null
        if (names.hasAny(passwordWords)) return Role.Password
        if (type == "email" || f.emailInput || names.hasAny(userWords)) return Role.User
        return null
    }

    /**
     * Browsers, whose word for the website is taken. Any other app could claim to show any site, so there only
     * the app itself counts.
     */
    val browsers = setOf(
        "org.mozilla.firefox", "org.mozilla.firefox_beta", "org.mozilla.fenix", "org.mozilla.focus", "org.mozilla.klar", "org.mozilla.fennec_fdroid",
        "org.ironfoxoss.ironfox", "org.ironfoxoss.ironfox.nightly", "io.github.forkmaintainers.iceraven", "com.iode.firefox", "eu.weblibre.gecko", "org.torproject.torbrowser",
        "com.android.chrome", "com.chrome.beta", "com.chrome.dev", "org.chromium.chrome", "org.calyxos.chromium", "app.vanadium.browser", "org.cromite.cromite",
        "com.brave.browser", "com.vivaldi.browser", "com.microsoft.emmx", "com.opera.browser", "com.duckduckgo.mobile.android", "com.sec.android.app.sbrowser", "org.lineageos.jelly",
    )
}
