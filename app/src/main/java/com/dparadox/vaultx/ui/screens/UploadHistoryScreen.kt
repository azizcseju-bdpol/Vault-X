@file:OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.dparadox.vaultx.ui.screens

import android.widget.Toast
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.dparadox.vaultx.VaultXApp
import com.dparadox.vaultx.data.db.TgUpload
import com.dparadox.vaultx.data.files.FileOps
import com.dparadox.vaultx.work.TelegramReconcile
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val histFmt = SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault())

/** One line of the history list, whichever table it came from. */
private data class HistRow(
    val key: String, val at: Long, val name: String, val detail: String, val channel: String,
    val state: Int, val kind: String,
    /** Set for rows that are real Telegram uploads: those can be multi-selected and bulk-deleted. */
    val upload: TgUpload? = null
)

/**
 * Full-screen upload history: everything that reached Telegram (all channels), what the scheduled backup uploaded,
 * and uploads that are still waiting or failed. Newest first, filter by channel and by kind.
 */
@Composable
fun UploadHistoryScreen(nav: NavController) {
    val ctx = LocalContext.current
    val sl = remember { (ctx.applicationContext as VaultXApp).sl }
    val uploads by sl.db.tgDao().all().collectAsState(emptyList())
    val queue by sl.db.queueDao().all().collectAsState(emptyList())
    val backups by sl.db.backupDao().recent().collectAsState(emptyList())
    val targets by sl.db.targetDao().all().collectAsState(emptyList())
    var kind by rememberSaveable { mutableStateOf("all") }       // all, uploaded, backup, pending
    var channel by rememberSaveable { mutableStateOf("") }        // "" = every channel
    var query by rememberSaveable { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    var selectMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var bulkDeleteConfirm by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }

    fun chName(id: String?): String = when {
        id.isNullOrBlank() -> "Default channel"
        id == "me" -> "Saved Messages"
        else -> targets.firstOrNull { it.chatId == id }?.title ?: id
    }

    val rows = remember(uploads, queue, backups, targets) {
        val l = ArrayList<HistRow>()
        uploads.forEach { u ->
            l += HistRow("u${u.id}", u.uploadedAt, u.fileName,
                FileOps.formatSize(u.fileSize) + if (u.folderPath.isNotBlank()) " • ${u.folderPath}" else "",
                u.chatId, 0, "uploaded", u)
        }
        backups.forEach { b ->
            l += HistRow("b${b.fp}|${b.chatId}", b.backedUpAt, File(b.path).name, FileOps.formatSize(b.size) + " • " + b.path, b.chatId, 0, "backup")
        }
        queue.filter { it.status != "DONE" }.forEach { q ->
            l += HistRow("q${q.id}", q.createdAt, File(q.path).name,
                q.status + (q.error?.let { " — $it" } ?: ""), q.chatId.orEmpty(),
                if (q.status == "FAILED") 2 else 1, "pending")
        }
        l.sortedByDescending { it.at }
    }
    val shown = rows.filter {
        (kind == "all" || it.kind == kind) &&
            (channel.isEmpty() || it.channel == channel) &&
            (query.isBlank() || it.name.contains(query, true) || it.detail.contains(query, true))
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ nav.popBackStack() }) { Icon(Icons.Rounded.ArrowBack, "Back") }
            Column(Modifier.weight(1f)) {
                Text("Upload history", style = MaterialTheme.typography.headlineSmall)
                Text("${shown.size} of ${rows.size} entries", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        OutlinedTextField(query, { query = it }, singleLine = true, placeholder = { Text("Search history") },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        LazyRow(contentPadding = PaddingValues(16.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("all" to "All", "uploaded" to "Uploaded", "backup" to "Backup", "pending" to "Waiting / failed").forEach { (k, l) ->
                item { FilterChip(kind == k, { kind = k }, { Text(l) }) }
            }
        }
        if (targets.size > 1) {
            LazyRow(contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { FilterChip(channel.isEmpty(), { channel = "" }, { Text("All channels") }) }
                items(targets, key = { it.chatId }, contentType = { "row" }) { t -> FilterChip(channel == t.chatId, { channel = if (channel == t.chatId) "" else t.chatId }, { Text(t.title, maxLines = 1) }) }
            }
        }
        // Multi-select bulk delete for uploaded rows (Select button or long-press a row).
        val shownUploads = shown.mapNotNull { it.upload }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!selectMode) {
                FilledTonalButton({ selectMode = true }, enabled = shownUploads.isNotEmpty()) {
                    Icon(Icons.Rounded.CheckBox, null); Spacer(Modifier.width(4.dp)); Text("Select")
                }
                Text("Long-press an uploaded file to select several", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
            } else {
                val allShown = shownUploads.isNotEmpty() && shownUploads.all { it.id in selectedIds }
                Text("${selectedIds.size} selected", style = MaterialTheme.typography.labelLarge)
                TextButton({
                    selectedIds = if (allShown) selectedIds - shownUploads.map { it.id }.toSet()
                    else selectedIds + shownUploads.map { it.id }
                }, enabled = shownUploads.isNotEmpty()) { Text(if (allShown) "Unselect all" else "Select all (${shownUploads.size})") }
                FilledTonalButton(
                    { bulkDeleteConfirm = true },
                    enabled = selectedIds.isNotEmpty() && !deleting,
                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                ) {
                    Icon(Icons.Rounded.Delete, null); Spacer(Modifier.width(4.dp))
                    Text(if (deleting) "Deleting…" else "Delete selected (${selectedIds.size})")
                }
                TextButton({ selectMode = false; selectedIds = emptySet() }, enabled = !deleting) { Text("Cancel") }
            }
        }
        if (bulkDeleteConfirm) {
            val chosen = uploads.filter { it.id in selectedIds }
            AlertDialog(
                onDismissRequest = { bulkDeleteConfirm = false },
                title = { Text("Delete ${chosen.size} file(s) from Telegram?") },
                text = {
                    AdvancedWarning(
                        "Advanced warning: the selected files will be removed from their channel for everybody, " +
                            "and their local list entries, backup records and cached copies will be cleared. This cannot be undone."
                    )
                },
                confirmButton = {
                    TextButton(enabled = !deleting, onClick = {
                        bulkDeleteConfirm = false
                        deleting = true
                        scope.launch {
                            val (done, errors) = TelegramReconcile.deleteUploads(ctx, sl, chosen)
                            deleting = false
                            selectedIds = selectedIds - done.map { it.id }.toSet()
                            if (selectedIds.isEmpty()) selectMode = false
                            Toast.makeText(
                                ctx,
                                when {
                                    errors.isEmpty() -> "Deleted ${done.size} file(s) from Telegram"
                                    done.isEmpty() -> "Delete failed: ${errors.first()}"
                                    else -> "Deleted ${done.size} file(s); ${errors.size} failed: ${errors.first()}"
                                },
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }) { Text("Delete all") }
                },
                dismissButton = { TextButton({ bulkDeleteConfirm = false }) { Text("Cancel") } }
            )
        }
        HorizontalDivider()
        LazyColumn(contentPadding = PaddingValues(bottom = 32.dp), modifier = Modifier.fillMaxSize()) {
            if (shown.isEmpty()) item { Text("Nothing here yet.", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.outline) }
            items(shown, key = { it.key }, contentType = { "row" }) { r ->
                val up = r.upload
                ListItem(
                    modifier = if (up != null) Modifier.combinedClickable(
                        onClick = {
                            if (selectMode) selectedIds =
                                if (up.id in selectedIds) selectedIds - up.id else selectedIds + up.id
                        },
                        onLongClick = { selectMode = true; selectedIds = selectedIds + up.id }
                    ) else Modifier,
                    headlineContent = { Text(r.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        Column {
                            Text(r.detail, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(
                                histFmt.format(Date(r.at)) + " • → " + chName(r.channel),
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline
                            )
                        }
                    },
                    leadingContent = {
                        if (selectMode && up != null) {
                            Checkbox(up.id in selectedIds, { on ->
                                selectedIds = if (on) selectedIds + up.id else selectedIds - up.id
                            })
                        } else when (r.state) {
                            0 -> Icon(if (r.kind == "backup") Icons.Rounded.CloudDone else Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
                            1 -> Icon(Icons.Rounded.Schedule, null, tint = MaterialTheme.colorScheme.tertiary)
                            else -> Icon(Icons.Rounded.ErrorOutline, null, tint = MaterialTheme.colorScheme.error)
                        }
                    }
                )
            }
        }
    }
}
