@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.dparadox.vaultx.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.core.graphics.drawable.toBitmap
import androidx.navigation.NavController
import coil.compose.AsyncImage
import com.dparadox.vaultx.data.files.FileKind
import com.dparadox.vaultx.data.files.FileOps
import com.dparadox.vaultx.data.files.SortMode
import com.dparadox.vaultx.ui.MainViewModel
import com.dparadox.vaultx.ui.LocalPicker
import com.dparadox.vaultx.ui.PickerBar
import com.dparadox.vaultx.ui.openFile
import com.dparadox.vaultx.ui.components.*
import com.dparadox.vaultx.ui.theme.*
import java.io.File
import java.text.BreakIterator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

private sealed interface FileDialog {
    data class Rename(val f: File) : FileDialog
    data object NewFolder : FileDialog
    data object NewFile : FileDialog
    data object Compress : FileDialog
    data class Info(val f: File) : FileDialog
    data class Archive(val f: File) : FileDialog
    data class ExtractTo(val f: File) : FileDialog
}

internal val dateFmt = SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault())

@Composable
fun FilesScreen(nav: NavController, main: MainViewModel, vm: FilesViewModel = viewModel()) {
    val ctx = LocalContext.current
    val cur = vm.current
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.reload(); vm.refreshVolumes() }
    var dialog by remember { mutableStateOf<FileDialog?>(null) }
    var menu by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var showRecents by remember { mutableStateOf(false) }
    var managePlaces by remember { mutableStateOf(false) }
    val searchFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(searching) { if (searching) runCatching { searchFocus.requestFocus() } }
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val sl = remember { (ctx.applicationContext as com.dparadox.vaultx.VaultXApp).sl }
    var uploadPick by remember { mutableStateOf<List<File>?>(null) }
    val selecting = vm.selected.isNotEmpty()
    val picker = LocalPicker.current   // set when another app asked for a file
    val dual = LocalUiStyle.current == UiStyle.DUAL_PANE && picker == null
    var showDashboard by remember { mutableStateOf(false) }

    // While items are selected the floating bottom bar is hidden, so the action bar never overlaps it.
    LaunchedEffect(selecting) { main.forceHideNav = selecting }
    // a new folder starts at the top of its list, so the bar must be visible again
    LaunchedEffect(cur?.path) { main.navScrolledAway = false }
    var confirmDelete by remember { mutableStateOf(false) }
    var cloneApkFile by remember { mutableStateOf<File?>(null) }
    var mergeApkFile by remember { mutableStateOf<File?>(null) }
    var signApkFile by remember { mutableStateOf<File?>(null) }
    var downgradeApkFile by remember { mutableStateOf<File?>(null) }
    var apkInfoFile by remember { mutableStateOf<File?>(null) }      // normal .apk tap popup
    var splitApkFile by remember { mutableStateOf<File?>(null) }     // .apks/.xapk/.apkm tap popup
    var privInstallFile by remember { mutableStateOf<File?>(null) }  // FUNCTION > Install via Shizuku/Root
    var cloneLabelPkg by remember { mutableStateOf<Pair<String, String?>?>(null) }
    DisposableEffect(Unit) { onDispose { main.forceHideNav = false } }

    // Back order (MP Manager style): search -> selection -> recents -> up one folder
    // in the active pane. At a pane root, focus switches to the other pane if it is
    // deeper; when both panes are at root this handler disables itself so AppRoot's
    // exit confirmation runs. Back never dumps the user onto the dashboard -- that
    // stays an explicit overflow/drawer action.
    fun paneCanGoUp(dir: File?) = dir != null && dir.path != "/" && dir.parentFile != null
    val dualBackActive = dual && !showDashboard &&
        (paneCanGoUp(vm.dualDir(vm.dualActive)) || paneCanGoUp(vm.dualDir(1 - vm.dualActive)))
    BackHandler(enabled = searching || vm.selected.isNotEmpty() || showRecents || dualBackActive || (!dual && cur != null)) {
        when {
            searching -> { searching = false; vm.search("") }
            vm.selected.isNotEmpty() -> vm.selected = emptySet()
            showRecents -> showRecents = false
            dual && !showDashboard -> {
                val dir = vm.dualDir(vm.dualActive)
                if (paneCanGoUp(dir)) vm.dualSet(vm.dualActive, dir!!.parentFile!!)
                else vm.dualActivate(1 - vm.dualActive)
            }
            else -> vm.up()
        }
    }

    // Dual-Pane: browsing a folder from the dashboard/drawer (vm.go) returns to the two panes.
    LaunchedEffect(cur, dual) {
        if (dual && cur != null && cur.path != vm.dualDir(vm.dualActive)?.path) {
            showDashboard = false
            vm.dualSet(vm.dualActive, cur)
        } else if (dual && showDashboard && cur != null) {
            showDashboard = false
        }
    }

    // Drawer (Purple Dark / Cyan Pro) actions arrive through MainViewModel; consume each one once.
    LaunchedEffect(main.pendingFilesAction) {
        val action = main.pendingFilesAction ?: return@LaunchedEffect
        main.pendingFilesAction = null
        when {
            action == "dashboard" -> { showRecents = false; searching = false; if (dual) showDashboard = true; vm.go(null) }
            action == "recents" -> { searching = false; showDashboard = false; showRecents = true }
            action == "search" -> {
                showRecents = false; showDashboard = false
                if (vm.current == null) vm.go(vm.storageRoot())
                searching = true
            }
            action == "add" -> {
                showRecents = false; showDashboard = false
                if (vm.current == null) vm.go(vm.storageRoot())
                vm.selected = emptySet()
                menu = true
            }
            action == "places" -> managePlaces = true
            action.startsWith("path:") -> {
                showRecents = false; searching = false; showDashboard = false
                val dir = File(action.removePrefix("path:"))
                if (dir.isDirectory) vm.go(dir) else vm.message = "Folder not found: ${dir.path}"
            }
        }
    }
    LaunchedEffect(vm.message) { vm.message?.let { snack.showSnackbar(it); vm.message = null } }

    // picker mode: hand the files back to the app that asked (Android/data files are copied to the cache first)
    fun pickNow(files: List<File>) {
        scope.launch {
            val out = files.map { f ->
                if (com.dparadox.vaultx.data.files.PrivilegedAccess.shouldUse(f)) runCatching { vm.pullToCache(f) }.getOrNull() ?: f else f
            }
            picker?.pick(out)
        }
    }
    LaunchedEffect(picker) {
        picker?.let { vm.message = if (it.multiple) "Tap files to select them, then press Select" else "Tap a file to choose it" }
    }

    fun open(f: File) {
        if (f.isDirectory) { showRecents = false; vm.go(f); return }
        if (picker != null) {
            if (!picker.accepts(f)) vm.message = "This app can't use this file type"
            else if (picker.multiple) vm.toggle(f) else pickNow(listOf(f))
            return
        }
        vm.markOpened(f)
        // APK / split-bundle taps get the MT Manager-style popups in every UI style
        // (Tools > APK Manager stays as it is). Archives keep their dialog.
        fun routeFile(file: File) {
            when {
                com.dparadox.vaultx.data.files.ApkSplitMerge.isBundle(file) -> splitApkFile = file
                file.extension.equals("apk", true) -> apkInfoFile = file
                FileOps.isArchive(file) -> dialog = FileDialog.Archive(file)
                else -> openFile(ctx, nav, file)
            }
        }
        if (com.dparadox.vaultx.data.files.PrivilegedAccess.shouldUse(f)) {
            // Android/data (Root / Shizuku): copy to the cache first, then open the copy.
            // For an APK/bundle the popup then acts on that cache copy (same name/content).
            scope.launch {
                runCatching { vm.pullToCache(f) }
                    .onSuccess { c -> routeFile(c) }
                    .onFailure { vm.message = it.message ?: "Cannot read this file" }
            }
            return
        }
        routeFile(f)
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            if (showRecents) {
                RecentsList(vm, onBack = { showRecents = false }) { open(it) }
            } else if (dual && !showDashboard) {
                DualPaneBrowser(
                    vm = vm, nav = nav, main = main,
                    searching = searching, onSearching = { searching = it },
                    addMenu = menu, onAddMenu = { menu = it },
                    open = { open(it) },
                    onNewFolder = { dialog = FileDialog.NewFolder },
                    onNewFile = { dialog = FileDialog.NewFile },
                    onDashboard = { showDashboard = true; vm.go(null) },
                    onRecents = { showRecents = true },
                    onSavedPlaces = { managePlaces = true }
                )
            } else if (cur == null) {
                Dashboard(vm, nav, main) { open(it) }
            } else {
                // top bar
                TopAppBar(
                    title = {
                        if (vm.selected.isNotEmpty()) Text("${vm.selected.size} selected")
                        else if (searching) OutlinedTextField(vm.query, { vm.search(it) }, singleLine = true, placeholder = { Text("Search") }, modifier = Modifier.fillMaxWidth().focusRequester(searchFocus))
                        else Text(cur.name.ifBlank { "Storage" }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    navigationIcon = { IconButton({ vm.up() }) { Icon(Icons.Rounded.ArrowBack, "Back") } },
                    actions = {
                        if (vm.selected.isNotEmpty()) {
                            IconButton({ vm.selectAll() }) { Icon(Icons.Rounded.SelectAll, "All") }
                        } else {
                            IconButton({ searching = !searching; if (!searching) vm.search("") }) { Icon(Icons.Rounded.Search, "Search") }
                            IconButton({ vm.grid = !vm.grid }) { Icon(if (vm.grid) Icons.Rounded.ViewList else Icons.Rounded.GridView, "View") }
                            Box {
                                IconButton({ sortMenu = true }) { Icon(Icons.Rounded.Sort, "Sort") }
                                DropdownMenu(sortMenu, { sortMenu = false }) {
                                    SortMode.values().forEach { m ->
                                        DropdownMenuItem(
                                            text = { Text(m.name.lowercase().replaceFirstChar { it.uppercase() }) },
                                            trailingIcon = { if (vm.sort == m) Icon(Icons.Rounded.Check, null) },
                                            onClick = { vm.sort = m; vm.reload(); sortMenu = false })
                                    }
                                    DropdownMenuItem(
                                        text = { Text(if (vm.showHidden) "Hide hidden files" else "Show hidden files") },
                                        onClick = { vm.showHidden = !vm.showHidden; vm.reload(); sortMenu = false })
                                }
                            }
                        }
                    }
                )
                Breadcrumbs(cur, vm)
                if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                // picker mode shows folders and only the files the other app can use
                val listItems = if (picker != null) vm.items.filter { it.isDirectory || picker.accepts(it) } else vm.items
                val rowClick: (File) -> Unit = { f -> if (vm.selected.isNotEmpty() && (picker == null || !f.isDirectory)) vm.toggle(f) else open(f) }
                val rowLong: (File) -> Unit = { f -> if (picker == null || (picker.multiple && !f.isDirectory)) vm.toggle(f) }
                if (listItems.isEmpty()) {
                    Box(Modifier.fillMaxSize().padding(24.dp), Alignment.Center) {
                        Text(
                            if (com.dparadox.vaultx.data.files.PrivilegedAccess.isRestricted(cur) &&
                                !com.dparadox.vaultx.data.files.PrivilegedAccess.enabled)
                                "No access to this system folder.\nTurn on Root or Shizuku in Settings → System file access to browse it."
                            else "Empty",
                            color = MaterialTheme.colorScheme.outline,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    }
                } else if (vm.grid) {
                    LazyVerticalGrid(GridCells.Adaptive(104.dp), contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 120.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        gridItems(listItems, key = { it.path }, contentType = { if (it.isDirectory) "dir" else "file" }) { f -> GridCell(f, f.path in vm.selected, vm.selected.isNotEmpty(), { rowClick(f) }, { rowLong(f) }) }
                    }
                } else {
                    LazyColumn(contentPadding = PaddingValues(bottom = 120.dp)) {
                        items(listItems, key = { it.path }, contentType = { if (it.isDirectory) "dir" else "file" }) { f -> FileRow(f, f.path in vm.selected, vm.selected.isNotEmpty(), { rowClick(f) }, { rowLong(f) }) }
                    }
                }
            }
        }

        // FAB (new folder / file) + paste bar
        if (cur != null && vm.selected.isEmpty() && picker == null && !(dual && !showDashboard)) {
            val navInset = with(androidx.compose.ui.platform.LocalDensity.current) {
                WindowInsets.navigationBars.getBottom(this).toDp()
            }
            val fabBottom by animateDpAsState(
                if (main.navShown) 112.dp else maxOf(16.dp, navInset + 16.dp), label = "fab")
            Column(Modifier.align(Alignment.BottomEnd).padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = fabBottom), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (vm.clip.isNotEmpty()) {
                    SmallFloatingActionButton(onClick = { vm.clip = emptyList() }) { Icon(Icons.Rounded.Close, "Clear clipboard") }
                    ExtendedFloatingActionButton(onClick = { vm.paste() }, icon = { Icon(Icons.Rounded.ContentPaste, null) }, text = { Text("Paste ${vm.clip.size}") })
                }
                Box {
                    FloatingActionButton(onClick = { menu = true }) { Icon(Icons.Rounded.Add, "New") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text("New folder") }, onClick = { dialog = FileDialog.NewFolder; menu = false })
                        DropdownMenuItem(text = { Text("New file") }, onClick = { dialog = FileDialog.NewFile; menu = false })
                    }
                }
            }
        }

        // Picker mode: Cancel / Select instead of the file actions
        if (vm.selected.isNotEmpty() && picker != null) {
            PickerBar(
                vm.selected.size,
                onSelect = { pickNow(vm.selectedFiles()) },
                onCancel = { picker.cancel() },
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(12.dp)
            )
        }
        // Selection action bar
        if (vm.selected.isNotEmpty() && picker == null) {
            val sel = vm.selectedFiles()
            SelectionActionBar(
                sel,
                SelectionCallbacks(
                    onCopy = { vm.copyOrCut(false) },
                    onCut = { vm.copyOrCut(true) },
                    onDelete = { confirmDelete = true },
                    onShareLink = { main.shareDraft = sel.map { it.path }; vm.selected = emptySet(); nav.navigate("newlink") },
                    onUpload = { uploadPick = sel },
                    onCompress = { dialog = FileDialog.Compress },
                    onRename = { dialog = FileDialog.Rename(it) },
                    onInfo = { dialog = FileDialog.Info(it) },
                    onFavorite = { vm.toggleFavorite(it) },
                    onExtractHere = { vm.extract(it) },
                    onExtractTo = { dialog = FileDialog.ExtractTo(it) },
                    onSendVia = { sendViaOtherApps(ctx, sel) },
                    onSelectAll = { vm.selectAll() },
                    onPaste = if (vm.clip.isNotEmpty() && sel.all { it.isDirectory }) ({ vm.paste(sel) }) else null,
                    onCloneApk = { cloneApkFile = it },
                    onSignApk = { signApkFile = it },
                    onDowngradeApk = { downgradeApkFile = it },
                    onMergeApk = { mergeApkFile = it },
                    onViewApkContents = { nav.navigate("apkcontents/" + com.dparadox.vaultx.ui.Nav.enc(it.path)) }
                ),
                Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(12.dp)
            )
        }
        SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(horizontal = 12.dp).padding(bottom = if (selecting) 96.dp else if (main.navShown) 112.dp else 16.dp))
    }

    cloneApkFile?.let { f ->
        val lp = cloneLabelPkg
        CloneApkDialog(CloneSource(f, false, lp?.first ?: f.nameWithoutExtension, lp?.second)) {
            cloneApkFile = null; cloneLabelPkg = null
        }
    }
    signApkFile?.let { f -> SignApkDialog(f) { signApkFile = null } }
    downgradeApkFile?.let { f -> DowngradeApkDialog(f, onDismiss = { downgradeApkFile = null }) }
    mergeApkFile?.let { f -> MergeApkDialog(f) { mergeApkFile = null } }
    apkInfoFile?.let { f ->
        ApkInfoDialog(
            file = f,
            onDismiss = { apkInfoFile = null },
            onMessage = { vm.message = it },
            onSign = { apkInfoFile = null; signApkFile = it },
            onClone = { file, label, pkg -> apkInfoFile = null; cloneApkFile = file; cloneLabelPkg = label to pkg },
            onDowngrade = { apkInfoFile = null; downgradeApkFile = it },
            onView = { apkInfoFile = null; nav.navigate("apkcontents/" + com.dparadox.vaultx.ui.Nav.enc(it.path)) },
            onPrivilegedInstall = { apkInfoFile = null; privInstallFile = it },
            onProperties = { apkInfoFile = null; dialog = FileDialog.Info(it) }
        )
    }
    splitApkFile?.let { f ->
        SplitOpenDialog(
            file = f,
            onDismiss = { splitApkFile = null },
            onView = { splitApkFile = null; nav.navigate("apkcontents/" + com.dparadox.vaultx.ui.Nav.enc(it.path)) },
            onConvert = { splitApkFile = null; mergeApkFile = it }
        )
    }
    privInstallFile?.let { f -> PrivilegedInstallDialog(f) { privInstallFile = null } }

    if (managePlaces) {
        ManagePlacesDialog(
            vm = vm,
            onDismiss = { managePlaces = false },
            onOpen = { dir -> managePlaces = false; showRecents = false; showDashboard = false; vm.go(dir) }
        )
    }

    if (confirmDelete) {
        val sel = vm.selectedFiles()
        DeleteDialog(
            count = sel.size,
            forcePermanent = sel.any { com.dparadox.vaultx.data.files.PrivilegedAccess.shouldUse(it) },
            onDismiss = { confirmDelete = false }
        ) { permanent -> confirmDelete = false; vm.delete(permanent) }
    }

    uploadPick?.let { picked ->
        UploadTargetDialog(sl, picked.size, onDismiss = { uploadPick = null }) { chats -> vm.upload(picked, chats); uploadPick = null }
    }

    when (val d = dialog) {
        is FileDialog.Rename -> InputDialog("Rename", d.f.name, { dialog = null }, selectBaseName = !d.f.isDirectory) { vm.rename(d.f, it); dialog = null }
        FileDialog.NewFolder -> InputDialog("New folder", "", { dialog = null }) { vm.newFolder(it); dialog = null }
        FileDialog.NewFile -> InputDialog("New file (e.g. notes.txt)", "", { dialog = null }) { vm.newFile(it); dialog = null }
        FileDialog.Compress -> CompressDialog({ dialog = null }) { fmt, name -> vm.compress(fmt, name); dialog = null }
        is FileDialog.Info -> InfoDialog(d.f, { dialog = null }, onExtract = { vm.extract(d.f); dialog = null })
        is FileDialog.Archive -> AlertDialog(onDismissRequest = { dialog = null }, title = { Text(d.f.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column {
                    if (d.f.extension.equals("zip", true)) TextButton({
                        dialog = null; nav.navigate("zip/" + com.dparadox.vaultx.ui.Nav.enc(d.f.path))
                    }) { Text("View contents (no extract)") }
                    TextButton({ vm.extract(d.f); dialog = null }) { Text("Extract here") }
                    TextButton({ dialog = FileDialog.ExtractTo(d.f) }) { Text("Extract to…") }
                    TextButton({ dialog = FileDialog.Info(d.f) }) { Text("Properties") }
                }
            },
            confirmButton = {}, dismissButton = { TextButton({ dialog = null }) { Text("Cancel") } })
        is FileDialog.ExtractTo -> FolderPickerDialog(d.f.parentFile ?: vm.storageRoot(), vm.storageRoot(), { dialog = null }) { dest -> vm.extractTo(d.f, dest); dialog = null }
        null -> {}
    }
}

/** Recent files (same data as the dashboard "Recent" section), opened from the Purple drawer. */
@Composable
private fun RecentsList(vm: FilesViewModel, onBack: () -> Unit, open: (File) -> Unit) {
    val recents by vm.recents.collectAsState()
    val files = recents.map { File(it.path) }.filter { it.exists() }
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Recents") },
            navigationIcon = { IconButton(onBack) { Icon(Icons.Rounded.ArrowBack, "Back") } }
        )
        if (files.isEmpty()) {
            Box(Modifier.fillMaxSize(), Alignment.Center) {
                Text("No recent files yet", color = MaterialTheme.colorScheme.outline)
            }
        } else {
            LazyColumn(contentPadding = PaddingValues(bottom = 120.dp)) {
                items(files, key = { "rec" + it.path }, contentType = { "file" }) { f -> FileRow(f, false, false, { open(f) }, {}) }
            }
        }
    }
}

/** Saved places = the existing favorites. Tap a folder to open it, trash icon removes it. */
@Composable
private fun ManagePlacesDialog(vm: FilesViewModel, onDismiss: () -> Unit, onOpen: (File) -> Unit) {
    val favs by vm.favorites.collectAsState()
    val files = favs.map { File(it.path) }
    val cur = vm.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Saved places") },
        text = {
            Column {
                if (files.isEmpty()) Text("No saved places yet. Long-press a file or folder and tap Favorite to save it here.")
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(files, key = { "place" + it.path }, contentType = { "row" }) { f ->
                        ListItem(
                            modifier = Modifier.clickable {
                                if (f.isDirectory) onOpen(f) else vm.message = "Not a folder: ${f.name}"
                            },
                            headlineContent = { Text(f.name.ifBlank { f.path }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            supportingContent = { Text(f.path, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingContent = { Icon(if (f.isDirectory) Icons.Rounded.Folder else Icons.Rounded.Description, null) },
                            trailingContent = {
                                IconButton({ vm.toggleFavorite(f) }) { Icon(Icons.Rounded.Delete, "Remove") }
                            }
                        )
                    }
                }
                if (cur != null && files.none { it.path == cur.path }) {
                    TextButton({ vm.toggleFavorite(cur) }) { Text("Save current folder (${cur.name.ifBlank { cur.path }})") }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Close") } }
    )
}

@Composable
private fun Dashboard(vm: FilesViewModel, nav: NavController, main: MainViewModel, open: (File) -> Unit) {
    val favs by vm.favorites.collectAsState()
    val recents by vm.recents.collectAsState()
    val ctx = LocalContext.current
    val priv by remember { (ctx.applicationContext as com.dparadox.vaultx.VaultXApp).sl.settings.privMode }.collectAsState("off")
    LazyColumn(contentPadding = PaddingValues(bottom = 132.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            VxTopAppBar(
                subtitle = "Your Files. Your Cloud.",
                onSettings = { nav.navigate("settings") }
            )
        }
        items(vm.volumes) { v ->
            Box(Modifier.padding(horizontal = VxSpace.screen)) {
                StorageCard(v, onBrowse = { vm.go(v.root) }, onCloud = { main.tab = 1 }, onShare = { main.tab = 2 })
            }
        }
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = VxSpace.screen), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { AssistChip({ nav.navigate("trash") }, { Text("Recycle bin") }, leadingIcon = { Icon(Icons.Rounded.Delete, null) }) }
                item { AssistChip({ nav.navigate("analyzer") }, { Text("Storage analyzer") }, leadingIcon = { Icon(Icons.Rounded.PieChart, null) }) }
                item { AssistChip({ nav.navigate("vault") }, { Text("Secret vault") }, leadingIcon = { Icon(Icons.Rounded.Lock, null) }) }
                item { AssistChip({ main.tab = 2 }, { Text("Share link") }, leadingIcon = { Icon(Icons.Rounded.Share, null) }) }
                if (priv != "off") {
                    val root = vm.storageRoot()
                    item { AssistChip({ vm.go(File(root, "Android/data")) }, { Text("Android/data") }, leadingIcon = { Icon(Icons.Rounded.AdminPanelSettings, null) }) }
                    item { AssistChip({ vm.go(File(root, "Android/obb")) }, { Text("Android/obb") }, leadingIcon = { Icon(Icons.Rounded.AdminPanelSettings, null) }) }
                }
            }
        }
        item { Box(Modifier.padding(horizontal = VxSpace.screen)) { QuickAccess(vm, nav) } }
        val favFiles = favs.map { File(it.path) }.filter { it.exists() }
        if (favFiles.isNotEmpty()) {
            item { VxSectionLabel("Favorites", Modifier.padding(horizontal = VxSpace.screen)) }
            items(favFiles, key = { "f" + it.path }, contentType = { "row" }) { f -> FileRow(f, false, false, { open(f) }, {}) }
        }
        val recFiles = recents.map { File(it.path) }.filter { it.exists() }
        if (recFiles.isNotEmpty()) {
            item { VxSectionLabel("Recent", Modifier.padding(horizontal = VxSpace.screen)) }
            items(recFiles, key = { "r" + it.path }, contentType = { "row" }) { f -> FileRow(f, false, false, { open(f) }, {}) }
        }
    }
}

@Composable
private fun StorageCard(v: FileOps.Volume, onBrowse: () -> Unit, onCloud: () -> Unit, onShare: () -> Unit) {
    val used = ((v.total - v.free).toFloat() / v.total.coerceAtLeast(1)).coerceIn(0f, 1f)
    val anim by animateFloatAsState(used, tween(900), label = "storage")
    val heroFg = heroForeground()
    val ringAccent = MaterialTheme.colorScheme.primary
    VxHeroCard(modifier = Modifier.clickable(onClick = onBrowse)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(92.dp), Alignment.Center) {
                Canvas(Modifier.fillMaxSize().padding(6.dp)) {
                    val stroke = Stroke(10.dp.toPx(), cap = StrokeCap.Round)
                    drawArc(heroFg.copy(alpha = 0.22f), 0f, 360f, false, style = stroke, size = Size(size.width, size.height))
                    drawArc(
                        brush = androidx.compose.ui.graphics.Brush.sweepGradient(
                            listOf(heroFg, ringAccent, heroFg)
                        ),
                        startAngle = -90f, sweepAngle = 360f * anim, useCenter = false, style = stroke, size = Size(size.width, size.height)
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("${(anim * 100).toInt()}%", style = MaterialTheme.typography.titleMedium, color = heroFg)
                    Text("used", style = MaterialTheme.typography.labelSmall, color = heroFg.copy(alpha = 0.78f))
                }
            }
            Spacer(Modifier.width(VxSpace.lg))
            Column(Modifier.weight(1f)) {
                Text(v.name.uppercase(), style = VxOverline, color = heroFg.copy(alpha = 0.78f))
                Text(FileOps.formatSize(v.total - v.free), style = MaterialTheme.typography.headlineMedium, color = heroFg, maxLines = 1)
                Text("${FileOps.formatSize(v.free)} free of ${FileOps.formatSize(v.total)}", style = MaterialTheme.typography.bodySmall, color = heroFg.copy(alpha = 0.80f))
            }
            if (LocalUiStyle.current == UiStyle.MARIN) {
                Spacer(Modifier.width(VxSpace.md))
                MarinHeroImage(
                    modifier = Modifier
                        .width(104.dp)
                        .height(148.dp)
                        .clip(RoundedCornerShape(24.dp))
                )
            }
        }
        Spacer(Modifier.height(VxSpace.lg))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(VxSpace.sm)) {
            VxHeroSolidButton("Browse", Icons.Rounded.FolderOpen, onBrowse, Modifier.weight(1f), stacked = true)
            VxHeroGlassButton("Cloud", Icons.Rounded.CloudUpload, onCloud, Modifier.weight(1f), stacked = true)
            VxHeroGlassButton("Share", Icons.Rounded.Share, onShare, Modifier.weight(1f), stacked = true)
        }
    }
}

@Composable
private fun Breadcrumbs(cur: File, vm: FilesViewModel) {
    val parts = remember(cur) {
        val l = mutableListOf<File>(); var f: File? = cur
        while (f != null) { l.add(0, f); f = f.parent?.let { File(it) } }
        l.takeLast(6)
    }
    LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        items(parts) { f ->
            TextButton({ vm.go(f) }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text((f.name.ifBlank { "/" }) + " ›", maxLines = 1) }
        }
    }
}

/**
 * Rough on-screen width of a name in "average latin character" units, so the
 * font step-down below reacts to what is actually wide: CJK and emoji count
 * double, combining marks / joiners / variation selectors count zero (they
 * add no width), narrow punctuation counts half. Raw String.length got all
 * of those wrong (a 30-char CJK name is far wider than a 30-char latin one,
 * while an emoji name's surrogate pairs inflated its length).
 */
private fun estimatedNameWidth(name: String): Float {
    var width = 0f
    var i = 0
    var joined = false // previous code point was a ZWJ: this one renders inside the same glyph
    var flagHalf = false // previous code point was a regional indicator awaiting its pair
    while (i < name.length) {
        val cp = Character.codePointAt(name, i)
        i += Character.charCount(cp)
        val type = Character.getType(cp)
        val wasJoined = joined
        joined = cp == 0x200D
        val wasFlagHalf = flagHalf
        flagHalf = cp in 0x1F1E6..0x1F1FF && !wasFlagHalf
        width += when {
            wasJoined || (wasFlagHalf && cp in 0x1F1E6..0x1F1FF) -> 0f
            // Zero-width: combining marks, ZWJ/ZWNJ, variation selectors, skin tones, keycap.
            type == Character.NON_SPACING_MARK.toInt() || type == Character.ENCLOSING_MARK.toInt() ||
                cp == 0x200C || cp == 0x200D || cp in 0xFE00..0xFE0F ||
                cp in 0x1F3FB..0x1F3FF || cp == 0x20E3 -> 0f
            // Wide: CJK, Hangul, fullwidth forms, emoji / pictographs.
            cp in 0x1100..0x115F || cp in 0x2E80..0xA4CF || cp in 0xAC00..0xD7A3 ||
                cp in 0xF900..0xFAFF || cp in 0xFE30..0xFE6F || cp in 0xFF00..0xFF60 ||
                cp in 0xFFE0..0xFFE6 || cp in 0x1F000..0x1FAFF || cp in 0x20000..0x3FFFD -> 2f
            cp.toChar() in "iIlj.,:;'|! " -> 0.5f
            else -> 1f
        }
    }
    return width
}

/**
 * The name with zero-width spaces at clean break points, so it can wrap
 * inside a narrow pane instead of overflowing or being cut. Breaks are
 * offered after separators (snake_case, kebab-case, dotted, bracketed,
 * versioned names), before an opening bracket, at camelCase humps, and
 * before the final extension (so ".tar.gz" can move to the next line whole
 * instead of stranding the extension). A single very long unbroken word
 * gets a break every ~14 width units. Insertion happens only between
 * grapheme clusters (BreakIterator), never inside an emoji ZWJ sequence,
 * a flag, or a combining-mark cluster, and never after a leading dot, so
 * ".gitignore" cannot strand its dot on its own line. CJK text already
 * breaks between characters natively and is left alone. The ZWSPs are
 * invisible and only used if the line actually needs to wrap there.
 */
private fun breakableName(name: String): String {
    if (name == ".." || name.length < 2) return name
    val lastDot = name.lastIndexOf('.')
    val it = BreakIterator.getCharacterInstance(Locale.ROOT)
    it.setText(name)
    val out = StringBuilder(name.length + 8)
    var prevStart = -1
    var prev = ""
    var runWidth = 0f // width since the last break opportunity
    var start = it.first()
    var end = it.next()
    while (end != BreakIterator.DONE) {
        val cluster = name.substring(start, end)
        if (prev.isNotEmpty() && prev != " " && cluster != " ") {
            val prevCp = Character.codePointAt(prev, 0)
            val cp = Character.codePointAt(cluster, 0)
            val bothCjk = prevCp in 0x2E80..0xD7A3 && cp in 0x2E80..0xD7A3
            // Never split a joiner sequence or strand a combining mark,
            // even on a platform whose grapheme iterator is less strict.
            val unsafeBoundary = prev.last() == '\u200D' || cp == 0x200D ||
                Character.getType(cp) == Character.NON_SPACING_MARK.toInt()
            val breakHere = !unsafeBoundary && when {
                // Before the final extension, keeping ".ext" together.
                start == lastDot && lastDot > 0 && name.length - lastDot <= 11 -> true
                // After a separator (but not a leading dot/underscore).
                // (not after the final extension dot: ".gz" stays whole)
                prev.length == 1 && prev[0] in "_-.,;+=&@#%()[]{}~" && prevStart > 0 &&
                    prevStart != lastDot -> true
                // Before an opening bracket.
                cluster.length == 1 && cluster[0] in "([{" -> true
                // camelCase / digit-to-Upper hump inside a long run.
                runWidth >= 5f && (prev.last().isLowerCase() || prev.last().isDigit()) &&
                    cluster.first().isUpperCase() -> true
                // One huge unbroken word: force periodic breaks (never
                // right before a separator, which would strand it at the
                // start of the next line).
                runWidth >= 14f && !bothCjk &&
                    !(cluster.length == 1 && cluster[0] in "_-.,;+=&@#%()[]{}~") -> true
                else -> false
            }
            if (breakHere) {
                out.append('\u200B')
                runWidth = 0f
            }
        }
        out.append(cluster)
        runWidth = if (cluster == " " || (cluster.length == 1 && cluster[0] in "_-.,;+=&@#%()[]{}~")) {
            0f
        } else {
            runWidth + estimatedNameWidth(cluster)
        }
        prev = cluster
        prevStart = start
        start = end
        end = it.next()
    }
    return out.toString()
}

/**
 * File/folder name that is always shown in full: no ellipsis and no line
 * cap (a cap with visible overflow silently cut or overlapped the tail of
 * very long names in a half-width pane). It wraps at the clean break points
 * from [breakableName] and steps the font down gently as the estimated
 * width grows, with a floor around 80% so even a 255-char name stays
 * readable; short names all render at the same size, keeping rows uniform.
 * Line height is tightened to 1.35x the font size (the typography default
 * is ~1.43x) so multi-line names stay dense without lines touching.
 */
@Composable
private fun FileNameText(
    name: String,
    style: androidx.compose.ui.text.TextStyle,
    color: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified
) {
    val display = remember(name) { breakableName(name) }
    val scale = remember(name) {
        val w = estimatedNameWidth(name)
        when {
            w <= 20f -> 1f
            w <= 32f -> 0.96f
            w <= 48f -> 0.92f
            w <= 72f -> 0.87f
            w <= 110f -> 0.83f
            else -> 0.80f
        }
    }
    Text(
        display,
        style = style.copy(
            fontSize = style.fontSize * scale,
            lineHeight = style.fontSize * (scale * 1.35f)
        ),
        color = color,
        overflow = TextOverflow.Visible,
        softWrap = true
    )
}

@Composable
fun FileRow(f: File, selected: Boolean, selecting: Boolean, onClick: () -> Unit, onLong: () -> Unit) {
    val style = LocalUiStyle.current
    val purple = style == UiStyle.PURPLE_DARK
    // Stat calls (lastModified/length/canRead...) are syscalls; cache the
    // formatted meta per path so recompositions (selection toggles etc.)
    // do not re-stat every visible row on the main thread.
    val meta = remember(f.path) {
        Triple(
            dateFmt.format(Date(f.lastModified())),
            if (f.isDirectory) "" else FileOps.formatSize(f.length()),
            buildString {
                append(if (f.canRead()) "r" else "-")
                append(if (f.canWrite()) "w" else "-")
                append(if (f.canExecute()) "x" else "-")
                append(if (f.isDirectory) "rwx---" else "rw----")
            }
        )
    }
    val d = meta.first
    if (style == UiStyle.CYAN_PRO) {
        val perm = meta.third
        Row(
            Modifier.fillMaxWidth()
                .background(
                    if (selected) MaterialTheme.colorScheme.primaryContainer
                    else androidx.compose.ui.graphics.Color.Transparent
                )
                .combinedClickable(onClick = onClick, onLongClick = onLong)
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.Top
        ) {
            FileThumb(f, 46)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                FileNameText(f.name, MaterialTheme.typography.titleSmall)
                Text(
                    if (f.isDirectory) "$d   $perm"
                    else "$d   ${meta.second}   $perm",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (selecting) Checkbox(selected, null)
        }
        return
    }
    if (purple) {
        Row(
            Modifier.fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(
                    if (selected) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceContainer
                )
                .combinedClickable(onClick = onClick, onLongClick = onLong)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.Top
        ) {
            FileThumb(f, 44)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                FileNameText(f.name, MaterialTheme.typography.titleSmall)
                Text(
                    if (f.isDirectory) "Folder | $d"
                    else "${f.extension.uppercase().ifBlank { "File" }} | ${meta.second} | $d",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (selecting) Checkbox(selected, null)
            else Icon(
                Icons.Rounded.ChevronRight, contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }
    ListItem(
        modifier = Modifier.combinedClickable(onClick = onClick, onLongClick = onLong),
        headlineContent = { FileNameText(f.name, MaterialTheme.typography.bodyLarge) },
        supportingContent = {
            Text(if (f.isDirectory) d else "${meta.second} • $d")
        },
        leadingContent = { FileThumb(f, 44) },
        trailingContent = { if (selecting) Checkbox(selected, null) },
        colors = ListItemDefaults.colors(containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent)
    )
}

@Composable
private fun GridCell(f: File, selected: Boolean, selecting: Boolean, onClick: () -> Unit, onLong: () -> Unit) {
    Column(
        Modifier.clip(RoundedCornerShape(16.dp)).combinedClickable(onClick = onClick, onLongClick = onLong)
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else if (LocalUiStyle.current != UiStyle.MAIN) MaterialTheme.colorScheme.surfaceContainer else androidx.compose.ui.graphics.Color.Transparent).padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        FileThumb(f, 84)
        Text(f.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

/**
 * Text input dialog. With [selectBaseName] (rename), only the part before the last
 * extension is selected, so typing replaces the name and keeps ".zip" / ".apk" etc.
 * The cursor can still be moved to edit the extension manually. Dotfiles and
 * extension-less names are selected whole.
 */
@Composable
fun InputDialog(title: String, initial: String, onDismiss: () -> Unit, selectBaseName: Boolean = false, onOk: (String) -> Unit) {
    var t by remember {
        mutableStateOf(
            TextFieldValue(
                initial,
                selection = if (selectBaseName) TextRange(0, renameBaseLength(initial))
                            else TextRange(initial.length)
            )
        )
    }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) },
        text = { OutlinedTextField(t, { t = it }, singleLine = true, modifier = Modifier.focusRequester(focus)) },
        confirmButton = { TextButton({ if (t.text.isNotBlank()) onOk(t.text.trim()) }) { Text("OK") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}

/** Length of the selectable base name: "a.tar.gz" -> 5 ("a.tar"), ".gitignore" -> whole, "folder" -> whole. */
internal fun renameBaseLength(name: String): Int {
    val dot = name.lastIndexOf('.')
    return if (dot > 0) dot else name.length
}

@Composable
internal fun CompressDialog(onDismiss: () -> Unit, onOk: (String, String) -> Unit) {
    var name by remember { mutableStateOf("archive") }
    var fmt by remember { mutableStateOf("zip") }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Compress") },
        text = {
            Column {
                OutlinedTextField(name, { name = it }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
                    listOf("zip", "7z", "tar.gz").forEach { FilterChip(fmt == it, { fmt = it }, { Text(it) }) }
                }
            }
        },
        confirmButton = { TextButton({ if (name.isNotBlank()) onOk(fmt, name.trim()) }) { Text("Compress") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}

@Composable
internal fun InfoDialog(f: File, onDismiss: () -> Unit, onExtract: () -> Unit) {
    var size by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(f) { size = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { FileOps.size(f) } }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(f.name) },
        text = {
            Column {
                Text("Path: ${f.parent}")
                Text("Size: ${size?.let { FileOps.formatSize(it) } ?: "calculating…"}")
                Text("Modified: ${dateFmt.format(Date(f.lastModified()))}")
                Text("Type: ${if (f.isDirectory) "Folder" else FileOps.mime(f)}")
            }
        },
        confirmButton = { if (FileOps.isArchive(f)) TextButton(onExtract) { Text("Extract here") } else TextButton(onDismiss) { Text("Close") } },
        dismissButton = { if (FileOps.isArchive(f)) TextButton(onDismiss) { Text("Close") } })
}

private data class Quick(val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val route: String)

/** A user-made shortcut stored in settings as "createdAt|type|value|label"; type is dir (folder) or ext (file types). */
private data class Custom(val raw: String, val at: Long, val type: String, val value: String, val label: String)

private fun parseCustom(raw: String): Custom? {
    val p = raw.split('|', limit = 4)
    if (p.size < 4) return null
    return Custom(raw, p[0].toLongOrNull() ?: 0L, p[1], p[2], p[3])
}

@Composable
private fun QuickTile(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, tint: androidx.compose.ui.graphics.Color,
                      modifier: Modifier, onClick: () -> Unit, onLong: (() -> Unit)? = null) {
    val shape = RoundedCornerShape(VxRadius.Tile)
    Column(
        modifier = modifier
            .liquidGlassSurface(shape = shape)
            .combinedClickable(onClick = onClick, onLongClick = onLong)
            .padding(vertical = 14.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (LocalUiStyle.current == UiStyle.MARIN) {
            MarinFace(MarinFaces.forLabel(label), size = 46.dp)
        } else {
            VxIconTile(icon = icon, tint = tint, size = 40.dp)
        }
        Spacer(Modifier.height(8.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun QuickAccess(vm: FilesViewModel, nav: NavController) {
    val ctx = LocalContext.current
    val sl = remember { (ctx.applicationContext as com.dparadox.vaultx.VaultXApp).sl }
    val scope = rememberCoroutineScope()
    val stored by sl.settings.shortcuts.collectAsState(emptySet())
    val customs = remember(stored) { stored.mapNotNull { parseCustom(it) }.sortedBy { it.at } }
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Custom?>(null) }
    val primary = MaterialTheme.colorScheme.primary

    fun goLibrary(key: String) = nav.navigate("library/" + com.dparadox.vaultx.ui.Nav.enc(key))

    val media = listOf(
        Quick("Images", Icons.Rounded.Image, "images"),
        Quick("Videos", Icons.Rounded.VideoLibrary, "video"),
        Quick("Audio", Icons.Rounded.LibraryMusic, "audio")
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Quick access", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            media.forEach { q -> QuickTile(q.icon, q.label, primary, Modifier.weight(1f), { goLibrary(q.route) }) }
        }
        Text("Categories", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 4.dp))

        // APK, Documents, then custom shortcuts, then the + tile.
        val tiles = buildList<@Composable (Modifier) -> Unit> {
            add { m -> QuickTile(Icons.Rounded.History, "Recent", primary, m, { goLibrary("recent") }) }
            add { m -> QuickTile(Icons.Rounded.Android, "APK", primary, m, { goLibrary("apk") }) }
            add { m -> QuickTile(Icons.Rounded.Description, "Documents", primary, m, { goLibrary("docs") }) }
            add { m -> QuickTile(Icons.Rounded.Archive, "Archives", primary, m, { goLibrary("archives") }) }
            add { m -> QuickTile(Icons.Rounded.Download, "Downloads", primary, m, { goLibrary("downloads") }) }
            customs.forEach { c ->
                add { m ->
                    QuickTile(if (c.type == "dir") Icons.Rounded.Folder else Icons.Rounded.Category, c.label, primary, m,
                        onClick = {
                            if (c.type == "dir") {
                                val d = File(c.value)
                                if (d.isDirectory) vm.go(d) else vm.message = "Folder no longer exists"
                            } else goLibrary("ext:${c.value}|${c.label}")
                        },
                        onLong = { deleting = c })
                }
            }
            add { m -> QuickTile(Icons.Rounded.Add, "Add", MaterialTheme.colorScheme.secondary, m, { adding = true }) }
        }
        tiles.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { t -> t(Modifier.weight(1f)) }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (customs.isNotEmpty()) Text("Long-press a custom shortcut to delete it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
    }

    if (adding) AddShortcutDialog(vm.storageRoot(), { adding = false }) { type, value, label ->
        scope.launch {
            val clean = label.replace('|', ' ').trim().ifBlank { "Shortcut" }
            sl.settings.setShortcuts(stored + "${System.currentTimeMillis()}|$type|${value.replace('|', ' ')}|$clean")
        }
        adding = false
    }
    deleting?.let { c ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("Delete shortcut?") },
            text = { Text(c.label) },
            confirmButton = { TextButton({ scope.launch { sl.settings.setShortcuts(stored - c.raw) }; deleting = null }) { Text("Delete") } },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } })
    }
}

@Composable
private fun AddShortcutDialog(root: File, onDismiss: () -> Unit, onOk: (type: String, value: String, label: String) -> Unit) {
    var label by remember { mutableStateOf("") }
    var type by remember { mutableStateOf("dir") }
    var folder by remember { mutableStateOf<File?>(null) }
    var exts by remember { mutableStateOf("") }
    var picking by remember { mutableStateOf(false) }
    val valid = if (type == "dir") folder != null else exts.split(',', ' ').any { it.isNotBlank() }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("New shortcut") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(label, { label = it }, singleLine = true, label = { Text("Name") })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(type == "dir", { type = "dir" }, { Text("Folder") })
                    FilterChip(type == "ext", { type = "ext" }, { Text("File types") })
                }
                if (type == "dir") {
                    OutlinedButton({ picking = true }) { Text(folder?.path ?: "Choose folder") }
                } else {
                    OutlinedTextField(exts, { exts = it }, singleLine = true, label = { Text("Extensions, e.g. pdf, epub") })
                }
            }
        },
        confirmButton = {
            TextButton({
                val value = if (type == "dir") folder!!.path
                else exts.split(',', ' ').map { it.trim().trimStart('.').lowercase() }.filter { it.isNotEmpty() }.joinToString(",")
                val name = label.ifBlank { if (type == "dir") folder!!.name.ifBlank { "Folder" } else value.replace(",", " ") }
                onOk(type, value, name)
            }, enabled = valid) { Text("Add") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
    if (picking) FolderPickerDialog(folder ?: root, root, { picking = false }) { folder = it; picking = false }
}

@Composable
fun FolderPickerDialog(start: File, root: File, onDismiss: () -> Unit, onPick: (File) -> Unit) {
    var cur by remember { mutableStateOf(if (start.isDirectory) start else root) }
    val dirs = remember(cur) {
        cur.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }?.sortedBy { it.name.lowercase() } ?: emptyList()
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(cur.path, style = MaterialTheme.typography.titleSmall, maxLines = 2) },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                if (cur != root) item {
                    ListItem(modifier = Modifier.clickable { cur.parentFile?.let { cur = it } },
                        headlineContent = { Text("..  (up)") }, leadingContent = { Icon(Icons.Rounded.ArrowUpward, null) })
                }
                items(dirs, key = { it.path }, contentType = { "row" }) { d ->
                    ListItem(modifier = Modifier.clickable { cur = d },
                        headlineContent = { Text(d.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingContent = { Icon(Icons.Rounded.Folder, null) })
                }
                if (dirs.isEmpty()) item { Text("No sub-folders", Modifier.padding(12.dp), color = MaterialTheme.colorScheme.outline) }
            }
        },
        confirmButton = { TextButton({ onPick(cur) }) { Text("Select this folder") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}

/**
 * Dual-Pane browser, MT Manager style: one top header for the active pane
 * (full path + Folders/Files/Disk), two compact panes, a three-dot menu and
 * the bottom back/forward/new/swap/up bar. Every menu item is wired to a real
 * action; there are no dead buttons. File operations reuse FilesViewModel,
 * and the selection bar / dialogs act on the active pane (vm.current tracks it).
 */
@Composable
private fun DualPaneBrowser(
    vm: FilesViewModel,
    nav: NavController,
    main: MainViewModel,
    searching: Boolean,
    onSearching: (Boolean) -> Unit,
    addMenu: Boolean,
    onAddMenu: (Boolean) -> Unit,
    open: (File) -> Unit,
    onNewFolder: () -> Unit,
    onNewFile: () -> Unit,
    onDashboard: () -> Unit,
    onRecents: () -> Unit,
    onSavedPlaces: () -> Unit
) {
    val ctx = LocalContext.current
    val openDrawer = LocalOpenDrawer.current
    var query by remember { mutableStateOf("") }
    var overflow by remember { mutableStateOf(false) }
    var sortDialog by remember { mutableStateOf(false) }
    var filterDialog by remember { mutableStateOf(false) }
    var leftItems by remember { mutableStateOf<List<File>>(emptyList()) }
    var rightItems by remember { mutableStateOf<List<File>>(emptyList()) }
    var searchItems by remember { mutableStateOf<List<File>>(emptyList()) }
    val favs by vm.favorites.collectAsState()

    LaunchedEffect(Unit) {
        val root = vm.storageRoot()
        if (vm.dualLeft == null) vm.dualSet(0, vm.dualHome ?: root)
        if (vm.dualRight == null) {
            val dl = File(root, "Download")
            vm.dualSet(1, if (dl.isDirectory) dl else root)
        }
        vm.dualDir(vm.dualActive)?.let { vm.current = it }
    }
    LaunchedEffect(vm.dualLeft, vm.dualRefresh, vm.sort, vm.showHidden) {
        // Capture snapshot state on main before IO (reading it on a worker thread can crash).
        val d = vm.dualLeft ?: return@LaunchedEffect
        val hidden = vm.showHidden
        val mode = vm.sort
        leftItems = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { FileOps.list(d, hidden, mode) }
    }
    LaunchedEffect(vm.dualRight, vm.dualRefresh, vm.sort, vm.showHidden) {
        val d = vm.dualRight ?: return@LaunchedEffect
        val hidden = vm.showHidden
        val mode = vm.sort
        rightItems = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { FileOps.list(d, hidden, mode) }
    }
    LaunchedEffect(query, searching, vm.dualActive, vm.dualLeft, vm.dualRight) {
        val d = vm.dualDir(vm.dualActive)
        searchItems = if (searching && query.isNotBlank() && d != null)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { FileOps.search(d, query) }
        else emptyList()
    }

    // Extension filter (MT "Filter"): folders always stay, files must match.
    val filterExts = remember(vm.dualFilter) {
        vm.dualFilter.split(',', ' ', ';').map { it.trim().trimStart('.').lowercase() }.filter { it.isNotEmpty() }.toSet()
    }
    fun filtered(items: List<File>): List<File> =
        if (filterExts.isEmpty()) items else items.filter { it.isDirectory || it.extension.lowercase() in filterExts }

    fun paneClick(pane: Int, f: File) {
        vm.dualActivate(pane)
        when {
            vm.selected.isNotEmpty() -> vm.toggle(f)
            f.isDirectory -> vm.dualSet(pane, f)
            else -> open(f)
        }
    }
    fun paneLong(pane: Int, f: File) {
        vm.dualActivate(pane)
        vm.toggle(f)
    }
    fun toOtherPane(cut: Boolean) {
        val dest = vm.dualOtherDir() ?: return
        vm.clip = vm.selectedFiles()
        vm.cut = cut
        vm.selected = emptySet()
        vm.paste(listOf(dest))
    }

    val activeDir = vm.dualDir(vm.dualActive)
    val activeItems = if (vm.dualActive == 0) leftItems else rightItems
    val volume = vm.volumes.firstOrNull { v -> activeDir?.path?.startsWith(v.root.path) == true }
        ?: vm.volumes.firstOrNull()
    val bookmarked = activeDir != null && favs.any { it.path == activeDir.path }

    val navInset = with(androidx.compose.ui.platform.LocalDensity.current) {
        WindowInsets.navigationBars.getBottom(this).toDp()
    }
    val bottomPad by animateDpAsState(
        maxOf(
            if (vm.selected.isNotEmpty()) 92.dp else if (main.navShown) 104.dp else 12.dp,
            navInset + 12.dp
        ),
        label = "dualBottom"
    )

    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
        // MT-style header: active pane path + counts/disk, drawer left, three-dot right.
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            Row(
                Modifier.fillMaxWidth().padding(start = 2.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (openDrawer != null) IconButton(onClick = openDrawer) { Icon(Icons.Rounded.Menu, "Menu") }
                Column(Modifier.weight(1f)) {
                    Text(
                        if (vm.selected.isNotEmpty()) "${vm.selected.size} selected"
                        else (activeDir?.path ?: "Vault X"),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        buildString {
                            append("Folders: ${activeItems.count { it.isDirectory }}  ")
                            append("Files: ${activeItems.count { !it.isDirectory }}")
                            volume?.let {
                                append("  Disk: ${FileOps.formatSize(it.total - it.free)}/${FileOps.formatSize(it.total)}")
                            }
                            if (filterExts.isNotEmpty()) append("  Filter: ${filterExts.joinToString(",")}")
                        },
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Box {
                    IconButton({ overflow = true }) { Icon(Icons.Rounded.MoreVert, "More") }
                    DropdownMenu(overflow, { overflow = false }) {
                        DropdownMenuItem(
                            text = { Text("Refresh") },
                            leadingIcon = { Icon(Icons.Rounded.Refresh, null) },
                            onClick = { overflow = false; vm.dualRefresh++; vm.reload(); vm.refreshVolumes() }
                        )
                        DropdownMenuItem(
                            text = { Text("Search") },
                            leadingIcon = { Icon(Icons.Rounded.Search, null) },
                            onClick = { overflow = false; onSearching(true) }
                        )
                        DropdownMenuItem(
                            text = { Text("Select all") },
                            leadingIcon = { Icon(Icons.Rounded.SelectAll, null) },
                            onClick = {
                                overflow = false
                                vm.selected = filtered(activeItems).map { it.path }.toSet()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(if (filterExts.isEmpty()) "Filter" else "Filter (${filterExts.joinToString(",")})") },
                            leadingIcon = { Icon(Icons.Rounded.FilterList, null) },
                            onClick = { overflow = false; filterDialog = true }
                        )
                        DropdownMenuItem(
                            text = { Text("Sort") },
                            leadingIcon = { Icon(Icons.Rounded.Sort, null) },
                            onClick = { overflow = false; sortDialog = true }
                        )
                        DropdownMenuItem(
                            text = { Text("Open terminal") },
                            leadingIcon = { Icon(Icons.Rounded.Terminal, null) },
                            onClick = { overflow = false; nav.navigate("console") }
                        )
                        DropdownMenuItem(
                            text = { Text("Hidden files") },
                            leadingIcon = { Icon(if (vm.showHidden) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff, null) },
                            trailingIcon = { Checkbox(vm.showHidden, null) },
                            onClick = { vm.showHidden = !vm.showHidden; overflow = false }
                        )
                        if (activeDir != null) {
                            DropdownMenuItem(
                                text = { Text(if (bookmarked) "Remove bookmark" else "Add to bookmarks") },
                                leadingIcon = { Icon(if (bookmarked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder, null) },
                                onClick = {
                                    overflow = false
                                    vm.toggleFavorite(activeDir)
                                    vm.message = if (bookmarked) "Bookmark removed" else "Bookmarked ${activeDir.path}"
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Bookmarks") },
                            leadingIcon = { Icon(Icons.Rounded.Star, null) },
                            onClick = { overflow = false; onSavedPlaces() }
                        )
                        if (activeDir != null) {
                            DropdownMenuItem(
                                text = { Text("Set as Home") },
                                leadingIcon = { Icon(Icons.Rounded.Home, null) },
                                onClick = { overflow = false; vm.dualSetHome(activeDir) }
                            )
                        }
                        vm.dualHome?.let { home ->
                            DropdownMenuItem(
                                text = { Text("Open Home") },
                                leadingIcon = { Icon(Icons.Rounded.FolderOpen, null) },
                                onClick = { overflow = false; vm.dualSet(vm.dualActive, home) }
                            )
                        }
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text("Dashboard") },
                            leadingIcon = { Icon(Icons.Rounded.Dashboard, null) },
                            onClick = { overflow = false; onDashboard() }
                        )
                        DropdownMenuItem(
                            text = { Text("Recents") },
                            leadingIcon = { Icon(Icons.Rounded.History, null) },
                            onClick = { overflow = false; onRecents() }
                        )
                        DropdownMenuItem(
                            text = { Text("Preferences") },
                            leadingIcon = { Icon(Icons.Rounded.Settings, null) },
                            onClick = { overflow = false; nav.navigate("settings") }
                        )
                        DropdownMenuItem(
                            text = { Text("Exit") },
                            leadingIcon = { Icon(Icons.Rounded.ExitToApp, null) },
                            onClick = {
                                overflow = false
                                (ctx as? android.app.Activity)?.finish()
                            }
                        )
                    }
                }
            }
        }
        if (searching) {
            OutlinedTextField(
                query, { query = it }, singleLine = true,
                placeholder = { Text("Search in active pane") },
                trailingIcon = {
                    IconButton({ onSearching(false); query = "" }) { Icon(Icons.Rounded.Close, "Close search") }
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
            )
        }
        if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())

        Row(Modifier.weight(1f).fillMaxWidth()) {
            DualPane(
                pane = 0, dir = vm.dualLeft,
                items = filtered(if (searching && query.isNotBlank() && vm.dualActive == 0) searchItems else leftItems),
                active = vm.dualActive == 0, vm = vm,
                onHeader = { vm.dualActivate(0) },
                onClick = { paneClick(0, it) }, onLong = { paneLong(0, it) },
                modifier = Modifier.weight(1f)
            )
            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            DualPane(
                pane = 1, dir = vm.dualRight,
                items = filtered(if (searching && query.isNotBlank() && vm.dualActive == 1) searchItems else rightItems),
                active = vm.dualActive == 1, vm = vm,
                onHeader = { vm.dualActivate(1) },
                onClick = { paneClick(1, it) }, onLong = { paneLong(1, it) },
                modifier = Modifier.weight(1f)
            )
        }

        if (vm.selected.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton({ toOtherPane(false) }, Modifier.weight(1f)) {
                    Icon(Icons.Rounded.ContentCopy, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp)); Text("Copy to other pane", maxLines = 1)
                }
                FilledTonalButton({ toOtherPane(true) }, Modifier.weight(1f)) {
                    Icon(Icons.Rounded.ContentCut, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp)); Text("Move to other pane", maxLines = 1)
                }
            }
        } else if (vm.clip.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    { vm.dualDir(vm.dualActive)?.let { vm.paste(listOf(it)) } },
                    Modifier.weight(1f)
                ) {
                    Icon(Icons.Rounded.ContentPaste, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp)); Text("Paste ${vm.clip.size} here", maxLines = 1)
                }
                OutlinedButton({ vm.clip = emptyList() }) { Text("Clear") }
            }
        }

        // MT bottom bar: back / forward / new / swap / up (active pane).
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val histIdx = if (vm.dualActive == 0) vm.dualHistLi else vm.dualHistRi
                val histSize = if (vm.dualActive == 0) vm.dualHistL.size else vm.dualHistR.size
                IconButton({ vm.dualBack(vm.dualActive) }, enabled = histIdx > 0) {
                    Icon(Icons.Rounded.ChevronLeft, "Back")
                }
                IconButton({ vm.dualForward(vm.dualActive) }, enabled = histIdx < histSize - 1) {
                    Icon(Icons.Rounded.ChevronRight, "Forward")
                }
                Box {
                    IconButton({ onAddMenu(true) }) { Icon(Icons.Rounded.Add, "New") }
                    DropdownMenu(addMenu, { onAddMenu(false) }) {
                        DropdownMenuItem(text = { Text("New folder") }, onClick = { onAddMenu(false); onNewFolder() })
                        DropdownMenuItem(text = { Text("New file") }, onClick = { onAddMenu(false); onNewFile() })
                    }
                }
                IconButton({ vm.dualSwap() }) { Icon(Icons.Rounded.SwapHoriz, "Swap panes") }
                IconButton(
                    {
                        val dir = vm.dualDir(vm.dualActive)
                        dir?.parentFile?.let { vm.dualSet(vm.dualActive, it) }
                    },
                    enabled = activeDir?.parentFile != null
                ) { Icon(Icons.Rounded.ArrowUpward, "Up") }
            }
        }
        Spacer(Modifier.height(bottomPad))
    }

    if (sortDialog) {
        AlertDialog(
            onDismissRequest = { sortDialog = false },
            title = { Text("Sort") },
            text = {
                Column {
                    SortMode.values().forEach { m ->
                        Row(
                            Modifier.fillMaxWidth().clickable { vm.sort = m; sortDialog = false }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(vm.sort == m, null)
                            Spacer(Modifier.width(10.dp))
                            Text(m.name.lowercase().replaceFirstChar { it.uppercase() })
                        }
                    }
                }
            },
            confirmButton = { TextButton({ sortDialog = false }) { Text("Close") } }
        )
    }
    if (filterDialog) {
        var text by remember(vm.dualFilter) { mutableStateOf(vm.dualFilter) }
        AlertDialog(
            onDismissRequest = { filterDialog = false },
            title = { Text("Filter by extension") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Only files with these extensions are shown. Folders always stay visible. Leave empty to show everything.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        text, { text = it }, singleLine = true,
                        placeholder = { Text("e.g. apk, zip, pdf") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("apk", "zip", "pdf", "mp4").forEach { ext ->
                            FilterChip(text == ext, { text = ext }, { Text(ext) })
                        }
                    }
                }
            },
            confirmButton = {
                TextButton({ vm.dualFilter = text.trim(); filterDialog = false }) { Text("Apply") }
            },
            dismissButton = {
                Row {
                    TextButton({ vm.dualFilter = ""; filterDialog = false }) { Text("Clear") }
                    TextButton({ filterDialog = false }) { Text("Cancel") }
                }
            }
        )
    }
}

@Composable
private fun DualPane(
    pane: Int,
    dir: File?,
    items: List<File>,
    active: Boolean,
    vm: FilesViewModel,
    onHeader: () -> Unit,
    onClick: (File) -> Unit,
    onLong: (File) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier.fillMaxHeight()) {
        // Compact per-pane path strip; the full header above follows the active pane.
        Box(
            Modifier.fillMaxWidth()
                .background(if (active) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.surface)
                .clickable { onHeader() }
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Text(
                dir?.path ?: "…",
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 11.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal
                ),
                color = if (active) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        Box(
            Modifier.fillMaxWidth().height(2.dp)
                .background(if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)
        )
        if (dir == null) {
            Box(Modifier.fillMaxSize(), Alignment.Center) {
                Text("…", color = MaterialTheme.colorScheme.outline)
            }
        } else {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 8.dp)) {
                dir.parentFile?.let { parent ->
                    item(key = "up$pane") {
                        DualRow(parent, "..", false, false, { vm.dualActivate(pane); vm.dualSet(pane, parent) }, {})
                    }
                }
                items(items, key = { "p$pane" + it.path }, contentType = { if (it.isDirectory) "dir" else "file" }) { f ->
                    DualRow(f, f.name, f.path in vm.selected, vm.selected.isNotEmpty(), { onClick(f) }, { onLong(f) })
                }
                if (items.isEmpty()) item(key = "empty$pane") {
                    Text(
                        if (com.dparadox.vaultx.data.files.PrivilegedAccess.isRestricted(dir) &&
                            !com.dparadox.vaultx.data.files.PrivilegedAccess.enabled)
                            "No access. Turn on Root or Shizuku in Settings → System file access."
                        else "Empty",
                        color = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        }
    }
}

private val dualDateFmt = SimpleDateFormat("yy-MM-dd HH:mm", Locale.getDefault())

/**
 * Compact MT Manager-like row: small icon, name (always wraps in full, never
 * ellipsized), and a one-line "yy-MM-dd HH:mm  size" subtitle, so many more
 * items fit per screen than the normal file rows.
 */
@Composable
private fun DualRow(f: File, label: String, selected: Boolean, selecting: Boolean, onClick: () -> Unit, onLong: () -> Unit) {
    val isUp = label == ".."
    // Hidden entries (dotfiles) are dimmed, symlinks are tagged in the
    // subtitle -- same signals MT Manager gives, so neither is mistaken
    // for a normal file/folder at a glance.
    val hidden = !isUp && f.name.startsWith(".")
    val symlink = remember(f.path) {
        !isUp && runCatching { java.nio.file.Files.isSymbolicLink(f.toPath()) }.getOrDefault(false)
    }
    val nameColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
        else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 42.dp)
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else androidx.compose.ui.graphics.Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLong)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(Modifier.padding(top = 2.dp).alpha(if (hidden) 0.55f else 1f)) { FileThumb(f, 28) }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            FileNameText(
                label,
                MaterialTheme.typography.bodyMedium.copy(fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold),
                color = if (hidden) nameColor.copy(alpha = 0.55f) else nameColor
            )
            // No subtitle on the ".." row: the parent folder's date there
            // only reads as if it belonged to the entry above it.
            if (!isUp) Text(
                remember(f.path, symlink) {
                    buildString {
                        append(dualDateFmt.format(Date(f.lastModified())))
                        if (!f.isDirectory) append("  ").append(FileOps.formatSize(f.length()))
                        if (symlink) append("  \u2022 Link")
                    }
                },
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, lineHeight = 13.sp),
                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f)
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        // A slim check instead of a full Checkbox: the checkbox's 48dp
        // touch target stole a quarter of the pane width while selecting,
        // re-wrapping every name; the row itself is the tap target.
        if (selecting) Icon(
            if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
            contentDescription = null,
            tint = if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.outline,
            modifier = Modifier.padding(start = 6.dp, top = 2.dp).size(20.dp)
        )
    }
}

// ---------------------------------------------------------------------------
// APK / split-bundle tap popups (MT Manager style)
// ---------------------------------------------------------------------------

/**
 * Normal .apk tap: icon, app name + version, package / version code / file
 * size / signature schemes / protection, and FUNCTION / VIEW / INSTALL.
 * FUNCTION lists only functions VaultX really has (Sign, Clone, Downgrade,
 * View contents, Share, privileged install when Shizuku/Root is ready,
 * Properties). There is deliberately no "Kill Signature Verification":
 * that needs dex bytecode patching, which no library in this app can do
 * (ARSCLib edits manifest/resources, apksig only signs), so a button for it
 * would either do nothing or produce a broken APK.
 */
@Composable
internal fun ApkInfoDialog(
    file: File,
    onDismiss: () -> Unit,
    onMessage: (String) -> Unit,
    onSign: (File) -> Unit,
    onClone: (File, String, String?) -> Unit,
    onDowngrade: (File) -> Unit,
    onView: (File) -> Unit,
    onPrivilegedInstall: (File) -> Unit,
    onProperties: (File) -> Unit
) {
    val ctx = LocalContext.current
    var showFunctions by remember(file.path) { mutableStateOf(false) }
    val info by produceState<com.dparadox.vaultx.data.files.ApkPopupInfo?>(null, file.path) {
        value = runCatching { com.dparadox.vaultx.data.files.ApkTools.popupInfo(ctx, file) }.getOrNull()
    }
    val icon by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, file.path) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                com.dparadox.vaultx.data.files.ApkManager.iconOfFile(ctx, file)
                    ?.toBitmap(144, 144)
                    ?.asImageBitmap()
            }.getOrNull()
        }
    }
    val backend = remember { com.dparadox.vaultx.data.files.ApkTools.backendLabel() }

    if (showFunctions) {
        Dialog(onDismissRequest = { showFunctions = false }) {
            Surface(shape = RoundedCornerShape(8.dp), tonalElevation = 6.dp) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
                    ApkFunctionRow("Sign APK", Icons.Rounded.Draw) { onSign(file) }
                    ApkFunctionRow("Clone APK", Icons.Rounded.ContentCopy) {
                        onClone(file, info?.label ?: file.nameWithoutExtension, info?.pkg)
                    }
                    ApkFunctionRow("Downgrade installed app", Icons.Rounded.History) { onDowngrade(file) }
                    ApkFunctionRow("View APK contents", Icons.Rounded.FolderOpen) { onView(file) }
                    ApkFunctionRow("Share APK", Icons.Rounded.Share) {
                        runCatching { com.dparadox.vaultx.data.files.ApkManager.share(ctx, file) }
                            .onFailure { onMessage(it.message ?: "Cannot share this APK") }
                        onDismiss()
                    }
                    if (backend != null) {
                        ApkFunctionRow(
                            "Install via ${if (backend == "shizuku") "Shizuku" else "Root"}",
                            Icons.Rounded.AdminPanelSettings
                        ) { onPrivilegedInstall(file) }
                    }
                    ApkFunctionRow("Properties", Icons.Rounded.Info) { onProperties(file) }
                }
            }
        }
        return
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(8.dp), tonalElevation = 6.dp) {
            Column(Modifier.fillMaxWidth().padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val bmp = icon
                    if (bmp != null) Image(bmp, null, Modifier.size(52.dp))
                    else Box(Modifier.size(52.dp), Alignment.Center) {
                        Icon(Icons.Rounded.Android, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            info?.label ?: file.nameWithoutExtension,
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            maxLines = 2, overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            info?.versionName?.ifBlank { null } ?: "Reading APK…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                ApkInfoRow("Package name", info?.pkg ?: "…")
                ApkInfoRow("Version code", info?.versionCode?.takeIf { it > 0 }?.toString() ?: "…")
                ApkInfoRow("File size", FileOps.formatSize(file.length()))
                ApkInfoRow("Signature", info?.signatureSchemes ?: "…")
                ApkInfoRow("Protection", info?.protection ?: "…")
                if (info != null && (info!!.minSdk > 0 || info!!.targetSdk > 0)) {
                    ApkInfoRow("SDK", "min ${info!!.minSdk} / target ${info!!.targetSdk}")
                }
                info?.installedVersion?.let { ApkInfoRow("Installed", it) }
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ showFunctions = true }) { Text("FUNCTION") }
                    Spacer(Modifier.weight(1f))
                    TextButton({ onView(file) }) { Text("VIEW") }
                    TextButton({
                        val msg = com.dparadox.vaultx.data.files.ApkManager.install(ctx, file)
                        if (msg != null) onMessage(msg)
                        onDismiss()
                    }) { Text("INSTALL") }
                }
            }
        }
    }
}

/**
 * Split bundle (.apks/.xapk/.apkm) tap: "Open with…" Install / View /
 * Convert to apk. Install uses the existing privileged split installer
 * (Shizuku/Root session install); if that is unavailable or fails, the error
 * is shown here with Convert to apk as the fallback. View opens the existing
 * APK contents browser, Convert opens the existing merge dialog.
 */
@Composable
internal fun SplitOpenDialog(
    file: File,
    onDismiss: () -> Unit,
    onView: (File) -> Unit,
    onConvert: (File) -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var progress by remember(file.path) { mutableStateOf<String?>(null) }
    var result by remember(file.path) { mutableStateOf<String?>(null) }
    var error by remember(file.path) { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = { if (progress == null) onDismiss() }) {
        Surface(shape = RoundedCornerShape(8.dp), tonalElevation = 6.dp) {
            Column(Modifier.fillMaxWidth().padding(20.dp)) {
                Text(
                    if (result != null) "Installed" else "Open with…",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                )
                Text(
                    "${file.name} · ${FileOps.formatSize(file.length())}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp, bottom = 10.dp)
                )
                when {
                    progress != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator()
                        Text(progress!!, Modifier.padding(start = 16.dp))
                    }
                    result != null -> {
                        Text(result!!, style = MaterialTheme.typography.bodyMedium)
                        Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.End) {
                            TextButton(onDismiss) { Text("Done") }
                        }
                    }
                    else -> {
                        error?.let {
                            Text(
                                it, color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(bottom = 10.dp)
                            )
                        }
                        SplitChoiceRow("Install") {
                            error = null
                            progress = "Starting…"
                            scope.launch {
                                runCatching {
                                    com.dparadox.vaultx.data.files.ApkTools.installBundle(ctx, file) { progress = it }
                                }.onSuccess { result = it }
                                    .onFailure {
                                        error = (it.message ?: "Split install failed") +
                                            "\n\nYou can Convert to apk instead, then install the merged APK."
                                    }
                                progress = null
                            }
                        }
                        SplitChoiceRow("View") { onView(file) }
                        SplitChoiceRow("Convert to apk") { onConvert(file) }
                        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.End) {
                            TextButton(onDismiss) { Text("Cancel") }
                        }
                    }
                }
            }
        }
    }
}

/** FUNCTION > Install via Shizuku/Root for a normal APK (existing privileged installer). */
@Composable
internal fun PrivilegedInstallDialog(file: File, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var progress by remember(file.path) { mutableStateOf<String?>("Starting…") }
    var result by remember(file.path) { mutableStateOf<String?>(null) }
    var error by remember(file.path) { mutableStateOf<String?>(null) }
    LaunchedEffect(file.path) {
        runCatching {
            com.dparadox.vaultx.data.files.ApkTools.installSingle(file) { progress = it }
        }.onSuccess { result = it }
            .onFailure { error = it.message ?: "Install failed" }
        progress = null
    }
    AlertDialog(
        onDismissRequest = { if (progress == null) onDismiss() },
        title = { Text("Install ${file.name}", maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            when {
                progress != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator()
                    Text(progress!!, Modifier.padding(start = 16.dp))
                }
                error != null -> Text(error!!, color = MaterialTheme.colorScheme.error)
                else -> Text(result ?: "Done")
            }
        },
        confirmButton = {
            if (progress == null) TextButton(onDismiss) { Text("Done") }
        }
    )
}

@Composable
private fun ApkFunctionRow(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, action: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { action() }
            .padding(horizontal = 20.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(16.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun ApkInfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
            modifier = Modifier.width(128.dp)
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun SplitChoiceRow(label: String, action: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { action() }
            .padding(vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(false, null)
        Spacer(Modifier.width(14.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}
