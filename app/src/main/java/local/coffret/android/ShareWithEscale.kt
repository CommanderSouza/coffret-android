package local.coffret.android

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import local.coffret.core.Item
import local.coffret.core.Kind
import local.coffret.core.Vault
import local.escale.integration.EscaleProvider

/**
 * What Escale's search can do here:
 *
 * - `search`, with the words in arg and a `limit`: the items' names, never a secret. `ready` is false while the
 *   vault is locked, unless the names may be shared then too; user names come only from an open vault.
 * - `copy`, with an item's id in arg and `what` ([PASSWORD], [USER] or [CODE]): Coffret copies it itself, and
 *   Escale never sees it. When a person has to unlock or confirm first, `done` is false and `ask` opens the page
 *   for that. Only Escale gets it: a page that any app could open would let it take passwords by the clipboard.
 */
class ShareWithEscale : EscaleProvider() {
    private class Row(val id: String, val name: String, val host: String, val user: String, val kind: Int, val offers: Int)

    override fun answer(context: Context, method: String, arg: String?, extras: Bundle?): Bundle? {
        Hub.init(context)
        Hub.lockIfIdle()
        return when (method) {
            "search" -> search(arg.orEmpty(), extras?.getInt("limit", 10) ?: 10)
            "copy" -> copy(context, arg.orEmpty(), extras?.getInt("what") ?: PASSWORD)
            else -> null
        }
    }

    private fun search(query: String, limit: Int): Bundle {
        val vault = Hub.state.value.vault
        val open = vault?.items?.filter { it.name != null && !it.deleted && !it.archived }?.map {
            Row(it.id, it.name!!, it.host.orEmpty(), it.user.orEmpty().takeIf { _ -> it.kind == Kind.Login }.orEmpty(), it.kind?.number ?: 0, offers(vault, it))
        }
        val rows = open ?: Hub.sharedNames()?.let { all ->
            (0 until all.length()).map { all.getJSONObject(it) }.map {
                val kind = it.getInt("kind")
                Row(it.getString("id"), it.getString("name"), it.getString("host"), "", kind, if (kind == Kind.Login.number) PASSWORD else 0)
            }
        }
        val out = Bundle()
        out.putBoolean("ready", rows != null)
        val words = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (rows == null || words.isEmpty()) return out
        val found = rows.filter { r -> words.all { r.name.contains(it, true) || r.host.contains(it, true) || r.user.contains(it, true) } }
            .sortedByDescending { it.name.startsWith(words.first(), true) }.take(limit)
        out.putStringArray("ids", found.map { it.id }.toTypedArray())
        out.putStringArray("names", found.map { it.name }.toTypedArray())
        out.putStringArray("details", found.map { r -> r.user.ifEmpty { r.host.ifEmpty { Kind.of(r.kind)?.label.orEmpty() } } }.toTypedArray())
        out.putIntArray("kinds", found.map { it.kind }.toIntArray())
        out.putIntArray("offers", found.map { it.offers }.toIntArray())
        return out
    }

    private fun copy(context: Context, id: String, what: Int): Bundle {
        val vault = Hub.state.value.vault
        val item = vault?.get(id)
        val out = Bundle()
        if (vault != null && item != null && !(item.guarded && what != USER)) {
            val value = secret(vault, item, what)
            if (value != null) Clip.copy(context, value)
            Hub.touch()
            out.putBoolean("done", value != null)
        } else {
            out.putBoolean("done", false)
            // The address tells the pages of different items apart, as Android ignores the extras for that
            val page = Intent(context, CopyActivity::class.java).setData(Uri.fromParts("item", id, null)).putExtra(CopyActivity.WHAT, what)
            out.putParcelable("ask", PendingIntent.getActivity(context, what, page, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_CANCEL_CURRENT))
        }
        return out
    }

    companion object {
        const val PASSWORD = 1
        const val USER = 2
        const val CODE = 4

        private fun offers(vault: Vault, item: Item) = when {
            item.kind != Kind.Login -> 0
            else -> (if (item.seesSecrets) PASSWORD else 0) or (if (item.user.isNullOrEmpty()) 0 else USER) or (if (item.seesSecrets && vault.otp(item) != null) CODE else 0)
        }

        fun secret(vault: Vault, item: Item, what: Int): String? = when (what) {
            USER -> item.user
            CODE -> vault.otp(item)?.code(System.currentTimeMillis() / 1000)
            else -> vault.password(item)
        }?.ifEmpty { null }
    }
}
