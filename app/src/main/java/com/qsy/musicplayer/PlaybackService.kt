package com.qsy.musicplayer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.audiofx.BassBoost
import android.media.audiofx.EnvironmentalReverb
import android.media.audiofx.Equalizer
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.media.app.NotificationCompat.MediaStyle

class PlaybackService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): PlaybackService = this@PlaybackService
    }

    private val binder = LocalBinder()
    private val prefs by lazy { getSharedPreferences("qsy_music_prefs", Context.MODE_PRIVATE) }

    private var mediaPlayer: MediaPlayer? = null
    private var mediaSession: MediaSessionCompat? = null

    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var reverb: EnvironmentalReverb? = null

    private var currentTitle: String = "Q&R Music"
    private var currentArtist: String = "ملف صوتي"
    private var currentUriString: String? = null
    private var currentCoverBitmap: Bitmap? = null
    private var pendingSeekPosition: Int = 0

    private var speed: Float = 1.0f
    private var eqPresetIndex: Int = 0
    private var depthStrength: Int = 0
    private var isForegroundStarted: Boolean = false

    companion object {
        const val CHANNEL_ID = "qsy_music_media_channel_v2"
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
        setupMediaSession()
        restoreLastMetadata()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY_PAUSE -> {
                if (isPlaying()) pausePlayback() else resumeOrPrepareLast()
            }
            ACTION_NEXT -> {
                sendBroadcast(Intent(ACTION_NEXT).setPackage(packageName))
            }
            ACTION_PREV -> {
                sendBroadcast(Intent(ACTION_PREV).setPackage(packageName))
            }
            ACTION_STOP_DISMISS -> {
                saveCurrentPosition()
                stopAndDismissNotification()
            }
        }
        return START_NOT_STICKY
    }

    private fun setupMediaSession() {
        mediaSession = MediaSessionCompat(this, "QsyMusicMediaSession").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() {
                    resumeOrPrepareLast()
                }

                override fun onPause() {
                    pausePlayback()
                }

                override fun onSkipToNext() {
                    sendBroadcast(Intent(ACTION_NEXT).setPackage(packageName))
                }

                override fun onSkipToPrevious() {
                    sendBroadcast(Intent(ACTION_PREV).setPackage(packageName))
                }

                override fun onStop() {
                    saveCurrentPosition()
                    stopAndDismissNotification()
                }

                override fun onSeekTo(pos: Long) {
                    seekTo(pos.toInt())
                }
            })
            isActive = true
        }
        updateMediaSessionState()
    }

    private fun updateMediaSessionState() {
        val state = if (isPlaying()) {
            PlaybackStateCompat.STATE_PLAYING
        } else {
            PlaybackStateCompat.STATE_PAUSED
        }
        val pos = getCurrentPosition().toLong().coerceAtLeast(0L)
        val playbackState = PlaybackStateCompat.Builder()
            .setActions(
                PlaybackStateCompat.ACTION_PLAY or
                    PlaybackStateCompat.ACTION_PAUSE or
                    PlaybackStateCompat.ACTION_PLAY_PAUSE or
                    PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                    PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                    PlaybackStateCompat.ACTION_STOP or
                    PlaybackStateCompat.ACTION_SEEK_TO
            )
            .setState(state, pos, if (isPlaying()) speed else 0f)
            .build()
        mediaSession?.setPlaybackState(playbackState)

        val dur = getDuration().toLong().coerceAtLeast(0L)
        val metaBuilder = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, currentTitle)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, currentArtist)
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, dur)
        currentCoverBitmap?.let {
            metaBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, roundBitmapCorners(it, 28f))
        }
        mediaSession?.setMetadata(metaBuilder.build())
    }

    private fun restoreLastMetadata() {
        val lastUri = prefs.getString("last_uri", null)
        if (!lastUri.isNullOrBlank()) {
            currentUriString = lastUri
            currentTitle = prefs.getString("last_title", "Q&R Music") ?: "Q&R Music"
            currentArtist = prefs.getString("last_artist", "ملف صوتي") ?: "ملف صوتي"
            pendingSeekPosition = prefs.getInt("last_position_ms", 0).coerceAtLeast(0)
        }
    }

    fun saveCurrentPosition() {
        val pos = getCurrentPosition()
        if (pos > 0) {
            pendingSeekPosition = pos
            prefs.edit().putInt("last_position_ms", pos).apply()
        }
    }

    fun getRestoredPosition(): Int {
        val mpPos = try { mediaPlayer?.currentPosition ?: 0 } catch (_: Exception) { 0 }
        return if (mpPos > 0) mpPos else pendingSeekPosition
    }

    fun playUri(
        context: Context,
        uriString: String,
        title: String,
        artist: String = "ملف صوتي",
        cover: Bitmap? = null,
        startFromMs: Int = 0
    ) {
        currentUriString = uriString
        currentTitle = title.ifBlank { "مقطع صوتي" }
        currentArtist = artist.ifBlank { "ملف صوتي" }
        currentCoverBitmap = cover
        pendingSeekPosition = startFromMs.coerceAtLeast(0)

        prefs.edit()
            .putString("last_uri", uriString)
            .putString("last_title", currentTitle)
            .putString("last_artist", currentArtist)
            .putInt("last_position_ms", pendingSeekPosition)
            .apply()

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
                    if (pendingSeekPosition > 0 && pendingSeekPosition < player.duration) {
                        player.seekTo(pendingSeekPosition)
                    }
                    player.start()
                    updateMediaSessionState()
                    showOrUpdateNotification()
                    onStateChanged?.invoke()
                }
                setOnCompletionListener {
                    prefs.edit().putInt("last_position_ms", 0).apply()
                    pendingSeekPosition = 0
                    updateMediaSessionState()
                    showOrUpdateNotification()
                    onStateChanged?.invoke()
                    onTrackEnded?.invoke()
                }
                setOnErrorListener { _, _, _ ->
                    updateMediaSessionState()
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

    fun resumeOrPrepareLast() {
        val mp = mediaPlayer
        if (mp != null) {
            try {
                if (!mp.isPlaying) {
                    applyPlaybackSpeed(speed)
                    mp.start()
                    updateMediaSessionState()
                    showOrUpdateNotification()
                    onStateChanged?.invoke()
                }
                return
            } catch (_: Exception) {
            }
        }

        val uri = currentUriString ?: prefs.getString("last_uri", null)
        if (!uri.isNullOrBlank()) {
            val pos = prefs.getInt("last_position_ms", pendingSeekPosition).coerceAtLeast(0)
            playUri(this, uri, currentTitle, currentArtist, currentCoverBitmap, pos)
        }
    }

    fun resumePlayback() {
        resumeOrPrepareLast()
    }

    fun pausePlayback() {
        val mp = mediaPlayer ?: return
        try {
            if (mp.isPlaying) {
                mp.pause()
                saveCurrentPosition()
                updateMediaSessionState()
                showOrUpdateNotification()
                onStateChanged?.invoke()
            }
        } catch (_: Exception) {
        }
    }

    fun stopAndDismissNotification() {
        saveCurrentPosition()
        try {
            mediaPlayer?.let {
                if (it.isPlaying) it.stop()
            }
        } catch (_: Exception) {
        }
        releasePlayerOnly()
        releaseEffects()

        mediaSession?.isActive = false
        updateMediaSessionState()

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
            val cur = mediaPlayer?.currentPosition ?: 0
            if (cur > 0) cur else pendingSeekPosition
        } catch (_: Exception) {
            pendingSeekPosition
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
        val target = positionMs.coerceAtLeast(0)
        pendingSeekPosition = target
        prefs.edit().putInt("last_position_ms", target).apply()
        try {
            mediaPlayer?.seekTo(target)
            updateMediaSessionState()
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
                val decay = ((depthStrength / 1000f) * 2400f).toInt().coerceIn(0, 2400)
                val room = ((depthStrength / 1000f) * -1200f).toInt().coerceIn(-1200, 0)
                rv.decayTime = decay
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

    private fun roundBitmapCorners(src: Bitmap, radiusPx: Float): Bitmap {
        val output = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rect = Rect(0, 0, src.width, src.height)
        val rectF = RectF(rect)
        canvas.drawRoundRect(rectF, radiusPx, radiusPx, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(src, rect, rect, paint)
        return output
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

        val playPauseIcon = if (isPlaying()) R.drawable.ic_qsy_pause else R.drawable.ic_qsy_play
        val smallIconRes = resources.getIdentifier("ic_launcher", "mipmap", packageName)
            .takeIf { it != 0 } ?: android.R.drawable.ic_media_play

        val mediaStyle = MediaStyle()
            .setShowActionsInCompactView(0, 1, 2)
        mediaSession?.sessionToken?.let { mediaStyle.setMediaSession(it) }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(currentTitle)
            .setContentText(currentArtist)
            .setSubText("Q&R Music")
            .setSmallIcon(smallIconRes)
            .setContentIntent(contentPendingIntent)
            .setDeleteIntent(stopDismissPendingIntent)
            .setOngoing(isPlaying())
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setStyle(mediaStyle)
            .addAction(R.drawable.ic_qsy_prev, "", prevPendingIntent)
            .addAction(playPauseIcon, "", playPausePendingIntent)
            .addAction(R.drawable.ic_qsy_next, "", nextPendingIntent)
            .addAction(R.drawable.ic_qsy_close, "", stopDismissPendingIntent)

        currentCoverBitmap?.let {
            builder.setLargeIcon(roundBitmapCorners(it, 28f))
        }

        return builder.build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Q&R Music",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "مشغل صوت الوسائط"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        saveCurrentPosition()
        if (!isPlaying()) {
            stopAndDismissNotification()
        }
    }

    override fun onDestroy() {
        saveCurrentPosition()
        mediaSession?.isActive = false
        mediaSession?.release()
        mediaSession = null
        stopAndDismissNotification()
        super.onDestroy()
    }
}
