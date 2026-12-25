package com.dparadox.vaultx.work

import android.app.Notification
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Environment
import androidx.core.app.NotificationCompat
import androidx.work.*
import com.dparadox.vaultx.ServiceLocator
import com.dparadox.vaultx.VaultXApp
import com.dparadox.vaultx.data.Settings
import com.dparadox.vaultx.data.db.BackupTargets
import com.dparadox.vaultx.data.db.BackupRecord
import com.dparadox.vaultx.data.db.QueueItem
import com.dparadox.vaultx.data.db.TgUpload
import com.dparadox.vaultx.data.files.FileOps
import com.dparadox.vaultx.security.VxCrypt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

object Notif {
    const val CH_TRANSFER = "transfers"
    const val CH_SHARE = "share"
    const val CH_PLAYBACK = "playback"
    const val ID_TRANSFER = 1001

    fun build(ctx: Context, text: String): Notification =
        NotificationCompat.Builder(ctx, CH_TRANSFER)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Vault X").setContentText(text).setOngoing(true).build()

    private fun wrap(n: Notification): ForegroundInfo =
        if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(ID_TRANSFER, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(ID_TRANSFER, n)

    fun info(ctx: Context, text: String): ForegroundInfo = wrap(build(ctx, text))

    /** Upload notification with progress bar, file name, speed and time left. */
    fun progress(ctx: Context, s: TransferState): ForegroundInfo {
        val sizes = FileOps.formatSize(s.bytesDone) + " of " + FileOps.formatSize(s.bytesTotal)
        val title = if (s.filesTotal > 0) "${s.label} ${minOf(s.filesDone + 1, s.filesTotal)} of ${s.filesTotal} · ${s.percent}%" else s.label
        val line1 = if (s.fileName.isNotBlank()) s.fileName else "Preparing…"
        val line2 = if (s.waitSec > 0) "Waiting ${s.waitSec}s before the next file (flood-wait protection)"
        else "${TransferTracker.speedText(s.speedBps)} · ${TransferTracker.etaText(s.etaSec)} left"
        val n = NotificationCompat.Builder(ctx, CH_TRANSFER)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(title)
            .setContentText("$line1 · $line2")
            .setStyle(NotificationCompat.BigTextStyle().bigText("$line1\n$line2\n$sizes"))
            .setProgress(100, s.percent, s.bytesTotal <= 0)
            .setOnlyAlertOnce(true).setOngoing(true).build()
        return wrap(n)
    }
}

/** "10m", "6h", "8d", "2w" or daily / weekly / monthly → minutes. */
object Intervals {
    const val MIN_MINUTES = 5L
    private const val MAX_MINUTES = 525_600L // one year
    private val rx = Regex("^(\\d{1,4})\\s*(min|m|hr|h|d|w)$")

    fun parse(text: String): Long? {
        val t = text.trim().lowercase()
        when (t) { "daily" -> return 1_440L; "weekly" -> return 10_080L; "monthly" -> return 43_200L }
        val m = rx.matchEntire(t) ?: return null
        val n = m.groupValues[1].toLongOrNull() ?: return null
        val mult = when (m.groupValues[2]) { "m", "min" -> 1L; "h", "hr" -> 60L; "d" -> 1_440L; else -> 10_080L }
        val v = n * mult
        return if (v < MIN_MINUTES || v > MAX_MINUTES) null else v
    }

    /** "off", "0", "40s", "5m", "1h" → seconds (0 = no pause). null = not understood. At most 24 hours. */
    fun parseSeconds(text: String): Long? {
        val t = text.trim().lowercase()
        if (t.isEmpty() || t == "off" || t == "0") return 0L
        val m = Regex("^(\\d{1,5})\\s*(sec|s|min|m|hr|h)$").matchEntire(t) ?: return null
        val n = m.groupValues[1].toLongOrNull() ?: return null
        val mult = when (m.groupValues[2]) { "s", "sec" -> 1L; "m", "min" -> 60L; else -> 3600L }
        val v = n * mult
        return if (v > 86_400L) null else v
    }

    /** "auto" → null; "100mb", "500 MB", "1gb" → bytes (at least 5 MB). Anything else → null too. */
    fun parseSize(text: String): Long? {
        val t = text.trim().lowercase()
        if (t.isEmpty() || t == "auto") return null
        val m = Regex("^(\\d{1,5})\\s*(mb|gb)$").matchEntire(t) ?: return null
        val n = m.groupValues[1].toLongOrNull() ?: return null
        val v = n * (if (m.groupValues[2] == "gb") 1024L * 1024 * 1024 else 1024L * 1024)
        return if (v < 5L * 1024 * 1024) null else v
    }

    fun describeSeconds(text: String): String {
        val s = parseSeconds(text) ?: return "invalid"
        return when {
            s == 0L -> "no pause between uploads"
            s % 3600L == 0L -> "${s / 3600L} hour(s) between uploads"
            s % 60L == 0L -> "${s / 60L} minute(s) between uploads"
            else -> "$s second(s) between uploads"
        }
    }

    fun describe(text: String): String {
        val m = parse(text) ?: return "invalid"
        return when {
            m % 10_080L == 0L -> "every ${m / 10_080L} week(s)"
            m % 1_440L == 0L -> "every ${m / 1_440L} day(s)"
            m % 60L == 0L -> "every ${m / 60L} hour(s)"
            else -> "every $m minute(s)"
        }
    }
}

/**
 * Shared scheduling: 15 minutes or more uses WorkManager's periodic work; shorter intervals chain one-time work
 * (each run schedules the next one when it ends), because periodic work cannot run more often than every 15 minutes.
 * Android may still delay background work in battery saver / doze.
 */
private suspend fun scheduleWork(
    wm: WorkManager, enabled: Boolean, interval: String, periodicName: String, chainName: String,
    periodic: (Long) -> PeriodicWorkRequest, chain: (Long) -> OneTimeWorkRequest
) {
    val minutes = if (enabled) Intervals.parse(interval) else null
    if (minutes == null) {
        wm.cancelUniqueWork(periodicName); wm.cancelUniqueWork(chainName); return
    }
    if (minutes >= 15L) {
        wm.cancelUniqueWork(chainName)
        wm.enqueueUniquePeriodicWork(periodicName, ExistingPeriodicWorkPolicy.UPDATE, periodic(minutes))
    } else {
        wm.cancelUniqueWork(periodicName)
        wm.enqueueUniqueWork(chainName, ExistingWorkPolicy.REPLACE, chain(minutes))
    }
}

private suspend fun netConstraints(s: Settings, charging: Boolean): Constraints = Constraints.Builder()
    .setRequiredNetworkType(if (s.wifiOnly.first()) NetworkType.UNMETERED else NetworkType.CONNECTED)
    .setRequiresCharging(charging).build()

object Uploads {
    /** @param only send to these channel keys ("me" = Saved Messages); null / empty = every ticked channel. */
    suspend fun enqueue(ctx: Context, sl: ServiceLocator, files: List<File>, only: List<String>? = null) {
        val dao = sl.db.queueDao()
        var count = 0
        var bytes = 0L
        // Every ticked channel gets its own copy of the upload. No channel ticked: the destination from settings.
        BackupTargets.ensureSeeded(sl)
        val ids = if (!only.isNullOrEmpty()) only else sl.db.targetDao().list().map { it.chatId }
        val chats: List<String?> = if (ids.isEmpty()) listOf(null) else ids
        withContext(Dispatchers.IO) {
            files.forEach { f ->
                if (f.isDirectory) {
                    f.walkTopDown().filter { it.isFile }.forEach { c ->
                        val rel = c.parentFile!!.relativeTo(f.parentFile!!).path
                        for (ch in chats) { dao.insert(QueueItem(path = c.path, relPath = rel, chatId = ch)); count++; bytes += c.length() }
                    }
                } else {
                    for (ch in chats) { dao.insert(QueueItem(path = f.path, relPath = "", chatId = ch)); count++; bytes += f.length() }
                }
            }
        }
        sl.transfers.extend(count, bytes)
        kick(ctx, sl)
    }

    suspend fun kick(ctx: Context, sl: ServiceLocator) {
        WorkManager.getInstance(ctx).enqueueUniqueWork(
            "upload_queue", ExistingWorkPolicy.APPEND_OR_REPLACE,
            OneTimeWorkRequestBuilder<UploadWorker>().setConstraints(netConstraints(sl.settings, false)).build()
        )
    }

    private fun uploadingNow(sl: ServiceLocator) = sl.transfers.state.value.active

    suspend fun pause(sl: ServiceLocator, q: QueueItem) {
        sl.db.queueDao().setStatus(q.id, "PAUSED")
        if (sl.transfers.state.value.queueId == q.id) sl.telegram.cancelUpload()
    }

    suspend fun resume(ctx: Context, sl: ServiceLocator, q: QueueItem) {
        sl.db.queueDao().setStatus(q.id, "PENDING")
        kick(ctx, sl)
    }

    suspend fun cancel(sl: ServiceLocator, q: QueueItem) {
        sl.db.queueDao().delete(q.id)
        if (sl.transfers.state.value.queueId == q.id) sl.telegram.cancelUpload()
    }

    suspend fun pauseAll(sl: ServiceLocator) {
        sl.db.queueDao().pauseAll()
        if (uploadingNow(sl)) sl.telegram.cancelUpload()
    }

    suspend fun resumeAll(ctx: Context, sl: ServiceLocator) {
        sl.db.queueDao().resumeAll()
        kick(ctx, sl)
    }

    suspend fun cancelAll(sl: ServiceLocator) {
        sl.db.queueDao().cancelAll()
        if (uploadingNow(sl)) sl.telegram.cancelUpload()
    }
}

/** Works through the upload queue. Only one engine runs at a time (manual uploads and backups share it). */
object UploadEngine {
    enum class Outcome { DONE, STOPPED, FAILING, BUSY }

    private val lock = Mutex()

    suspend fun drain(
        ctx: Context, sl: ServiceLocator, label: String,
        foreground: suspend (ForegroundInfo) -> Unit, stopped: () -> Boolean
    ): Outcome {
        if (!lock.tryLock()) return Outcome.BUSY
        try {
            return run(ctx, sl, label, foreground, stopped)
        } finally {
            lock.unlock()
        }
    }

    /** Uploads a big file part by part. The number of finished parts is saved, so a later run continues where this one stopped. */
    private suspend fun uploadParts(
        ctx: Context, sl: ServiceLocator, tracker: TransferTracker, q: QueueItem, f: File, size: Long, partSize: Long,
        encKey: ByteArray? = null
    ): kotlin.Result<Unit> {
        val total = FileParts.count(size, partSize)
        var done = if (q.partsDone > 0 && q.partSize == partSize) minOf(q.partsDone, total) else 0
        val dir = File(ctx.cacheDir, "split").apply { mkdirs() }
        // an encrypted part needs a second copy of itself next to the plain part
        val need = if (encKey != null) partSize * 2 else partSize
        if (dir.usableSpace < need + 64L * 1024 * 1024) {
            return kotlin.Result.failure(IOException("Not enough free space to cut a ${FileOps.formatSize(partSize)} part"))
        }
        // encrypted parts are named name.ext.vxenc.part001of003 and every part is its own encrypted file
        val baseName = if (encKey != null) f.name + VxCrypt.EXT else f.name
        tracker.progress(done.toLong() * partSize)
        while (done < total) {
            val offset = done.toLong() * partSize
            val len = minOf(partSize, size - offset)
            val partName = FileParts.name(baseName, done + 1, total)
            val part = File(dir, partName)
            val encDir = File(ctx.cacheDir, "enc/${q.id}")
            val encPart = File(encDir, partName)
            try {
                withContext(Dispatchers.IO) { FileParts.cut(f, offset, len, part) }
                val toSend = if (encKey != null) {
                    withContext(Dispatchers.IO) { VxCrypt.encryptFile(part, encPart, encKey) }
                    part.delete()
                    encPart
                } else part
                val sendSize = toSend.length()
                val caption = if (q.relPath.isBlank()) partName else q.relPath + "/" + partName
                val s = sl.telegram.sendDocument(toSend, caption, q.chatId.orEmpty()) { sent -> tracker.progress(offset + minOf(sent, len)) }
                    .getOrElse { return kotlin.Result.failure(it) }
                sl.db.tgDao().insert(TgUpload(chatId = s.chatId, messageId = s.messageId, fileId = s.fileId,
                    fileName = partName, fileSize = if (encKey != null) sendSize else len, folderPath = q.relPath, uploadedAt = System.currentTimeMillis()))
                done++
                sl.db.queueDao().setParts(q.id, done, partSize)
            } finally {
                part.delete()
                encPart.delete()
            }
        }
        return kotlin.Result.success(Unit)
    }

    /** Encrypts the file into the cache, uploads the encrypted copy as name.ext.vxenc, then deletes the copy. */
    private suspend fun uploadSingleEncrypted(
        ctx: Context, sl: ServiceLocator, tracker: TransferTracker, q: QueueItem, f: File, size: Long, encKey: ByteArray
    ): kotlin.Result<Unit> {
        val dir = File(ctx.cacheDir, "enc/${q.id}").apply { mkdirs() }
        if (dir.usableSpace < size + 64L * 1024 * 1024) {
            return kotlin.Result.failure(IOException("Not enough free space to encrypt ${f.name}"))
        }
        val name = f.name + VxCrypt.EXT
        val enc = File(dir, name)
        try {
            withContext(Dispatchers.IO) { VxCrypt.encryptFile(f, enc, encKey) }
            val encSize = enc.length()
            val caption = if (q.relPath.isBlank()) name else q.relPath + "/" + name
            val s = sl.telegram.sendDocument(enc, caption, q.chatId.orEmpty()) { sent -> tracker.progress(minOf(sent, size)) }
                .getOrElse { return kotlin.Result.failure(it) }
            sl.db.tgDao().insert(TgUpload(chatId = s.chatId, messageId = s.messageId, fileId = s.fileId,
                fileName = name, fileSize = encSize, folderPath = q.relPath, uploadedAt = System.currentTimeMillis()))
            return kotlin.Result.success(Unit)
        } finally {
            enc.delete()
            dir.delete()
        }
    }

    private fun floodSeconds(msg: String?): Long =
        Regex("(?:retry after|flood_wait_)\\s*(\\d+)", RegexOption.IGNORE_CASE).find(msg.orEmpty())?.groupValues?.get(1)?.toLongOrNull() ?: 0L

    private suspend fun waitFor(tracker: TransferTracker, seconds: Long, stopped: () -> Boolean) {
        var left = seconds
        while (left > 0 && !stopped()) { tracker.setWait(left); delay(1000); left-- }
        tracker.setWait(0)
    }

    private suspend fun run(
        ctx: Context, sl: ServiceLocator, label: String,
        foreground: suspend (ForegroundInfo) -> Unit, stopped: () -> Boolean
    ): Outcome = coroutineScope {
        val dao = sl.db.queueDao()
        val tracker = sl.transfers
        dao.resetStuck()
        val todo = dao.active()
        if (todo.isEmpty()) return@coroutineScope Outcome.DONE
        val total = withContext(Dispatchers.IO) { todo.sumOf { File(it.path).length() } }
        tracker.begin(label, todo.size, total)
        val ticker = launch {
            while (isActive) {
                try { foreground(Notif.progress(ctx, tracker.state.value)) } catch (_: Exception) {}
                delay(1000)
            }
        }
        var outcome = Outcome.DONE
        var failures = 0
        val floodTries = HashMap<Long, Int>()
        try {
            while (true) {
                if (stopped()) { outcome = Outcome.STOPPED; break }
                val q = dao.nextPending() ?: break
                val f = File(q.path)
                val size = f.length()
                if (!f.exists() || size <= 0L) {
                    dao.update(q.copy(status = "FAILED", error = "File missing"))
                    tracker.startFile(q.id, f.name, 0L); tracker.finishFile(0L, false)
                    continue
                }
                // Encrypted upload: with the switch on, a file is only ever uploaded encrypted.
                val encOn = sl.settings.encEnabled.first()
                val encKey = if (encOn) sl.settings.encRing.first().activeKey() else null
                if (encOn && encKey == null) {
                    dao.update(q.copy(status = "FAILED", error = "Encrypted upload is on but there is no key. Settings → Encrypted upload."))
                    tracker.startFile(q.id, f.name, 0L); tracker.finishFile(0L, false)
                    failures++
                    if (failures >= 5) { outcome = Outcome.FAILING; break }
                    continue
                }
                dao.update(q.copy(status = "UPLOADING", error = null))
                tracker.startFile(q.id, f.name, size)
                val caption = if (q.relPath.isBlank()) f.name else q.relPath + "/" + f.name
                var flood = 0L
                // Files bigger than one message can carry are cut into parts (part size from settings, "auto" = the limit).
                val limit = sl.telegram.maxUploadBytes() - 1_048_576L
                val pref = Intervals.parseSize(sl.settings.splitSize.first())
                val partSize = if (q.partsDone > 0 && q.partSize > 0) q.partSize
                else (if (pref != null) minOf(pref, limit) else limit).coerceAtLeast(5L * 1024 * 1024)
                val r: kotlin.Result<Unit> = if (size <= partSize && encKey != null) {
                    uploadSingleEncrypted(ctx, sl, tracker, q, f, size, encKey)
                } else if (size <= partSize) {
                    sl.telegram.sendDocument(f, caption, q.chatId.orEmpty()) { sent -> tracker.progress(sent) }.map { s ->
                        sl.db.tgDao().insert(TgUpload(chatId = s.chatId, messageId = s.messageId, fileId = s.fileId,
                            fileName = f.name, fileSize = size, folderPath = q.relPath, uploadedAt = System.currentTimeMillis()))
                    }
                } else {
                    uploadParts(ctx, sl, tracker, q, f, size, partSize, encKey)
                }
                r.onSuccess {
                    val now = System.currentTimeMillis()
                    if (q.fp != null) sl.db.backupDao().insert(BackupRecord(q.fp, f.absolutePath, size, now, q.chatId.orEmpty()))
                    dao.setStatus(q.id, "DONE")
                    tracker.finishFile(size, true)
                    failures = 0
                }.onFailure { e ->
                    // Paused or cancelled by the user: leave the row as the user set it.
                    val fresh = dao.byId(q.id)
                    if (fresh != null && fresh.status == "UPLOADING") {
                        val fl = floodSeconds(e.message)
                        val tries = floodTries[q.id] ?: 0
                        if (fl > 0 && tries < 5) {
                            // Telegram flood wait: try the same file again after the wait Telegram asked for.
                            floodTries[q.id] = tries + 1
                            dao.setStatus(q.id, "PENDING")
                            flood = fl
                        } else {
                            dao.update(fresh.copy(status = "FAILED", error = e.message))
                            failures++
                        }
                    }
                    tracker.finishFile(size, false)
                }
                if (flood > 0L) {
                    tracker.extend(1, size)
                    waitFor(tracker, minOf(flood + 1, 3600L), stopped)
                    continue
                }
                if (failures >= 5) { outcome = Outcome.FAILING; break } // bad token / no network: stop early
                // Upload delay between files (settings), so Telegram does not answer with flood wait.
                val gap = Intervals.parseSeconds(sl.settings.uploadDelay.first()) ?: 0L
                if (gap > 0L && dao.nextPending() != null) waitFor(tracker, gap, stopped)
            }
        } finally {
            ticker.cancel()
            tracker.end()
        }
        outcome
    }
}

class UploadWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        val sl = (applicationContext as VaultXApp).sl
        try { setForeground(Notif.info(applicationContext, "Uploading to Telegram")) } catch (_: Exception) {}
        val outcome = UploadEngine.drain(applicationContext, sl, "Uploading", { info ->
            try { setForeground(info) } catch (_: Exception) {}
        }, { isStopped })
        return if (outcome == UploadEngine.Outcome.STOPPED) Result.retry() else Result.success()
    }
}

/** Finds files in the backup folders that were not backed up yet. */
object BackupScanner {
    /** [chat] = the channel (settings key) this file is backed up to. */
    data class Candidate(val file: File, val fp: String, val relDir: String, val chat: String)

    /**
     * New files in the backup folders of every selected channel. Each channel has its own folder list and gets
     * only the files of its own folders (the same folder in two channels is uploaded to both).
     */
    suspend fun pending(sl: ServiceLocator): List<Candidate> = withContext(Dispatchers.IO) {
        BackupTargets.ensureSeeded(sl)
        val dao = sl.db.targetDao()
        val foldersByChat = dao.folderList().groupBy({ it.chatId }, { it.path })
        val storageRoot = Environment.getExternalStorageDirectory()
        val out = ArrayList<Candidate>()
        for (target in dao.list()) {
            val chat = target.chatId
            for (folder in foldersByChat[chat].orEmpty()) {
                val dir = File(folder)
                if (!dir.exists()) continue
                for (f in dir.walkTopDown().filter { it.isFile && it.length() > 0 }) {
                    val fp = "${f.absolutePath}|${f.length()}|${f.lastModified()}"
                    if (sl.db.backupDao().has(fp, chat) > 0) continue
                    val relDir = f.parentFile?.relativeToOrNull(storageRoot)?.path ?: f.parent.orEmpty()
                    out += Candidate(f, fp, relDir, chat)
                }
            }
        }
        // a folder inside another folder of the same channel would otherwise be listed twice
        out.distinctBy { it.chat to it.fp }
    }

    /** Puts every new file into the upload queue (so it can be paused or cancelled there). Returns how many were added. */
    suspend fun enqueueNew(sl: ServiceLocator): Int {
        val q = sl.db.queueDao()
        var added = 0
        for (c in pending(sl)) {
            if (q.queuedFp(c.fp, c.chat) > 0) continue
            q.insert(QueueItem(path = c.file.path, relPath = c.relDir, fp = c.fp, chatId = c.chat))
            added++
        }
        return added
    }
}

object BackupScheduler {
    private const val PERIODIC = "backup_periodic"
    private const val CHAIN = "backup_chain"

    private inline fun <reified W : ListenableWorker> periodicReq(minutes: Long, c: Constraints) =
        PeriodicWorkRequestBuilder<W>(minutes, TimeUnit.MINUTES).setConstraints(c).build()

    private inline fun <reified W : ListenableWorker> chainReq(minutes: Long, c: Constraints) =
        OneTimeWorkRequestBuilder<W>().setInitialDelay(minutes, TimeUnit.MINUTES).setConstraints(c)
            .setInputData(workDataOf("chain" to true)).build()

    /** Scheduled backup is on and at least one selected channel has a folder. */
    private suspend fun enabled(ctx: Context, s: Settings): Boolean {
        if (!s.backupEnabled.first()) return false
        val sl = (ctx.applicationContext as VaultXApp).sl
        BackupTargets.ensureSeeded(sl)
        val targets = sl.db.targetDao().list().map { it.chatId }.toSet()
        return sl.db.targetDao().folderList().any { it.chatId in targets }
    }

    suspend fun apply(ctx: Context, s: Settings) {
        val c = netConstraints(s, s.chargingOnly.first())
        scheduleWork(WorkManager.getInstance(ctx), enabled(ctx, s), s.backupInterval.first(), PERIODIC, CHAIN,
            { m -> periodicReq<BackupWorker>(m, c) }, { m -> chainReq<BackupWorker>(m, c) })
    }

    /** Called when a chained run ends: plans the next one. */
    suspend fun scheduleNext(ctx: Context, s: Settings) {
        val minutes = if (enabled(ctx, s)) Intervals.parse(s.backupInterval.first()) else null
        if (minutes == null || minutes >= 15L) return
        val c = netConstraints(s, s.chargingOnly.first())
        WorkManager.getInstance(ctx).enqueueUniqueWork(CHAIN, ExistingWorkPolicy.APPEND_OR_REPLACE, chainReq<BackupWorker>(minutes, c))
    }

    fun runNow(ctx: Context) {
        WorkManager.getInstance(ctx).enqueueUniqueWork(
            "backup_now", ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<BackupWorker>().setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            ).build()
        )
    }
}

class BackupWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        val sl = (applicationContext as VaultXApp).sl
        val chain = inputData.getBoolean("chain", false)
        try { setForeground(Notif.info(applicationContext, "Checking folders for backup")) } catch (_: Exception) {}
        sl.db.queueDao().retryFailedBackups()
        BackupScanner.enqueueNew(sl)
        val outcome = UploadEngine.drain(applicationContext, sl, "Backing up", { info ->
            try { setForeground(info) } catch (_: Exception) {}
        }, { isStopped })
        if (chain) {
            if (outcome == UploadEngine.Outcome.STOPPED) return Result.retry()
            BackupScheduler.scheduleNext(applicationContext, sl.settings)
            return Result.success()
        }
        return if (outcome == UploadEngine.Outcome.STOPPED || outcome == UploadEngine.Outcome.FAILING) Result.retry() else Result.success()
    }
}

/**
 * Uploads the upload-database backup (JSON: uploads, backup history, selected channels and their folders) to every
 * selected channel and pins it there. Each channel keeps only its newest pinned copy.
 */
object DbBackupJob {
    /** "chat|message;chat|message": the last pinned backup message of every channel. Old versions stored a single "chat|message". */
    private fun parseLast(raw: String): Map<String, Long> = raw.split(';').mapNotNull { e ->
        val c = e.substringBefore('|', "")
        val m = e.substringAfter('|', "").toLongOrNull()
        if (c.isNotBlank() && m != null) c to m else null
    }.toMap()

    private fun encodeLast(m: Map<String, Long>): String = m.entries.joinToString(";") { "${it.key}|${it.value}" }

    suspend fun uploadNow(ctx: Context, sl: ServiceLocator): kotlin.Result<Unit> {
        com.dparadox.vaultx.data.db.BackupTargets.ensureSeeded(sl)
        val file = File(ctx.cacheDir, com.dparadox.vaultx.data.db.DbBackup.fileName())
        try {
            withContext(Dispatchers.IO) { file.outputStream().buffered().use { com.dparadox.vaultx.data.db.DbBackup.export(sl, it) } }
            val uploaded = sl.db.tgDao().count()
            val caption = "Vault X upload database · ${java.text.SimpleDateFormat("dd MMM yyyy HH:mm", java.util.Locale.getDefault()).format(java.util.Date())} · $uploaded files"
            val targets = sl.db.targetDao().list()
            // no channel ticked yet: use the single destination from settings, like before
            val chats = if (targets.isEmpty()) listOf("" to "the destination chat") else targets.map { it.chatId to it.title }
            val last = parseLast(sl.settings.dbLastMsg.first()).toMutableMap()
            val errors = ArrayList<String>()
            for ((chat, title) in chats) {
                val res = sl.telegram.sendDocument(file, caption, chat)
                val sent = res.getOrNull()
                if (sent == null) { errors += "$title: ${res.exceptionOrNull()?.message}"; continue }
                val pin = sl.telegram.pinMessage(sent.chatId, sent.messageId)
                if (pin.isFailure) { errors += "$title: uploaded, but pinning failed: ${pin.exceptionOrNull()?.message}"; continue }
                // Replace the previous pin of this channel so automatic backups do not pile up pinned messages.
                last[sent.chatId]?.let { sl.telegram.unpinMessage(sent.chatId, it) }
                last[sent.chatId] = sent.messageId
            }
            sl.settings.setDbLastMsg(encodeLast(last))
            return if (errors.isEmpty()) kotlin.Result.success(Unit) else kotlin.Result.failure(IOException(errors.joinToString("; ")))
        } finally {
            file.delete()
        }
    }
}

/** Brings the upload database back after a reinstall: downloads the pinned backup of the chat and imports it. */
suspend fun restoreDbFromTelegram(ctx: Context, sl: ServiceLocator): kotlin.Result<com.dparadox.vaultx.data.db.DbBackup.ImportResult> {
    val doc = sl.telegram.pinnedDocument().getOrElse { return kotlin.Result.failure(it) }
        ?: return kotlin.Result.failure(IOException("No pinned database backup in the chat"))
    val tmp = File(ctx.cacheDir, "db_restore.json")
    try {
        sl.telegram.download(doc.fileId, tmp).getOrElse { return kotlin.Result.failure(it) }
        return runCatching {
            withContext(Dispatchers.IO) { tmp.inputStream().use { com.dparadox.vaultx.data.db.DbBackup.import(sl, it) } }
        }
    } finally {
        tmp.delete()
    }
}

object DbBackupScheduler {
    private const val PERIODIC = "db_backup_periodic"
    private const val CHAIN = "db_backup_chain"

    private inline fun <reified W : ListenableWorker> periodicReq(minutes: Long, c: Constraints) =
        PeriodicWorkRequestBuilder<W>(minutes, TimeUnit.MINUTES).setConstraints(c).build()

    private inline fun <reified W : ListenableWorker> chainReq(minutes: Long, c: Constraints) =
        OneTimeWorkRequestBuilder<W>().setInitialDelay(minutes, TimeUnit.MINUTES).setConstraints(c)
            .setInputData(workDataOf("chain" to true)).build()

    suspend fun apply(ctx: Context, s: Settings) {
        val c = netConstraints(s, false)
        scheduleWork(WorkManager.getInstance(ctx), s.dbAutoEnabled.first(), s.dbAutoInterval.first(), PERIODIC, CHAIN,
            { m -> periodicReq<DbBackupWorker>(m, c) }, { m -> chainReq<DbBackupWorker>(m, c) })
    }

    suspend fun scheduleNext(ctx: Context, s: Settings) {
        val minutes = if (s.dbAutoEnabled.first()) Intervals.parse(s.dbAutoInterval.first()) else null
        if (minutes == null || minutes >= 15L) return
        WorkManager.getInstance(ctx).enqueueUniqueWork(CHAIN, ExistingWorkPolicy.APPEND_OR_REPLACE, chainReq<DbBackupWorker>(minutes, netConstraints(s, false)))
    }
}

class DbBackupWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        val sl = (applicationContext as VaultXApp).sl
        val chain = inputData.getBoolean("chain", false)
        val r = DbBackupJob.uploadNow(applicationContext, sl)
        if (chain) {
            DbBackupScheduler.scheduleNext(applicationContext, sl.settings)
            return Result.success()
        }
        return if (r.isSuccess) Result.success() else Result.retry()
    }
}

/**
 * Telegram is the source of truth for the Cloud / Backup lists.
 *
 * The old CloudSync (data/db/DbBackup.kt) only ADDED files found in the channel; a file deleted directly in
 * Telegram stayed in the local list forever. This reconciles both ways for one channel: remote files that are
 * unknown locally are added, local upload rows whose message is no longer in the channel are deleted, and
 * backup-history records that no longer have a file in the channel are deleted (so the next backup uploads
 * them again instead of believing they are still backed up).
 *
 * Safety: this only runs in TDLib mode. The Bot API cannot read channel history, so in Bot mode (or on any
 * read error) nothing is deleted - a failed/empty-looking read must never wipe the local list. Deletion only
 * happens after a complete successful history read of that channel.
 */
object TelegramReconcile {
    data class Counts(
        val added: Int = 0,
        val removed: Int = 0,
        val backupRemoved: Int = 0,
        val chats: Int = 0,
        val errors: List<String> = emptyList()
    ) {
        operator fun plus(o: Counts) = Counts(
            added + o.added, removed + o.removed, backupRemoved + o.backupRemoved,
            chats + o.chats, errors + o.errors
        )

        fun describe(): String {
            val parts = ArrayList<String>()
            if (added > 0) parts += "$added new file(s) found"
            if (removed > 0) parts += "$removed removed (deleted in Telegram)"
            if (backupRemoved > 0) parts += "$backupRemoved stale backup record(s) cleared"
            if (parts.isEmpty()) parts += "Already up to date with Telegram"
            var msg = parts.joinToString(", ")
            if (errors.isNotEmpty()) msg += ". Could not refresh: " + errors.joinToString("; ")
            return msg
        }
    }

    private val lock = Mutex()

    /** Bot API message ids are the plain number, TDLib ids are that number times 2^20: compare the plain number. */
    private fun plainMsg(id: Long): Long = if (id >= (1L shl 20) && id % (1L shl 20) == 0L) id shr 20 else id

    /** "name.ext.vxenc.part001of003" / "name.ext.part001of003" / "name.ext.vxenc" -> "name.ext" (the backed-up file). */
    private fun baseName(fileName: String): String =
        (FileParts.parse(fileName)?.base ?: fileName).removeSuffix(VxCrypt.EXT)

    /** Folder of a local backup file relative to the storage root, matching TgUpload.folderPath. */
    private fun relParent(path: String): String {
        val root = Environment.getExternalStorageDirectory()
        return File(path).parentFile?.relativeToOrNull(root)?.path.orEmpty()
    }

    private fun backupMatchesUpload(recPath: String, recChat: String, u: TgUpload): Boolean {
        if (recChat.isNotEmpty() && recChat != u.chatId) return false
        if (File(recPath).name != baseName(u.fileName)) return false
        // Same name in a different folder is a different file; only reject when both folders are known.
        val rel = relParent(recPath)
        return u.folderPath.isBlank() || rel.isBlank() || rel == u.folderPath
    }

    /**
     * Removes the local traces of uploads that are already gone from Telegram: the upload row, the matching
     * backup-history record (so a later backup re-uploads the file) and the cached "open with" copy.
     */
    suspend fun removeLocal(ctx: Context?, sl: ServiceLocator, uploads: List<TgUpload>) {
        if (uploads.isEmpty()) return
        val records = sl.db.backupDao().all()
        for (u in uploads) {
            records.filter { backupMatchesUpload(it.path, it.chatId, u) }
                .forEach { sl.db.backupDao().deleteRecord(it.fp, it.chatId) }
            if (ctx != null) {
                val openDir = File(ctx.cacheDir, "open")
                File(openDir, u.fileName.substringAfterLast('/')).delete()
                File(openDir, baseName(u.fileName).substringAfterLast('/')).delete()
            }
        }
        sl.db.tgDao().deleteIds(uploads.map { it.id })
    }

    /**
     * Bulk delete from Telegram, one message at a time (parallel deletes invite flood waits). A local row is
     * removed only after Telegram confirmed that message is deleted; failures stay listed and are reported.
     * Returns (deleted uploads, failure messages).
     */
    suspend fun deleteUploads(
        ctx: Context?, sl: ServiceLocator, uploads: List<TgUpload>
    ): Pair<List<TgUpload>, List<String>> {
        val done = ArrayList<TgUpload>()
        val errors = ArrayList<String>()
        for (u in uploads) {
            val r = sl.telegram.deleteMessage(u.chatId, u.messageId)
            if (r.isSuccess) {
                done += u
                // Clean this row immediately so cancelling/navigating away cannot strand it.
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { removeLocal(ctx, sl, listOf(u)) }
            } else errors += "${u.fileName}: ${r.exceptionOrNull()?.message ?: "delete failed"}"
        }
        return done to errors
    }

    /** Reconciles one channel ([chat] = settings key, "" = the channel selected in settings). */
    suspend fun syncChat(sl: ServiceLocator, chat: String = ""): kotlin.Result<Counts> = lock.withLock {
        runCatching {
            if (sl.settings.tgMode.first() != "tdlib") {
                throw IOException(
                    "Bot API cannot read the channel, so deleted files cannot be detected. " +
                        "Switch to TDLib in Settings to refresh from Telegram."
                )
            }
            val key = com.dparadox.vaultx.data.chatKey(chat.ifBlank { sl.settings.tgChat.first() })
            // Throws on any read failure: in that case nothing below runs and nothing is deleted.
            val remote = sl.telegram.listRemote(chat).getOrThrow()
                .filterNot { it.fileName.startsWith("vaultx_upload_db_") && it.fileName.endsWith(".json") }
                .distinctBy { plainMsg(it.messageId) }
            val dao = sl.db.tgDao()
            val local = dao.listFor(key)
            val remoteMsgs = remote.map { plainMsg(it.messageId) }.toSet()
            val localMsgs = local.map { plainMsg(it.messageId) }.toMutableSet()

            var added = 0
            for (r in remote) {
                if (plainMsg(r.messageId) in localMsgs) continue
                dao.insert(
                    TgUpload(
                        chatId = key, messageId = r.messageId, fileId = r.fileId, fileName = r.fileName,
                        fileSize = r.fileSize, folderPath = r.folderPath, uploadedAt = r.date
                    )
                )
                localMsgs += plainMsg(r.messageId)
                added++
            }

            // Stale: known locally, but the message is no longer in the channel.
            val stale = local.filter { plainMsg(it.messageId) !in remoteMsgs }
            if (stale.isNotEmpty()) dao.deleteIds(stale.map { it.id })

            // Backup history has no message id, so it is matched by file name (parts / .vxenc names of the
            // same file count as that file). A record is stale when nothing in the channel can be that file,
            // or when the exact upload it came from vanished and no identical copy remains.
            val remoteNames = remote.map { it.fileName }
            val remoteNameFolder = remote.map { it.fileName to it.folderPath }.toSet()
            fun plausible(name: String): Boolean = remoteNames.any {
                it == name || it == name + VxCrypt.EXT ||
                    it.startsWith("$name.part") || it.startsWith(name + VxCrypt.EXT + ".part")
            }
            // Legacy records (chatId "") count for every channel; only judge them when there is one channel.
            val singleChannel = sl.db.targetDao().list().size <= 1
            var backupRemoved = 0
            for (rec in sl.db.backupDao().all()) {
                if (rec.chatId != key && !(rec.chatId.isEmpty() && singleChannel)) continue
                val name = File(rec.path).name
                val vanished = stale.any { u ->
                    backupMatchesUpload(rec.path, rec.chatId, u) &&
                        (u.fileName to u.folderPath) !in remoteNameFolder
                }
                if (vanished || !plausible(name)) {
                    sl.db.backupDao().deleteRecord(rec.fp, rec.chatId)
                    backupRemoved++
                }
            }
            Counts(added = added, removed = stale.size, backupRemoved = backupRemoved, chats = 1)
        }
    }

    /** Reconciles every selected channel (Backup section / background refresh). One bad channel does not stop the rest. */
    suspend fun syncAll(sl: ServiceLocator): kotlin.Result<Counts> {
        BackupTargets.ensureSeeded(sl)
        val targets = sl.db.targetDao().list()
        if (targets.isEmpty()) return syncChat(sl, "")
        var total = Counts()
        for (t in targets) {
            syncChat(sl, t.chatId)
                .onSuccess { total += it }
                .onFailure { total += Counts(errors = listOf("${t.title}: ${it.message ?: "refresh failed"}")) }
        }
        return if (total.chats == 0 && total.errors.isNotEmpty()) {
            kotlin.Result.failure(IOException(total.errors.joinToString("; ")))
        } else {
            kotlin.Result.success(total)
        }
    }
}

/**
 * Background refresh every 15 minutes (the shortest WorkManager periodic interval): keeps the Cloud and
 * Backup lists matching Telegram even when files are deleted in Telegram while the app is closed.
 * Scheduling is (re-)armed from the Cloud tab and after channel selection changes; KEEP means re-opening
 * the Cloud tab does not push the next run back.
 */
object CloudRefreshScheduler {
    private const val PERIODIC = "cloud_refresh_periodic"

    suspend fun apply(ctx: Context, s: Settings) {
        val req = PeriodicWorkRequestBuilder<CloudRefreshWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(ctx)
            .enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, req)
    }
}

class CloudRefreshWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        val sl = (applicationContext as VaultXApp).sl
        // Bot mode cannot read channels and a logged-out TDLib cannot either: skip quietly, the next
        // 15-minute run tries again. Never delete anything on a failed read (see TelegramReconcile).
        if (sl.settings.tgMode.first() == "tdlib") {
            val r = runCatching { TelegramReconcile.syncAll(sl) }.getOrNull()
            if (r == null || r.isFailure) return Result.retry()
        }
        return Result.success()
    }
}
