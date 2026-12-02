package com.qsy.musicplayer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.audiofx.BassBoost
import android.media.audiofx.EnvironmentalReverb
import android.media.audiofx.Equalizer
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

class PlaybackService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): PlaybackService = this@PlaybackService
    }

    private val binder = LocalBinder()
    private var mediaPlayer: MediaPlayer? = null

    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var reverb: EnvironmentalReverb? = null

    private var currentTitle: String = "QSY Music"
    private var currentArtist: String = "ملف صوتي"
    private var currentUriString: String? = null
    private var currentCoverBitmap: Bitmap? = null

    private var speed: Float = 1.0f
    private var eqPresetIndex: Int = 0
    private var depthStrength: Int = 0
    private var isForegroundStarted: Boolean = false

    companion object {
        const val CHANNEL_ID = "qsy_music_playback_channel"
        const val NOTIFICATION_ID = 1001

        const val ACTION_PLAY_PAUSE = "com.qsy.musicplayer.ACTION_PLAY_PAUSE"
        const val ACTION_NEXT = "com.qsy.musicplayer.ACTION_NEXT"
        const val ACTION_PREV = "com.qsy.musicplayer.ACTION_PREV"
        const val ACTION_STOP_DISMISS = "com.qsy.musicplayer.ACTION_STOP_DISMISS"
    }

    var onStateChanged: (() -> Unit)? = null
    var onTrackEnded: (() -> Unit)? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY_PAUSE -> {
                if (isPlaying()) pausePlayback() else resumePlayback()
            }
            ACTION_NEXT -> {
                sendBroadcast(Intent(ACTION_NEXT).setPackage(packageName))
            }
            ACTION_PREV -> {
                sendBroadcast(Intent(ACTION_PREV).setPackage(packageName))
            }
            ACTION_STOP_DISMISS -> {
                stopAndDismissNotification()
            }
        }
        return START_NOT_STICKY
    }

    fun playUri(
        context: Context,
        uriString: String,
        title: String,
        artist: String = "ملف صوتي",
        cover: Bitmap? = null
    ) {
        currentUriString = uriString
        currentTitle = title.ifBlank { "مقطع صوتي" }
        currentArtist = artist.ifBlank { "ملف صوتي" }
        currentCoverBitmap = cover

        releasePlayerOnly()

        try {
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                setDataSource(context, Uri.parse(uriString))
                setOnPreparedListener { player ->
                    setupAudioEffects(player.audioSessionId)
                    applyPlaybackSpeed(speed)
                    player.start()
                    showOrUpdateNotification()
                    onStateChanged?.invoke()
                }
                setOnCompletionListener {
                    showOrUpdateNotification()
                    onStateChanged?.invoke()
                    onTrackEnded?.invoke()
                }
                setOnErrorListener { _, _, _ ->
                    showOrUpdateNotification()
                    onStateChanged?.invoke()
                    true
                }
                prepareAsync()
            }
            mediaPlayer = mp
        } catch (_: Exception) {
            onStateChanged?.invoke()
        }
    }

    fun resumePlayback() {
        val mp = mediaPlayer ?: return
        try {
            if (!mp.isPlaying) {
                applyPlaybackSpeed(speed)
                mp.start()
                showOrUpdateNotification()
                onStateChanged?.invoke()
            }
        } catch (_: Exception) {
        }
    }

    fun pausePlayback() {
        val mp = mediaPlayer ?: return
        try {
            if (mp.isPlaying) {
                mp.pause()
                showOrUpdateNotification()
                onStateChanged?.invoke()
            }
        } catch (_: Exception) {
        }
    }

    fun stopAndDismissNotification() {
        try {
            mediaPlayer?.let {
                if (it.isPlaying) it.stop()
            }
        } catch (_: Exception) {
        }
        releasePlayerOnly()
        releaseEffects()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        isForegroundStarted = false

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(NOTIFICATION_ID)
        onStateChanged?.invoke()
        stopSelf()
    }

    fun isPlaying(): Boolean {
        return try {
            mediaPlayer?.isPlaying == true
        } catch (_: Exception) {
            false
        }
    }

    fun getCurrentPosition(): Int {
        return try {
            mediaPlayer?.currentPosition ?: 0
        } catch (_: Exception) {
            0
        }
    }

    fun getDuration(): Int {
        return try {
            mediaPlayer?.duration ?: 0
        } catch (_: Exception) {
            0
        }
    }

    fun seekTo(positionMs: Int) {
        try {
            mediaPlayer?.seekTo(positionMs.coerceAtLeast(0))
            onStateChanged?.invoke()
        } catch (_: Exception) {
        }
    }

    fun setPlaybackSpeed(newSpeed: Float) {
        speed = newSpeed.coerceIn(0.5f, 2.0f)
        applyPlaybackSpeed(speed)
    }

    fun getPlaybackSpeed(): Float = speed

    private fun applyPlaybackSpeed(targetSpeed: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val mp = mediaPlayer ?: return
                val wasPlaying = mp.isPlaying
                val params = mp.playbackParams.apply {
                    pitch = 1.0f
                    setSpeed(targetSpeed)
                }
                mp.playbackParams = params
                if (!wasPlaying && mp.isPlaying) {
                    mp.pause()
                }
            } catch (_: Exception) {
            }
        }
    }

    fun setEqPreset(presetIndex: Int) {
        eqPresetIndex = presetIndex
        try {
            equalizer?.let { eq ->
                val numPresets = eq.numberOfPresets.toInt()
                if (numPresets > 0) {
                    val safeIndex = presetIndex.mod(numPresets)
                    eq.usePreset(safeIndex.toShort())
                }
            }
        } catch (_: Exception) {
        }
    }

    fun getEqPresetName(): String {
        return try {
            val eq = equalizer ?: return "عادي"
            if (eq.numberOfPresets > 0) {
                val idx = eqPresetIndex.mod(eq.numberOfPresets.toInt()).toShort()
                eq.getPresetName(idx) ?: "عادي"
            } else {
                "عادي"
            }
        } catch (_: Exception) {
            "عادي"
        }
    }

    fun setDepth(strength0To1000: Int) {
        depthStrength = strength0To1000.coerceIn(0, 1000)
        try {
            bassBoost?.let { bb ->
                if (bb.strengthSupported) {
                    bb.setStrength(depthStrength.toShort())
                }
            }
            reverb?.let { rv ->
                val decay = ((depthStrength / 1000f) * 2400f).toInt().coerceIn(0, Short.MAX_VALUE.toInt())
                val room = ((depthStrength / 1000f) * -1200f).toInt().coerceIn(Short.MIN_VALUE.toInt(), 0)
                rv.decayTime = decay.toShort()
                rv.roomLevel = room.toShort()
            }
        } catch (_: Exception) {
        }
    }

    fun getDepth(): Int = depthStrength

    private fun setupAudioEffects(audioSessionId: Int) {
        releaseEffects()
        if (audioSessionId == 0) return

        try {
            equalizer = Equalizer(0, audioSessionId).apply {
                enabled = true
            }
            setEqPreset(eqPresetIndex)
        } catch (_: Exception) {
        }

        try {
            bassBoost = BassBoost(0, audioSessionId).apply {
                enabled = true
            }
        } catch (_: Exception) {
        }

        try {
            reverb = EnvironmentalReverb(0, audioSessionId).apply {
                enabled = true
            }
        } catch (_: Exception) {
        }

        setDepth(depthStrength)
    }

    private fun releaseEffects() {
        try {
            equalizer?.release()
        } catch (_: Exception) {
        }
        equalizer = null

        try {
            bassBoost?.release()
        } catch (_: Exception) {
        }
        bassBoost = null

        try {
            reverb?.release()
        } catch (_: Exception) {
        }
        reverb = null
    }

    private fun releasePlayerOnly() {
        try {
            mediaPlayer?.reset()
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null
    }

    private fun showOrUpdateNotification() {
        val notification = buildNotification()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        if (isPlaying()) {
            if (!isForegroundStarted) {
                startForeground(NOTIFICATION_ID, notification)
                isForegroundStarted = true
            } else {
                nm.notify(NOTIFICATION_ID, notification)
            }
        } else {
            if (isForegroundStarted) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    stopForeground(STOP_FOREGROUND_DETACH)
                } else {
                    @Suppress("DEPRECATION")
                    stopForeground(false)
                }
                isForegroundStarted = false
            }
            nm.notify(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val prevPendingIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, PlaybackService::class.java).setAction(ACTION_PREV),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val playPausePendingIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, PlaybackService::class.java).setAction(ACTION_PLAY_PAUSE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val nextPendingIntent = PendingIntent.getService(
            this,
            3,
            Intent(this, PlaybackService::class.java).setAction(ACTION_NEXT),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopDismissPendingIntent = PendingIntent.getService(
            this,
            4,
            Intent(this, PlaybackService::class.java).setAction(ACTION_STOP_DISMISS),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val playPauseLabel = if (isPlaying()) "❚❚ إيقاف" else "▶ تشغيل"
        val smallIconRes = resources.getIdentifier("ic_launcher", "mipmap", packageName)
            .takeIf { it != 0 } ?: android.R.drawable.ic_media_play

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(currentTitle)
            .setContentText(currentArtist)
            .setSmallIcon(smallIconRes)
            .setContentIntent(contentPendingIntent)
            .setDeleteIntent(stopDismissPendingIntent)
            .setOngoing(isPlaying())
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(android.R.drawable.ic_media_previous, "السابق", prevPendingIntent)
            .addAction(
                if (isPlaying()) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                playPauseLabel,
                playPausePendingIntent
            )
            .addAction(android.R.drawable.ic_media_next, "التالي", nextPendingIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "إغلاق ×", stopDismissPendingIntent)

        currentCoverBitmap?.let { builder.setLargeIcon(it) }

        return builder.build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "تشغيل الموسيقى QSY",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "عناصر تحكم الصوت في الخلفية وشاشة القفل"
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (!isPlaying()) {
            stopAndDismissNotification()
        }
    }

    override fun onDestroy() {
        stopAndDismissNotification()
        super.onDestroy()
    }
}
