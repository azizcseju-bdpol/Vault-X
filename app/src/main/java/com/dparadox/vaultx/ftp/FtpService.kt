package com.dparadox.vaultx.ftp

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.dparadox.vaultx.ui.MainActivity
import com.dparadox.vaultx.work.Notif
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

/** What the FTP screen shows while the server runs. */
data class FtpInfo(val addresses: List<String>, val port: Int, val user: String, val pass: String, val readOnly: Boolean)

/** Keeps the FTP server alive in the background (foreground service with a Stop button). */
class FtpService : Service() {
    private var server: FtpServer? = null
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        goForeground(notification("Starting…"))
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, FtpService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, Notif.CH_SHARE)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("Vault X FTP server")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), "Stop", stop).build())
            .build()
    }

    private fun goForeground(n: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(NOTIF_ID, n)
        } catch (_: Exception) {
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || intent == null) {
            goForeground(notification("Stopping…"))
            shutdown()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val port = intent.getIntExtra("port", 2121)
        val user = intent.getStringExtra("user").orEmpty().ifBlank { "vaultx" }
        val pass = intent.getStringExtra("pass").orEmpty()
        val hidden = intent.getBooleanExtra("hidden", false)
        val readOnly = intent.getBooleanExtra("readonly", false)

        goForeground(notification("Starting…"))
        shutdown()
        error.value = null
        try {
            val sl = (application as com.dparadox.vaultx.VaultXApp).sl
            // Files deleted over FTP go to the Vault X recycle bin instead of being lost for good.
            val s = FtpServer(Environment.getExternalStorageDirectory(), port, user, pass, hidden, readOnly) { f ->
                runCatching { kotlinx.coroutines.runBlocking { sl.trash.trash(f) } }.isSuccess
            }
            s.start()
            server = s
            grabLocks()
            val addrs = localAddresses().map { "ftp://$it:$port" }
            state.value = FtpInfo(addrs, port, user, pass, readOnly)
            goForeground(notification(addrs.firstOrNull() ?: "Running on port $port"))
        } catch (e: Exception) {
            error.value = e.message ?: "Cannot start the server"
            shutdown()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun grabLocks() {
        try {
            wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vaultx:ftp").apply {
                setReferenceCounted(false); acquire(6 * 60 * 60 * 1000L)
            }
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "vaultx:ftp").apply { setReferenceCounted(false); acquire() }
        } catch (_: Exception) {
        }
    }

    private fun shutdown() {
        runCatching { server?.stop() }
        server = null
        runCatching { if (wake?.isHeld == true) wake?.release() }
        runCatching { if (wifi?.isHeld == true) wifi?.release() }
        wake = null; wifi = null
        state.value = null
    }

    override fun onDestroy() {
        shutdown()
        super.onDestroy()
    }

    companion object {
        const val NOTIF_ID = 2004
        const val ACTION_STOP = "com.dparadox.vaultx.STOP_FTP"

        val state = MutableStateFlow<FtpInfo?>(null)
        val error = MutableStateFlow<String?>(null)
        val running: StateFlow<FtpInfo?> get() = state

        fun start(ctx: Context, port: Int, user: String, pass: String, hidden: Boolean, readOnly: Boolean) {
            val i = Intent(ctx, FtpService::class.java)
                .putExtra("port", port).putExtra("user", user).putExtra("pass", pass)
                .putExtra("hidden", hidden).putExtra("readonly", readOnly)
            ContextCompat.startForegroundService(ctx, i)
        }

        fun stop(ctx: Context) {
            runCatching { ctx.startService(Intent(ctx, FtpService::class.java).setAction(ACTION_STOP)) }
        }

        /** IPv4 addresses of this phone (Wi-Fi, hotspot, USB tethering). */
        fun localAddresses(): List<String> = runCatching {
            Collections.list(NetworkInterface.getNetworkInterfaces())
                .filter { it.isUp && !it.isLoopback }
                .flatMap { Collections.list(it.inetAddresses) }
                .filterIsInstance<Inet4Address>()
                .mapNotNull { it.hostAddress }
        }.getOrDefault(emptyList())
    }
}
