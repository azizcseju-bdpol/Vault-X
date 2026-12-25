@file:OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.dparadox.vaultx.ui.screens

import com.dparadox.vaultx.ui.components.VxSwitch

import android.os.Environment
import android.widget.Toast
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.saveable.rememberSaveable
import com.dparadox.vaultx.VaultXApp
import com.dparadox.vaultx.ui.MainViewModel
import com.dparadox.vaultx.data.db.QueueItem
import com.dparadox.vaultx.data.db.TgUpload
import com.dparadox.vaultx.data.files.FileOps
import com.dparadox.vaultx.ui.openWithChooser
import com.dparadox.vaultx.ui.components.*
import com.dparadox.vaultx.ui.theme.*
import com.dparadox.vaultx.work.BackupScheduler
import com.dparadox.vaultx.work.CloudRefreshScheduler
import com.dparadox.vaultx.work.TelegramReconcile
import com.dparadox.vaultx.work.RestoreManager
import com.dparadox.vaultx.work.TransferTracker
import com.dparadox.vaultx.work.Uploads
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File

@Composable
fun CloudScreen(main: MainViewModel, nav: androidx.navigation.NavController) {
    val ctx = LocalContext.current
    val sl = remember { (ctx.applicationContext as VaultXApp).sl }
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableStateOf(-1) } // -1 = no section window open
    val chatId by sl.settings.tgChat.collectAsState("")
    // Only the files of the selected channel: after a channel change the list follows the new channel.
    val uploads by remember(chatId) { sl.db.tgDao().allFor(com.dparadox.vaultx.data.chatKey(chatId)) }.collectAsState(emptyList())
    val queue by sl.db.queueDao().all().collectAsState(emptyList())
    val backups by sl.db.backupDao().recent().collectAsState(emptyList())
    val backupCount by sl.db.backupDao().count().collectAsState(0)
    val xfer by sl.transfers.state.collectAsState()
    val mode by sl.settings.tgMode.collectAsState("bot")
    var syncing by remember { mutableStateOf(false) }
    var syncMsg by remember { mutableStateOf("") }
    var folderFilter by rememberSaveable { mutableStateOf("") }
    var status by remember { mutableStateOf("Checking Telegram…") }
    var filter by rememberSaveable { mutableStateOf("") }
    var picker by remember { mutableStateOf(false) }
    var channelsDialog by remember { mutableStateOf(false) }
    var encCountdown by remember { mutableStateOf(false) }
    var editUpload by remember { mutableStateOf<TgUpload?>(null) }
    var deleteUpload by remember { mutableStateOf<TgUpload?>(null) }
    // Multi-select in the Uploads list (Select button or long-press), for bulk delete.
    var selectMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var bulkDeleteConfirm by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var backupSyncing by remember { mutableStateOf(false) }
    var backupSyncMsg by remember { mutableStateOf("") }
    var editQueue by remember { mutableStateOf<QueueItem?>(null) }
    val chatName by sl.settings.tgChatName.collectAsState("")
    // Channels ticked in the picker and their backup folders; the chip row switches which one the Cloud tab shows.
    val targets by sl.db.targetDao().all().collectAsState(emptyList())
    val encOn by sl.settings.encEnabled.collectAsState(false)
    val encRing by sl.settings.encRing.collectAsState(com.dparadox.vaultx.security.EncKeyring.EMPTY)
    val targetFolders by sl.db.targetDao().allFolders().collectAsState(emptyList())

    LaunchedEffect(Unit) {
        // Background refresh every 15 minutes keeps Cloud/Backup matching Telegram (TDLib mode).
        runCatching { CloudRefreshScheduler.apply(ctx, sl.settings) }
        status = sl.telegram.getMe().fold({ "Connected as @$it" }, { "Not connected: ${it.message}" })
    }
    // Selection belongs to one channel's list; never carry it across a channel switch.
    LaunchedEffect(chatId) { selectedIds = emptySet(); selectMode = false }

    // Leaving the Uploads section auto-cancels selection: closing its window (Back / dismiss)
    // or switching to Queue / Backup / DB must not bring the checkboxes and the old selection
    // back on the next visit. The section is a dialog over this screen, so its state lives
    // here and would otherwise survive being closed and reopened. Leaving the Cloud tab
    // disposes this screen, and the selection state above is plain remember, so it is gone
    // on return as well. A bulk delete already running keeps its captured list and finishes
    // normally; only the selection UI is cleared.
    LaunchedEffect(tab) {
        if (tab != 0) {
            selectMode = false
            selectedIds = emptySet()
            bulkDeleteConfirm = false
        }
    }

    // TDLib can read the channel: Telegram is the source of truth. New files are added and local entries
    // whose message was deleted directly in Telegram are removed (the old sync only ever added).
    suspend fun syncChannel() {
        if (syncing) return
        syncing = true
        TelegramReconcile.syncChat(sl)
            .onSuccess { syncMsg = it.describe() }
            .onFailure { syncMsg = it.message ?: "Could not read the channel" }
        syncing = false
    }

    // Backup section refresh: reconcile every selected channel, clearing stale backup records too.
    suspend fun syncBackup() {
        if (backupSyncing) return
        backupSyncing = true
        TelegramReconcile.syncAll(sl)
            .onSuccess { backupSyncMsg = it.describe() }
            .onFailure { backupSyncMsg = it.message ?: "Could not refresh from Telegram" }
        backupSyncing = false
    }
    LaunchedEffect(tab, mode, chatId) { if (tab == 0 && mode == "tdlib") syncChannel() }

    // Folder/name come from the Telegram caption (editable), so never let them climb out of VaultX_Restore.
    fun safePath(part: String) = part.split('/', '\\').filter { it.isNotBlank() && it != "." && it != ".." }.joinToString("/")

    fun dest(u: TgUpload): File {
        val folder = safePath(u.folderPath)
        val name = safePath(u.fileName).replace("/", "_").ifBlank { "file" }
        return File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "VaultX_Restore/" + (if (folder.isEmpty()) "" else "$folder/") + name
        )
    }

    fun inFolder(u: TgUpload) = folderFilter.isEmpty() || u.folderPath == folderFilter || u.folderPath.startsWith("$folderFilter/")

    val restore by sl.restores.state.collectAsState()
    val restoreMsg by RestoreManager.lastResult.collectAsState()

    // Restore runs in a foreground service (progress in the notification panel too), four files at a time;
    // big files that were uploaded in parts are joined again.
    fun download(list: List<TgUpload>) {
        if (list.isEmpty()) { Toast.makeText(ctx, "Nothing to restore", Toast.LENGTH_SHORT).show(); return }
        if (RestoreManager.running) { Toast.makeText(ctx, "A restore is already running", Toast.LENGTH_SHORT).show(); return }
        RestoreManager.start(ctx, sl, list)
    }

    // Download one file to the cache and let the user pick the app (browser / video player / ...).
    fun openWith(u: TgUpload) {
        scope.launch {
            val dir = File(ctx.cacheDir, "open").apply { mkdirs() }
            val rawName = safePath(u.fileName).replace("/", "_").ifBlank { "file" }
            val enc = com.dparadox.vaultx.security.VxCrypt.isEncryptedName(rawName)
            val target = File(dir, if (enc) com.dparadox.vaultx.security.VxCrypt.plainName(rawName).ifBlank { "file" } else rawName)
            val expected = if (enc) com.dparadox.vaultx.security.VxCrypt.plainSize(u.fileSize) else u.fileSize
            Toast.makeText(ctx, "Downloading ${u.fileName}…", Toast.LENGTH_SHORT).show()
            val r: Result<Unit> = if (target.exists() && target.length() == expected && expected > 0) Result.success(Unit)
            else if (!enc) sl.telegram.download(u.fileId, target.also { it.delete() }).map { }
            else {
                // encrypted upload: download the .vxenc file, then decrypt it with the keys of this phone
                val encFile = File(dir, "$rawName.dl")
                val ring = sl.settings.encRing.first()
                sl.telegram.download(u.fileId, encFile.also { it.delete() }).mapCatching {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        try {
                            target.delete()
                            com.dparadox.vaultx.security.VxCrypt.decryptFile(encFile, target) { kid -> ring.keyFor(kid) }
                        } catch (e: Exception) { target.delete(); throw e } finally { encFile.delete() }
                    }
                }
            }
            r.onSuccess { openWithChooser(ctx, target) }
                .onFailure { Toast.makeText(ctx, "Failed: ${it.message}", Toast.LENGTH_LONG).show() }
        }
    }

    fun resend(u: TgUpload) {
        scope.launch {
            sl.telegram.resend(u.chatId, u.messageId, u.fileId).onSuccess { sent ->
                sl.db.tgDao().insert(u.copy(id = 0, chatId = sent.chatId, messageId = sent.messageId, uploadedAt = System.currentTimeMillis()))
                Toast.makeText(ctx, "Sent again", Toast.LENGTH_SHORT).show()
            }.onFailure { Toast.makeText(ctx, "Resend failed: ${it.message}", Toast.LENGTH_LONG).show() }
        }
    }

    // Removes the message from the Telegram channel, then the local row, backup record and cached copy.
    fun deleteFromTelegram(u: TgUpload) {
        scope.launch {
            val (done, errors) = TelegramReconcile.deleteUploads(ctx, sl, listOf(u))
            if (done.isNotEmpty()) {
                selectedIds = selectedIds - u.id
                com.dparadox.vaultx.ui.Feedback.delete(ctx)
                Toast.makeText(ctx, "Deleted from Telegram", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(ctx, "Delete failed: ${errors.firstOrNull() ?: "unknown error"}", Toast.LENGTH_LONG).show()
            }
        }
    }

    // Bulk delete: one Telegram delete per selected file; only confirmed deletions leave the local list.
    fun bulkDelete(list: List<TgUpload>) {
        if (list.isEmpty() || deleting) return
        deleting = true
        scope.launch {
            val (done, errors) = TelegramReconcile.deleteUploads(ctx, sl, list)
            deleting = false
            selectedIds = selectedIds - done.map { it.id }.toSet()
            if (selectedIds.isEmpty()) selectMode = false
            if (done.isNotEmpty()) com.dparadox.vaultx.ui.Feedback.delete(ctx)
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
    }

    fun saveEdit(u: TgUpload, text: String) {
        scope.launch {
            val name = text.substringAfterLast('/').ifBlank { u.fileName }
            val folder = if (text.contains('/')) text.substringBeforeLast('/') else ""
            sl.telegram.editCaption(u.chatId, u.messageId, text).onSuccess {
                sl.db.tgDao().rename(u.id, name, folder)
                Toast.makeText(ctx, "Caption updated", Toast.LENGTH_SHORT).show()
            }.onFailure { Toast.makeText(ctx, "Edit failed: ${it.message}", Toast.LENGTH_LONG).show() }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        VxTopAppBar(onSettings = { nav.navigate("settings") })
        Row(
            Modifier.fillMaxWidth().padding(horizontal = VxSpace.screen, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(VxSpace.sm)
        ) {
            Text("Telegram Cloud", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            VxStatusPill(
                label = if (status.startsWith("Connected")) "Connected" else if (status.startsWith("Not connected")) "Offline" else "Checking",
                tone = if (status.startsWith("Connected")) VxTone.Success else if (status.startsWith("Not connected")) VxTone.Warning else VxTone.Info
            )
        }
        Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = VxSpace.screen))
        if (status.startsWith("Not connected")) TextButton({ nav.navigate("settings") }, Modifier.padding(horizontal = 8.dp)) { Text("Open Telegram settings") }
        Card(Modifier.fillMaxWidth().padding(16.dp, 8.dp)) {
          Column {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (targets.size > 1) "Upload channels (${targets.size})" else "Upload destination", style = MaterialTheme.typography.labelMedium)
                    Text(
                        if (targets.isNotEmpty()) targets.joinToString(", ") { it.title }
                        else chatName.ifBlank { if (chatId.isBlank()) "Saved Messages / not chosen" else chatId },
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                FilledTonalButton({ picker = true }) { Text("Choose / create") }
            }
            // quick on/off for encrypted upload (the key is created in Settings → Encrypted upload)
            Row(Modifier.padding(16.dp, 0.dp, 16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Lock, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Encrypted upload", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                VxSwitch(encOn, { on ->
                    if (!on) scope.launch { sl.settings.setEncEnabled(false) }
                    else encCountdown = true
                })
                if (encCountdown) EncryptedCountdownDialog(
                    onDismiss = { encCountdown = false },
                    onConfirm = {
                        encCountdown = false
                        if (encRing.activeKey() != null) scope.launch { sl.settings.setEncEnabled(true) }
                        else {
                            Toast.makeText(ctx, "Set a password and create your keystore first", Toast.LENGTH_SHORT).show()
                            nav.navigate("settings")
                        }
                    }
                )
            }
          }
        }
        OutlinedButton(
            { channelsDialog = true },
            Modifier.fillMaxWidth().padding(16.dp, 0.dp, 16.dp, 8.dp)
        ) { Icon(Icons.Rounded.Add, null); Spacer(Modifier.width(6.dp)); Text("Add more channel") }
        // Compact channel -> folders map (full editing stays in Channels & folders / Settings).
        if (targets.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().padding(16.dp, 0.dp, 16.dp, 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                targets.forEach { t ->
                    val fs = targetFolders.filter { it.chatId == t.chatId }.map { it.path }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Campaign, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(6.dp))
                        Text(t.title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (fs.isEmpty()) "no folders" else fs.joinToString(", ") { path ->
                                // Show the last two segments so subfolders stay visible in the compact row.
                                path.trimEnd('/').split('/').takeLast(2).joinToString("/")
                            },
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline,
                            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
        if (targets.size > 1) {
            Text("Showing files of:", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
            LazyRow(contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(targets, key = { it.chatId }, contentType = { "row" }) { t ->
                    FilterChip(
                        com.dparadox.vaultx.data.chatKey(chatId) == t.chatId,
                        { scope.launch { com.dparadox.vaultx.data.db.BackupTargets.setActive(sl, t.chatId, t.title); folderFilter = "" } },
                        label = { Text(t.title, maxLines = 1) }
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(16.dp, 0.dp, 16.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton({ nav.navigate("drive") }, Modifier.weight(1f)) {
                Icon(Icons.Rounded.CloudQueue, null); Spacer(Modifier.width(6.dp)); Text("Google Drive", maxLines = 1)
            }
            FilledTonalButton({ nav.navigate("ftp") }, Modifier.weight(1f)) {
                Icon(Icons.Rounded.Dns, null); Spacer(Modifier.width(6.dp)); Text("FTP server", maxLines = 1)
            }
        }
        Row(Modifier.fillMaxWidth().padding(16.dp, 0.dp, 16.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton({ nav.navigate("stream") }, Modifier.weight(1f)) {
                Icon(Icons.Rounded.PlayCircle, null); Spacer(Modifier.width(6.dp)); Text("Stream", maxLines = 1)
            }
            FilledTonalButton({ nav.navigate("cloudmedia") }, Modifier.weight(1f)) {
                Icon(Icons.Rounded.PermMedia, null); Spacer(Modifier.width(6.dp)); Text("Media", maxLines = 1)
            }
        }
        if (picker) ChatPickerDialog(sl) { picker = false }
        if (channelsDialog) ChannelsDialog(sl) { channelsDialog = false }
        editUpload?.let { u ->
            InputDialog("Edit caption (folder/name)", if (u.folderPath.isBlank()) u.fileName else u.folderPath + "/" + u.fileName,
                { editUpload = null }) { saveEdit(u, it); editUpload = null }
        }
        deleteUpload?.let { u ->
            AlertDialog(
                onDismissRequest = { deleteUpload = null },
                title = { Text("Delete from Telegram?") },
                text = { AdvancedWarning("Advanced warning: “${u.fileName}” will be removed from the channel for everybody. This cannot be undone.") },
                confirmButton = { TextButton({ deleteUpload = null; deleteFromTelegram(u) }) { Text("Delete") } },
                dismissButton = { TextButton({ deleteUpload = null }) { Text("Cancel") } }
            )
        }
        editQueue?.let { q ->
            InputDialog("Edit caption folder", q.relPath, { editQueue = null }) {
                scope.launch { sl.db.queueDao().update(q.copy(relPath = it.trim('/'))) }; editQueue = null
            }
        }
        if (xfer.active) {
            Card(Modifier.fillMaxWidth().padding(16.dp, 0.dp, 16.dp, 8.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "${xfer.label} ${minOf(xfer.filesDone + 1, maxOf(xfer.filesTotal, 1))} of ${xfer.filesTotal} · ${xfer.percent}%",
                        style = MaterialTheme.typography.titleSmall
                    )
                    LinearProgressIndicator(progress = { xfer.percent / 100f }, modifier = Modifier.fillMaxWidth())
                    if (xfer.fileName.isNotBlank()) Text(xfer.fileName, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                    if (xfer.waitSec > 0) AdvancedWarning("Advanced warning: waiting ${xfer.waitSec}s before the next file (Telegram flood-wait protection). Do not force-stop uploads repeatedly.")
                    Text(
                        "Speed ${TransferTracker.speedText(xfer.speedBps)} · ${TransferTracker.etaText(xfer.etaSec)} left · " +
                            "${FileOps.formatSize(xfer.bytesDone)} of ${FileOps.formatSize(xfer.bytesTotal)}",
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline
                    )
                }
            }
        }
        if (restore.active) {
            Card(Modifier.fillMaxWidth().padding(16.dp, 0.dp, 16.dp, 8.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Restoring ${minOf(restore.filesDone + 1, maxOf(restore.filesTotal, 1))} of ${restore.filesTotal} · ${restore.percent}%",
                            Modifier.weight(1f), style = MaterialTheme.typography.titleSmall
                        )
                        TextButton({ RestoreManager.cancel() }) { Text("Cancel") }
                    }
                    LinearProgressIndicator(progress = { restore.percent / 100f }, modifier = Modifier.fillMaxWidth())
                    if (restore.fileName.isNotBlank()) Text(restore.fileName, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                    Text(
                        "Speed ${TransferTracker.speedText(restore.speedBps)} · ${TransferTracker.etaText(restore.etaSec)} left · " +
                            "${FileOps.formatSize(restore.bytesDone)} of ${FileOps.formatSize(restore.bytesTotal)}",
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline
                    )
                }
            }
        } else if (restoreMsg.isNotBlank()) {
            Card(Modifier.fillMaxWidth().padding(16.dp, 0.dp, 16.dp, 8.dp)) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(restoreMsg, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextButton({ RestoreManager.clearResult() }) { Text("OK") }
                }
            }
        }
        // Each section opens in its own full-screen window, so lists are never cut off by the bottom bar.
        val sections = listOf(
            Triple("Uploads (${uploads.size})", Icons.Rounded.CloudDone, "Files stored in the channel"),
            Triple("Queue (${queue.count { it.status != "DONE" }})", Icons.Rounded.Schedule, "Pending and running uploads"),
            Triple("Backup", Icons.Rounded.Backup, "Auto backup and history"),
            Triple("DB", Icons.Rounded.Storage, "Export / import the database"),
        )
        Column(Modifier.padding(16.dp, 4.dp, 16.dp, 132.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            sections.chunked(2).forEachIndexed { row, pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEachIndexed { col, (title, icon, sub) ->
                        val idx = row * 2 + col
                        Card(onClick = { tab = idx }, modifier = Modifier.weight(1f)) {
                            Column(Modifier.padding(14.dp)) {
                                Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.height(6.dp))
                                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline, maxLines = 2)
                            }
                        }
                    }
                }
            }
        }
    }
    if (tab >= 0) androidx.compose.ui.window.Dialog(
        onDismissRequest = { tab = -1 },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
      Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            TopAppBar(
                title = { Text(listOf("Uploads (${uploads.size})", "Queue (${queue.count { it.status != "DONE" }})", "Backup", "Database backup").getOrElse(tab) { "" }) },
                navigationIcon = { IconButton({ tab = -1 }) { Icon(Icons.Rounded.ArrowBack, "Back") } }
            )
            Box(Modifier.weight(1f)) {
        when (tab) {
            0 -> Column {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(filter, { filter = it }, singleLine = true, placeholder = { Text("Search uploaded files") }, modifier = Modifier.weight(1f))
                }
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton({ download(uploads) }) { Icon(Icons.Rounded.Download, null); Spacer(Modifier.width(4.dp)); Text("Restore all (${uploads.size})") }
                    if (folderFilter.isNotEmpty()) {
                        val n = uploads.count { inFolder(it) }
                        FilledTonalButton({ download(uploads.filter { inFolder(it) }) }) { Icon(Icons.Rounded.Folder, null); Spacer(Modifier.width(4.dp)); Text("Restore folder ($n)") }
                    }
                    if (filter.isNotBlank()) {
                        val n = uploads.count { it.fileName.contains(filter, true) || it.folderPath.contains(filter, true) }
                        FilledTonalButton({ download(uploads.filter { it.fileName.contains(filter, true) || it.folderPath.contains(filter, true) }) }) { Text("Restore results ($n)") }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (mode == "tdlib") {
                        FilledTonalButton({ scope.launch { syncChannel() } }, enabled = !syncing) {
                            Icon(Icons.Rounded.Refresh, null); Spacer(Modifier.width(6.dp)); Text(if (syncing) "Reading channel…" else "Refresh from channel")
                        }
                        Spacer(Modifier.width(8.dp))
                        if (syncing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.weight(1f))
                        TextButton({ nav.navigate("history") }) { Icon(Icons.Rounded.History, null); Spacer(Modifier.width(4.dp)); Text("Show more") }
                    } else {
                        AdvancedWarning(
                            "Advanced warning: Bot API cannot read the channel, so this list only has files uploaded from this app and files deleted in Telegram cannot be detected. Switch to TDLib in Settings to list everything in the channel.",
                            Modifier.weight(1f)
                        )
                        TextButton({ nav.navigate("history") }) { Icon(Icons.Rounded.History, null); Spacer(Modifier.width(4.dp)); Text("Show more") }
                    }
                }
                if (syncMsg.isNotBlank() && mode == "tdlib") Text(syncMsg, Modifier.padding(horizontal = 16.dp, vertical = 2.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
                val folders = remember(uploads) { uploads.map { it.folderPath }.filter { it.isNotBlank() }.groupingBy { it }.eachCount().toList().sortedBy { it.first } }
                if (folders.isNotEmpty()) {
                    LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item { FilterChip(folderFilter.isEmpty(), { folderFilter = "" }, label = { Text("All files") }) }
                        items(folders, key = { it.first }, contentType = { "row" }) { (name, n) ->
                            FilterChip(folderFilter == name, { folderFilter = if (folderFilter == name) "" else name },
                                leadingIcon = { Icon(Icons.Rounded.Folder, null, Modifier.size(18.dp)) }, label = { Text("$name ($n)") })
                        }
                    }
                }
                val visible = uploads.filter { (it.fileName.contains(filter, true) || it.folderPath.contains(filter, true)) && inFolder(it) }
                // Multi-select toolbar: Select toggles checkboxes (long-press a row also starts selection).
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!selectMode) {
                        FilledTonalButton({ selectMode = true }, enabled = visible.isNotEmpty()) {
                            Icon(Icons.Rounded.CheckBox, null); Spacer(Modifier.width(4.dp)); Text("Select")
                        }
                        Text("Long-press a file to select several", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
                    } else {
                        val allVisible = visible.isNotEmpty() && visible.all { it.id in selectedIds }
                        Text("${selectedIds.size} selected", style = MaterialTheme.typography.labelLarge)
                        TextButton({
                            selectedIds = if (allVisible) selectedIds - visible.map { it.id }.toSet()
                            else selectedIds + visible.map { it.id }
                        }, enabled = visible.isNotEmpty()) { Text(if (allVisible) "Unselect all" else "Select all (${visible.size})") }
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
                                "Advanced warning: the selected files will be removed from the channel for everybody, " +
                                    "and their local list entries, backup records and cached copies will be cleared. This cannot be undone."
                            )
                        },
                        confirmButton = {
                            TextButton(enabled = !deleting, onClick = { bulkDeleteConfirm = false; bulkDelete(chosen) }) { Text("Delete all") }
                        },
                        dismissButton = { TextButton({ bulkDeleteConfirm = false }) { Text("Cancel") } }
                    )
                }
                LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                    if (uploads.isEmpty()) item { Text(if (mode == "tdlib") "Nothing found in this channel yet." else "Nothing uploaded yet. In Files, select items and tap the cloud-upload icon.", Modifier.padding(16.dp)) }
                    items(visible, key = { it.id }) { u ->
                        ListItem(
                            modifier = Modifier.combinedClickable(
                                onClick = {
                                    if (selectMode) selectedIds = if (u.id in selectedIds) selectedIds - u.id else selectedIds + u.id
                                },
                                onLongClick = { selectMode = true; selectedIds = selectedIds + u.id }
                            ),
                            leadingContent = if (selectMode) {
                                {
                                    Checkbox(u.id in selectedIds, { on ->
                                        selectedIds = if (on) selectedIds + u.id else selectedIds - u.id
                                    })
                                }
                            } else null,
                            headlineContent = { Text(u.fileName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            supportingContent = { Text("${FileOps.formatSize(u.fileSize)}${if (u.folderPath.isNotBlank()) " • ${u.folderPath}" else ""} • msg ${u.messageId}") },
                            trailingContent = {
                                var menu by remember { mutableStateOf(false) }
                                Row {
                                    IconButton({ download(listOf(u)) }) { Icon(Icons.Rounded.Download, "Download") }
                                    Box {
                                        IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "More") }
                                        DropdownMenu(menu, { menu = false }) {
                                            DropdownMenuItem(text = { Text("Open with…") }, leadingIcon = { Icon(Icons.Rounded.OpenInNew, null) },
                                                onClick = { menu = false; openWith(u) })
                                            DropdownMenuItem(text = { Text("Send again") }, leadingIcon = { Icon(Icons.Rounded.Send, null) },
                                                onClick = { menu = false; resend(u) })
                                            DropdownMenuItem(text = { Text("Edit caption") }, leadingIcon = { Icon(Icons.Rounded.Edit, null) },
                                                onClick = { menu = false; editUpload = u })
                                            DropdownMenuItem(text = { Text("Delete from Telegram") }, leadingIcon = { Icon(Icons.Rounded.Delete, null) },
                                                onClick = { menu = false; deleteUpload = u })
                                        }
                                    }
                                }
                            }
                        )
                    }
                }
            }
            1 -> Column {
                val running = queue.any { it.status == "PENDING" || it.status == "UPLOADING" }
                val paused = queue.any { it.status == "PAUSED" }
                Row(Modifier.padding(12.dp, 12.dp, 12.dp, 0.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (running) FilledTonalButton({ scope.launch { Uploads.pauseAll(sl) } }) { Icon(Icons.Rounded.Pause, null); Spacer(Modifier.width(4.dp)); Text("Pause all") }
                    if (paused) FilledTonalButton({ scope.launch { Uploads.resumeAll(ctx, sl) } }) { Icon(Icons.Rounded.PlayArrow, null); Spacer(Modifier.width(4.dp)); Text("Resume all") }
                    if (queue.any { it.status != "DONE" }) OutlinedButton({ scope.launch { Uploads.cancelAll(sl) } }) { Icon(Icons.Rounded.Close, null); Spacer(Modifier.width(4.dp)); Text("Cancel all") }
                }
                Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton({ scope.launch { sl.db.queueDao().retryFailed(); Uploads.kick(ctx, sl) } }) { Text("Retry failed") }
                    OutlinedButton({ scope.launch { sl.db.queueDao().clearDone() } }) { Text("Clear done") }
                }
                LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                    if (queue.isEmpty()) item { Text("The upload queue is empty.", Modifier.padding(16.dp)) }
                    items(queue, key = { it.id }, contentType = { "row" }) { q ->
                        val live = xfer.active && xfer.queueId == q.id
                        ListItem(
                            headlineContent = { Text(File(q.path).name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            supportingContent = {
                                Column {
                                    Text(
                                        if (live) "UPLOADING · ${xfer.filePercent}% · ${TransferTracker.speedText(xfer.speedBps)} · ${TransferTracker.etaText(xfer.etaSec)} left"
                                        else q.status + (q.error?.let { " — $it" } ?: "")
                                    )
                                    if (live) LinearProgressIndicator(progress = { xfer.filePercent / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                                    val chTitle = targets.firstOrNull { it.chatId == q.chatId }?.title
                                    if (chTitle != null && targets.size > 1) Text("→ $chTitle", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                                }
                            },
                            trailingContent = {
                                Row {
                                    if (q.status == "PENDING" || q.status == "PAUSED") {
                                        IconButton({ scope.launch { sl.db.queueDao().update(q.copy(priority = q.priority + 1)) } }) { Icon(Icons.Rounded.ArrowUpward, "Priority") }
                                    }
                                    if (q.status == "PENDING" || q.status == "UPLOADING") {
                                        IconButton({ scope.launch { Uploads.pause(sl, q) } }) { Icon(Icons.Rounded.Pause, "Pause") }
                                    }
                                    if (q.status == "PAUSED") {
                                        IconButton({ scope.launch { Uploads.resume(ctx, sl, q) } }) { Icon(Icons.Rounded.PlayArrow, "Resume") }
                                    }
                                    if (q.status == "DONE") IconButton({ scope.launch { sl.db.queueDao().update(q.copy(status = "PENDING", error = null)); Uploads.kick(ctx, sl) } }) { Icon(Icons.Rounded.Replay, "Resend") }
                                    if (q.status != "UPLOADING") IconButton({ editQueue = q }) { Icon(Icons.Rounded.Edit, "Edit") }
                                    if (q.status == "FAILED") IconButton({ scope.launch { sl.db.queueDao().update(q.copy(status = "PENDING", error = null)); Uploads.kick(ctx, sl) } }) { Icon(Icons.Rounded.Refresh, "Retry") }
                                    IconButton({ scope.launch { Uploads.cancel(sl, q) } }) { Icon(Icons.Rounded.Close, "Cancel") }
                                }
                            }
                        )
                    }
                }
            }
            2 -> LazyColumn(contentPadding = PaddingValues(16.dp, 16.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item { Text("Configure channels, folders, schedule and rules in Settings → Auto backup. New files are put in the Queue tab, where each can be paused or cancelled.") }
                // Telegram is the source of truth here too: refresh drops entries deleted in Telegram.
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton({ scope.launch { syncBackup() } }, enabled = !backupSyncing && mode == "tdlib") {
                                Icon(Icons.Rounded.Refresh, null); Spacer(Modifier.width(6.dp))
                                Text(if (backupSyncing) "Refreshing from Telegram…" else "Refresh from Telegram")
                            }
                            if (backupSyncing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        }
                        if (mode == "tdlib") {
                            Text(
                                "Only files still in Telegram are shown. This also refreshes automatically in the background every 15 minutes.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline
                            )
                        } else {
                            AdvancedWarning("Advanced warning: Bot API cannot read the channel, so files deleted in Telegram cannot be detected here. Switch to TDLib in Settings for Refresh from Telegram and the 15-minute background refresh.")
                        }
                        if (backupSyncMsg.isNotBlank()) {
                            Text(backupSyncMsg, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
                        }
                    }
                }
                if (targets.isEmpty()) item { Text("No channel selected yet. Use “Choose / create” above and tick one or more channels.", style = MaterialTheme.typography.bodySmall) }
                items(targets, key = { it.chatId }, contentType = { "row" }) { t ->
                    val fs = targetFolders.filter { it.chatId == t.chatId }.map { it.path }
                    Column {
                        Text("${t.title} — ${fs.size} folder(s)", style = MaterialTheme.typography.bodyMedium)
                        fs.forEach { path ->
                            Text(
                                path, style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.outline, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(start = 12.dp)
                            )
                        }
                    }
                }
                item { Button({ BackupScheduler.runNow(ctx); Toast.makeText(ctx, "Backup started", Toast.LENGTH_SHORT).show() }) { Text("Backup now") } }
                item { Text("Uploaded by backup ($backupCount)", style = MaterialTheme.typography.titleMedium) }
                items(backups, key = { it.fp + "|" + it.chatId }, contentType = { "row" }) { b ->
                    ListItem(headlineContent = { Text(File(b.path).name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text("${FileOps.formatSize(b.size)} • ${b.path}", maxLines = 1, overflow = TextOverflow.Ellipsis) })
                }
                if (backupCount > backups.size) item { Text("Showing the newest ${backups.size}. Export the database in the DB tab to get the full list.", Modifier.padding(8.dp), style = MaterialTheme.typography.labelMedium) }
            }
            else -> DbBackupTab(sl)
        }
            }
        }
      }
    }
}
