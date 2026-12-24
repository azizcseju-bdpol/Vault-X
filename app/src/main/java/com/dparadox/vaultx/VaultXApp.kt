package com.dparadox.vaultx

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import androidx.room.Room
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.VideoFrameDecoder
import com.dparadox.vaultx.data.Settings
import com.dparadox.vaultx.data.db.AppDatabase
import com.dparadox.vaultx.data.db.MIGRATION_1_2
import com.dparadox.vaultx.data.db.MIGRATION_2_3
import com.dparadox.vaultx.data.db.MIGRATION_3_4
import com.dparadox.vaultx.data.db.MIGRATION_4_5
import com.dparadox.vaultx.data.files.TrashRepo
import com.dparadox.vaultx.data.telegram.TdlibClient
import com.dparadox.vaultx.data.telegram.TelegramApi
import com.dparadox.vaultx.data.telegram.TgRouter
import com.dparadox.vaultx.media.MusicPlayer
import com.dparadox.vaultx.share.ShareManager
import com.dparadox.vaultx.work.Notif
import com.dparadox.vaultx.work.TransferTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Tiny manual DI container (no Hilt/KSP surprises). */
class ServiceLocator(app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val db: AppDatabase = Room.databaseBuilder(app, AppDatabase::class.java, "vaultx.db")
        .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
        .fallbackToDestructiveMigration().build()
    /** Live upload progress (speed, time left) for the Cloud dashboard and the notification. */
    val transfers = TransferTracker()
    /** Same for restores (downloads from Telegram). */
    val restores = TransferTracker()
    val settings = Settings(app)
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.MINUTES)
        .readTimeout(15, TimeUnit.MINUTES)
        .build()
    val drive = com.dparadox.vaultx.data.drive.DriveClient(http, settings)
    val bot = TelegramApi(http, settings)
    val td = TdlibClient(app, settings)
    val telegram = TgRouter(bot, td, settings)
    val trash = TrashRepo(db.trashDao(), settings)
    val share = ShareManager(app, db, scope, settings)
    val music = MusicPlayer(app)
}

class VaultXApp : Application(), ImageLoaderFactory {
    lateinit var sl: ServiceLocator

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        sl = ServiceLocator(this)
        // Channels + folders now live in the upload database: copy the old settings once.
        sl.scope.launch(Dispatchers.IO) { runCatching { com.dparadox.vaultx.data.db.BackupTargets.ensureSeeded(sl) }; runCatching { com.dparadox.vaultx.work.CloudRefreshScheduler.apply(this@VaultXApp, sl.settings) } }
        val tdFlag = java.io.File(filesDir, "td_starting.flag")
        val tdWiped = java.io.File(filesDir, "td_wiped.flag")
        if (tdFlag.exists()) {
            tdFlag.delete()
            if (!tdWiped.exists()) {
                // TDLib aborts ("Wrong version ...") when its saved database was written by another TDLib version.
                java.io.File(filesDir, "tdlib").deleteRecursively()
                runCatching { tdWiped.writeText("1") }
                CrashLog.note(this, "TDLib crashed while starting (its saved data was incompatible). The old TDLib data was deleted: open Settings > Telegram and log in again.")
            } else {
                tdWiped.delete()
                CrashLog.note(this, "TDLib crashed again even with fresh data, so Telegram mode was switched back to Bot API.")
                sl.scope.launch(Dispatchers.IO) { runCatching { sl.settings.setTgMode("bot") } }
            }
        }
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(Notif.CH_TRANSFER, "Transfers", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(Notif.CH_SHARE, "Sharing", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(Notif.CH_PLAYBACK, "Music playback", NotificationManager.IMPORTANCE_LOW))
        }
        sl.scope.launch(Dispatchers.IO) {
            runCatching { sl.trash.autoClean() }
            runCatching { sl.db.shareDao().deactivateAll() }
        }
    }

    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this).components { add(VideoFrameDecoder.Factory()) }.crossfade(true).build()
}
