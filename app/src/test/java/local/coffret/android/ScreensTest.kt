// SPDX-License-Identifier: GPL-3.0-or-later
package local.coffret.android

import android.content.Context
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import local.coffret.core.SymKey
import local.coffret.core.Vault
import local.escale.theme.EscaleTheme
import org.json.JSONObject
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Base64

/**
 * The list, an item and the settings with the made-up vault of testdata/, drawn on the JVM in light
 * and dark and with Escale's square and round corners. `gradle :app:recordRoborazziDebug` redraws
 * src/test/screenshots.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w400dp-h800dp-xhdpi")
class ScreensTest(private val dark: Boolean, private val corner: Int) {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val name = (if (dark) "dark" else "light") + "_r$corner"
    private val data = listOf(File("../testdata"), File("testdata")).first { it.isDirectory }
    private val vault by lazy {
        Vault(JSONObject(File(data, "demo-vault.json").readText()), SymKey.of(Base64.getDecoder().decode(File(data, "demo-key.txt").readText().trim())))
    }

    @Before
    fun setUp() {
        if (dark) RuntimeEnvironment.setQualifiers("+night")
        SampleTheme.use(context, corner)
        Hub::class.java.getDeclaredField("settings").apply { isAccessible = true }
            .set(Hub, Settings(context.getSharedPreferences("settings", Context.MODE_PRIVATE)))
    }

    private fun shoot(file: String, content: @Composable () -> Unit) = captureRoboImage("src/test/screenshots/${file}_$name.png") {
        EscaleTheme {
            val scope = rememberCoroutineScope()
            val nav = remember { Nav(scope, SnackbarHostState()) }
            CompositionLocalProvider(LocalNav provides nav) { content() }
        }
    }

    private fun state() = State(phase = Phase.Open, vault = vault)

    @Test fun list() = shoot("list") { ListScreen(state(), vault, mutableStateOf(Filter.All), mutableStateOf("")) }

    @Test fun folder() = shoot("list_folder") { ListScreen(state(), vault, mutableStateOf(Filter.In(vault.folders.firstOrNull()?.id)), mutableStateOf("")) }

    @Test fun item() = shoot("item") { ItemScreen(vault, vault.items.first { it.kind == local.coffret.core.Kind.Login }.id) }

    @Test fun settings() = shoot("settings") { SettingsScreen(state()) }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0} corner={1}")
        fun cases() = listOf(arrayOf<Any>(false, 0), arrayOf<Any>(false, 24), arrayOf<Any>(true, 0), arrayOf<Any>(true, 24))
    }
}
