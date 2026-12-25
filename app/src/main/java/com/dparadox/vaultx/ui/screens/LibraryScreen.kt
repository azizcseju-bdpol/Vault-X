@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.dparadox.vaultx.ui.screens

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.material3.pulltorefresh.PullToRefreshContainer
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.navigation.NavController
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.dparadox.vaultx.data.files.FileOps
import com.dparadox.vaultx.ui.MainViewModel
import com.dparadox.vaultx.ui.LocalPicker
import com.dparadox.vaultx.ui.PickerBar
import com.dparadox.vaultx.ui.openFile
import com.dparadox.vaultx.work.FileOpProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * What a library screen shows. [kind] is images, video, audio, apk, docs or custom (custom = [exts] only).
 * Route key formats: "images", "video", "audio", "apk", "docs" or "ext:pdf,epub|My label".
 */
internal class LibSpec(val title: String, val icon: ImageVector, val kind: String, val exts: Set<String>) {
    val grid get() = kind == "images" || kind == "video"
}

private val IMG = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif")
private val VID = setOf("mp4", "mkv", "webm", "avi", "mov", "3gp", "m4v", "flv", "wmv", "ts")
private val AUD = setOf("mp3", "m4a", "aac", "wav", "ogg", "flac", "opus", "amr", "wma")
private val APK = setOf("apk", "apks", "xapk", "apkm")
private val DOCS = setOf(
    "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "rtf", "txt", "md", "csv",
    "html", "htm", "xml", "json", "epub"
)
private val ARCH = setOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "zst")

internal fun libSpec(key: String): LibSpec = when {
    key == "images" -> LibSpec("Images", Icons.Rounded.Image, "images", IMG)
    key == "video" -> LibSpec("Videos", Icons.Rounded.VideoLibrary, "video", VID)
    key == "audio" -> LibSpec("Audio", Icons.Rounded.LibraryMusic, "audio", AUD)
    key == "apk" -> LibSpec("APK files", Icons.Rounded.Android, "apk", APK)
    key == "docs" -> LibSpec("Documents", Icons.Rounded.Description, "docs", DOCS)
    key == "archives" -> LibSpec("Archives", Icons.Rounded.Archive, "archives", ARCH)
    key == "downloads" -> LibSpec("Downloads", Icons.Rounded.Download, "downloads", emptySet())
    key == "recent" -> LibSpec("Recent files", Icons.Rounded.History, "recent", emptySet())
    key.startsWith("ext:") -> {
        val label = key.substringAfter('|', "Files")
        val exts = key.substringAfter("ext:").substringBefore('|').split(',')
            .map { it.trim().trimStart('.').lowercase() }.filter { it.isNotEmpty() }.toSet()
        LibSpec(label, Icons.Rounded.Category, "custom", exts)
    }
    else -> LibSpec("Files", Icons.Rounded.InsertDriveFile, "custom", emptySet())
}

private fun queryStore(ctx: Context, uri: Uri): List<File> {
    val out = ArrayList<File>()
    val proj = arrayOf(MediaStore.MediaColumns.DATA)
    ctx.contentResolver.query(uri, proj, null, null, "${MediaStore.MediaColumns.DATE_MODIFIED} DESC")?.use { c ->
        val i = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATA)
        while (c.moveToNext() && out.size < 50_000) {
            val p = c.getString(i) ?: continue
            if (p.contains("/.") || p.contains("/Android/data/") || p.contains("/Android/obb/")) continue
            out += File(p)   // trust MediaStore; stat-ing every row is what made this slow
        }
    }
    return out
}

/**
 * Fast category lookup through MediaStore.Files instead of walking the whole
 * storage tree (a full walk can take minutes on a large phone and leaves the
 * screen stuck on "Scanning…"). [exts] empty = any type; [sinceMs] > 0 limits
 * to recently modified files; [pathPrefix] limits to one folder tree.
 */
private fun queryFiles(ctx: Context, exts: Set<String>, sinceMs: Long = 0, pathPrefix: String? = null): List<File> {
    val out = ArrayList<File>()
    val uri = MediaStore.Files.getContentUri("external")
    val proj = arrayOf(MediaStore.MediaColumns.DATA)
    val clauses = mutableListOf<String>()
    val args = mutableListOf<String>()
    if (exts.isNotEmpty()) {
        clauses += exts.joinToString(" OR ", "(", ")") { "LOWER(${MediaStore.MediaColumns.DATA}) LIKE ?" }
        exts.forEach { args += "%.$it" }
    }
    if (sinceMs > 0) {
        clauses += "${MediaStore.MediaColumns.DATE_MODIFIED} >= ?"
        args += (sinceMs / 1000).toString()
    }
    if (pathPrefix != null) {
        clauses += "${MediaStore.MediaColumns.DATA} LIKE ?"
        args += "$pathPrefix/%"
    }
    val sel = clauses.joinToString(" AND ").ifEmpty { null }
    ctx.contentResolver.query(
        uri, proj, sel, if (args.isEmpty()) null else args.toTypedArray(),
        "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
    )?.use { c ->
        val i = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATA)
        while (c.moveToNext() && out.size < 50_000) {
            val p = c.getString(i) ?: continue
            if (p.contains("/.") || p.contains("/Android/data/") || p.contains("/Android/obb/")) continue
            out += File(p)
        }
    }
    return out
}

private fun walk(exts: Set<String>): List<File> {
    val root = Environment.getExternalStorageDirectory()
    val androidDir = File(root, "Android")
    val out = ArrayList<File>()
    root.walkTopDown()
        .onEnter { d ->
            val hidden = d != root && d.name.startsWith(".")
            val appPrivate = d == androidDir   // whole Android/ tree is app-private caches; skipping it bounds the walk
            !hidden && !appPrivate
        }
        .forEach { f ->
            if (out.size < 50_000 && f.isFile && !f.name.startsWith(".") && f.extension.lowercase() in exts) out += f
        }
    return out
}

/** Files of any type that were added or changed in the last [days] days, newest first. */
private fun walkRecent(days: Int = 30): List<File> {
    val root = Environment.getExternalStorageDirectory()
    val androidDir = File(root, "Android")
    val since = System.currentTimeMillis() - days * 86_400_000L
    val out = ArrayList<File>()
    root.walkTopDown()
        .onEnter { d ->
            val hidden = d != root && d.name.startsWith(".")
            val appPrivate = d == androidDir   // whole Android/ tree is app-private caches; skipping it bounds the walk
            !hidden && !appPrivate
        }
        .forEach { f ->
            if (out.size < 20_000 && f.isFile && !f.name.startsWith(".") && f.lastModified() >= since) out += f
        }
    return out.sortedByDescending { it.lastModified() }
}

internal fun mediaPermMissing(ctx: Context, kind: String): Boolean {
    if (android.os.Build.VERSION.SDK_INT < 33) return false
    val perm = when (kind) {
        "images" -> android.Manifest.permission.READ_MEDIA_IMAGES
        "video" -> android.Manifest.permission.READ_MEDIA_VIDEO
        "audio" -> android.Manifest.permission.READ_MEDIA_AUDIO
        else -> return false
    }
    return androidx.core.content.ContextCompat.checkSelfPermission(ctx, perm) !=
        android.content.pm.PackageManager.PERMISSION_GRANTED
}

private suspend fun scan(ctx: Context, spec: LibSpec): List<File> = withContext(Dispatchers.IO) {
    if (mediaPermMissing(ctx, spec.kind)) return@withContext emptyList()   // UI shows Grant prompt instead
    if (spec.kind == "recent") {
        val since = System.currentTimeMillis() - 30 * 86_400_000L
        val fast = runCatching { queryFiles(ctx, emptySet(), sinceMs = since) }.getOrDefault(emptyList())
        return@withContext fast.ifEmpty { runCatching { walkRecent() }.getOrDefault(emptyList()) }
    }
    if (spec.kind == "downloads") {
        val dir = File(Environment.getExternalStorageDirectory(), "Download")
        val fast = runCatching { queryFiles(ctx, emptySet(), pathPrefix = dir.path) }.getOrDefault(emptyList())
        return@withContext fast.ifEmpty {
            runCatching {
                if (!dir.isDirectory) emptyList()
                else dir.walkTopDown().filter { it.isFile && !it.name.startsWith(".") }
                    .take(20_000).toList().sortedByDescending { it.lastModified() }
            }.getOrDefault(emptyList())
        }
    }
    val uri = when (spec.kind) {
        "images" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        "video" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        else -> null
    }
    var list: List<File> = if (uri != null) runCatching { queryStore(ctx, uri) }.getOrDefault(emptyList()) else emptyList()
    if (list.isEmpty() && spec.exts.isNotEmpty()) list = runCatching { queryFiles(ctx, spec.exts) }.getOrDefault(emptyList())
    if (list.isEmpty() && spec.exts.isNotEmpty()) list = runCatching { walk(spec.exts) }.getOrDefault(emptyList())
    list.distinctBy { it.path }   // MediaStore rows already come DATE_MODIFIED DESC
}


/**
 * Category results cache: memory first, then a small file in cacheDir.
 * Entry shows cached files instantly; a background refresh replaces them.
 * Refresh button / file ops force a rescan; otherwise refresh when >10 min old.
 */
private object LibCache {
    private val mem = HashMap<String, Pair<Long, List<File>>>()
    @Synchronized fun get(key: String): Pair<Long, List<File>>? = mem[key]
    @Synchronized fun put(key: String, ts: Long, files: List<File>) { mem[key] = ts to files }
    private fun file(ctx: Context, key: String): File {
        val dir = File(ctx.cacheDir, "library-cache").apply { mkdirs() }
        return File(dir, key.hashCode().toString() + ".txt")
    }
    fun load(ctx: Context, key: String): Pair<Long, List<File>>? = runCatching {
        val lines = file(ctx, key).readLines()
        if (lines.isEmpty()) null
        else lines[0].toLong() to lines.drop(1).filter { it.isNotEmpty() }.map { File(it) }
    }.getOrNull()
    fun save(ctx: Context, key: String, ts: Long, files: List<File>) {
        put(key, ts, files)
        runCatching { file(ctx, key).writeText(ts.toString() + "\n" + files.joinToString("\n") { it.path }) }
    }
}

private class FolderGroup(val path: String, val files: List<File>) {
    val name: String get() = File(path).name.ifBlank { path }
}

@Composable
fun LibraryScreen(key: String, nav: NavController, main: MainViewModel) {
    val ctx = LocalContext.current
    val sl = remember { (ctx.applicationContext as com.dparadox.vaultx.VaultXApp).sl }
    val scope = rememberCoroutineScope()
    val spec = remember(key) { libSpec(key) }
    var tick by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var tab by rememberSaveable(key) { mutableStateOf(if (key == "recent") 1 else 0) }
    var openFolder by rememberSaveable(key) { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var confirmDelete by remember { mutableStateOf(false) }
    var uploadPick by remember { mutableStateOf<List<File>?>(null) }
    val selecting = selected.isNotEmpty()
    val picker = LocalPicker.current   // set when another app asked for a file

    var files by remember(key) { mutableStateOf(LibCache.get(key)?.second ?: emptyList()) }
    val mediaLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { tick++ }
    LaunchedEffect(key, tick) {
        if (files.isEmpty()) {
            val disk = withContext(Dispatchers.IO) { LibCache.load(ctx, key) }
            if (disk != null) { LibCache.put(key, disk.first, disk.second); files = disk.second }
        }
        val ts = LibCache.get(key)?.first ?: 0L
        val stale = System.currentTimeMillis() - ts > 10 * 60_000L
        if (tick > 0 || stale || files.isEmpty()) {
            loading = files.isEmpty() || tick > 0
            val fresh = scan(ctx, spec)
            if (fresh.isNotEmpty() || files.isEmpty()) {
                files = fresh
                withContext(Dispatchers.IO) { LibCache.save(ctx, key, System.currentTimeMillis(), fresh) }
            }
            loading = false
        }
    }
    val folders = remember(files) {
        files.groupBy { it.parentFile?.path ?: "" }.map { FolderGroup(it.key, it.value) }
            .sortedByDescending { g -> g.files.firstOrNull()?.lastModified() ?: 0L }
    }
    val folderPath = openFolder
    val visible = remember(files, folderPath, tab) {
        if (folderPath != null) files.filter { (it.parentFile?.path ?: "") == folderPath } else if (tab == 1) files else emptyList()
    }
    fun toggle(f: File) {
        selected = if (f.path in selected) selected - f.path else selected + f.path
        com.dparadox.vaultx.ui.Feedback.select(ctx)
    }
    fun selectedFiles(): List<File> = files.filter { it.path in selected }

    var busy by remember { mutableStateOf(false) }
    var transfer by remember { mutableStateOf<Pair<Boolean, List<File>>?>(null) }   // (isMove, files) waiting for a target folder
    var renameFile by remember { mutableStateOf<File?>(null) }
    var cloneApkFile by remember { mutableStateOf<File?>(null) }
    var mergeApkFile by remember { mutableStateOf<File?>(null) }
    var signApkFile by remember { mutableStateOf<File?>(null) }
    var downgradeApkFile by remember { mutableStateOf<File?>(null) }
    var infoFile by remember { mutableStateOf<File?>(null) }
    var extractToFile by remember { mutableStateOf<File?>(null) }
    var compressing by remember { mutableStateOf<List<File>?>(null) }
    var apkInfoFile by remember { mutableStateOf<File?>(null) }
    var splitApkFile by remember { mutableStateOf<File?>(null) }
    var privInstallFile by remember { mutableStateOf<File?>(null) }

    /**
     * Runs a file operation off the main thread. [block] returns the paths MediaStore should rescan.
     * With [opTitle] set, the operation also gets a progress notification with Cancel, and the
     * block receives the reporter to pass into FileOps (null for instant operations like rename).
     */
    fun runOp(ok: String, opTitle: String? = null, block: (FileOpProgress.Reporter?) -> List<String>) {
        scope.launch {
            busy = true
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    if (opTitle == null) block(null)
                    else FileOpProgress.run(ctx, opTitle, ok) { reporter -> block(reporter) }
                }
            }
            r.getOrNull()?.let { scanMedia(ctx, it) }
            busy = false; selected = emptySet(); tick++
            android.widget.Toast.makeText(ctx, r.fold({ ok }, { "Failed: ${it.message}" }), android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    fun extractInto(f: File, dir: File) = runOp("Extracted ${f.name}", "Extracting") { reporter ->
        val base = f.name.removeSuffix(".tar.gz").removeSuffix(".tgz").substringBeforeLast('.')
        val out = FileOps.unique(dir, base)
        FileOps.extract(f, out, reporter)
        out.walkTopDown().filter { it.isFile }.map { it.path }.take(200).toList()
    }
    val storageRoot = remember { Environment.getExternalStorageDirectory() }

    val grantMedia: () -> Unit = {
        if (android.os.Build.VERSION.SDK_INT >= 33) mediaLauncher.launch(
            arrayOf(
                android.Manifest.permission.READ_MEDIA_IMAGES,
                android.Manifest.permission.READ_MEDIA_VIDEO,
                android.Manifest.permission.READ_MEDIA_AUDIO
            )
        )
    }
    val pullState = rememberPullToRefreshState()
    var pullRefreshing by remember { mutableStateOf(false) }
    LaunchedEffect(pullState.isRefreshing) {
        if (pullState.isRefreshing && !pullRefreshing) { pullRefreshing = true; tick++ }   // forced rescan + cache update
    }
    LaunchedEffect(loading, pullRefreshing) {
        if (!loading && pullRefreshing) { pullRefreshing = false; pullState.endRefresh() }
    }
    BackHandler(enabled = selecting || openFolder != null) { if (selecting) selected = emptySet() else openFolder = null }

    Scaffold(topBar = {
        TopAppBar(
            title = {
                if (selecting) Text("${selected.size} selected")
                else Text(openFolder?.let { File(it).name } ?: spec.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            },
            navigationIcon = {
                IconButton({ if (selecting) selected = emptySet() else if (openFolder != null) openFolder = null else nav.popBackStack() }) {
                    Icon(if (selecting) Icons.Rounded.Close else Icons.Rounded.ArrowBack, if (selecting) "Clear selection" else "Back")
                }
            },
            actions = {
                if (selecting) {
                    IconButton({ selected = visible.map { it.path }.toSet() }) { Icon(Icons.Rounded.SelectAll, "Select all") }
                } else IconButton({ tick++ }) { Icon(Icons.Rounded.Refresh, "Refresh") }
            }
        )
    }, bottomBar = {
        if (selecting && picker != null) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                PickerBar(selected.size, onSelect = { picker.pick(selectedFiles()) }, onCancel = { picker.cancel() }, modifier = Modifier.navigationBarsPadding().padding(12.dp))
            }
        } else if (selecting) {
            val sel = selectedFiles()
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            SelectionActionBar(
                sel,
                SelectionCallbacks(
                    onCopy = { transfer = false to sel },
                    onCut = { transfer = true to sel },
                    onDelete = { confirmDelete = true },
                    onShareLink = { main.shareDraft = sel.map { it.path }; selected = emptySet(); nav.navigate("newlink") },
                    onUpload = { uploadPick = sel },
                    onCompress = { compressing = sel },
                    onRename = { renameFile = it },
                    onInfo = { infoFile = it },
                    onFavorite = { f ->
                        scope.launch(Dispatchers.IO) {
                            val dao = sl.db.favDao()
                            if (dao.isFav(f.path) > 0) dao.removeFav(f.path)
                            else dao.addFav(com.dparadox.vaultx.data.db.Favorite(f.path, System.currentTimeMillis()))
                        }
                        selected = emptySet()
                    },
                    onExtractHere = { f -> f.parentFile?.let { extractInto(f, it) } },
                    onExtractTo = { extractToFile = it },
                    onSendVia = { sendViaOtherApps(ctx, sel) },
                    onSelectAll = { selected = visible.map { it.path }.toSet() },
                    onCloneApk = { cloneApkFile = it },
                    onSignApk = { signApkFile = it },
                    onDowngradeApk = { downgradeApkFile = it },
                    onMergeApk = { mergeApkFile = it },
                    onViewApkContents = { nav.navigate("apkcontents/" + com.dparadox.vaultx.ui.Nav.enc(it.path)) }
                ),
                Modifier.navigationBarsPadding().padding(12.dp)
            )
            }
        }
    }) { pad ->
        Box(Modifier.padding(pad).fillMaxSize().nestedScroll(pullState.nestedScrollConnection)) {
        Column(Modifier.fillMaxSize()) {
            if (openFolder == null) {
                TabRow(tab) {
                    Tab(tab == 0, { tab = 0 }, text = { Text("Folders (${folders.size})") })
                    Tab(tab == 1, { tab = 1 }, text = { Text("All (${files.size})") })
                }
            }
            if (loading || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            val open: (File) -> Unit = { f ->
                when {
                    picker != null -> if (picker.multiple) toggle(f) else picker.pick(listOf(f))
                    com.dparadox.vaultx.data.files.ApkSplitMerge.isBundle(f) -> splitApkFile = f
                    f.extension.equals("apk", true) -> apkInfoFile = f
                    else -> openFile(ctx, nav, f, files)
                }
            }
            when {
                folderPath != null -> FileCollection(visible, spec, loading, selected, open, ::toggle, grantMedia)
                tab == 0 -> FolderList(folders, loading, spec.kind, grantMedia, { openFolder = it.path }) { g ->
                    // long press on a folder: open it with all its files selected
                    openFolder = g.path; selected = g.files.map { it.path }.toSet()
                }
                else -> FileCollection(files, spec, loading, selected, open, ::toggle, grantMedia)
            }
        }
        PullToRefreshContainer(pullState, Modifier.align(Alignment.TopCenter))
        }
    }

    uploadPick?.let { picked ->
        UploadTargetDialog(sl, picked.size, onDismiss = { uploadPick = null }) { chats ->
            scope.launch { com.dparadox.vaultx.work.Uploads.enqueue(ctx, sl, picked, chats) }
            android.widget.Toast.makeText(ctx, "Queued ${picked.size} item(s) for Telegram", android.widget.Toast.LENGTH_SHORT).show()
            uploadPick = null; selected = emptySet()
        }
    }
    transfer?.let { (isMove, fs) ->
        FolderPickerDialog(fs.firstOrNull()?.parentFile ?: storageRoot, storageRoot, { transfer = null }) { dest ->
            transfer = null
            runOp(
                if (isMove) "Moved ${fs.size} item(s) to ${dest.path}" else "Copied ${fs.size} item(s) to ${dest.path}",
                if (isMove) "Moving" else "Copying"
            ) { reporter ->
                val touched = mutableListOf<String>()
                val weights = fs.map { FileOps.size(it).coerceAtLeast(1L) }
                val total = weights.sum()
                var base = 0L
                fs.forEachIndexed { i, f ->
                    require(!(f.isDirectory && (dest.canonicalPath == f.canonicalPath || dest.canonicalPath.startsWith(f.canonicalPath + File.separator)))) { "Cannot put a folder into itself" }
                    if (!(isMove && f.parentFile?.canonicalPath == dest.canonicalPath)) {
                        val t = FileOps.unique(dest, f.name)
                        val sub = reporter?.sub(base, weights[i], total)
                        if (isMove) FileOps.moveTo(f, t, sub, weights[i]) else FileOps.copyTo(f, t, sub, weights[i])
                        touched += t.path
                        if (isMove) touched += f.path
                    }
                    base += weights[i]
                    reporter?.report(base, total, f.name)
                }
                touched
            }
        }
    }
    apkInfoFile?.let { f -> ApkInfoDialog(f, { apkInfoFile = null }, { android.widget.Toast.makeText(ctx, it, android.widget.Toast.LENGTH_SHORT).show() },
        { apkInfoFile = null; signApkFile = it }, { file, _, _ -> apkInfoFile = null; cloneApkFile = file },
        { apkInfoFile = null; downgradeApkFile = it }, { apkInfoFile = null; nav.navigate("apkcontents/" + com.dparadox.vaultx.ui.Nav.enc(it.path)) },
        { apkInfoFile = null; privInstallFile = it }, { apkInfoFile = null; infoFile = it }) }
    splitApkFile?.let { f -> SplitOpenDialog(f, { splitApkFile = null },
        { splitApkFile = null; nav.navigate("apkcontents/" + com.dparadox.vaultx.ui.Nav.enc(it.path)) },
        { splitApkFile = null; mergeApkFile = it }) }
    privInstallFile?.let { f -> PrivilegedInstallDialog(f) { privInstallFile = null } }
    cloneApkFile?.let { f -> CloneApkDialog(CloneSource(f, false, f.nameWithoutExtension, null)) { cloneApkFile = null } }
    signApkFile?.let { f -> SignApkDialog(f) { signApkFile = null } }
    downgradeApkFile?.let { f -> DowngradeApkDialog(f, onDismiss = { downgradeApkFile = null }) }
    mergeApkFile?.let { f -> MergeApkDialog(f) { mergeApkFile = null } }
    renameFile?.let { f ->
        InputDialog("Rename", f.name, { renameFile = null }, selectBaseName = !f.isDirectory) { name ->
            renameFile = null
            runOp("Renamed") {
                val t = File(f.parentFile, name)
                require(!t.exists()) { "Name already exists" }
                require(f.renameTo(t)) { "Rename failed" }
                listOf(t.path, f.path)
            }
        }
    }
    infoFile?.let { f -> InfoDialog(f, { infoFile = null }, onExtract = { infoFile = null; f.parentFile?.let { extractInto(f, it) } }) }
    extractToFile?.let { f ->
        FolderPickerDialog(f.parentFile ?: storageRoot, storageRoot, { extractToFile = null }) { dest -> extractToFile = null; extractInto(f, dest) }
    }
    compressing?.let { fs ->
        CompressDialog({ compressing = null }) { fmt, name ->
            compressing = null
            runOp("Compressed to $name.$fmt", "Compressing") { reporter ->
                val dir = fs.first().parentFile ?: storageRoot
                val out = FileOps.unique(dir, "$name.$fmt")
                FileOps.compress(fs, out, fmt, reporter)
                listOf(out.path)
            }
        }
    }
    if (confirmDelete) DeleteDialog(
        count = selected.size,
        forcePermanent = false,
        onDismiss = { confirmDelete = false }
    ) { permanent ->
        val fs = selectedFiles(); confirmDelete = false; selected = emptySet()
        scope.launch {
            busy = true
            val err = withContext(Dispatchers.IO) {
                runCatching {
                    FileOpProgress.run(ctx, if (permanent) "Deleting" else "Moving to recycle bin",
                        if (permanent) "Deleted ${fs.size} item(s)" else "Moved ${fs.size} item(s) to recycle bin") { reporter ->
                        val weights = fs.map { FileOps.size(it).coerceAtLeast(1L) }
                        val total = weights.sum()
                        var base = 0L
                        var firstError: String? = null
                        fs.forEachIndexed { i, f ->
                            reporter.check(f.name)
                            val sub = reporter.sub(base, weights[i], total)
                            val e = runCatching {
                                kotlinx.coroutines.runBlocking {
                                    if (permanent) sl.trash.deleteNow(f, sub) else sl.trash.trash(f, sub, weights[i])
                                }
                            }.exceptionOrNull()
                            // Cancel must stop the whole batch, not be recorded as one item's error.
                            if (e is FileOps.OpCancelled) throw e
                            if (firstError == null) firstError = e?.message
                            base += weights[i]
                            reporter.report(base, total, f.name)
                        }
                        // Partial failure must not post a "Deleted" completion notification.
                        firstError?.let { error(it) }
                        null
                    }
                }.getOrElse { it.message }
            }
            runCatching { scanMedia(ctx, fs.map { it.path }) }
            busy = false; tick++
            com.dparadox.vaultx.ui.Feedback.delete(ctx)
            if (err != null) android.widget.Toast.makeText(ctx, "Failed: $err", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
}

@Composable
private fun FolderList(folders: List<FolderGroup>, loading: Boolean, kind: String, onGrantMedia: () -> Unit, onOpen: (FolderGroup) -> Unit, onLong: (FolderGroup) -> Unit) {
    if (folders.isEmpty()) { EmptyHint(loading, kind, onGrantMedia); return }
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        items(folders, key = { it.path }, contentType = { "folder" }) { g ->
            ListItem(
                modifier = Modifier.combinedClickable(onClick = { onOpen(g) }, onLongClick = { onLong(g) }),
                headlineContent = { Text(g.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                supportingContent = { Text("${g.files.size} item(s) • ${g.path}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingContent = { FileThumb(g.files.first(), 44) }
            )
        }
    }
}

@Composable
private fun FileCollection(
    files: List<File>, spec: LibSpec, loading: Boolean, selected: Set<String>,
    onOpen: (File) -> Unit, onToggle: (File) -> Unit, onGrantMedia: (() -> Unit)? = null
) {
    if (files.isEmpty()) { EmptyHint(loading, spec.kind, onGrantMedia); return }
    val selecting = selected.isNotEmpty()
    // tap opens the file, or toggles it while something is selected; long press starts / extends the selection
    val click: (File) -> Unit = { if (selecting) onToggle(it) else onOpen(it) }
    if (spec.grid) {
        LazyVerticalGrid(
            GridCells.Adaptive(104.dp), contentPadding = PaddingValues(8.dp, 8.dp, 8.dp, 24.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            gridItems(files, key = { it.path }, contentType = { "media" }) { f ->
                val on = f.path in selected
                Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(14.dp)).combinedClickable(onClick = { click(f) }, onLongClick = { onToggle(f) })) {
                    AsyncImage(
                        model = ImageRequest.Builder(LocalContext.current).data(f).size(360).crossfade(false).build(),
                        contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop
                    )
                    if (spec.kind == "video") Icon(
                        Icons.Rounded.PlayCircle, null, Modifier.align(Alignment.Center).size(28.dp),
                        tint = androidx.compose.ui.graphics.Color.White
                    )
                    if (on) Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)))
                    if (selecting) Icon(
                        if (on) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, null,
                        Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp),
                        tint = if (on) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.White
                    )
                }
            }
        }
    } else {
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            items(files, key = { it.path }, contentType = { "file" }) { f ->
                val on = f.path in selected
                ListItem(
                    modifier = Modifier.combinedClickable(onClick = { click(f) }, onLongClick = { onToggle(f) }),
                    headlineContent = { Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(remember(f.path) { "${FileOps.formatSize(f.length())} • ${f.parent.orEmpty()}" }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingContent = { FileThumb(f, 44) },
                    trailingContent = { if (selecting) Checkbox(on, null) },
                    colors = ListItemDefaults.colors(containerColor = if (on) MaterialTheme.colorScheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent)
                )
            }
        }
    }
}

@Composable
private fun EmptyHint(loading: Boolean, kind: String = "", onGrantMedia: (() -> Unit)? = null) {
    val ctx = LocalContext.current
    val noAccess = android.os.Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()
    val noMedia = kind.isNotEmpty() && mediaPermMissing(ctx, kind)
    Box(Modifier.fillMaxSize(), Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                when {
                    loading -> "Scanning…"
                    noMedia -> "Media permission is not granted, so this category cannot be shown."
                    noAccess -> "All-files access is not granted, so no files can be shown."
                    else -> "Nothing found"
                },
                color = MaterialTheme.colorScheme.outline
            )
            if (!loading && noMedia && onGrantMedia != null) {
                Spacer(Modifier.height(12.dp))
                Button(onClick = onGrantMedia) { Text("Grant media permission") }
            }
            if (!loading && noAccess) {
                Spacer(Modifier.height(12.dp))
                Button(onClick = {
                    ctx.startActivity(
                        android.content.Intent(
                            android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:${ctx.packageName}")
                        )
                    )
                }) { Text("Grant access") }
            }
        }
    }
}
