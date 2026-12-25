@file:OptIn(ExperimentalMaterial3Api::class)

package com.dparadox.vaultx.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.navigation.NavController
import com.dparadox.vaultx.data.files.ApkFile
import com.dparadox.vaultx.data.files.ApkManager
import com.dparadox.vaultx.data.files.ApkTools
import com.dparadox.vaultx.data.files.FileOps
import com.dparadox.vaultx.data.files.InstalledApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date

@Composable
private fun AppIcon(key: Any, load: () -> android.graphics.drawable.Drawable?) {
    // Cache decoded icons: without this every scroll pass re-loaded and
    // re-decoded every app icon on IO, which made the list stutter.
    val icon by produceState<ImageBitmap?>(ThumbCache.get("appicon:$key")?.asImageBitmap(), key) {
        if (value == null) {
            val bmp = withContext(Dispatchers.IO) { load()?.toBitmap(96, 96) }
            if (bmp != null) ThumbCache.put("appicon:$key", bmp)
            value = bmp?.asImageBitmap()
        }
    }
    val bmp = icon
    if (bmp != null) Image(bmp, null, Modifier.size(44.dp))
    else Icon(Icons.Rounded.Android, null, Modifier.size(44.dp), tint = MaterialTheme.colorScheme.outline)
}

/** Tools → APK manager: installed apps and the APK files on the storage. */
@Composable
fun ApkManagerScreen(nav: NavController) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var sort by rememberSaveable { mutableStateOf("name") }          // name | size | date
    var sortMenu by remember { mutableStateOf(false) }
    var showSystem by rememberSaveable { mutableStateOf(false) }
    var installed by remember { mutableStateOf<List<InstalledApp>?>(null) }
    var files by remember { mutableStateOf<List<ApkFile>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirmUninstall by remember { mutableStateOf<InstalledApp?>(null) }
    var cloneSource by remember { mutableStateOf<CloneSource?>(null) }
    var signTarget by remember { mutableStateOf<java.io.File?>(null) }
    var downgradeTarget by remember { mutableStateOf<java.io.File?>(null) }
    var downgradePickFor by remember { mutableStateOf<InstalledApp?>(null) }
    var mergeTarget by remember { mutableStateOf<java.io.File?>(null) }
    var bundleTarget by remember { mutableStateOf<java.io.File?>(null) }
    var detailsFor by remember { mutableStateOf<InstalledApp?>(null) }
    var compareFor by remember { mutableStateOf<java.io.File?>(null) }
    var privAction by remember { mutableStateOf<PrivAction?>(null) }
    var selectMode by rememberSaveable { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    val snack = remember { SnackbarHostState() }

    // also refreshes the list after coming back from the uninstall / install screen
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { scope.launch { installed = ApkManager.listInstalled(ctx) } }
    LaunchedEffect(tab) { if (tab == 1 && files == null) files = ApkManager.scanApkFiles(ctx) }

    fun say(msg: String) { scope.launch { snack.showSnackbar(msg) } }

    val q = query.trim()
    val apps = installed.orEmpty()
        .filter { (showSystem || !it.system) && (q.isEmpty() || it.label.contains(q, true) || it.pkg.contains(q, true)) }
        .let { l ->
            when (sort) {
                "size" -> l.sortedByDescending { it.size }
                "date" -> l.sortedByDescending { it.installTime }
                else -> l.sortedBy { it.label.lowercase() }
            }
        }
    val apks = files.orEmpty()
        .filter { q.isEmpty() || it.label.contains(q, true) || it.file.name.contains(q, true) }
        .let { l ->
            when (sort) {
                "size" -> l.sortedByDescending { it.size }
                "date" -> l.sortedByDescending { it.modified }
                else -> l.sortedBy { it.label.lowercase() }
            }
        }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    if (searching) OutlinedTextField(query, { query = it }, singleLine = true, placeholder = { Text("Search") }, modifier = Modifier.fillMaxWidth())
                    else Text("APK manager")
                },
                navigationIcon = { IconButton({ if (searching) { searching = false; query = "" } else nav.popBackStack() }) { Icon(Icons.Rounded.ArrowBack, "Back") } },
                actions = {
                    IconButton({ searching = !searching; if (!searching) query = "" }) { Icon(Icons.Rounded.Search, "Search") }
                    Box {
                        IconButton({ sortMenu = true }) { Icon(Icons.AutoMirrored.Rounded.Sort, "Sort") }
                        DropdownMenu(sortMenu, { sortMenu = false }) {
                            listOf("name" to "Name", "size" to "Size", "date" to if (tab == 0) "Install date" else "Modified").forEach { (k, label) ->
                                DropdownMenuItem(text = { Text(if (sort == k) "✓ $label" else label) }, onClick = { sort = k; sortMenu = false })
                            }
                        }
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snack, Modifier.navigationBarsPadding().padding(horizontal = 12.dp, vertical = 12.dp)) }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            TabRow(tab) {
                Tab(tab == 0, { tab = 0 }, text = { Text("Installed (${apps.size})") })
                Tab(tab == 1, { tab = 1 }, text = { Text("APK files" + if (files != null) " (${apks.size})" else "") })
            }
            if (tab == 0) Row(
                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(showSystem, { showSystem = !showSystem }, label = { Text("Show system apps") })
                FilterChip(selectMode, {
                    selectMode = !selectMode
                    if (!selectMode) selected = emptySet()
                }, label = { Text(if (selectMode) "Selecting (${selected.size})" else "Select") })
                if (selectMode && selected.isNotEmpty()) {
                    TextButton(onClick = {
                        val chosen = apps.filter { it.pkg in selected }
                        privAction = PrivAction(
                            "Uninstall ${chosen.size} apps?",
                            "These apps and their data will be removed through Shizuku (or Root), " +
                                "without one-by-one system prompts:\n\n" +
                                chosen.joinToString("\n") { "• ${it.label} (${it.pkg})" } +
                                if (chosen.any { it.system }) "\n\nSystem apps in the list are only removed for this user; they can come back after a factory reset." else "",
                            "Uninstall all"
                        ) { progress -> ApkTools.uninstallMany(chosen, progress) }
                    }) { Text("Uninstall selected", color = MaterialTheme.colorScheme.error) }
                }
            }
            VxRedWarning(
                "Warning: clone, downgrade, freeze, clear data and batch uninstall are advanced. " +
                    "Shizuku / Root actions can break the target app or remove its data for good.",
                Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())

            if (tab == 0) {
                when {
                    installed == null -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
                    apps.isEmpty() -> Box(Modifier.fillMaxSize(), Alignment.Center) { Text("No apps found", color = MaterialTheme.colorScheme.outline) }
                    else -> LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                        items(apps, key = { it.pkg }, contentType = { "app" }) { a ->
                            var menu by remember { mutableStateOf(false) }
                            ListItem(
                                modifier = if (selectMode) Modifier.clickable {
                                    selected = if (a.pkg in selected) selected - a.pkg else selected + a.pkg
                                } else Modifier,
                                leadingContent = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (selectMode) Checkbox(a.pkg in selected, { on ->
                                            selected = if (on) selected + a.pkg else selected - a.pkg
                                        })
                                        AppIcon(a.pkg) { ApkManager.iconOf(ctx, a.pkg) }
                                    }
                                },
                                headlineContent = { Text(a.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                supportingContent = {
                                    Text(
                                        "v${a.versionName.ifBlank { "?" }} (${a.versionCode}) · ${FileOps.formatSize(a.size)}${if (a.split) " · split" else ""}${if (!a.enabled) " · FROZEN" else ""}\n" +
                                            "Installed ${dateFmt.format(Date(a.installTime))}\n${a.pkg}",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                },
                                trailingContent = {
                                    Box {
                                        IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "Actions") }
                                        DropdownMenu(menu, { menu = false }) {
                                            DropdownMenuItem(text = { Text("Details") }, onClick = { menu = false; detailsFor = a })
                                            DropdownMenuItem(text = { Text("System app info") }, onClick = { menu = false; ApkManager.appInfo(ctx, a.pkg) })
                                            DropdownMenuItem(text = { Text(if (a.enabled) "Freeze app" else "Unfreeze app") }, onClick = {
                                                menu = false
                                                privAction = PrivAction(
                                                    if (a.enabled) "Freeze ${a.label}?" else "Unfreeze ${a.label}?",
                                                    if (a.enabled)
                                                        "The app stays installed with its data, but cannot run, " +
                                                            "show notifications or use battery until you unfreeze it. " +
                                                            "Runs through Shizuku (or Root)."
                                                    else "The app will be able to run again. Its data was kept while frozen.",
                                                    if (a.enabled) "Freeze" else "Unfreeze"
                                                ) { progress -> ApkTools.setFrozen(a, a.enabled, progress) }
                                            })
                                            DropdownMenuItem(text = { Text("Clear data") }, onClick = {
                                                menu = false
                                                privAction = PrivAction(
                                                    "Clear data of ${a.label}?",
                                                    "All app data, accounts and settings of ${a.label} are deleted " +
                                                        "through Shizuku (or Root). The app itself stays installed " +
                                                        "and will start like a fresh install. This cannot be undone.",
                                                    "Clear data"
                                                ) { progress -> ApkTools.clearApp(a, cacheOnly = false, progress) }
                                            })
                                            DropdownMenuItem(text = { Text("Clear cache") }, onClick = {
                                                menu = false
                                                privAction = PrivAction(
                                                    "Clear cache of ${a.label}?",
                                                    "Only temporary cache files are deleted through Shizuku (or Root). " +
                                                        "Accounts, settings and app data stay.",
                                                    "Clear cache"
                                                ) { progress -> ApkTools.clearApp(a, cacheOnly = true, progress) }
                                            })
                                            DropdownMenuItem(text = { Text(if (a.split) "Extract APKs (.apks bundle)" else "Extract APK") }, onClick = {
                                                menu = false; busy = true
                                                scope.launch {
                                                    runCatching { ApkManager.extract(a, ApkManager.backupDir()) }
                                                        .onSuccess { say("Saved ${it.name} in Download/VaultX_APKs") }
                                                        .onFailure { say("Failed: ${it.message}") }
                                                    busy = false
                                                }
                                            })
                                            DropdownMenuItem(text = { Text("Share APK") }, onClick = {
                                                menu = false; busy = true
                                                scope.launch {
                                                    runCatching { ApkManager.shareCopy(ctx, a) }
                                                        .onSuccess { ApkManager.share(ctx, it) }
                                                        .onFailure { say("Failed: ${it.message}") }
                                                    busy = false
                                                }
                                            })
                                            DropdownMenuItem(text = { Text("Clone app") }, onClick = {
                                                menu = false
                                                cloneSource = CloneSource(java.io.File(a.apkPaths.first()), a.split, a.label, a.pkg)
                                            })
                                            DropdownMenuItem(text = { Text("Downgrade…") }, onClick = {
                                                menu = false
                                                downgradePickFor = a
                                                if (files == null) scope.launch { files = ApkManager.scanApkFiles(ctx) }
                                            })
                                            if (!a.system) DropdownMenuItem(text = { Text("Uninstall", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; confirmUninstall = a })
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            } else {
                when {
                    files == null -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(); Spacer(Modifier.height(8.dp)); Text("Looking for APK files…", color = MaterialTheme.colorScheme.outline)
                        }
                    }
                    apks.isEmpty() -> Box(Modifier.fillMaxSize(), Alignment.Center) { Text("No APK files found", color = MaterialTheme.colorScheme.outline) }
                    else -> LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                        items(apks, key = { it.file.path }, contentType = { if (it.bundle) "bundle" else "apk" }) { a ->
                            var menu by remember { mutableStateOf(false) }
                            ListItem(
                                modifier = if (a.bundle) Modifier.clickable { bundleTarget = a.file } else Modifier,
                                leadingContent = { AppIcon(a.file.path) { ApkManager.iconOfFile(ctx, a.file) } },
                                headlineContent = { Text(a.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                supportingContent = {
                                    Text(
                                        (if (a.bundle) "Split bundle (.${a.file.extension.lowercase()}) · " else "") +
                                            (if (a.pkg != null) "v${a.versionName.ifBlank { "?" }} (${a.versionCode}) · " else if (a.bundle) "" else "Unreadable APK · ") +
                                            "${FileOps.formatSize(a.size)} · ${dateFmt.format(Date(a.modified))}\n" +
                                            (a.installedVersion?.let { "Installed: v$it\n" } ?: "") + a.file.parent,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                },
                                trailingContent = {
                                    Box {
                                        IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "Actions") }
                                        DropdownMenu(menu, { menu = false }) {
                                            if (a.bundle) DropdownMenuItem(text = { Text("Install splits (Shizuku)") }, onClick = {
                                                menu = false; bundleTarget = a.file
                                            })
                                            if (a.bundle) DropdownMenuItem(text = { Text("Merge to APK") }, onClick = {
                                                menu = false; mergeTarget = a.file
                                            })
                                            if (!a.bundle && a.pkg != null) DropdownMenuItem(text = { Text("Install via Shizuku") }, onClick = {
                                                menu = false
                                                privAction = PrivAction(
                                                    "Install ${a.label}?",
                                                    "Installs v${a.versionName.ifBlank { "?" }} (${a.versionCode}) silently " +
                                                        "through Shizuku (or Root), staged in /data/local/tmp. " +
                                                        "Signature must match the installed app to update it.",
                                                    "Install"
                                                ) { progress -> ApkTools.installSingle(a.file, onProgress = progress) }
                                            })
                                            DropdownMenuItem(text = { Text("View APK contents") }, onClick = {
                                                menu = false; nav.navigate("apkcontents/" + com.dparadox.vaultx.ui.Nav.enc(a.file.path))
                                            })
                                            DropdownMenuItem(text = { Text("Compare with another APK…") }, onClick = {
                                                menu = false; compareFor = a.file
                                            })
                                            if (!a.bundle && a.pkg != null) DropdownMenuItem(text = { Text(if (a.installedVersion != null) "Install / update (system)" else "Install (system)") }, onClick = {
                                                menu = false
                                                ApkManager.install(ctx, a.file)?.let { say(it) }
                                            })
                                            if (!a.bundle) DropdownMenuItem(text = { Text("Clone app") }, onClick = {
                                                menu = false
                                                cloneSource = CloneSource(a.file, false, a.label, a.pkg)
                                            })
                                            if (!a.bundle) DropdownMenuItem(text = { Text("Sign APK") }, onClick = { menu = false; signTarget = a.file })
                                            if (!a.bundle && a.pkg != null) DropdownMenuItem(text = { Text("Downgrade installed app") }, onClick = { menu = false; downgradeTarget = a.file })
                                            DropdownMenuItem(text = { Text("Share APK") }, onClick = { menu = false; runCatching { ApkManager.share(ctx, a.file) }.onFailure { say("Failed: ${it.message}") } })
                                            if (a.installedVersion != null && a.pkg != null) DropdownMenuItem(text = { Text("App info") }, onClick = { menu = false; ApkManager.appInfo(ctx, a.pkg) })
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    cloneSource?.let { src -> CloneApkDialog(src) { cloneSource = null } }
    mergeTarget?.let { f ->
        MergeApkDialog(f) {
            mergeTarget = null
            scope.launch { files = ApkManager.scanApkFiles(ctx) }
        }
    }
    signTarget?.let { f -> SignApkDialog(f) { signTarget = null } }
    downgradeTarget?.let { f ->
        DowngradeApkDialog(f, onDismiss = { downgradeTarget = null }) {
            scope.launch { installed = ApkManager.listInstalled(ctx); files = ApkManager.scanApkFiles(ctx) }
        }
    }
    downgradePickFor?.let { app ->
        val matching = files.orEmpty().filter { it.pkg == app.pkg }
            .sortedByDescending { it.versionCode }
        AlertDialog(
            onDismissRequest = { downgradePickFor = null },
            title = { Text("Downgrade ${app.label}") },
            text = {
                Column {
                    Text(
                        "Installed: v${app.versionName.ifBlank { "?" }} (${app.versionCode})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    when {
                        files == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator()
                            Text("Looking for APK files…", Modifier.padding(start = 16.dp))
                        }
                        matching.isEmpty() -> Text(
                            "No APK file for ${app.pkg} was found on the storage. " +
                                "Put the older APK somewhere on the phone (for example Download), then try again.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        else -> LazyColumn(Modifier.heightIn(max = 360.dp)) {
                            items(matching, key = { it.file.path }, contentType = { "row" }) { a ->
                                ListItem(
                                    headlineContent = {
                                        Text("v${a.versionName.ifBlank { "?" }} (${a.versionCode})" +
                                            if (a.versionCode < app.versionCode) "  ·  older" else "",
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    },
                                    supportingContent = {
                                        Text("${FileOps.formatSize(a.size)} · ${a.file.path}",
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    },
                                    modifier = Modifier.clickable {
                                        downgradePickFor = null
                                        downgradeTarget = a.file
                                    }
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton({ downgradePickFor = null }) { Text("Cancel") } }
        )
    }

    bundleTarget?.let { f ->
        BundleInstallDialog(f, onDismiss = { bundleTarget = null }) {
            scope.launch { installed = ApkManager.listInstalled(ctx) }
        }
    }
    detailsFor?.let { a -> AppDetailsDialog(a) { detailsFor = null } }
    compareFor?.let { f -> CompareApkDialog(f, files.orEmpty()) { compareFor = null } }
    privAction?.let { pa ->
        PrivilegedActionDialog(
            title = pa.title, body = pa.body, confirmLabel = pa.confirmLabel,
            action = pa.action,
            onDismiss = { privAction = null },
            onDone = {
                selected = emptySet()
                selectMode = false
                scope.launch {
                    installed = ApkManager.listInstalled(ctx)
                    if (files != null) files = ApkManager.scanApkFiles(ctx)
                }
            }
        )
    }

    confirmUninstall?.let { a ->
        AlertDialog(
            onDismissRequest = { confirmUninstall = null },
            title = { Text("Uninstall ${a.label}?") },
            text = { Text("Android will ask you to confirm. The app and its data are removed from this phone.") },
            confirmButton = { TextButton({ confirmUninstall = null; ApkManager.uninstall(ctx, a.pkg) }) { Text("Uninstall") } },
            dismissButton = { TextButton({ confirmUninstall = null }) { Text("Cancel") } }
        )
    }
}


/** One queued privileged action (freeze / clear / batch uninstall / Shizuku install) for the confirm dialog. */
private data class PrivAction(
    val title: String,
    val body: String,
    val confirmLabel: String,
    val action: suspend ((String) -> Unit) -> String
)
