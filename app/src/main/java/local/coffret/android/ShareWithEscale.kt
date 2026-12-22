package local.coffret.android

import android.content.Context
import android.os.Bundle
import local.coffret.core.Kind
import local.escale.integration.EscaleProvider

/**
 * Item names for Escale's search: `search`, with the words in arg and a `limit`. Never a secret, not even a
 * user name. `ready` is false while the vault is locked, unless the names may be shared then too.
 */
class ShareWithEscale : EscaleProvider() {
    private class Row(val id: String, val name: String, val host: String, val kind: Int)

    override fun answer(context: Context, method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != "search") return null
        Hub.init(context)
        Hub.lockIfIdle()
        val open = Hub.state.value.vault?.items?.filter { it.name != null && !it.deleted && !it.archived }?.map { Row(it.id, it.name!!, it.host.orEmpty(), it.kind?.number ?: 0) }
        val rows = open ?: Hub.sharedNames()?.let { all ->
            (0 until all.length()).map { all.getJSONObject(it) }.map { Row(it.getString("id"), it.getString("name"), it.getString("host"), it.getInt("kind")) }
        }
        val out = Bundle()
        out.putBoolean("ready", rows != null)
        val words = arg.orEmpty().trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (rows == null || words.isEmpty()) return out
        val found = rows.filter { r -> words.all { r.name.contains(it, true) || r.host.contains(it, true) } }
            .sortedByDescending { it.name.startsWith(words.first(), true) }.take(extras?.getInt("limit", 10) ?: 10)
        out.putStringArray("ids", found.map { it.id }.toTypedArray())
        out.putStringArray("names", found.map { it.name }.toTypedArray())
        out.putStringArray("details", found.map { r -> r.host.ifEmpty { Kind.of(r.kind)?.label.orEmpty() } }.toTypedArray())
        out.putIntArray("kinds", found.map { it.kind }.toIntArray())
        return out
    }
}
