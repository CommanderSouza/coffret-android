package local.coffret.android

import android.app.PendingIntent
import android.app.assist.AssistStructure
import android.app.assist.AssistStructure.ViewNode
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.Dataset
import android.service.autofill.Field
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.InlinePresentation
import android.service.autofill.Presentations
import android.service.autofill.SaveCallback
import android.service.autofill.SaveInfo
import android.service.autofill.SaveRequest
import android.text.InputType
import android.view.View
import android.view.autofill.AutofillId
import android.view.autofill.AutofillValue
import android.view.inputmethod.InlineSuggestionsRequest
import android.widget.RemoteViews
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.v1.InlineSuggestionUi
import local.coffret.core.Address
import local.coffret.core.Draft
import local.coffret.core.FieldInfo
import local.coffret.core.Forms
import local.coffret.core.Item
import local.coffret.core.Kind
import local.coffret.core.Role
import local.coffret.core.Sites

/** A login form in another app, and the address its logins are saved under. */
class Form(val target: String, val fields: List<Pair<AutofillId, Role>>, private val texts: Map<AutofillId, String>) {
    fun typed(vararg roles: Role) = fields.firstNotNullOfOrNull { (id, role) -> texts[id]?.takeIf { role in roles && it.isNotEmpty() } }

    companion object {
        fun of(structure: AssistStructure): Form? {
            val app = structure.activityComponent.packageName
            val nodes = ArrayList<ViewNode>()
            var domain: String? = null
            fun walk(node: ViewNode) {
                if (node.visibility != View.VISIBLE) return
                node.webDomain?.takeIf { it.isNotEmpty() && domain == null }?.let { domain = "${node.webScheme ?: "https"}://$it" }
                if (node.autofillId != null && node.autofillType == View.AUTOFILL_TYPE_TEXT) nodes += node
                for (i in 0 until node.childCount) walk(node.getChildAt(i))
            }
            for (i in 0 until structure.windowNodeCount) walk(structure.getWindowNodeAt(i).rootViewNode)
            val roles = Forms.roles(nodes.map(::info))
            val fields = nodes.zip(roles).mapNotNull { (node, role) -> role?.let { node.autofillId!! to it } }
            if (fields.isEmpty()) return null
            return Form(
                target = domain?.takeIf { app in Forms.browsers } ?: "androidapp://$app",
                fields = fields,
                texts = nodes.associate { it.autofillId!! to it.autofillValue?.takeIf { v -> v.isText }?.textValue?.toString().orEmpty() },
            )
        }

        private fun info(node: ViewNode): FieldInfo {
            val variation = node.inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)
            val text = InputType.TYPE_CLASS_TEXT
            return FieldInfo(
                hints = node.autofillHints?.toList().orEmpty(),
                html = node.htmlInfo?.takeIf { it.tag.equals("input", true) }?.attributes.orEmpty().associate { it.first.lowercase() to it.second.orEmpty() },
                idName = node.idEntry.orEmpty(),
                label = node.hint.orEmpty(),
                passwordInput = variation in listOf(text or InputType.TYPE_TEXT_VARIATION_PASSWORD, text or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD),
                emailInput = variation in listOf(text or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, text or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS),
            )
        }
    }
}

/**
 * Offers logins in other apps. Every suggestion opens [FillActivity] first, so Android gets a user name and
 * password only once one is chosen, and an item that asks for the master password still asks.
 */
class FillService : AutofillService() {
    override fun onFillRequest(request: FillRequest, cancel: CancellationSignal, callback: FillCallback) {
        val structure = request.fillContexts.last().structure
        if (structure.activityComponent.packageName == packageName) return callback.onSuccess(null)
        val form = Form.of(structure) ?: return callback.onSuccess(null)
        Hub.init(this)
        Hub.lockIfIdle()
        val state = Hub.state.value
        if (state.phase == Phase.LoggedOut) return callback.onSuccess(null)
        val offers = Offers(this, form, request.inlineSuggestionsRequest)
        val response = FillResponse.Builder()
        val vault = state.vault
        if (vault != null) for (item in loginsFor(vault.items, form).take(MOST)) offers.add(response, item.name!!, item.user, item.id)
        offers.add(response, if (vault == null) "Unlock Coffret" else "Search Coffret", form.target.substringAfter("://"), null)
        saveInfo(form)?.let(response::setSaveInfo)
        callback.onSuccess(response.build())
    }

    /** Lets Android offer to save what is typed by hand. */
    private fun saveInfo(form: Form): SaveInfo? {
        val passwords = form.fields.filter { it.second == Role.Password || it.second == Role.NewPassword }.map { it.first }
        if (passwords.isEmpty()) return null
        val users = form.fields.filter { it.second == Role.User }.map { it.first }
        return SaveInfo.Builder(SaveInfo.SAVE_DATA_TYPE_USERNAME or SaveInfo.SAVE_DATA_TYPE_PASSWORD, arrayOf(passwords.first())).run {
            if (users.isNotEmpty()) setOptionalIds(users.toTypedArray())
            // Web pages do not close a screen when the form is sent
            if (!Sites.isApp(form.target)) setFlags(SaveInfo.FLAG_SAVE_ON_ALL_VIEWS_INVISIBLE)
            build()
        }
    }

    override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) {
        val form = Form.of(request.fillContexts.last().structure)
        val password = form?.typed(Role.NewPassword, Role.Password) ?: return callback.onSuccess()
        pendingSave = Draft(
            Kind.Login, if (Sites.isApp(form.target)) appName(form.target.substringAfter("://")) else Sites.hostOf(form.target).orEmpty(),
            mapOf("username" to form.typed(Role.User).orEmpty(), "password" to password), listOf(Address(form.target)),
        )
        callback.onSuccess(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_SAVE), PendingIntent.FLAG_IMMUTABLE).intentSender)
    }

    private fun appName(app: String) = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(app, 0)).toString() }.getOrDefault(app)

    companion object {
        private const val MOST = 8

        /** A login typed elsewhere, on its way to the edit screen. Kept here because an intent is no place for a password. */
        var pendingSave: Draft? = null

        fun loginsFor(items: List<Item>, form: Form) = items.filter { i -> i.kind == Kind.Login && i.name != null && !i.deleted && !i.archived && i.seesSecrets && i.addresses.any { Hub.sites.matches(it.uri, it.match, form.target) } }
            .sortedByDescending { i -> i.addresses.any { Sites.hostOf(it.uri) != null && Sites.hostOf(it.uri) == Sites.hostOf(form.target) } }

        /** The values of the form's fields, or null when [item] has none for them. */
        fun dataset(form: Form, item: Item): Dataset? {
            val vault = Hub.state.value.vault ?: return null
            var any = false
            val out = Dataset.Builder()
            for ((id, role) in form.fields) {
                val value = when (role) {
                    Role.User -> item.user
                    Role.Password -> vault.password(item)
                    Role.Code -> vault.otp(item)?.code(System.currentTimeMillis() / 1000)
                    Role.NewPassword -> null
                }
                if (value.isNullOrEmpty()) continue
                out.setField(id, Field.Builder().setValue(AutofillValue.forText(value)).build())
                any = true
            }
            return if (any) out.build() else null
        }
    }
}

/** Builds the suggestions, for the keyboard's own row when it has one and for the list under the field. */
private class Offers(private val context: Context, private val form: Form, private val inline: InlineSuggestionsRequest?) {
    private var count = 0

    fun add(response: FillResponse.Builder, title: String, detail: String, item: String?) {
        val index = count++
        val look = Presentations.Builder().setMenuPresentation(row(title, detail))
        chip(index, title, detail, item == null)?.let(look::setInlinePresentation)
        // Android adds the form to this intent, so it may not be immutable; it names its activity
        val intent = Intent(context, FillActivity::class.java).putExtra(FillActivity.ITEM, item)
        val open = PendingIntent.getActivity(context, index, intent, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_CANCEL_CURRENT)
        val offer = Dataset.Builder(look.build()).setAuthentication(open.intentSender)
        for ((id, role) in form.fields) if (role != Role.NewPassword || item == null) offer.setField(id, null)
        runCatching { offer.build() }.onSuccess(response::addDataset)
    }

    private fun row(title: String, detail: String) = RemoteViews(context.packageName, R.layout.fill_row).apply {
        setTextViewText(R.id.title, title)
        setTextViewText(R.id.detail, detail)
        setViewVisibility(R.id.detail, if (detail.isEmpty()) View.GONE else View.VISIBLE)
        val colors = local.escale.theme.EscaleTheme.run { load(context); colorScheme(context, context.resources.configuration.isNightModeActive) }
        setInt(R.id.row, "setBackgroundColor", colors.surfaceContainer.argb())
        setTextColor(R.id.title, colors.onSurface.argb())
        setTextColor(R.id.detail, colors.onSurfaceVariant.argb())
        setInt(R.id.icon, "setColorFilter", colors.primary.argb())
    }

    private fun chip(index: Int, title: String, detail: String, pinned: Boolean): InlinePresentation? {
        val specs = inline?.inlinePresentationSpecs?.takeIf { it.isNotEmpty() } ?: return null
        if (index >= inline.maxSuggestionCount) return null
        val spec = specs[index.coerceAtMost(specs.lastIndex)]
        if (UiVersions.INLINE_UI_VERSION_1 !in UiVersions.getVersions(spec.style)) return null
        val about = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val slice = InlineSuggestionUi.newContentBuilder(about).setTitle(title).setContentDescription("$title $detail")
            .setStartIcon(Icon.createWithResource(context, R.drawable.sym_encrypted)).apply { if (detail.isNotEmpty() && !pinned) setSubtitle(detail) }.build().slice
        return InlinePresentation(slice, spec, false)
    }
}
