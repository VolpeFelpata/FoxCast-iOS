package com.foxcast.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock

/** Tiene vivo il processo (e il proxy) a schermo spento e mostra i comandi di riproduzione. */
class CastService : Service() {
    companion object {
        @Volatile var server: LocalCastServer? = null
    }

    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private lateinit var session: MediaSession
    private val handler = Handler(Looper.getMainLooper())
    private var lastState = ""

    private val refresh = object : Runnable {
        override fun run() {
            update()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("cast", "FoxCast", NotificationManager.IMPORTANCE_LOW)
        )
        session = MediaSession(this, "FoxCast")
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = command("toggle")
            override fun onPause() = command("toggle")
            override fun onSeekTo(pos: Long) {
                server?.sendSeekTo(pos / 1000.0)
            }
            override fun onCustomAction(action: String, extras: android.os.Bundle?) = command(action)
        })
        session.isActive = true
        startForeground(1, buildNotification(false))

        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        @Suppress("DEPRECATION")
        wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "foxcast:wifi").apply { acquire() }
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "foxcast:cpu").apply { acquire() }
        handler.post(refresh)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.action?.let { command(it) }
        return START_NOT_STICKY
    }

    private fun command(action: String) {
        val s = server ?: return
        when (action) {
            "toggle" -> s.sendTogglePlayPause()
            "rew" -> s.sendSeek(-10)
            "fwd" -> s.sendSeek(10)
            "stop" -> s.sendStop()
        }
    }

    private fun update() {
        val s = server ?: return
        val playing = !s.isStopped && !s.isPaused
        val position = (s.currentTime * 1000).toLong()
        val duration = (s.duration * 1000).toLong()

        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "FoxCast")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "In riproduzione sull'altro dispositivo")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, if (duration > 0) duration else -1L)
                .build()
        )
        var actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE
        if (duration > 0) actions = actions or PlaybackState.ACTION_SEEK_TO
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(actions)
                .addCustomAction("rew", "-10s", android.R.drawable.ic_media_rew)
                .addCustomAction("fwd", "+10s", android.R.drawable.ic_media_ff)
                .setState(
                    if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    position, if (playing) 1f else 0f, SystemClock.elapsedRealtime()
                )
                .build()
        )
        // La notifica va ripubblicata solo quando cambia l'icona play/pausa
        val state = "$playing"
        if (state != lastState) {
            lastState = state
            getSystemService(NotificationManager::class.java).notify(1, buildNotification(playing))
        }
    }

    @Suppress("DEPRECATION")
    private fun button(icon: Int, label: String, action: String): Notification.Action {
        val intent = PendingIntent.getService(
            this, action.hashCode(),
            Intent(this, CastService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Action.Builder(icon, label, intent).build()
    }

    private fun buildNotification(playing: Boolean): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, "cast")
            .setContentTitle("FoxCast attivo")
            .setContentText("Il telefono sta servendo il player")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .addAction(button(android.R.drawable.ic_media_rew, "-10s", "rew"))
            .addAction(
                button(
                    if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                    if (playing) "Pausa" else "Play", "toggle"
                )
            )
            .addAction(button(android.R.drawable.ic_media_ff, "+10s", "fwd"))
            .addAction(button(android.R.drawable.ic_menu_close_clear_cancel, "Stop", "stop"))
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacks(refresh)
        session.release()
        wifiLock?.let { if (it.isHeld) it.release() }
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }
}
