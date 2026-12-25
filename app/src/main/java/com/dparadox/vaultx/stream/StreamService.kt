package com.dparadox.vaultx.stream

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.dparadox.vaultx.VaultXApp
import com.dparadox.vaultx.work.Notif
import kotlinx.coroutines.launch

/** Keeps the app alive while a video is being streamed to a browser (so playback does not stop when the browser is in front). */
class StreamService : Service() {
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureForeground()
    }

    private var foregroundStarted = false

    private fun ensureForeground() {
        if (foregroundStarted) return
        val stop = PendingIntent.getService(
            this, 1, Intent(this, StreamService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(this, Notif.CH_SHARE)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Vault X is streaming a video")
            .setContentText("Playing from Telegram in your browser")
            .addAction(0, "Stop streaming", stop)
            .setOngoing(true).build()
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        try {
            ServiceCompat.startForeground(this, 2003, n, type)
            foregroundStarted = true
        } catch (e: Exception) {
            Log.e("VaultX", "startForeground failed: ${e.message}")
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureForeground()
        if (!foregroundStarted) { stopSelf(); return START_NOT_STICKY }
        val sl = (application as VaultXApp).sl
        if (intent?.action == ACTION_STOP) {
            sl.scope.launch { StreamServer.stopAll(applicationContext, sl) }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        if (wake == null) {
            wake = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vaultx:stream").apply { acquire(3 * 3600_000L) }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runCatching { wake?.takeIf { it.isHeld }?.release() }
        super.onDestroy()
    }

    companion object {
        private const val ACTION_STOP = "vaultx.stream.STOP"
        fun start(ctx: Context) = ContextCompat.startForegroundService(ctx, Intent(ctx, StreamService::class.java))
        fun stop(ctx: Context) {
            runCatching { ctx.startService(Intent(ctx, StreamService::class.java).setAction(ACTION_STOP)) }
        }
    }
}
