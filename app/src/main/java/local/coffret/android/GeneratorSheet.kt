package local.coffret.android

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import local.coffret.core.Recipe
import kotlin.math.roundToInt

/** The last recipe, until Coffret stops. */
private var kept by mutableStateOf(Recipe())

/** Makes passwords and passphrases. With [onUse] the result goes to a field, else to the clipboard. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GeneratorSheet(onDismiss: () -> Unit, onUse: ((String) -> Unit)? = null) {
    val context = LocalContext.current
    var round by remember { mutableIntStateOf(0) }
    val result = remember(kept, round) { Hub.generator.make(kept) }
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(result, Modifier.weight(1f), style = LocalMono.copy(fontSize = MaterialTheme.typography.titleLarge.fontSize), color = MaterialTheme.colorScheme.primary)
                SymButton(R.drawable.sym_refresh, "Another one") { round++ }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("Password", !kept.words) { kept = kept.copy(words = false) }
                Chip("Passphrase", kept.words) { kept = kept.copy(words = true) }
            }
            if (kept.words) {
                Amount("Words", kept.wordCount, 3..12) { kept = kept.copy(wordCount = it) }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("Capitals", kept.capitals) { kept = kept.copy(capitals = !kept.capitals) }
                    Chip("Number", kept.number) { kept = kept.copy(number = !kept.number) }
                    for ((name, sign) in listOf("Dashes" to "-", "Dots" to ".", "Spaces" to " ")) Chip(name, kept.separator == sign) { kept = kept.copy(separator = sign) }
                }
            } else {
                Amount("Length", kept.length, 8..64) { kept = kept.copy(length = it) }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("A-Z", kept.upper) { kept = kept.copy(upper = !kept.upper) }
                    Chip("a-z", kept.lower) { kept = kept.copy(lower = !kept.lower) }
                    Chip("2-9", kept.digits) { kept = kept.copy(digits = !kept.digits) }
                    Chip("!@#", kept.symbols) { kept = kept.copy(symbols = !kept.symbols) }
                }
            }
            Button({ onUse?.invoke(result) ?: Clip.copy(context, result); onDismiss() }, Modifier.fillMaxWidth().padding(vertical = 8.dp)) { Text(if (onUse == null) "Copy" else "Use") }
        }
    }
}

@Composable
private fun Chip(label: String, on: Boolean, onClick: () -> Unit) = FilterChip(on, onClick, { Text(label) })

@Composable
private fun Amount(label: String, value: Int, range: IntRange, onChange: (Int) -> Unit) = Column {
    Text("$label: $value", style = MaterialTheme.typography.bodyLarge)
    Slider(value.toFloat(), { onChange(it.roundToInt()) }, valueRange = range.first.toFloat()..range.last.toFloat())
}
