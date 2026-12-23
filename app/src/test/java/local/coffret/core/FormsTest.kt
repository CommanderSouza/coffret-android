package local.coffret.core

import kotlin.test.Test
import kotlin.test.assertEquals

class FormsTest {
    private fun html(vararg a: Pair<String, String>) = FieldInfo(html = mapOf(*a))
    private fun roles(vararg f: FieldInfo) = Forms.roles(f.toList())

    @Test fun webForms() {
        assertEquals(listOf(null, Role.User, Role.Password), roles(html("type" to "search", "name" to "q"), html("type" to "text", "name" to "session"), html("type" to "password", "name" to "pw")))
        assertEquals(listOf(Role.User), roles(html("type" to "email", "name" to "identifier")))
        assertEquals(listOf(Role.Code), roles(html("type" to "text", "autocomplete" to "one-time-code")))
        assertEquals(listOf(Role.Code), roles(html("type" to "password", "name" to "otp_input")))
        assertEquals(listOf(Role.User, Role.NewPassword, Role.NewPassword), roles(html("autocomplete" to "username"), html("type" to "password", "autocomplete" to "new-password"), html("type" to "password", "autocomplete" to "new-password")))
        assertEquals(listOf<Role?>(null, null), roles(html("type" to "checkbox", "name" to "login_remember"), html("type" to "text", "name" to "city")))
    }

    @Test fun apps() {
        assertEquals(listOf(Role.User, Role.Password), roles(FieldInfo(hints = listOf("emailAddress")), FieldInfo(hints = listOf("password"))))
        assertEquals(listOf(Role.User, Role.Password), roles(FieldInfo(label = "CPF"), FieldInfo(label = "Senha")))
        assertEquals(listOf(Role.User, Role.Password), roles(FieldInfo(idName = "field_1"), FieldInfo(passwordInput = true)))
        assertEquals(listOf<Role?>(null, Role.Password), roles(FieldInfo(idName = "search_box"), FieldInfo(passwordInput = true)))
    }

    @Test fun cards() {
        assertEquals(
            listOf(Role.CardNumber, Role.CardDate, Role.CardCode, Role.CardName),
            roles(html("autocomplete" to "cc-number", "name" to "n"), html("autocomplete" to "billing cc-exp"), html("type" to "password", "autocomplete" to "cc-csc"), html("autocomplete" to "cc-name")),
        )
        assertEquals(
            listOf(null, Role.CardNumber, Role.CardName, Role.CardMonth, Role.CardYear, Role.CardCode),
            roles(html("type" to "email", "name" to "email"), html("name" to "cardNumber"), html("name" to "cardholder"), html("name" to "expiryMonth"), html("name" to "expiryYear"), html("type" to "password", "name" to "cvv")),
        )
        assertEquals(
            listOf(Role.CardNumber, Role.CardName, Role.CardDate, Role.CardCode),
            roles(FieldInfo(label = "Número do cartão"), FieldInfo(label = "Nome impresso no cartão"), FieldInfo(label = "Validade (MM/AA)"), FieldInfo(label = "Código de segurança")),
        )
        // Not a card: a bill's due date, and a login
        assertEquals(listOf<Role?>(null, null), roles(FieldInfo(label = "Vencimento"), FieldInfo(label = "Mês")))
        assertEquals(listOf(Role.User, Role.Password), roles(html("type" to "text", "name" to "username"), html("type" to "password", "name" to "password")))
    }

    @Test fun cardDates() {
        assertEquals("03/29", Forms.date(FieldInfo(), 3, 2029))
        assertEquals("03/2029", Forms.date(html("placeholder" to "MM/YYYY"), 3, 2029))
        assertEquals("0329", Forms.date(html("placeholder" to "MMYY"), 3, 2029))
        assertEquals("03 / 29", Forms.date(html("placeholder" to "MM / AA"), 3, 2029))
        val months = (1..12).map { "%02d".format(it) }
        assertEquals(2, Forms.option(Role.CardMonth, months, 3, 2029))
        assertEquals(3, Forms.option(Role.CardMonth, listOf("Month") + months, 3, 2029))
        assertEquals(3, Forms.option(Role.CardMonth, listOf("Mês", "janeiro", "fevereiro", "março") + List(9) { "x" }, 3, 2029))
        assertEquals(1, Forms.option(Role.CardYear, listOf("2028", "2029"), 3, 2029))
        assertEquals(1, Forms.option(Role.CardYear, listOf("28", "29"), 3, 2029))
        assertEquals(null, Forms.option(Role.CardYear, listOf("2030"), 3, 2029))
    }
}
