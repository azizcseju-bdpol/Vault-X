package com.dparadox.vaultx.ui.screens

import android.app.Application
import android.os.Environment
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.dparadox.vaultx.VaultXApp
import com.dparadox.vaultx.data.db.Favorite
import com.dparadox.vaultx.data.db.Recent
import com.dparadox.vaultx.data.files.FileOps
import com.dparadox.vaultx.data.files.SortMode
import com.dparadox.vaultx.work.FileOpProgress
import com.dparadox.vaultx.work.Uploads
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class FilesViewModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    private val sl = (app as VaultXApp).sl

    var current by mutableStateOf<File?>(saved.get<String>("cur")?.let { File(it) }?.takeIf { it.exists() })   // null = dashboard
    var items by mutableStateOf<List<File>>(emptyList())
    var selected by mutableStateOf<Set<String>>(emptySet())
    var sort by mutableStateOf(SortMode.DATE)
    var showHidden by mutableStateOf(false)
    var grid by mutableStateOf(false)
    var clip by mutableStateOf<List<File>>(emptyList())
    var cut by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
    var query by mutableStateOf("")
    var volumes by mutableStateOf<List<FileOps.Volume>>(emptyList())

    // Dual-Pane UI: each pane keeps its own folder and back/forward history.
    var dualLeft by mutableStateOf<File?>(saved.get<String>("dualL")?.let { File(it) }?.takeIf { it.isDirectory })
    var dualRight by mutableStateOf<File?>(saved.get<String>("dualR")?.let { File(it) }?.takeIf { it.isDirectory })
    var dualActive by mutableIntStateOf(saved.get<Int>("dualA") ?: 0)
    val dualHistL = mutableStateListOf<String>()
    val dualHistR = mutableStateListOf<String>()
    var dualHistLi by mutableIntStateOf(-1)
    var dualHistRi by mutableIntStateOf(-1)
    /** Bumped after every file operation so both panes reload their lists. */
    var dualRefresh by mutableIntStateOf(0)
    /** Dual-Pane extension filter (e.g. "apk,zip"); blank = show everything. Folders always stay visible. */
    var dualFilter by mutableStateOf("")
    /** Dual-Pane home folder (MT Manager "Set as Home"), kept in plain prefs so it survives relaunch. */
    var dualHome by mutableStateOf<File?>(
        getApplication<Application>().getSharedPreferences("vaultx_files", android.content.Context.MODE_PRIVATE)
            .getString("dual_home", null)?.let { File(it) }?.takeIf { it.isDirectory }
    )

    fun dualSetHome(dir: File) {
        dualHome = dir
        getApplication<Application>().getSharedPreferences("vaultx_files", android.content.Context.MODE_PRIVATE)
            .edit().putString("dual_home", dir.path).apply()
        message = "Home set to ${dir.path}"
    }

    fun dualDir(pane: Int): File? = if (pane == 0) dualLeft else dualRight
    fun dualOtherDir(): File? = dualDir(1 - dualActive)

    fun dualSet(pane: Int, dir: File, record: Boolean = true) {
        if (pane == 0) { dualLeft = dir; saved["dualL"] = dir.path } else { dualRight = dir; saved["dualR"] = dir.path }
        if (record) {
            val hist = if (pane == 0) dualHistL else dualHistR
            var idx = if (pane == 0) dualHistLi else dualHistRi
            while (hist.lastIndex > idx) hist.removeAt(hist.lastIndex)
            if (hist.lastOrNull() != dir.path) { hist.add(dir.path); idx = hist.lastIndex }
            if (pane == 0) dualHistLi = idx else dualHistRi = idx
        }
        if (pane == dualActive) current = dir
    }

    fun dualActivate(pane: Int) {
        dualActive = pane; saved["dualA"] = pane
        dualDir(pane)?.let { current = it }
    }

    fun dualBack(pane: Int): Boolean {
        val hist = if (pane == 0) dualHistL else dualHistR
        val idx = if (pane == 0) dualHistLi else dualHistRi
        if (idx <= 0) return false
        val ni = idx - 1
        if (pane == 0) dualHistLi = ni else dualHistRi = ni
        dualSet(pane, File(hist[ni]), record = false)
        return true
    }

    fun dualForward(pane: Int): Boolean {
        val hist = if (pane == 0) dualHistL else dualHistR
        val idx = if (pane == 0) dualHistLi else dualHistRi
        if (idx >= hist.lastIndex) return false
        val ni = idx + 1
        if (pane == 0) dualHistLi = ni else dualHistRi = ni
        dualSet(pane, File(hist[ni]), record = false)
        return true
    }

    fun dualSwap() {
        val l = dualLeft; val r = dualRight
        dualLeft = r; dualRight = l
        saved["dualL"] = r?.path; saved["dualR"] = l?.path
        val hl = dualHistL.toList(); val hr = dualHistR.toList()
        dualHistL.clear(); dualHistL.addAll(hr)
        dualHistR.clear(); dualHistR.addAll(hl)
        val i = dualHistLi; dualHistLi = dualHistRi; dualHistRi = i
        dualDir(dualActive)?.let { current = it }
    }

    val recents = sl.db.favDao().recents().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val favorites = sl.db.favDao().favorites().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init { refreshVolumes(); reload() }

    fun refreshVolumes() {
        viewModelScope.launch { volumes = withContext(Dispatchers.IO) { runCatching { FileOps.volumes(getApplication()) }.getOrDefault(emptyList()) } }
    }

    fun go(dir: File?) { current = dir; saved["cur"] = dir?.path; selected = emptySet(); query = ""; reload() }

    fun reload() {
        // Capture Compose snapshot state here (main thread). Reading mutableStateOf inside
        // Dispatchers.IO crashes with "Reading a state that was created after the snapshot...".
        val d = current ?: return
        val hidden = showHidden
        val mode = sort
        viewModelScope.launch { items = withContext(Dispatchers.IO) { FileOps.list(d, hidden, mode) } }
    }

    /** @return true if the back press was consumed. */
    fun up(): Boolean {
        val c = current ?: return false
        val p = c.parentFile
        if (volumes.any { it.root == c } || p == null) go(null) else go(p)
        return true
    }

    fun toggle(f: File) {
        selected = if (f.path in selected) selected - f.path else selected + f.path
        com.dparadox.vaultx.ui.Feedback.select(getApplication())
    }
    fun selectAll() {
        val dir = dualDir(dualActive)
        if (dir != null && current == dir) {
            val hidden = showHidden; val mode = sort
            viewModelScope.launch { selected = withContext(Dispatchers.IO) { FileOps.list(dir, hidden, mode) }.map { it.path }.toSet() }
        } else selected = items.map { it.path }.toSet()
        com.dparadox.vaultx.ui.Feedback.select(getApplication())
    }
    fun selectedFiles(): List<File> { val m = items.associateBy { it.path }; return selected.map { m[it] ?: File(it) } }

    fun search(q: String) {
        query = q
        val d = current ?: return
        if (q.isBlank()) { reload(); return }
        viewModelScope.launch { items = withContext(Dispatchers.IO) { FileOps.search(d, q) } }
    }

    private fun run(onSuccess: () -> Unit = {}, block: suspend () -> Unit) {
        viewModelScope.launch {
            busy = true
            // block runs on IO: it must not read/write Compose snapshot state. UI updates go in onSuccess (main).
            try { withContext(Dispatchers.IO) { block() }; onSuccess() } catch (e: Exception) { message = e.message ?: "Failed" }
            finally { busy = false; selected = emptySet(); reload(); refreshVolumes(); dualRefresh++ }
        }
    }

    /** [permanent] = skip the recycle bin. Progress + Cancel live in the notification. */
    fun delete(permanent: Boolean = false) {
        val fs = selectedFiles()
        run {
            FileOpProgress.run(getApplication(), if (permanent) "Deleting" else "Moving to recycle bin",
                if (permanent) "Deleted ${fs.size} item(s)" else "Moved ${fs.size} item(s) to recycle bin") { reporter ->
                val weights = fs.map { FileOps.size(it).coerceAtLeast(1L) }
                val total = weights.sum()
                var base = 0L
                fs.forEachIndexed { i, f ->
                    reporter.check(f.name)
                    val sub = reporter.sub(base, weights[i], total)
                    // trash/deleteNow are suspend; this block already runs on Dispatchers.IO.
                    kotlinx.coroutines.runBlocking {
                        if (permanent) sl.trash.deleteNow(f, sub) else sl.trash.trash(f, sub, weights[i])
                    }
                    base += weights[i]
                    reporter.report(base, total, f.name)
                }
            }
            com.dparadox.vaultx.ui.Feedback.delete(getApplication())
        }
    }

    fun copyOrCut(isCut: Boolean) { clip = selectedFiles(); cut = isCut; selected = emptySet(); message = "${clip.size} item(s) ${if (isCut) "cut" else "copied"}" }

    /**
     * Pastes the clipboard into [targets] (default: the open folder). With several folders selected, the items go into
     * every one of them; for Cut, the originals are moved into the last folder and copied into the others.
     * The clipboard is emptied after a successful paste, so the Paste button disappears.
     */
    fun paste(targets: List<File> = listOfNotNull(current)) {
        if (targets.isEmpty()) return
        val files = clip; val isCut = cut
        run(onSuccess = {
            clip = emptyList()
            message = "Pasted ${files.size} item(s) into ${targets.size} folder(s)"
        }) {
            FileOpProgress.run(getApplication(), if (isCut) "Moving" else "Copying",
                if (isCut) "Moved ${files.size} item(s)" else "Copied ${files.size} item(s)") { reporter ->
                val weights = files.map { FileOps.size(it).coerceAtLeast(1L) }
                val total = weights.sum() * targets.size
                var base = 0L
                files.forEachIndexed { fi, src ->
                    val s = src.canonicalPath
                    targets.forEach { dir ->
                        val d = dir.canonicalPath
                        // compare whole path segments: "/a/foobar" is NOT inside "/a/foo"
                        require(!(src.isDirectory && (d == s || d.startsWith(s + File.separator)))) { "Cannot paste a folder into itself" }
                    }
                    targets.forEachIndexed { i, dir ->
                        val last = i == targets.lastIndex
                        if (!(isCut && src.parentFile?.canonicalPath == dir.canonicalPath)) {   // already there: skip
                            val t = FileOps.unique(dir, src.name)
                            val sub = reporter.sub(base, weights[fi], total)
                            if (isCut && last) FileOps.moveTo(src, t, sub, weights[fi]) else FileOps.copyTo(src, t, sub, weights[fi])
                        }
                        base += weights[fi]
                        reporter.report(base, total, src.name)
                    }
                }
            }
        }
    }

    fun rename(f: File, name: String) = run {
        val t = File(f.parentFile, name)
        require(!t.exists()) { "Name already exists" }
        if (com.dparadox.vaultx.data.files.PrivilegedAccess.shouldUse(f)) com.dparadox.vaultx.data.files.PrivilegedAccess.move(f, t)
        else require(f.renameTo(t)) { "Rename failed" }
    }

    fun newFolder(name: String) {
        val d = current ?: return
        run {
            if (com.dparadox.vaultx.data.files.PrivilegedAccess.shouldUse(d)) com.dparadox.vaultx.data.files.PrivilegedAccess.mkdir(File(d, name))
            else require(File(d, name).mkdirs()) { "Could not create folder" }
        }
    }
    fun newFile(name: String) { val d = current ?: return; run { require(File(d, name).createNewFile()) { "Could not create file" } } }

    fun compress(format: String, name: String) {
        val d = current ?: return
        val files = selectedFiles()
        run {
            FileOpProgress.run(getApplication(), "Compressing", "Compressed to $name.$format") { reporter ->
                FileOps.compress(files, FileOps.unique(d, "$name.$format"), format, reporter)
            }
        }
    }

    fun extract(f: File) {
        val d = f.parentFile ?: return
        val base = f.name.removeSuffix(".tar.gz").removeSuffix(".tgz").substringBeforeLast('.')
        run {
            FileOpProgress.run(getApplication(), "Extracting", "Extracted ${f.name}") { reporter ->
                FileOps.extract(f, FileOps.unique(d, base), reporter)
            }
        }
    }

    fun extractTo(f: File, dest: File) {
        val base = f.name.removeSuffix(".tar.gz").removeSuffix(".tgz").substringBeforeLast('.')
        run {
            FileOpProgress.run(getApplication(), "Extracting", "Extracted ${f.name}") { reporter ->
                FileOps.extract(f, FileOps.unique(dest, base), reporter)
            }
        }
        message = "Extracting to ${dest.path}"
    }

    fun toggleFavorite(f: File) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val dao = sl.db.favDao()
                if (dao.isFav(f.path) > 0) dao.removeFav(f.path) else dao.addFav(Favorite(f.path, System.currentTimeMillis()))
            }
            selected = emptySet()
        }
    }

    fun markOpened(f: File) = viewModelScope.launch(Dispatchers.IO) { sl.db.favDao().addRecent(Recent(f.path, System.currentTimeMillis())) }

    /** @param chats channel keys to send to; null = every channel that is ticked in the Cloud tab. */
    fun upload(files: List<File>, chats: List<String>? = null) {
        viewModelScope.launch {
            // Files inside Android/data are copied to the cache first, because Telegram upload reads them with normal file access.
            val ready = withContext(Dispatchers.IO) {
                files.map { f ->
                    if (!com.dparadox.vaultx.data.files.PrivilegedAccess.shouldUse(f)) f
                    else {
                        val t = File(getApplication<Application>().cacheDir, "priv_upload/" + f.name).also { it.parentFile?.mkdirs() }
                        runCatching { com.dparadox.vaultx.data.files.PrivilegedAccess.copy(f, t) }.getOrNull()
                        if (t.exists()) t else f
                    }
                }
            }
            Uploads.enqueue(getApplication(), sl, ready, chats)
            message = "Queued ${files.size} item(s) for Telegram"; selected = emptySet()
        }
    }

    /** Copies a file out of Android/data (Root/Shizuku) into the cache and returns the copy. */
    suspend fun pullToCache(f: File): File = withContext(Dispatchers.IO) {
        val t = File(getApplication<Application>().cacheDir, "priv_open/" + f.name).also { it.parentFile?.mkdirs() }
        com.dparadox.vaultx.data.files.PrivilegedAccess.pull(f, t)
        t
    }

    fun storageRoot(): File = Environment.getExternalStorageDirectory()
}
