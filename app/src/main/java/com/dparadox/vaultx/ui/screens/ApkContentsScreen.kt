@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.dparadox.vaultx.ui.screens

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.dparadox.vaultx.data.files.ApkContents
import com.dparadox.vaultx.data.files.ApkManager
import com.dparadox.vaultx.data.files.FileOps
import com.dparadox.vaultx.data.files.ZipTools
import com.dparadox.vaultx.ui.components.MarinFace
import com.dparadox.vaultx.ui.components.MarinFaces
import com.dparadox.vaultx.ui.theme.LocalUiStyle
import com.dparadox.vaultx.ui.theme.UiStyle
import com.dparadox.vaultx.work.FileOpProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val TEXT_EXTS = setOf(
    "xml", "txt", "json", "properties", "smali", "md", "html", "htm", "css", "js",
    "csv", "ini", "cfg", "conf", "yaml", "yml", "toml", "gradle", "mf", "sf", "rsa"
)
private val IMAGE_EXTS = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")
private const val TEXT_CAP = 512 * 1024
private const val IMAGE_CAP = 8 * 1024 * 1024

@Composable
fun ApkContentsScreen(apkPath: String, nav: NavController) {
    ApkContentsView(File(apkPath)) { nav.popBackStack() }
}

/**
 * Read-only browser for the inside of an APK/bundle (MT Manager style): folder
 * tree with sizes, name search, text + decoded-manifest viewing, image preview,
 * and extract-selected. The APK itself is never modified.
 */
@Composable
fun ApkContentsView(apk: File, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    var dir by rememberSaveable(apk.path) { mutableStateOf("") }
    var query by rememberSaveable(apk.path) { mutableStateOf("") }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var busy by remember { mutableStateOf(false) }
    var textView by remember { mutableStateOf<Pair<String, String>?>(null) } // title to body
    var imageView by remember { mutableStateOf<Pair<String, ByteArray>?>(null) }
    var infoView by remember { mutableStateOf<ZipTools.Node?>(null) }

    val entries by produceState<List<ZipTools.ZEntry>?>(null, apk.path) {
        value = withContext(Dispatchers.IO) {
            runCatching { ZipTools.list(apk) }.getOrElse { emptyList() }
        }
    }
    val searching = query.isNotBlank()
    val nodes = remember(entries, dir, query) {
        val all = entries ?: return@remember emptyList()
        if (searching) {
            val q = query.trim().lowercase()
            all.filter { !it.isDir && it.name.lowercase().contains(q) }
                .take(500)
                .map { ZipTools.Node(it.name, it.name, false, it.size, it.time) }
        } else ZipTools.children(all, dir)
    }

    fun up() { dir = dir.substringBeforeLast('/', ""); selected = emptySet() }
    BackHandler(enabled = selected.isNotEmpty() || searching || dir.isNotEmpty()) {
        when {
            selected.isNotEmpty() -> selected = emptySet()
            searching -> query = ""
            else -> up()
        }
    }

    fun extract(paths: Collection<String>) {
        scope.launch {
            busy = true
            val dest = File(ApkManager.backupDir(), "extracted")
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    FileOpProgress.run(ctx, "Extracting", "Extracted from ${apk.name}") { reporter ->
                        ZipTools.extractSelected(apk, paths, dest, reporter)
                    }
                }
            }
            busy = false; selected = emptySet()
            snack.showSnackbar(r.fold(
                { "Extracted $it file(s) to Download/VaultX_APKs/extracted" },
                { "Extract failed: ${it.message}" }
            ))
        }
    }

    fun openNode(n: ZipTools.Node) {
        val ext = n.name.substringAfterLast('.', "").lowercase()
        scope.launch {
            busy = true
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    when {
                        n.path == "AndroidManifest.xml" -> {
                            val decoded = ApkContents.decodeManifest(apk)
                            if (decoded != null) "text" to decoded
                            else "text" to "(Binary AndroidManifest.xml — could not decode this one. " +
                                "Extract it to inspect the raw bytes.)"
                        }
                        ext in IMAGE_EXTS -> "image" to ApkContents.readEntry(apk, n.path, IMAGE_CAP)
                        ext in TEXT_EXTS || n.name.uppercase() in setOf("META-INF/MANIFEST.MF") ->
                            "text" to String(ApkContents.readEntry(apk, n.path, TEXT_CAP), Charsets.UTF_8)
                        else -> "info" to n
                    }
                }
            }
            busy = false
            r.onSuccess { (kind, payload) ->
                when (kind) {
                    "text" -> textView = n.path to (payload as String)
                    "image" -> imageView = n.path to (payload as ByteArray)
                    else -> infoView = payload as ZipTools.Node
                }
            }.onFailure { snack.showSnackbar("Cannot open: ${it.message}") }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snack, Modifier.navigationBarsPadding().padding(horizontal = 12.dp, vertical = 12.dp)) },
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (LocalUiStyle.current == UiStyle.MARIN) {
                            MarinFace(MarinFaces.cool, 36.dp)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            when {
                                selected.isNotEmpty() -> "${selected.size} selected"
                                dir.isEmpty() -> apk.name
                                else -> "${apk.name}/$dir"
                            },
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = {
                    IconButton({
                        when {
                            selected.isNotEmpty() -> selected = emptySet()
                            searching -> query = ""
                            dir.isNotEmpty() -> up()
                            else -> onClose()
                        }
                    }) { Icon(Icons.Rounded.ArrowBack, "Back") }
                },
                actions = {
                    if (selected.isNotEmpty()) {
                        IconButton({ extract(selected) }) { Icon(Icons.Rounded.Unarchive, "Extract selected") }
                    }
                }
            )
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it; selected = emptySet() },
                placeholder = { Text("Search file names inside…") },
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Rounded.Close, "Clear search") }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
            )
            if (busy || entries == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (entries != null && nodes.isEmpty()) {
                Box(Modifier.fillMaxSize(), Alignment.Center) {
                    Text(
                        if (searching) "No file name matches" else "Empty",
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            }
            LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                items(nodes, key = { it.path }, contentType = { "row" }) { n ->
                    val sel = n.path in selected
                    val ext = n.name.substringAfterLast('.', "").lowercase()
                    ListItem(
                        modifier = Modifier.combinedClickable(
                            onClick = {
                                when {
                                    selected.isNotEmpty() -> selected = if (sel) selected - n.path else selected + n.path
                                    n.isDir -> dir = n.path
                                    else -> openNode(n)
                                }
                            },
                            onLongClick = { selected = if (sel) selected - n.path else selected + n.path }
                        ),
                        headlineContent = {
                            Text(
                                if (searching) n.path else n.name,
                                maxLines = 2, overflow = TextOverflow.Ellipsis
                            )
                        },
                        supportingContent = {
                            Text(
                                when {
                                    n.isDir -> "Folder"
                                    n.path == "AndroidManifest.xml" -> "${FileOps.formatSize(n.size)} • binary XML, tap to decode"
                                    ext == "dex" -> "${FileOps.formatSize(n.size)} • Dalvik bytecode"
                                    n.name == "resources.arsc" -> "${FileOps.formatSize(n.size)} • compiled resources"
                                    else -> FileOps.formatSize(n.size)
                                }
                            )
                        },
                        leadingContent = {
                            Icon(
                                when {
                                    n.isDir -> Icons.Rounded.Folder
                                    ext in IMAGE_EXTS -> Icons.Rounded.Image
                                    ext == "dex" -> Icons.Rounded.Code
                                    ext in TEXT_EXTS || n.path == "AndroidManifest.xml" -> Icons.Rounded.Description
                                    else -> Icons.Rounded.InsertDriveFile
                                },
                                null,
                                tint = if (n.isDir) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(36.dp)
                            )
                        },
                        trailingContent = { if (selected.isNotEmpty()) Checkbox(sel, null) },
                        colors = ListItemDefaults.colors(
                            containerColor = if (sel) MaterialTheme.colorScheme.secondaryContainer
                            else androidx.compose.ui.graphics.Color.Transparent
                        )
                    )
                }
            }
        }
    }

    textView?.let { (title, body) ->
        AlertDialog(
            onDismissRequest = { textView = null },
            title = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                SelectionContainer {
                    Text(
                        body,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())
                    )
                }
            },
            confirmButton = {
                TextButton({ extract(listOf(title)); textView = null }) { Text("Extract") }
            },
            dismissButton = { TextButton({ textView = null }) { Text("Close") } }
        )
    }

    imageView?.let { (title, bytes) ->
        val bmp = remember(title) {
            runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
        }
        AlertDialog(
            onDismissRequest = { imageView = null },
            title = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                if (bmp != null) {
                    Image(
                        bmp.asImageBitmap(), title,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp)
                    )
                } else Text("Cannot preview this image (${FileOps.formatSize(bytes.size.toLong())}).")
            },
            confirmButton = {
                TextButton({ extract(listOf(title)); imageView = null }) { Text("Extract") }
            },
            dismissButton = { TextButton({ imageView = null }) { Text("Close") } }
        )
    }

    infoView?.let { n ->
        AlertDialog(
            onDismissRequest = { infoView = null },
            title = { Text(n.path, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Text(
                    "Size: ${FileOps.formatSize(n.size)}\n\n" +
                        "Binary file — no preview. Extract it to open with another app."
                )
            },
            confirmButton = {
                TextButton({ extract(listOf(n.path)); infoView = null }) { Text("Extract") }
            },
            dismissButton = { TextButton({ infoView = null }) { Text("Close") } }
        )
    }
}
