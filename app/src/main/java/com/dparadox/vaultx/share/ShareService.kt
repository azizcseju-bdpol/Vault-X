package com.dparadox.vaultx.share

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.dparadox.vaultx.VaultXApp
import com.dparadox.vaultx.work.Notif

/**
 * Keeps the process alive while any share link / tunnel is active:
 * foreground service (no 6h timeout: specialUse on Android 14+), CPU wake lock and Wi-Fi lock.
 */
class ShareService : Service() {
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureForeground()
    }

    private var foregroundStarted = false

    private fun ensureForeground() {
        if (foregroundStarted) return
        val stop = PendingIntent.getService(
            this, 0, Intent(this, ShareService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(this, Notif.CH_SHARE)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("Vault X is sharing files")
            .setContentText("Links stay online in the background")
            .addAction(0, "Stop sharing", stop)
            .setOngoing(true).build()
        val type = when {
            Build.VERSION.SDK_INT >= 34 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            Build.VERSION.SDK_INT >= 29 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            else -> 0
        }
        try {
            ServiceCompat.startForeground(this, 2002, n, type)
            foregroundStarted = true
        } catch (e: Exception) {
            Log.e("VaultX", "startForeground failed: ${e.message}")
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Foreground first, whatever the action (Stop may be the first command delivered).
        ensureForeground()
        if (!foregroundStarted) { stopSelf(); return START_NOT_STICKY }
        if (intent?.action == ACTION_STOP) {
            (application as VaultXApp).sl.share.killAll()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        acquireLocks()
        return START_NOT_STICKY
    }

    private fun acquireLocks() {
        if (wake == null) {
            wake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vaultx:share").apply { setReferenceCounted(false); acquire() }
        }
        if (wifi == null) {
            val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else @Suppress("DEPRECATION") WifiManager.WIFI_MODE_FULL_HIGH_PERF
            wifi = applicationContext.getSystemService(WifiManager::class.java)
                ?.createWifiLock(mode, "vaultx:share")?.apply { setReferenceCounted(false); acquire() }
        }
    }

    override fun onDestroy() {
        runCatching { wake?.takeIf { it.isHeld }?.release() }
        runCatching { wifi?.takeIf { it.isHeld }?.release() }
        wake = null; wifi = null
        (application as VaultXApp).sl.share.killAll()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.dparadox.vaultx.STOP_SHARING"
        fun sync(ctx: Context, on: Boolean) {
            val i = Intent(ctx, ShareService::class.java)
            if (on) ContextCompat.startForegroundService(ctx, i)
            else runCatching { ctx.startService(i.setAction(ACTION_STOP)) } // queued stop, not stopService
        }
    }
}
