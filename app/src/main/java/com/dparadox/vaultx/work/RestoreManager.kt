package com.dparadox.vaultx.work

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Environment
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.dparadox.vaultx.ServiceLocator
import com.dparadox.vaultx.VaultXApp
import com.dparadox.vaultx.data.db.TgUpload
import com.dparadox.vaultx.data.files.FileOps
import com.dparadox.vaultx.security.VxCrypt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Downloads files from Telegram back to Download/VaultX_Restore (4 at a time) and joins big files that were
 * uploaded in parts. Runs as a foreground service, so progress, speed and time left show in the notification panel
 * and the restore goes on when the app is closed. Files that are already restored (same size) are skipped.
 */
object RestoreManager {
    private var job: Job? = null
    private val _result = MutableStateFlow("")
    /** Text about the last finished restore (shown in the Cloud screen). */
    val lastResult: StateFlow<String> get() = _result

    val running: Boolean get() = job?.isActive == true

    fun clearResult() { _result.value = "" }

    fun start(ctx: Context, sl: ServiceLocator, items: List<TgUpload>) {
        if (running || items.isEmpty()) return
        _result.value = ""
        RestoreService.start(ctx)
        job = sl.scope.launch(Dispatchers.IO) {
            var text = ""
            try {
                text = run(ctx, sl, items)
            } catch (e: kotlinx.coroutines.CancellationException) {
                text = "Restore cancelled"
                throw e
            } catch (e: Exception) {
                text = "Restore failed: ${e.message}"
            } finally {
                sl.restores.end()
                RestoreService.stop(ctx)
                _result.value = text
                if (text.isNotBlank()) finishedNotification(ctx, text)
            }
        }
    }

    fun cancel() { job?.cancel() }

    private fun finishedNotification(ctx: Context, text: String) {
        val n = Notification.Builder(ctx, Notif.CH_TRANSFER)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Vault X restore").setContentText(text).setAutoCancel(true).build()
        runCatching { ctx.getSystemService(NotificationManager::class.java).notify(1002, n) }
    }

    private fun safePath(part: String) =
        part.split('/', '\\').filter { it.isNotBlank() && it != "." && it != ".." }.joinToString("/")

    private sealed class Unit_ {
        class Single(val u: TgUpload) : Unit_()
        class Group(val folder: String, val base: String, val parts: List<TgUpload>) : Unit_()
    }

    /** Parts that are all there (001..N) become one group; everything else is restored as it is. */
    private fun buildUnits(items: List<TgUpload>): List<Unit_> {
        val out = ArrayList<Unit_>()
        val groups = LinkedHashMap<String, MutableMap<Int, TgUpload>>()
        val totals = HashMap<String, Int>()
        for (u in items) {
            val p = FileParts.parse(u.fileName)
            if (p == null) { out += Unit_.Single(u); continue }
            val key = u.folderPath + "\u0000" + p.base + "\u0000" + p.total
            groups.getOrPut(key) { LinkedHashMap() }.putIfAbsent(p.index, u)
            totals[key] = p.total
        }
        for ((key, parts) in groups) {
            val total = totals[key] ?: continue
            val folder = key.substringBefore('\u0000')
            val base = key.substringAfter('\u0000').substringBefore('\u0000')
            if (parts.size == total && (1..total).all { parts.containsKey(it) }) {
                out += Unit_.Group(folder, base, (1..total).map { parts.getValue(it) })
            } else {
                parts.values.forEach { out += Unit_.Single(it) } // some parts missing: keep the pieces
            }
        }
        return out
    }

    private suspend fun run(ctx: Context, sl: ServiceLocator, items: List<TgUpload>): String {
        val tracker = sl.restores
        val units = buildUnits(items)
        tracker.beginAggregate("Restoring", units.size, items.sumOf { it.fileSize })
        val root = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "VaultX_Restore")
        // Encrypted uploads (name.ext.vxenc) are decrypted with the keys of this phone and saved under their normal name.
        val ring = sl.settings.encRing.first()
        val keyFor: (String) -> ByteArray? = { ring.keyFor(it) }
        val gate = Semaphore(4)
        val ok = AtomicInteger(0)
        val fail = AtomicInteger(0)
        var lastError = ""

        suspend fun single(u: TgUpload) {
            val dir = File(root, safePath(u.folderPath))
            val rawName = safePath(u.fileName).replace("/", "_").ifBlank { "file" }
            val enc = VxCrypt.isEncryptedName(rawName)
            val name = if (enc) VxCrypt.plainName(rawName).ifBlank { "file" } else rawName
            val expected = if (enc) VxCrypt.plainSize(u.fileSize) else u.fileSize
            dir.mkdirs()
            val target = File(dir, name)
            tracker.nameNow(name)
            if (target.exists() && expected > 0 && target.length() == expected) { tracker.addBytes(u.fileSize); ok.incrementAndGet(); tracker.unitDone(); return }
            val tmp = File(dir, "$name.vxtmp")
            val dl = if (enc) File(dir, "$name.enc.vxtmp") else tmp
            var last = 0L
            val r = sl.telegram.download(u.fileId, dl) { cur -> tracker.addBytes(cur - last); last = cur }
            r.onSuccess {
                if (enc) {
                    val d = runCatching { VxCrypt.decryptFile(dl, tmp, keyFor) }
                    dl.delete()
                    if (d.isFailure) {
                        tmp.delete(); fail.incrementAndGet(); lastError = d.exceptionOrNull()?.message ?: "decrypt failed"
                        return@onSuccess
                    }
                }
                val final = if (target.exists()) FileOps.unique(dir, name) else target
                if (tmp.renameTo(final)) ok.incrementAndGet() else { fail.incrementAndGet(); lastError = "Cannot save $name" }
            }.onFailure { dl.delete(); tmp.delete(); fail.incrementAndGet(); lastError = it.message ?: "download failed" }
            tracker.unitDone()
        }

        suspend fun group(g: Unit_.Group) {
            val dir = File(root, safePath(g.folder))
            val rawName = safePath(g.base).replace("/", "_").ifBlank { "file" }
            val enc = VxCrypt.isEncryptedName(rawName)
            val name = if (enc) VxCrypt.plainName(rawName).ifBlank { "file" } else rawName
            dir.mkdirs()
            val total = if (enc) g.parts.sumOf { VxCrypt.plainSize(it.fileSize) } else g.parts.sumOf { it.fileSize }
            val target = File(dir, name)
            tracker.nameNow("$name (${g.parts.size} parts)")
            if (target.exists() && target.length() == total) { tracker.addBytes(g.parts.sumOf { it.fileSize }); ok.incrementAndGet(); tracker.unitDone(); return }
            val tmp = File(dir, "$name.vxtmp")
            val partDir = File(ctx.cacheDir, "restore").apply { mkdirs() }
            var failed: String? = null
            try {
                tmp.outputStream().buffered(256 * 1024).use { out ->
                    for (p in g.parts) {
                        val pf = File(partDir, "${p.id}_${p.fileName}")
                        var last = 0L
                        val r = sl.telegram.download(p.fileId, pf) { cur -> tracker.addBytes(cur - last); last = cur }
                        if (r.isFailure) { failed = r.exceptionOrNull()?.message ?: "part download failed"; break }
                        if (enc) {
                            // every part is its own encrypted file: decrypt it straight into the joined file
                            val d = runCatching { pf.inputStream().buffered(256 * 1024).use { VxCrypt.decryptStream(it, out, keyFor) } }
                            if (d.isFailure) { failed = d.exceptionOrNull()?.message ?: "decrypt failed"; pf.delete(); break }
                        } else pf.inputStream().use { it.copyTo(out, 256 * 1024) }
                        pf.delete()
                    }
                }
            } finally {
                g.parts.forEach { File(partDir, "${it.id}_${it.fileName}").delete() }
            }
            if (failed != null) { tmp.delete(); fail.incrementAndGet(); lastError = failed ?: "" }
            else {
                val final = if (target.exists()) FileOps.unique(dir, name) else target
                if (tmp.renameTo(final)) ok.incrementAndGet() else { fail.incrementAndGet(); lastError = "Cannot save $name" }
            }
            tracker.unitDone()
        }

        try {
            coroutineScope {
                units.map { u ->
                    async {
                        gate.withPermit {
                            if (u is Unit_.Single) single(u.u) else group(u as Unit_.Group)
                        }
                    }
                }.awaitAll()
            }
        } finally {
            // temp files of a cancelled restore
            withContext(kotlinx.coroutines.NonCancellable) {
                root.walkTopDown().filter { it.isFile && it.name.endsWith(".vxtmp") }.forEach { it.delete() }
            }
        }
        val good = ok.get()
        return "Restored $good of ${units.size}" + (if (fail.get() > 0) " · ${fail.get()} failed ($lastError)" else "") + " — saved in Download/VaultX_Restore"
    }
}

/** Foreground service that keeps the restore alive and shows its progress, speed and time left. */
class RestoreService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var ticker: Job? = null
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    private fun build(title: String, text: String, percent: Int, indeterminate: Boolean): Notification {
        val cancel = PendingIntent.getService(
            this, 21, Intent(this, RestoreService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, Notif.CH_TRANSFER)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setProgress(100, percent, indeterminate)
            .setOnlyAlertOnce(true).setOngoing(true)
            .addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), "Cancel", cancel).build())
            .build()
    }

    private fun show(n: Notification) {
        try {
            if (!started) {
                if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(NOTIF_ID, n)
                started = true
            } else getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n)
        } catch (_: Exception) {
        }
    }

    override fun onCreate() {
        super.onCreate()
        // Foreground immediately: see FileOpService (DidNotStartInTime crash on fast finish).
        show(build("Restoring from Telegram", "Preparing…", 0, true))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Foreground first, whatever the action (Cancel/Stop may arrive first).
        show(build("Restoring from Telegram", "Preparing…", 0, true))
        if (!started) { stopSelf(); return START_NOT_STICKY }
        if (intent?.action == ACTION_CANCEL) { RestoreManager.cancel(); return START_NOT_STICKY }
        if (intent?.action == ACTION_STOP_IF_IDLE) {
            if (!RestoreManager.running) {
                ticker?.cancel(); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
            }
            return START_NOT_STICKY
        }
        ticker?.cancel()
        val sl = (application as VaultXApp).sl
        ticker = scope.launch {
            while (isActive) {
                val s = sl.restores.state.value
                if (s.active) {
                    val title = "Restoring ${minOf(s.filesDone + 1, maxOf(s.filesTotal, 1))} of ${s.filesTotal} · ${s.percent}%"
                    val text = (if (s.fileName.isNotBlank()) s.fileName + "\n" else "") +
                        "${TransferTracker.speedText(s.speedBps)} · ${TransferTracker.etaText(s.etaSec)} left\n" +
                        "${FileOps.formatSize(s.bytesDone)} of ${FileOps.formatSize(s.bytesTotal)}"
                    show(build(title, text, s.percent, s.bytesTotal <= 0))
                }
                delay(1000)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        ticker?.cancel()
        scope.cancel()
        started = false
        super.onDestroy()
    }

    companion object {
        const val NOTIF_ID = 2005
        const val ACTION_CANCEL = "com.dparadox.vaultx.CANCEL_RESTORE"
        const val ACTION_STOP_IF_IDLE = "com.dparadox.vaultx.STOP_RESTORE_IF_IDLE"
        fun start(ctx: Context) { try { ContextCompat.startForegroundService(ctx, Intent(ctx, RestoreService::class.java)) } catch (_: Exception) {} }
        fun stop(ctx: Context) {
            // Queued stop intent, not stopService: avoids stopping before startForeground.
            runCatching { ctx.startService(Intent(ctx, RestoreService::class.java).setAction(ACTION_STOP_IF_IDLE)) }
        }
    }
}
