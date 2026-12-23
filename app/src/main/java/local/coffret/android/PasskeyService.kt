package local.coffret.android

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.CancellationSignal
import android.os.OutcomeReceiver
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.CreateCredentialUnknownException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialUnknownException
import androidx.credentials.provider.AuthenticationAction
import androidx.credentials.provider.BeginCreateCredentialRequest
import androidx.credentials.provider.BeginCreateCredentialResponse
import androidx.credentials.provider.BeginCreatePublicKeyCredentialRequest
import androidx.credentials.provider.BeginGetCredentialRequest
import androidx.credentials.provider.BeginGetCredentialResponse
import androidx.credentials.provider.BeginGetPublicKeyCredentialOption
import androidx.credentials.provider.CreateEntry
import androidx.credentials.provider.CredentialProviderService
import androidx.credentials.provider.ProviderClearCredentialStateRequest
import androidx.credentials.provider.PublicKeyCredentialEntry
import local.coffret.core.Item
import local.coffret.core.Passkey
import local.coffret.core.Vault
import local.coffret.core.WebAuthn
import java.util.concurrent.atomic.AtomicInteger

/**
 * Tells Android which passkeys there are for a site. Nothing is signed here: each one opens [PasskeyActivity],
 * which checks who is asking.
 */
class PasskeyService : CredentialProviderService() {
    override fun onBeginGetCredentialRequest(request: BeginGetCredentialRequest, cancel: CancellationSignal, callback: OutcomeReceiver<BeginGetCredentialResponse, GetCredentialException>) {
        try {
            callback.onResult(offers(this, request))
        } catch (e: Exception) {
            callback.onError(GetCredentialUnknownException(e.message))
        }
    }

    override fun onBeginCreateCredentialRequest(request: BeginCreateCredentialRequest, cancel: CancellationSignal, callback: OutcomeReceiver<BeginCreateCredentialResponse, CreateCredentialException>) {
        Hub.init(this)
        val state = Hub.state.value
        val answer = BeginCreateCredentialResponse.Builder()
        try {
            if (request is BeginCreatePublicKeyCredentialRequest && state.phase != Phase.LoggedOut && WebAuthn.Create(request.requestJson).supported)
                answer.addCreateEntry(CreateEntry.Builder(state.email, page(this, PasskeyActivity.CREATE)).setIcon(icon(this)).build())
            callback.onResult(answer.build())
        } catch (e: Exception) {
            callback.onError(CreateCredentialUnknownException(e.message))
        }
    }

    /** Coffret remembers nothing about who is logged in where. */
    override fun onClearCredentialStateRequest(request: ProviderClearCredentialStateRequest, cancel: CancellationSignal, callback: OutcomeReceiver<Void?, ClearCredentialException>) = callback.onResult(null)

    companion object {
        private val count = AtomicInteger()

        /** Android adds the request to the intent, so it may not be immutable; it names its activity. */
        private fun page(context: Context, action: String, item: String? = null, passkey: ByteArray? = null): PendingIntent = PendingIntent.getActivity(
            context, count.incrementAndGet(), Intent(context, PasskeyActivity::class.java).setAction(action).putExtra(PasskeyActivity.ITEM, item).putExtra(PasskeyActivity.PASSKEY, passkey),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_ONE_SHOT,
        )

        private fun icon(context: Context) = Icon.createWithResource(context, R.drawable.sym_encrypted)

        fun usable(vault: Vault, accepts: (Passkey) -> Boolean): List<Pair<Item, Passkey>> =
            vault.items.filter { it.passkeys > 0 && !it.deleted && !it.archived }.flatMap { i -> vault.passkeys(i).filter(accepts).map { i to it } }

        /** The passkeys for what [request] asks, or a way to unlock. */
        fun offers(context: Context, request: BeginGetCredentialRequest): BeginGetCredentialResponse {
            Hub.init(context)
            Hub.lockIfIdle()
            val answer = BeginGetCredentialResponse.Builder()
            val options = request.beginGetCredentialOptions.filterIsInstance<BeginGetPublicKeyCredentialOption>()
            val state = Hub.state.value
            val vault = state.vault
            if (options.isEmpty() || state.phase == Phase.LoggedOut) return answer.build()
            if (vault == null) return answer.addAuthenticationAction(AuthenticationAction.Builder("Unlock Coffret", page(context, PasskeyActivity.UNLOCK)).build()).build()
            for (option in options) for ((item, passkey) in usable(vault, WebAuthn.Get(option.requestJson)::accepts))
                answer.addCredentialEntry(PublicKeyCredentialEntry.Builder(context, passkey.label, page(context, PasskeyActivity.GET, item.id, passkey.id), option).setDisplayName(item.name).setIcon(icon(context)).build())
            return answer.build()
        }
    }
}
