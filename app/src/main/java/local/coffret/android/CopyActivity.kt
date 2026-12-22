package local.coffret.android

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import local.coffret.core.Item
import local.escale.theme.EscaleTheme

/** Unlocks, or asks for the master password when the item wants it, then copies what Escale's search asked for. */
class CopyActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        keepPrivate()
        Hub.init(this)
        Hub.lockIfIdle()
        val id = intent.data?.schemeSpecificPart ?: return finish()
        setContent { EscaleTheme { Copy(id) } }
    }

    @Composable
    private fun Copy(id: String) {
        val state by Hub.state.collectAsStateWithLifecycle()
        val vault = state.vault
        if (state.phase == Phase.LoggedOut) return finish()
        if (vault == null) return Surface(Modifier.fillMaxSize()) { UnlockPage(state) }
        val item = vault[id]
        val what = intent.getIntExtra(WHAT, ShareWithEscale.PASSWORD)
        if (item == null) LaunchedEffect(Unit) { done(null) }
        else Asked(item, what != ShareWithEscale.USER, ::finish) { done(ShareWithEscale.secret(vault, item, what)) }
    }

    private fun done(value: String?) {
        if (value != null) Clip.copy(this, value) else Toast.makeText(this, "Nothing to copy", Toast.LENGTH_SHORT).show()
        Hub.touch()
        finish()
    }

    override fun onUserInteraction() = Hub.touch()

    override fun onStop() {
        super.onStop()
        Hub.left()
        if (!isFinishing) finish()
    }

    companion object {
        const val WHAT = "what"
    }
}
