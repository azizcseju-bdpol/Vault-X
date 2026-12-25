package com.dparadox.vaultx.media

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.dparadox.vaultx.VaultXApp
import com.dparadox.vaultx.ui.MainActivity
import com.dparadox.vaultx.ui.screens.albumArt
import com.dparadox.vaultx.work.Notif
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps music playing in the background and shows the media card in the notification panel
 * (cover art, title, previous / play-pause / next / close, and a seek bar on Android 13+).
 */
class PlaybackService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var session: MediaSession? = null
    private var artJob: Job? = null
    private var artPath: String? = null
    private var art: Bitmap? = null
    private var foregroundStarted = false

    private val music get() = (application as VaultXApp).sl.music

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // Foreground immediately, before MediaSession setup: see FileOpService crash note.
        ensureForeground()
        val s = MediaSession(this, "VaultXMusic")
        s.setCallback(object : MediaSession.Callback() {
            override fun onPlay() { music.resume() }
            override fun onPause() { music.pause() }
            override fun onSkipToNext() { music.next() }
            override fun onSkipToPrevious() { music.previous() }
            override fun onSeekTo(pos: Long) { music.seekTo(pos) }
            override fun onStop() { stopAll() }
        })
        s.isActive = true
        session = s
        music.onChanged = { refresh() }
    }

    private fun ensureForeground() {
        if (foregroundStarted) return
        try {
            val n = Notification.Builder(this, Notif.CH_PLAYBACK).setSmallIcon(android.R.drawable.ic_media_play).setContentTitle("Vault X").build()
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) else startForeground(NOTIF_ID, n)
            foregroundStarted = true
        } catch (_: Exception) {
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Foreground first, whatever the action (Stop may be the first command delivered).
        ensureForeground()
        if (!foregroundStarted) { stopSelf(); return START_NOT_STICKY }
        when (intent?.action) {
            ACTION_STOP -> { stopAll(); return START_NOT_STICKY }
            ACTION_TOGGLE -> music.toggle()
            ACTION_NEXT -> music.next()
            ACTION_PREV -> music.previous()
        }
        if (music.current == null) {
            stopAll(); return START_NOT_STICKY
        }
        refresh()
        return START_NOT_STICKY
    }

    private fun stopAll() {
        music.onChanged = null
        music.stop()          // also asks to stop this service
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun action(code: Int, label: String, iconRes: Int, action: String): Notification.Action {
        val pi = PendingIntent.getService(
            this, code, Intent(this, PlaybackService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Action.Builder(Icon.createWithResource(this, iconRes), label, pi).build()
    }

    private fun refresh() {
        val cur = music.current ?: return
        val playing = music.isPlaying
        val dur = music.durationMs

        // cover art, loaded once per song
        if (artPath != cur.path) {
            artPath = cur.path; art = null
            artJob?.cancel()
            artJob = scope.launch {
                val bmp = albumArt(cur, 512)
                if (artPath == cur.path) { art = bmp; refresh() }
            }
        }

        session?.let { s ->
            val md = MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, cur.nameWithoutExtension)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "Vault X")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, dur)
            art?.let { md.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) }
            s.setMetadata(md.build())
            val actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_STOP
            s.setPlaybackState(
                PlaybackState.Builder().setActions(actions)
                    .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, music.positionMs, 1f, SystemClock.elapsedRealtime())
                    .build()
            )
        }

        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = Notification.Builder(this, Notif.CH_PLAYBACK)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(cur.nameWithoutExtension)
            .setContentText("Vault X · ${music.index + 1} of ${music.playlist.size}")
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(playing)
            .addAction(action(11, "Previous", android.R.drawable.ic_media_previous, ACTION_PREV))
            .addAction(
                if (playing) action(12, "Pause", android.R.drawable.ic_media_pause, ACTION_TOGGLE)
                else action(12, "Play", android.R.drawable.ic_media_play, ACTION_TOGGLE)
            )
            .addAction(action(13, "Next", android.R.drawable.ic_media_next, ACTION_NEXT))
            .addAction(action(14, "Close", android.R.drawable.ic_menu_close_clear_cancel, ACTION_STOP))
        val style = Notification.MediaStyle().setShowActionsInCompactView(0, 1, 2)
        session?.sessionToken?.let { style.setMediaSession(it) }
        b.setStyle(style)
        art?.let { b.setLargeIcon(it) }
        val n = b.build()

        try {
            if (!foregroundStarted) {
                val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
                if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, type) else startForeground(NOTIF_ID, n)
                foregroundStarted = true
            } else {
                getSystemService(android.app.NotificationManager::class.java).notify(NOTIF_ID, n)
            }
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        music.onChanged = null
        artJob?.cancel()
        scope.cancel()
        session?.release()
        session = null
        super.onDestroy()
    }

    companion object {
        const val NOTIF_ID = 2003
        const val ACTION_STOP = "com.dparadox.vaultx.STOP_MUSIC"
        const val ACTION_TOGGLE = "com.dparadox.vaultx.MUSIC_TOGGLE"
        const val ACTION_NEXT = "com.dparadox.vaultx.MUSIC_NEXT"
        const val ACTION_PREV = "com.dparadox.vaultx.MUSIC_PREV"

        fun start(ctx: Context) {
            try { ContextCompat.startForegroundService(ctx, Intent(ctx, PlaybackService::class.java)) } catch (_: Exception) {}
        }
        fun stop(ctx: Context) {
            // Queued stop intent, not stopService: avoids stopping before startForeground.
            runCatching { ctx.startService(Intent(ctx, PlaybackService::class.java).setAction(ACTION_STOP)) }
        }
    }
}
