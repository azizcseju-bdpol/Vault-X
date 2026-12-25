@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.dparadox.vaultx.ui.screens

import android.os.Environment
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.dparadox.vaultx.data.files.FileOps
import com.dparadox.vaultx.data.files.ZipTools
import com.dparadox.vaultx.ui.openFile
import com.dparadox.vaultx.work.FileOpProgress
import com.dparadox.vaultx.ui.theme.LocalUiStyle
import com.dparadox.vaultx.ui.theme.UiStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private sealed interface ZipAction {
    data class CopyTo(val paths: List<String>) : ZipAction
    data class MoveTo(val paths: List<String>) : ZipAction
    data class Rename(val path: String, val isDir: Boolean = false) : ZipAction
}

/** Browse a ZIP without extracting it: open files, copy/move out, rename inside the zip. */
@Composable
fun ZipBrowserScreen(zipPath: String, nav: NavController) {
    val ctx = LocalContext.current
    val zip = remember(zipPath) { File(zipPath) }
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    var reload by remember { mutableIntStateOf(0) }
    var dir by rememberSaveable(zipPath) { mutableStateOf("") }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var busy by remember { mutableStateOf(false) }
    var action by remember { mutableStateOf<ZipAction?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<List<String>?>(null) }
    val fmt = remember { SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault()) }

    val entries by produceState<List<ZipTools.ZEntry>?>(null, zipPath, reload) {
        value = null
        value = withContext(Dispatchers.IO) {
            runCatching { ZipTools.list(zip) }.getOrElse { error = "Cannot read zip: ${it.message}"; emptyList() }
        }
    }
    val nodes = remember(entries, dir) { entries?.let { ZipTools.children(it, dir) } ?: emptyList() }

    fun up() { dir = dir.substringBeforeLast('/', "") ; selected = emptySet() }
    BackHandler(enabled = selected.isNotEmpty() || dir.isNotEmpty()) { if (selected.isNotEmpty()) selected = emptySet() else up() }
    LaunchedEffect(error) { error?.let { snack.showSnackbar(it); error = null } }

    /** [opTitle] set = progress notification with Cancel; the block gets the reporter. */
    fun work(okMessage: String, opTitle: String? = null, block: (FileOpProgress.Reporter?) -> Unit) {
        scope.launch {
            busy = true
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    if (opTitle == null) block(null)
                    else FileOpProgress.run(ctx, opTitle, okMessage) { reporter -> block(reporter) }
                }
            }
            busy = false; selected = emptySet(); reload++
            snack.showSnackbar(r.fold({ okMessage }, { "Failed: ${it.message}" }))
        }
    }

    fun openEntry(n: ZipTools.Node) {
        scope.launch {
            busy = true
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val out = File(ctx.cacheDir, "zipview").apply { deleteRecursively(); mkdirs() }
                    ZipTools.extractSelected(zip, listOf(n.path), out)
                    File(out, n.name)
                }
            }
            busy = false
            r.onSuccess { openFile(ctx, nav, it) }.onFailure { snack.showSnackbar("Cannot open: ${it.message}") }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snack, Modifier.navigationBarsPadding().padding(horizontal = 12.dp, vertical = 12.dp)) },
        topBar = {
            TopAppBar(
                title = {
                    if (selected.isNotEmpty()) Text("${selected.size} selected")
                    else Text(if (dir.isEmpty()) zip.name else "${zip.name}/$dir", maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                navigationIcon = {
                    IconButton({ if (selected.isNotEmpty()) selected = emptySet() else if (dir.isNotEmpty()) up() else nav.popBackStack() }) {
                        Icon(Icons.Rounded.ArrowBack, "Back")
                    }
                },
                actions = {
                    if (selected.isNotEmpty()) {
                        IconButton({ selected = nodes.map { it.path }.toSet() }) { Icon(Icons.Rounded.SelectAll, "Select all") }
                        IconButton({ action = ZipAction.CopyTo(selected.toList()) }) { Icon(Icons.Rounded.ContentCopy, "Copy to…") }
                        IconButton({ action = ZipAction.MoveTo(selected.toList()) }) { Icon(Icons.Rounded.DriveFileMove, "Move to…") }
                        if (selected.size == 1) IconButton({ action = ZipAction.Rename(selected.first(), nodes.firstOrNull { it.path == selected.first() }?.isDir == true) }) { Icon(Icons.Rounded.DriveFileRenameOutline, "Rename") }
                        IconButton({ deleting = selected.toList() }) { Icon(Icons.Rounded.Delete, "Delete") }
                    }
                }
            )
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (busy || entries == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (entries != null && nodes.isEmpty()) {
                Box(Modifier.fillMaxSize(), Alignment.Center) { Text("Empty", color = MaterialTheme.colorScheme.outline) }
            }
            if (LocalUiStyle.current == UiStyle.CYAN_PRO) {
                Text(
                    "Archive",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp)
                )
            }
            LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                items(nodes, key = { it.path }, contentType = { "row" }) { n ->
                    val sel = n.path in selected
                    ListItem(
                        modifier = Modifier.combinedClickable(
                            onClick = {
                                when {
                                    selected.isNotEmpty() -> selected = if (sel) selected - n.path else selected + n.path
                                    n.isDir -> dir = n.path
                                    else -> openEntry(n)
                                }
                            },
                            onLongClick = { selected = if (sel) selected - n.path else selected + n.path }
                        ),
                        headlineContent = { Text(n.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = {
                            Text(
                                if (LocalUiStyle.current == UiStyle.CYAN_PRO) {
                                    if (n.isDir) (if (n.time > 0) fmt.format(Date(n.time)) else "Folder")
                                    else "${if (n.time > 0) fmt.format(Date(n.time)) else ""}   ${FileOps.formatSize(n.size)}"
                                } else if (n.isDir) "Folder"
                                else "${FileOps.formatSize(n.size)} • ${if (n.time > 0) fmt.format(Date(n.time)) else ""}"
                            )
                        },
                        leadingContent = {
                            Icon(
                                if (n.isDir) Icons.Rounded.Folder else Icons.Rounded.InsertDriveFile, null,
                                tint = when {
                                    !n.isDir -> MaterialTheme.colorScheme.onSurfaceVariant
                                    LocalUiStyle.current == UiStyle.DUAL_PANE -> MaterialTheme.colorScheme.tertiary
                                    LocalUiStyle.current == UiStyle.CYAN_PRO -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(36.dp)
                            )
                        },
                        trailingContent = { if (selected.isNotEmpty()) Checkbox(sel, null) },
                        colors = ListItemDefaults.colors(containerColor = if (sel) MaterialTheme.colorScheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent)
                    )
                }
            }
        }
    }

    deleting?.let { paths ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete ${paths.size} item(s) from the zip?") },
            text = { Text("They are removed from the zip file itself. This cannot be undone.") },
            confirmButton = { TextButton({ deleting = null; work("Deleted from ${zip.name}", "Deleting from zip") { reporter -> ZipTools.remove(zip, paths, reporter) } }) { Text("Delete") } },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } }
        )
    }

    when (val a = action) {
        is ZipAction.CopyTo -> FolderPickerDialog(zip.parentFile ?: Environment.getExternalStorageDirectory(), Environment.getExternalStorageDirectory(), { action = null }) { dest ->
            action = null
            work("Copied to ${dest.path}", "Copying from zip") { reporter -> ZipTools.extractSelected(zip, a.paths, dest, reporter) }
        }
        is ZipAction.MoveTo -> FolderPickerDialog(zip.parentFile ?: Environment.getExternalStorageDirectory(), Environment.getExternalStorageDirectory(), { action = null }) { dest ->
            action = null
            work("Moved to ${dest.path}", "Moving from zip") { reporter ->
                // Two halves of one bar: extract out, then rewrite the zip without the moved entries.
                ZipTools.extractSelected(zip, a.paths, dest, reporter?.sub(0, 1, 2))
                ZipTools.remove(zip, a.paths, reporter?.sub(1, 1, 2)) // only reached if extraction succeeded
            }
        }
        is ZipAction.Rename -> InputDialog("Rename inside zip", a.path.substringAfterLast('/'), { action = null }, selectBaseName = !a.isDir) { name ->
            action = null
            work("Renamed in ${zip.name}", "Renaming in zip") { reporter -> ZipTools.rename(zip, a.path, name, reporter) }
        }
        null -> {}
    }
}
