@file:OptIn(ExperimentalMaterial3Api::class)

package com.dparadox.vaultx.ui.screens

import com.dparadox.vaultx.ui.components.VxSwitch

import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.dparadox.vaultx.VaultXApp
import com.dparadox.vaultx.data.db.BackupFolder
import com.dparadox.vaultx.data.db.BackupTargets
import com.dparadox.vaultx.data.db.QueueItem
import com.dparadox.vaultx.data.files.FileOps
import com.dparadox.vaultx.work.BackupScanner
import com.dparadox.vaultx.work.BackupScheduler
import com.dparadox.vaultx.work.CloudRefreshScheduler
import com.dparadox.vaultx.work.Uploads
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** One folder that holds photos / videos / audio. */
private data class MediaFolder(val path: String, val images: Int, val videos: Int, val audio: Int, val bytes: Long) {
    val name get() = File(path).name.ifBlank { path }
    fun count(kind: Int) = when (kind) { 1 -> images; 2 -> videos; 3 -> audio; else -> images + videos + audio }
}

private suspend fun loadMediaFolders(ctx: android.content.Context): List<MediaFolder> = withContext(Dispatchers.IO) {
    class Acc { var i = 0; var v = 0; var a = 0; var b = 0L }
    val map = HashMap<String, Acc>()
    val uri = MediaStore.Files.getContentUri("external")
    val proj = arrayOf(MediaStore.Files.FileColumns.DATA, MediaStore.Files.FileColumns.SIZE, MediaStore.Files.FileColumns.MEDIA_TYPE)
    val sel = "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE}, " +
        "${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO}, ${MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO})"
    runCatching {
        ctx.contentResolver.query(uri, proj, sel, null, null)?.use { c ->
            val di = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATA)
            val si = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
            val ti = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
            while (c.moveToNext()) {
                val p = c.getString(di) ?: continue
                val dir = File(p).parent ?: continue
                val a = map.getOrPut(dir) { Acc() }
                when (c.getInt(ti)) {
                    MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE -> a.i++
                    MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO -> a.v++
                    MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO -> a.a++
                }
                a.b += c.getLong(si)
            }
        }
    }
    map.map { (p, a) -> MediaFolder(p, a.i, a.v, a.a, a.b) }.sortedBy { it.name.lowercase() }
}

/**
 * Cloud → Media: every folder with photos, videos or audio on the phone. Tick whole folders and a channel, then
 * upload them once, or turn on auto upload so new files of those folders go to the channel by the backup schedule.
 * Uploaded files keep their folder path, so Restore puts them back where they were.
 */
@Composable
fun CloudMediaScreen(nav: NavController) {
    val ctx = LocalContext.current
    val sl = remember { (ctx.applicationContext as VaultXApp).sl }
    val scope = rememberCoroutineScope()
    val targets by sl.db.targetDao().all().collectAsState(emptyList())
    val autoFolders by sl.db.targetDao().allFolders().collectAsState(emptyList())
    val backupOn by sl.settings.backupEnabled.collectAsState(false)
    val interval by sl.settings.backupInterval.collectAsState("daily")

    var folders by remember { mutableStateOf<List<MediaFolder>?>(null) }
    var kind by remember { mutableStateOf(0) }              // 0 all, 1 images, 2 videos, 3 audio
    var picked by remember { mutableStateOf(setOf<String>()) }
    var chats by remember { mutableStateOf(setOf<String>()) }
    var working by remember { mutableStateOf(false) }
    var picker by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        BackupTargets.ensureSeeded(sl)
        // Keep the 15-minute Telegram refresh armed (drops entries deleted in Telegram).
        runCatching { CloudRefreshScheduler.apply(ctx, sl.settings) }
        folders = loadMediaFolders(ctx)
    }
    // default channel: the first one that is ticked for backup
    LaunchedEffect(targets) { if (chats.isEmpty() || chats.any { c -> targets.none { it.chatId == c } }) chats = targets.firstOrNull()?.let { setOf(it.chatId) } ?: emptySet() }

    val shown = folders.orEmpty().filter { it.count(kind) > 0 }
    fun isAuto(path: String) = chats.isNotEmpty() && chats.all { c -> autoFolders.any { it.chatId == c && it.path == path } }

    fun upload(onceOnly: Boolean) {
        if (picked.isEmpty() || chats.isEmpty()) return
        working = true
        val chosen = picked.toList(); val ch = chats.toList()
        scope.launch {
            var added = 0
            withContext(Dispatchers.IO) {
                if (!onceOnly) {
                    ch.forEach { c -> chosen.forEach { p -> sl.db.targetDao().addFolder(BackupFolder(c, p)) } }
                    sl.settings.setBackupEnabled(true)
                    BackupScheduler.apply(ctx, sl.settings)
                    added = BackupScanner.enqueueNew(sl)
                } else {
                    val root = Environment.getExternalStorageDirectory()
                    val q = sl.db.queueDao()
                    for (c in ch) for (p in chosen) {
                        File(p).listFiles()?.filter { it.isFile && it.length() > 0 }?.forEach { f ->
                            val fp = "${f.absolutePath}|${f.length()}|${f.lastModified()}"
                            if (sl.db.backupDao().has(fp, c) > 0 || q.queuedFp(fp, c) > 0) return@forEach
                            val rel = f.parentFile?.relativeToOrNull(root)?.path ?: f.parent.orEmpty()
                            q.insert(QueueItem(path = f.path, relPath = rel, fp = fp, chatId = c))
                            added++
                        }
                    }
                }
            }
            if (added > 0) Uploads.kick(ctx, sl)
            working = false
            picked = emptySet()
            Toast.makeText(
                ctx,
                when {
                    added > 0 -> "$added file${if (added == 1) "" else "s"} queued" + if (!onceOnly) ". Auto upload is on." else ""
                    !onceOnly -> "Auto upload is on. Nothing new to upload right now."
                    else -> "Nothing new to upload"
                },
                Toast.LENGTH_LONG
            ).show()
        }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Media") }, navigationIcon = { IconButton({ nav.popBackStack() }) { Icon(Icons.Rounded.ArrowBack, "Back") } }) },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Column(Modifier.navigationBarsPadding().padding(16.dp, 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Auto upload", style = MaterialTheme.typography.titleSmall)
                            Text(
                                if (backupOn) "On · new files upload every $interval (change in Settings)" else "Off · turns on when you tap Auto upload",
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline
                            )
                            AdvancedWarning("Advanced warning: large folders can hit Telegram flood-wait limits; uploads then pause and continue automatically.")
                        }
                        VxSwitch(backupOn, { on -> scope.launch { sl.settings.setBackupEnabled(on); BackupScheduler.apply(ctx, sl.settings) } })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton({ upload(true) }, Modifier.weight(1f), enabled = picked.isNotEmpty() && chats.isNotEmpty() && !working) { Text("Upload now") }
                        Button({ upload(false) }, Modifier.weight(1f), enabled = picked.isNotEmpty() && chats.isNotEmpty() && !working) {
                            if (working) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("Auto upload")
                        }
                    }
                }
            }
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (targets.isEmpty()) {
                Card(Modifier.fillMaxWidth().padding(16.dp)) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Choose a channel first", style = MaterialTheme.typography.titleSmall)
                        Text("Media folders are uploaded to your Telegram channels.", style = MaterialTheme.typography.bodyMedium)
                        TextButton({ picker = true }) { Text("Choose / create channel") }
                    }
                }
            } else {
                Text("Upload to", Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(targets, key = { it.chatId }, contentType = { "row" }) { t ->
                        FilterChip(t.chatId in chats, { chats = if (t.chatId in chats) chats - t.chatId else chats + t.chatId }, label = { Text(t.title, maxLines = 1) })
                    }
                }
            }
            LazyRow(Modifier.padding(top = 8.dp), contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(listOf("All", "Images", "Videos", "Audio").withIndex().toList()) { (i, label) ->
                    FilterChip(kind == i, { kind = i }, label = { Text(label) })
                }
            }
            val all = shown.isNotEmpty() && shown.all { it.path in picked }
            Row(Modifier.fillMaxWidth().padding(16.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (picked.isEmpty()) "${shown.size} folders" else "${picked.size} selected",
                    Modifier.weight(1f), style = MaterialTheme.typography.labelLarge
                )
                TextButton({ picked = if (all) emptySet() else picked + shown.map { it.path } }, enabled = shown.isNotEmpty()) { Text(if (all) "Clear" else "Select all") }
            }
            when {
                folders == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                shown.isEmpty() -> Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) { Text("No media folders found") }
                else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                    items(shown, key = { it.path }, contentType = { "row" }) { f ->
                        val auto = isAuto(f.path)
                        ListItem(
                            modifier = Modifier.clickable { picked = if (f.path in picked) picked - f.path else picked + f.path },
                            leadingContent = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(f.path in picked, { picked = if (it) picked + f.path else picked - f.path })
                                    Icon(Icons.Rounded.Folder, null, tint = MaterialTheme.colorScheme.primary)
                                }
                            },
                            headlineContent = { Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            supportingContent = {
                                val parts = buildList {
                                    if (f.images > 0 && (kind == 0 || kind == 1)) add("${f.images} photo${if (f.images == 1) "" else "s"}")
                                    if (f.videos > 0 && (kind == 0 || kind == 2)) add("${f.videos} video${if (f.videos == 1) "" else "s"}")
                                    if (f.audio > 0 && (kind == 0 || kind == 3)) add("${f.audio} audio")
                                    add(FileOps.formatSize(f.bytes))
                                }
                                Text(parts.joinToString(" • ") + if (auto) " • Auto upload" else "", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            trailingContent = {
                                if (auto) IconButton({
                                    scope.launch { chats.forEach { c -> sl.db.targetDao().removeFolder(c, f.path) }; BackupScheduler.apply(ctx, sl.settings) }
                                }) { Icon(Icons.Rounded.Close, "Stop auto upload for this folder") }
                            }
                        )
                    }
                }
            }
        }
    }
    if (picker) ChatPickerDialog(sl) { picker = false }
}
