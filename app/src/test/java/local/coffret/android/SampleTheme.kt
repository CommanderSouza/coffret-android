// SPDX-License-Identifier: GPL-3.0-or-later
package local.coffret.android

import android.annotation.SuppressLint
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import com.google.android.material.color.utilities.DynamicColor
import com.google.android.material.color.utilities.Hct
import com.google.android.material.color.utilities.MaterialDynamicColors
import com.google.android.material.color.utilities.SchemeTonalSpot
import local.escale.theme.EscaleTheme
import org.json.JSONObject

/** Escale's theme as the launcher would send it: a sample palette and the given roundness. */
object SampleTheme {
    private val roles = listOf(
        "primary", "onPrimary", "primaryContainer", "onPrimaryContainer", "secondary", "onSecondary", "secondaryContainer",
        "onSecondaryContainer", "tertiary", "onTertiary", "tertiaryContainer", "onTertiaryContainer", "error", "onError",
        "errorContainer", "onErrorContainer", "surface", "onSurface", "onSurfaceVariant", "outline", "outlineVariant",
        "inverseSurface", "inverseOnSurface", "inversePrimary", "surfaceDim", "surfaceBright", "surfaceContainerLowest",
        "surfaceContainerLow", "surfaceContainer", "surfaceContainerHigh", "surfaceContainerHighest", "background",
        "onBackground", "surfaceTint", "scrim", "surfaceVariant",
    )

    @SuppressLint("RestrictedApi")
    private fun colors(dark: Boolean): JSONObject {
        val scheme = SchemeTonalSpot(Hct.fromInt(0xFF3C6089.toInt()), dark, 0.0)
        val dynamic = MaterialDynamicColors()
        val json = JSONObject()
        for (role in roles) json.put(role, (dynamic.javaClass.getMethod(role).invoke(dynamic) as DynamicColor).getArgb(scheme))
        return json
    }

    private fun JSONObject.toBundle() = Bundle().also { b -> keys().forEach { b.putInt(it, getInt(it)) } }

    /**
     * Keeps the theme and stands in for Escale's provider, as the app asks it again whenever it
     * comes to the front; without it the app would drop the kept theme.
     */
    fun use(context: Context, corner: Int) {
        val light = colors(false)
        val dark = colors(true)
        val theme = JSONObject().put("corner", corner).put("light", light).put("dark", dark)
        context.getSharedPreferences("escale_theme", Context.MODE_PRIVATE).edit().putString("theme", theme.toString()).commit()
        val escale = if (context.packageName.endsWith(".debug")) "local.escale.android.debug" else "local.escale.android"
        val info = ProviderInfo().apply { authority = "$escale.theme"; packageName = escale; name = "Theme"; exported = true }
        val packages = shadowOf(context.packageManager)
        if (runCatching { context.packageManager.getPackageInfo(escale, 0) }.isFailure)
            packages.installPackage(PackageInfo().apply { packageName = escale; applicationInfo = ApplicationInfo().apply { packageName = escale } })
        packages.addOrUpdateProvider(info)
        val answer = Bundle().apply {
            putInt("version", 1); putInt("corner", corner); putBundle("light", light.toBundle()); putBundle("dark", dark.toBundle())
        }
        Robolectric.buildContentProvider(Launcher::class.java).create(info).get().answer = answer
        EscaleTheme::class.java.getDeclaredField("loaded").apply { isAccessible = true }.setBoolean(EscaleTheme, false)
        EscaleTheme.load(context)
    }

    class Launcher : ContentProvider() {
        var answer: Bundle? = null
        override fun call(method: String, arg: String?, extras: Bundle?) = answer
        override fun onCreate() = true
        override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<out String>?) = 0
    }
}
