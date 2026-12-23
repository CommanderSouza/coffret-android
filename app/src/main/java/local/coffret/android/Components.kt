package local.coffret.android

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import android.app.Activity
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import local.coffret.core.Item
import local.coffret.core.Kind
import local.escale.theme.rounded
import javax.crypto.Cipher
import kotlin.coroutines.resume

fun Color.argb() = toArgb()

@Composable
fun Sym(@DrawableRes id: Int, description: String? = null, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) =
    Icon(painterResource(id), description, modifier.size(24.dp), tint)

@Composable
fun SymButton(@DrawableRes id: Int, description: String, enabled: Boolean = true, tint: Color = LocalContentColor.current, onClick: () -> Unit) =
    IconButton(onClick, enabled = enabled) { if (enabled) Sym(id, description, tint = tint) else Sym(id, description) }

/** A titled group of rows on a rounded surface. */
@Composable
fun Section(title: String? = null, content: @Composable ColumnScope.() -> Unit) = Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
    // Escale's preference group: a secondary title, the rows on surfaceBright with `medium` corners.
    if (title != null) Text(title, Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.secondary)
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceBright) { Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), content = content) }
}

/** Escale's screens: surfaceContainer, with a top bar of the same colour that darkens when scrolled. */
val ScreenColor: Color @Composable get() = MaterialTheme.colorScheme.surfaceContainer

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun barColors() = TopAppBarDefaults.topAppBarColors(containerColor = ScreenColor, scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh)

/** The shape of row [index] of [count] in a list drawn as one Escale group. */
@Composable
fun groupShape(index: Int, count: Int): Shape {
    val outer = MaterialTheme.shapes.medium
    val inner = MaterialTheme.shapes.extraSmall
    return RoundedCornerShape(
        topStart = if (index == 0) outer.topStart else inner.topStart, topEnd = if (index == 0) outer.topEnd else inner.topEnd,
        bottomStart = if (index == count - 1) outer.bottomStart else inner.bottomStart, bottomEnd = if (index == count - 1) outer.bottomEnd else inner.bottomEnd,
    )
}

/** A line in a [Section]: an icon, a title with a detail under it, and controls at the end. */
@Composable
fun Line(title: String, detail: String? = null, @DrawableRes icon: Int? = null, enabled: Boolean = true, onClick: (() -> Unit)? = null, end: @Composable RowScope.() -> Unit = {}) = Row(
    Modifier.fillMaxWidth().clickable(enabled && onClick != null) { onClick?.invoke() }.heightIn(min = 56.dp).padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    if (icon != null) Sym(icon, null, Modifier.padding(end = 0.dp), MaterialTheme.colorScheme.onSurfaceVariant)
    Column(Modifier.weight(1f).padding(start = if (icon != null) 16.dp else 0.dp, end = 8.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        if (!detail.isNullOrEmpty()) Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    end()
}

@Composable
fun SwitchLine(title: String, detail: String?, on: Boolean, @DrawableRes icon: Int? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit) =
    Line(title, detail, icon, enabled, { onChange(!on) }) { Switch(on, onChange, enabled = enabled) }

val Kind?.icon: Int
    get() = when (this) {
        Kind.Login -> R.drawable.sym_language
        Kind.Card -> R.drawable.sym_credit_card
        Kind.Identity -> R.drawable.sym_badge
        Kind.Note -> R.drawable.sym_sticky_note_2
        Kind.SshKey -> R.drawable.sym_terminal
        null -> R.drawable.sym_error
    }

/** The website's icon, or the symbol of the item's kind. */
@Composable
fun ItemIcon(item: Item) {
    val host = item.host?.takeIf { Hub.settings.icons }
    var image by remember(host) { mutableStateOf(host?.let(Icons::cached)) }
    if (host != null && image == null) LaunchedEffect(host) { image = Icons.load(host) }
    Box(Modifier.size(40.dp).clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.secondaryContainer), Alignment.Center) {
        image?.let { Image(it, null, Modifier.size(24.dp)) } ?: Sym(item.kind.icon, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
    }
}

@Composable
fun ItemRow(item: Item, onClick: () -> Unit, end: @Composable RowScope.() -> Unit = {}) = Row(
    Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 64.dp).padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    ItemIcon(item)
    Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(item.name ?: "Cannot be read", Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            for ((shown, icon, what) in listOf(Triple(item.favorite, R.drawable.sym_star_fill1, "Favorite"), Triple(item.guarded, R.drawable.sym_shield_lock, "Asks for the master password"), Triple(item.shared, R.drawable.sym_group, "Shared")))
                if (shown) Icon(painterResource(icon), what, Modifier.padding(start = 6.dp).size(16.dp), MaterialTheme.colorScheme.primary)
        }
        val detail = item.user.ifEmpty { item.host ?: item.kind?.label.orEmpty() }
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    end()
}

/**
 * A text field; a [secret] one can be shown and never teaches the keyboard its words. While not [enabled] it
 * ignores typing but keeps the focus, or the keyboard would close at every wrong password.
 */
@Composable
fun Entry(
    value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, secret: Boolean = false, lines: Int = 1,
    keyboard: KeyboardType = KeyboardType.Text, action: ImeAction = ImeAction.Next, enabled: Boolean = true, error: String? = null, end: @Composable () -> Unit = {}, onDone: () -> Unit = {},
) {
    var shown by remember { mutableStateOf(false) }
    OutlinedTextField(
        value, { if (enabled) onChange(it) }, modifier.fillMaxWidth(), label = { Text(label) }, isError = error != null, supportingText = error?.let { { Text(it) } },
        singleLine = lines == 1, minLines = lines, maxLines = if (lines == 1) 1 else 12,
        textStyle = if (secret) LocalMono else MaterialTheme.typography.bodyLarge,
        visualTransformation = if (secret && !shown) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else keyboard, imeAction = if (lines == 1) action else ImeAction.Default, autoCorrectEnabled = !secret && keyboard == KeyboardType.Text),
        keyboardActions = KeyboardActions(onDone = { onDone() }, onGo = { onDone() }),
        trailingIcon = {
            Row {
                if (secret) SymButton(if (shown) R.drawable.sym_visibility_off else R.drawable.sym_visibility, if (shown) "Hide" else "Show") { shown = !shown }
                end()
            }
        },
    )
}

val LocalMono: TextStyle @Composable get() = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace)

@Composable
fun Confirm(title: String, text: String, action: String, onDismiss: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismiss,
    confirmButton = { TextButton({ onDismiss(); onConfirm() }) { Text(action) } },
    dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    title = { Text(title) }, text = { Text(text) },
)

/** Asks for the master password before a guarded item shows its secrets. */
@Composable
fun AskPassword(onDismiss: () -> Unit, onRight: () -> Unit) {
    var password by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    fun check() {
        if (busy || password.isEmpty()) return
        busy = true
        scope.launch {
            if (Hub.check(password)) {
                onRight()
                onDismiss()
            } else wrong = true
            busy = false
        }
    }
    AlertDialog(
        onDismiss,
        confirmButton = { TextButton(::check, enabled = !busy) { Text("Continue") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
        title = { Text("Master password") },
        text = {
            Column {
                Text("This item asks for it before it shows its secrets.", Modifier.padding(bottom = 12.dp))
                Entry(password, { password = it; wrong = false }, "Master password", Modifier.focusRequester(focus), secret = true, action = ImeAction.Done, error = "Wrong master password".takeIf { wrong }, onDone = ::check)
            }
        },
    )
    LaunchedEffect(Unit) { focus.requestFocus() }
}

/** Goes on at once, or after the master password when [item] is guarded and [secret]s are wanted. */
@Composable
fun Asked(item: Item, secret: Boolean, onCancel: () -> Unit, onRight: () -> Unit) {
    var asking by remember { mutableStateOf(secret && item.guarded) }
    if (asking) AskPassword({ if (asking) onCancel() }) { asking = false } else LaunchedEffect(Unit) { onRight() }
}

object Fingerprint {
    fun available(activity: Activity) =
        activity.getSystemService(BiometricManager::class.java).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

    /** Asks whoever holds the phone for its fingerprint or PIN. Null when it has neither. */
    suspend fun confirm(activity: Activity, title: String): Boolean? {
        val means = BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        if (activity.getSystemService(BiometricManager::class.java).canAuthenticate(means) != BiometricManager.BIOMETRIC_SUCCESS) return null
        return suspendCancellableCoroutine { waiting ->
            val stop = CancellationSignal()
            waiting.invokeOnCancellation { stop.cancel() }
            BiometricPrompt.Builder(activity).setTitle(title).setConfirmationRequired(false).setAllowedAuthenticators(means).build()
                .authenticate(stop, activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = waiting.resume(true)
                    override fun onAuthenticationError(code: Int, message: CharSequence) {
                        if (waiting.isActive) waiting.resume(false)
                    }
                })
        }
    }

    /** Asks for the fingerprint (or face), which then allows one use of [cipher]. */
    fun ask(activity: Activity, title: String, cipher: Cipher, onOpen: (Cipher) -> Unit) {
        BiometricPrompt.Builder(activity).setTitle(title).setConfirmationRequired(false)
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .setNegativeButton("Use the password", activity.mainExecutor) { _, _ -> }.build()
            .authenticate(BiometricPrompt.CryptoObject(cipher), CancellationSignal(), activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    result.cryptoObject?.cipher?.let(onOpen)
                }
            })
    }
}
