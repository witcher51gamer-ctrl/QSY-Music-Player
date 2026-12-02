package com.qsy.musicplayer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaPlayer
import android.media.audiofx.BassBoost
import android.media.audiofx.EnvironmentalReverb
import android.media.audiofx.Equalizer
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import java.util.Locale

class PlaybackService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): PlaybackService = this@PlaybackService
    }

    interface Listener {
        fun onTrackChanged(track: MediaItemTrack?, index: Int)
        fun onPlaybackStateChanged(isPlaying: Boolean)
        fun onTrackCompleted()
        fun onError(message: String)
    }

    companion object {
        const val CHANNEL_ID = "qsy_music_playback_channel"
        const val NOTIFICATION_ID = 1001

        const val ACTION_PLAY_PAUSE = "com.qsy.musicplayer.ACTION_PLAY_PAUSE"
        const val ACTION_NEXT = "com.qsy.musicplayer.ACTION_NEXT"
        const val ACTION_PREV = "com.qsy.musicplayer.ACTION_PREV"
        const val ACTION_STOP = "com.qsy.musicplayer.ACTION_STOP"
    }

    private val binder = LocalBinder()
    private var listener: Listener? = null

    private var mediaPlayer: MediaPlayer? = null
    private var bassBoost: BassBoost? = null
    private var reverb: EnvironmentalReverb? = null
    private var equalizer: Equalizer? = null

    var currentTrack: MediaItemTrack? = null
        private set
    var currentIndex: Int = -1
        private set
    var currentCover: Bitmap? = null
        private set

    var speed: Float = 1.0f
        private set
    var depthProgress: Int = 0
        private set
    var eqPresetIndex: Int = 0
        private set
    var eqPresetName: String = "عادي"
        private set
    var isLoopingTrack: Boolean = false
        private set

    fun setListener(l: Listener?) {
        listener = l
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY_PAUSE -> togglePlayPause()
            ACTION_NEXT -> listener?.onTrackCompleted()
            ACTION_PREV -> {
                if (currentPositionMs() > 3000) {
                    seekTo(0)
                } else {
                    listener?.onTrackCompleted()
                }
            }
            ACTION_STOP -> stopPlaybackAndService()
        }
        return START_NOT_STICKY
    }

    fun playTrack(
        track: MediaItemTrack,
        index: Int,
        cover: Bitmap?,
        startPositionMs: Int = 0
    ) {
        currentTrack = track
        currentIndex = index
        currentCover = cover

        try {
            releaseEffects()
            mediaPlayer?.release()
            mediaPlayer = null

            val mp = MediaPlayer().apply {
                setDataSource(applicationContext, track.uri)
                prepare()
                isLooping = isLoopingTrack
                if (startPositionMs > 0 && startPositionMs < duration) {
                    seekTo(startPositionMs)
                }
                setupEffects(audioSessionId)
                applySpeedInternal(this, speed)
                start()
                setOnCompletionListener {
                    listener?.onPlaybackStateChanged(false)
                    if (!isLoopingTrack) {
                        listener?.onTrackCompleted()
                    }
                }
            }

            mediaPlayer = mp
            startForegroundSafely(buildNotification())
            listener?.onTrackChanged(track, index)
            listener?.onPlaybackStateChanged(true)
        } catch (_: Exception) {
            listener?.onError("تعذر تشغيل هذا الملف")
        }
    }

    fun togglePlayPause() {
        val mp = mediaPlayer ?: return
        try {
            if (mp.isPlaying) {
                mp.pause()
                listener?.onPlaybackStateChanged(false)
                updateNotificationSafely()
            } else {
                applySpeedInternal(mp, speed)
                mp.start()
                listener?.onPlaybackStateChanged(true)
                startForegroundSafely(buildNotification())
            }
        } catch (_: Exception) {
        }
    }

    fun pausePlayback() {
        try {
            mediaPlayer?.let {
                if (it.isPlaying) {
                    it.pause()
                    listener?.onPlaybackStateChanged(false)
                    updateNotificationSafely()
                }
            }
        } catch (_: Exception) {
        }
    }

    fun isPlaying(): Boolean {
        return try {
            mediaPlayer?.isPlaying == true
        } catch (_: Exception) {
            false
        }
    }

    fun currentPositionMs(): Int {
        return try {
            mediaPlayer?.currentPosition ?: 0
        } catch (_: Exception) {
            0
        }
    }

    fun durationMs(): Int {
        return try {
            (mediaPlayer?.duration ?: 0).coerceAtLeast(1)
        } catch (_: Exception) {
            1
        }
    }

    fun seekTo(posMs: Int) {
        try {
            mediaPlayer?.seekTo(posMs.coerceAtLeast(0))
        } catch (_: Exception) {
        }
    }

    fun seekBy(deltaMs: Int) {
        val mp = mediaPlayer ?: return
        try {
            val target = (mp.currentPosition + deltaMs).coerceIn(0, mp.duration.coerceAtLeast(0))
            mp.seekTo(target)
        } catch (_: Exception) {
        }
    }

    fun setLoopingTrack(loop: Boolean) {
        isLoopingTrack = loop
        try {
            mediaPlayer?.isLooping = loop
        } catch (_: Exception) {
        }
    }

    fun setPlaybackSpeed(newSpeed: Float) {
        speed = newSpeed.coerceIn(0.5f, 2.0f)
        mediaPlayer?.let { applySpeedInternal(it, speed) }
    }

    private fun applySpeedInternal(mp: MediaPlayer, targetSpeed: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val wasPlaying = mp.isPlaying
                val params = mp.playbackParams
                params.speed = targetSpeed
                mp.playbackParams = params
                if (!wasPlaying) {
                    mp.pause()
                }
            } catch (_: Exception) {
            }
        }
    }

    fun setSoundDepth(progress: Int) {
        depthProgress = progress.coerceIn(0, 1000)
        applySoundDepthInternal()
    }

    fun cycleEqPreset(): String {
        val eq = equalizer
        if (eq == null) {
            eqPresetIndex = (eqPresetIndex + 1) % 3
            eqPresetName = when (eqPresetIndex) {
                0 -> "عادي"
                1 -> "بيس"
                else -> "صوت نقي"
            }
            return eqPresetName
        }

        return try {
            val count = eq.numberOfPresets.toInt().coerceAtLeast(1)
            eqPresetIndex = (eqPresetIndex + 1) % count
            eq.usePreset(eqPresetIndex.toShort())
            eq.enabled = true
            val rawName = eq.getPresetName(eqPresetIndex.toShort()).orEmpty().trim()
            eqPresetName = if (rawName.isNotEmpty()) rawName else "وضع ${eqPresetIndex + 1}"
            eqPresetName
        } catch (_: Exception) {
            "عادي"
        }
    }

    fun applySavedEqPreset(savedIndex: Int) {
        val eq = equalizer ?: return
        try {
            val count = eq.numberOfPresets.toInt().coerceAtLeast(1)
            val idx = savedIndex.coerceIn(0, count - 1)
            eqPresetIndex = idx
            eq.usePreset(idx.toShort())
            eq.enabled = idx > 0
            val rawName = eq.getPresetName(idx.toShort()).orEmpty().trim()
            if (rawName.isNotEmpty()) {
                eqPresetName = rawName
            }
        } catch (_: Exception) {
        }
    }

    private fun setupEffects(sessionId: Int) {
        try {
            bassBoost = BassBoost(0, sessionId)
        } catch (_: Exception) {
            bassBoost = null
        }

        try {
            reverb = EnvironmentalReverb(0, sessionId)
        } catch (_: Exception) {
            reverb = null
        }

        try {
            equalizer = Equalizer(0, sessionId).apply {
                enabled = eqPresetIndex > 0
                if (numberOfPresets > 0) {
                    val safeIdx = eqPresetIndex.toInt().coerceIn(0, numberOfPresets - 1)
                    usePreset(safeIdx.toShort())
                }
            }
        } catch (_: Exception) {
            equalizer = null
        }

        applySoundDepthInternal()
    }

    private fun applySoundDepthInternal() {
        val enabled = depthProgress > 0
        try {
            bassBoost?.apply {
                this.enabled = enabled
                setStrength(depthProgress.toShort().coerceIn(0, 1000))
            }
        } catch (_: Exception) {
        }

        try {
            reverb?.apply {
                this.enabled = enabled
                val level = (-3500 + (depthProgress * 2200) / 1000).toShort()
                reverbLevel = level
                decayTime = (600 + (depthProgress * 1400) / 1000)
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseEffects() {
        try { bassBoost?.release() } catch (_: Exception) {}
        try { reverb?.release() } catch (_: Exception) {}
        try { equalizer?.release() } catch (_: Exception) {}
        bassBoost = null
        reverb = null
        equalizer = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "QSY Music Playback",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "تشغيل المقاطع والصوت في الخلفية"
                    setShowBadge(false)
                }
                manager.createNotificationChannel(channel)
            } catch (_: Exception) {
            }
        }
    }

    private fun pendingActivityIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        return PendingIntent.getActivity(this, 0, intent, flags)
    }

    private fun serviceActionIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, PlaybackService::class.java).apply {
            this.action = action
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        return PendingIntent.getService(this, requestCode, intent, flags)
    }

    private fun buildNotification(): Notification {
        val title = currentTrack?.title ?: "QSY Music"
        val sub = currentTrack?.subtitle ?: "مشغل صوتي"
        val playing = isPlaying()
        val playPauseLabel = if (playing) "إيقاف" else "تشغيل"

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(sub)
            .setContentIntent(pendingActivityIntent())
            .setOngoing(playing)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "السابق", serviceActionIntent(ACTION_PREV, 11))
            .addAction(0, playPauseLabel, serviceActionIntent(ACTION_PLAY_PAUSE, 12))
            .addAction(0, "التالي", serviceActionIntent(ACTION_NEXT, 13))

        currentCover?.let { bmp ->
            try {
                builder.setLargeIcon(bmp)
            } catch (_: Exception) {
            }
        }

        return builder.build()
    }

    private fun startForegroundSafely(notification: Notification) {
        try {
            startForeground(NOTIFICATION_ID, notification)
        } catch (_: Exception) {
            updateNotificationSafely()
        }
    }

    private fun updateNotificationSafely() {
        try {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.notify(NOTIFICATION_ID, buildNotification())
        } catch (_: Exception) {
        }
    }

    fun stopPlaybackAndService() {
        try {
            mediaPlayer?.stop()
        } catch (_: Exception) {
        }
        try {
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null
        releaseEffects()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (_: Exception) {
        }
        stopSelf()
    }

    override fun onDestroy() {
        releaseEffects()
        try {
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null
        super.onDestroy()
    }

    fun formatTime(ms: Int): String {
        val totalSec = (ms / 1000).coerceAtLeast(0)
        val mins = totalSec / 60
        val secs = totalSec % 60
        return String.format(Locale.US, "%02d:%02d", mins, secs)
    }
}
