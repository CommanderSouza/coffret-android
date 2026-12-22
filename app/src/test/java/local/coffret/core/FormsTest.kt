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
}
