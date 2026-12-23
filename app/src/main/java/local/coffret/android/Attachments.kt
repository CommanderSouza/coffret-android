package local.coffret.android

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import local.coffret.core.Attachment
import local.coffret.core.Item
import java.io.File
import java.io.IOException

/** The files of an item: a tap opens one, its menu saves or deletes it. */
@Composable
fun Attachments(item: Item, attachments: List<Attachment>, guarded: (() -> Unit) -> Unit) {
    val context = LocalContext.current
    val nav = LocalNav.current
    /** The ID of the attachment being worked on, or the empty one of a new file. */
    var busy by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf<Attachment?>(null) }
    var deleting by remember { mutableStateOf<Attachment?>(null) }

    fun work(id: String, done: String? = null, block: suspend () -> Unit) {
        if (busy != null) return
        busy = id
        nav.run(done) {
            try {
                block()
            } finally {
                busy = null
            }
        }
    }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { to ->
        val attachment = saving ?: return@rememberLauncherForActivityResult
        saving = null
        if (to != null) work(attachment.id, "Saved") { Hub.saveAttachment(item, attachment, to) }
    }
    val add = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { from -> if (from != null) work("", "Added") { Hub.attach(item, from) } }

    if (attachments.isNotEmpty() || item.editable && !item.deleted) Section("Attachments") {
        for (a in attachments) Line(a.name, a.size, R.drawable.sym_attach_file, busy == null, { guarded { work(a.id) { show(context, Hub.openAttachment(item, a)) } } }) {
            if (busy == a.id) CircularProgressIndicator(Modifier.padding(end = 12.dp).size(24.dp), strokeWidth = 2.dp) else Box {
                var open by remember { mutableStateOf(false) }
                SymButton(R.drawable.sym_more_vert, "More for ${a.name}") { open = true }
                DropdownMenu(open, { open = false }) {
                    DropdownMenuItem({ Text("Save to the phone") }, { open = false; guarded { saving = a; Hub.elsewhere(); save.launch(a.name) } }, leadingIcon = { Sym(R.drawable.sym_download) })
                    if (item.editable) DropdownMenuItem({ Text("Delete") }, { open = false; deleting = a }, leadingIcon = { Sym(R.drawable.sym_delete) })
                }
            }
        }
        if (item.editable && !item.deleted) Line("Add a file", if (busy == "") "Encrypting and sending" else null, R.drawable.sym_add, busy == null, { Hub.elsewhere(); add.launch(arrayOf("*/*")) })
    }
    deleting?.let { a -> Confirm("Delete ${a.name}?", "The file cannot be brought back.", "Delete", { deleting = null }) { work(a.id, "Deleted") { Hub.deleteAttachment(item, a) } } }
}

/** Lends the file to the app that is chosen, for reading only. */
private fun show(context: Context, file: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "application/octet-stream"
    val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    view.clipData = ClipData.newRawUri(null, uri)
    try {
        Hub.elsewhere()
        context.startActivity(view)
    } catch (_: ActivityNotFoundException) {
        throw IOException("No app opens this kind of file: save it to the phone instead")
    }
}

/** The name that the app a file comes from gives it. */
fun describe(context: Context, uri: Uri): String = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: uri.lastPathSegment ?: "file"
