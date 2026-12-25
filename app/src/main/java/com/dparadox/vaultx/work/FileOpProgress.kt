package com.dparadox.vaultx.work

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.dparadox.vaultx.data.files.FileOps
import com.dparadox.vaultx.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * CX-style progress notification for copy / cut-move / delete / compress / extract.
 *
 * [run] registers the operation, starts [FileOpService] as a foreground service (dataSync, the
 * type already declared for transfers) so the work survives the app being backgrounded, and hands
 * the block a [Reporter]. The block passes that reporter into FileOps / ZipTools / TrashRepo,
 * which report bytes (or items, for permanent delete) as they go. The notification shows a real
 * progress bar, the current file name and a Cancel action; Cancel flips a flag that the next
 * report turns into [FileOps.OpCancelled], which unwinds the operation and removes any
 * half-written file. When the block finishes, the ongoing notification is replaced by a
 * completion / failure / cancelled notification the user can dismiss.
 *
 * Several operations can run at once (for example Files and Library): each gets its own id, the
 * foreground notification shows the most recently started one, and each still posts its own
 * completion notification. The service stops when no operation is left.
 */
object FileOpProgress {

    internal class Op(val id: Int, val title: String) {
        @Volatile var done: Long = 0L
        @Volatile var total: Long = 0L
        @Volatile var name: String = ""
        val cancelled = AtomicBoolean(false)
        val startedAt: Long = System.currentTimeMillis()
        @Volatile var lastNotifyAt: Long = 0L
        @Volatile var lastPercent: Int = -1
    }

    private val nextId = AtomicInteger(1)
    internal val active = ConcurrentHashMap<Int, Op>()

    /** The operation the foreground notification currently shows: the newest one still running. */
    internal fun current(): Op? = active.values.maxByOrNull { it.id }

    /**
     * Progress sink handed to the operation. Also a [FileOps.Progress], so it can be passed
     * straight into FileOps.copyTo / moveTo / compress / extract, ZipTools and TrashRepo.
     */
    class Reporter internal constructor(private val ctx: Context, private val op: Op) : FileOps.Progress {
        override fun report(done: Long, total: Long, name: String) {
            // A completion report (done >= total) must never turn finished work into a
            // cancellation: the file is already moved/copied/deleted, and throwing here would
            // skip the caller's bookkeeping (e.g. the recycle-bin row) and orphan the result.
            // Cancel still stops anything not yet complete, and check() stops between items.
            if (op.cancelled.get() && !(total > 0 && done >= total)) throw FileOps.OpCancelled()
            op.done = done
            op.total = total
            if (name.isNotBlank()) op.name = name
            // Throttle shade updates: at most ~4 per second, and only when the percent moved.
            val percent = if (total > 0) ((done * 100) / total).toInt().coerceIn(0, 100) else -1
            val now = System.currentTimeMillis()
            if (now - op.lastNotifyAt >= 250L && (percent != op.lastPercent || total <= 0)) {
                op.lastNotifyAt = now
                op.lastPercent = percent
                if (current()?.id == op.id) notifyProgress(ctx, op)
            }
        }

        /** Throws [FileOps.OpCancelled] if Cancel was tapped; call between items of a batch. */
        fun check(name: String = "") {
            if (op.cancelled.get()) throw FileOps.OpCancelled()
            report(op.done, op.total, name)
        }

        /**
         * Maps a sub-operation's own done/total onto the slice [base, base + span) of this
         * operation's [parentTotal], so a batch (paste into several folders, delete many items)
         * still shows one smooth bar. The sub-operation's file name is passed through.
         */
        fun sub(base: Long, span: Long, parentTotal: Long): FileOps.Progress = FileOps.Progress { d, t, n ->
            if (t > 0) report(base + (span * (d.toDouble() / t)).toLong(), parentTotal, n)
            else report(base, parentTotal, n)
        }
    }

    /**
     * Runs [block] with a progress notification titled [title] (for example "Copying").
     * Blocking: call it from a background thread / Dispatchers.IO, like the operations themselves.
     * [doneTitle] is the completion notification title; failures and cancels are titled from
     * [title] automatically. The block's result or exception is passed through unchanged.
     */
    fun <T> run(ctx: Context, title: String, doneTitle: String = "$title done", block: (Reporter) -> T): T {
        val app = ctx.applicationContext
        val op = Op(nextId.getAndIncrement(), title)
        active[op.id] = op
        FileOpService.start(app)
        notifyProgress(app, op)
        try {
            val result = block(Reporter(app, op))
            finish(app, op, doneTitle, op.name, success = true)
            return result
        } catch (e: FileOps.OpCancelled) {
            finish(app, op, "$title cancelled", op.name, success = false)
            throw e
        } catch (e: Exception) {
            finish(app, op, "$title failed", e.message ?: op.name, success = false)
            throw e
        } finally {
            active.remove(op.id)
            if (active.isEmpty()) FileOpService.stop(app)
            else current()?.let { notifyProgress(app, it) }
        }
    }

    internal fun cancel(id: Int) {
        active[id]?.cancelled?.set(true)
    }

    private fun finish(ctx: Context, op: Op, title: String, text: String, success: Boolean) {
        // A blink-and-miss-it operation does not need a completion card left in the shade;
        // failures and cancels are always reported.
        if (success && System.currentTimeMillis() - op.startedAt < 1_500L) return
        val open = PendingIntent.getActivity(
            ctx, op.id, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(ctx, Notif.CH_TRANSFER)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()
        runCatching {
            ctx.getSystemService(NotificationManager::class.java).notify(COMPLETION_BASE + (op.id % 100), n)
        }
    }

    internal fun progressNotification(ctx: Context, op: Op): Notification {
        val percent = if (op.total > 0) ((op.done * 100) / op.total).toInt().coerceIn(0, 100) else 0
        val cancel = PendingIntent.getService(
            ctx, op.id,
            Intent(ctx, FileOpService::class.java).setAction(FileOpService.ACTION_CANCEL)
                .putExtra(FileOpService.EXTRA_OP_ID, op.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val detail = when {
            op.total > 0 && op.name.isNotBlank() ->
                "${op.name}\n${FileOps.formatSize(op.done)} of ${FileOps.formatSize(op.total)}"
            op.name.isNotBlank() -> op.name
            else -> "Preparing…"
        }
        return NotificationCompat.Builder(ctx, Notif.CH_TRANSFER)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(if (op.total > 0) "${op.title} · $percent%" else op.title)
            .setContentText(detail.substringBefore('\n'))
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setProgress(100, percent, op.total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancel)
            .build()
    }

    internal fun notifyProgress(ctx: Context, op: Op) {
        // Never resurrect the progress card after the operation finished.
        if (!active.containsKey(op.id)) return
        runCatching {
            ctx.getSystemService(NotificationManager::class.java)
                .notify(FileOpService.NOTIF_ID, progressNotification(ctx, op))
        }
    }

    private const val COMPLETION_BASE = 2200
}

/** Foreground service that keeps file operations alive in the background and shows their bar. */
class FileOpService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var ticker: Job? = null
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // Foreground IMMEDIATELY, before anything else. A fast delete can finish (and ask to
        // stop) before the main looper even delivers onStartCommand; if startForeground has
        // not run by then Android kills the app with
        // ForegroundServiceDidNotStartInTimeException. onCreate is the earliest safe point.
        ensureForeground()
    }

    private fun ensureForeground() {
        if (started) return
        // Channel must exist before startForeground on Android 8+ (Application creates it too,
        // this is belt-and-braces for a process started straight into this service).
        if (Build.VERSION.SDK_INT >= 26) {
            runCatching {
                getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                    android.app.NotificationChannel(Notif.CH_TRANSFER, "Transfers", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
        val op = FileOpProgress.current()
        val notification = if (op != null) FileOpProgress.progressNotification(this, op)
        else NotificationCompat.Builder(this, Notif.CH_TRANSFER)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Vault X").setContentText("Working…").setOngoing(true).build()
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else startForeground(NOTIF_ID, notification)
            started = true
        } catch (_: Exception) {
            // FGS start not allowed / type rejected: leave started=false so onStartCommand
            // retries once, then stops instead of lingering until the system timeout crash.
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // FIRST, whatever the action: a Cancel/Stop intent can be the first command delivered
        // after startForegroundService, and returning without startForeground is exactly the
        // DidNotStartInTime crash.
        ensureForeground()
        if (!started) { stopSelf(); return START_NOT_STICKY }
        if (intent?.action == ACTION_CANCEL) {
            FileOpProgress.cancel(intent.getIntExtra(EXTRA_OP_ID, -1))
            if (FileOpProgress.active.isEmpty()) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP_IF_IDLE) {
            if (FileOpProgress.active.isEmpty()) {
                ticker?.cancel()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return START_NOT_STICKY
        }
        val op = FileOpProgress.current()
        if (op == null) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                val cur = FileOpProgress.current()
                if (cur == null) break
                FileOpProgress.notifyProgress(this@FileOpService, cur)
                delay(500)
            }
            if (FileOpProgress.active.isEmpty()) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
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
        const val NOTIF_ID = 2006
        const val ACTION_CANCEL = "com.dparadox.vaultx.CANCEL_FILE_OP"
        const val ACTION_STOP_IF_IDLE = "com.dparadox.vaultx.STOP_FILE_OP_IF_IDLE"
        const val EXTRA_OP_ID = "op_id"

        fun start(ctx: Context) {
            runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, FileOpService::class.java)) }
        }

        fun stop(ctx: Context) {
            // NEVER stopService() here: a fast operation (small delete) finishes before the
            // service start is delivered, and stopping a startForegroundService that has not
            // called startForeground yet is the DidNotStartInTime crash. Queue a stop intent
            // instead: intents are delivered in order, so the service foregrounds first, then
            // this stops it if still idle. If startService is rejected (background), the
            // ticker in the service stops it once no operation is active.
            runCatching {
                ctx.startService(Intent(ctx, FileOpService::class.java).setAction(ACTION_STOP_IF_IDLE))
            }
        }
    }
}
