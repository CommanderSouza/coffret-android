package local.coffret.core

enum class Role {
    User, Password, NewPassword, Code, CardNumber, CardName, CardMonth, CardYear, CardDate, CardCode;

    val ofCard get() = this >= CardNumber
}

/** What Android tells about one text field: autofill hints, the web page's attributes, and the names around it. */
data class FieldInfo(
    val hints: List<String> = emptyList(),
    /** `type`, `autocomplete`, `name`, `id` and `placeholder` of an HTML input. */
    val html: Map<String, String> = emptyMap(),
    val idName: String = "",
    val label: String = "",
    val passwordInput: Boolean = false,
    val emailInput: Boolean = false,
)

/** Finds the fields of a login or a payment form. */
object Forms {
    private val passwordWords = listOf("password", "passwd", "passwort", "senha", "contrasena", "contraseña")
    private val userWords = listOf("username", "userid", "user_name", "user-name", "login", "email", "e-mail", "usuario", "usuário", "cpf", "account")
    private val codeWords = listOf("otp", "totp", "2fa", "mfa", "onetime", "one-time", "one_time", "authenticator", "verification code", "código de verificação")
    private val otherWords = listOf("search", "busca", "pesquis", "captcha", "coupon", "cupom")

    private val cardWords = listOf(
        Role.CardCode to Regex("cvv|cvc|csc|cvn|security.?code|card.?code|c[oó]digo de seguran[cç]a|c[oó]d.*seguran"),
        Role.CardName to Regex("name.?on.?card|card.?holder|card.?name|cc.?name|holder.?name|titular|nome (impresso|no cart|como no cart)|cardowner"),
        Role.CardMonth to Regex("exp.{0,12}month|month.{0,12}exp|exp.?mm|cc.?month|card.?month|m[eê]s"),
        Role.CardYear to Regex("exp.{0,12}year|year.{0,12}exp|exp.?yy|cc.?year|card.?year|\\bano\\b"),
        Role.CardDate to Regex("expir|exp.?date|cc.?exp|card.?exp|validade|vencimento|mm ?/ ?(yy|aa)"),
        Role.CardNumber to Regex("card.?(number|num|no)\\b|cc.?(number|num|no)\\b|credit.?card|n[uú]mero d[eo] cart[aã]o|n[uº°]. d[eo] cart[aã]o|^pan$"),
    )

    /** What the page or app says of itself, which needs no guessing. */
    private fun declared(f: FieldInfo): Role? {
        for (h in f.hints.map { it.lowercase() } + f.html["autocomplete"].orEmpty().lowercase().split(' ')) when (h) {
            "cc-number", "creditcardnumber" -> return Role.CardNumber
            "cc-name", "creditcardholdername" -> return Role.CardName
            "cc-exp", "creditcardexpirationdate" -> return Role.CardDate
            "cc-exp-month", "creditcardexpirationmonth" -> return Role.CardMonth
            "cc-exp-year", "creditcardexpirationyear" -> return Role.CardYear
            "cc-csc", "creditcardsecuritycode" -> return Role.CardCode
        }
        return null
    }

    private fun cards(fields: List<FieldInfo>): List<Role?>? {
        val declared = fields.map(::declared)
        val guessed = fields.mapIndexed { i, f -> declared[i] ?: if (role(f) == Role.User) null else f.names().trim().let { names -> cardWords.firstOrNull { it.second.containsMatchIn(names) }?.first } }
        // Words such as "month" mean a card only beside a card's number
        return if (Role.CardNumber in guessed) guessed else declared.takeIf { d -> d.any { it != null } }
    }

    /** The place of a card's month or year in a list to choose from. */
    fun option(role: Role, options: List<String>, month: Int?, year: Int?): Int? {
        val numbers = options.map { o -> o.filter(Char::isDigit).toIntOrNull() }
        return when (role) {
            Role.CardMonth -> month?.let { m -> numbers.indexOf(m).takeIf { it >= 0 } ?: (options.size - 12 + m - 1).takeIf { options.size in 12..13 } }
            Role.CardYear -> year?.let { y -> numbers.indexOfFirst { it == y || it == y % 100 }.takeIf { it >= 0 } }
            else -> null
        }
    }

    /** A card's expiry as the field shows that it wants it. */
    fun date(field: FieldInfo, month: Int, year: Int): String {
        val names = field.names()
        val long = Regex("yyyy|aaaa").containsMatchIn(names)
        val mark = Regex("mm( ?[/-] ?)?[ya]{2}").find(names)?.groupValues?.get(1)?.ifEmpty { null } ?: if (Regex("mm[ya]{2}").containsMatchIn(names)) "" else "/"
        return "%02d%s%s".format(month, mark, if (long) "$year" else "%02d".format(year % 100))
    }

    /** The role of each field, or null for one that is no part of logging in or paying. */
    fun roles(fields: List<FieldInfo>): List<Role?> {
        cards(fields)?.let { return it }
        val roles = fields.map(::role).toMutableList()
        // Without a named user field, it is the plain one right before the password
        val password = roles.indexOfFirst { it == Role.Password || it == Role.NewPassword }
        if (password > 0 && Role.User !in roles && roles[password - 1] == null && !fields[password - 1].names().hasAny(otherWords)) roles[password - 1] = Role.User
        return roles
    }

    private fun FieldInfo.names() = listOf(html["name"], html["id"], html["placeholder"], html["label"], idName, label).joinToString(" ") { it.orEmpty().lowercase() }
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
