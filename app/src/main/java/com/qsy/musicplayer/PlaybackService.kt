package com.qsy.musicplayer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.audiofx.BassBoost
import android.media.audiofx.EnvironmentalReverb
import android.media.audiofx.Equalizer
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.media.app.NotificationCompat.MediaStyle

class PlaybackService : Service() {

    companion object {
        const val CHANNEL_ID = "qsy_music_channel_v2"
        const val NOTIFICATION_ID = 7071

        const val ACTION_PLAY_PAUSE = "com.qsy.musicplayer.action.PLAY_PAUSE"
        const val ACTION_NEXT = "com.qsy.musicplayer.action.NEXT"
        const val ACTION_PREV = "com.qsy.musicplayer.action.PREV"
        const val ACTION_STOP = "com.qsy.musicplayer.action.STOP"
    }

    inner class LocalBinder : Binder() {
        fun getService(): PlaybackService = this@PlaybackService
    }

    private val binder = LocalBinder()
    private val prefs by lazy { getSharedPreferences("qsy_music_prefs", Context.MODE_PRIVATE) }

    private var mediaPlayer: MediaPlayer? = null
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var reverb: EnvironmentalReverb? = null
    private var mediaSession: MediaSessionCompat? = null

    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    private var currentUriString: String? = null
    private var currentTitle: String = "Q&R Music"
    private var currentArtist: String = "مقطع صوتي"
    private var currentCover: Bitmap? = null
    private var pendingSeekMs: Int = 0
    private var isPrepared: Boolean = false
    private var shouldPlayAfterPrepare: Boolean = false

    private var playbackSpeed: Float = 1.0f
    private var eqPresetIndex: Int = 0
    private var depthStrength: Int = 0

    var onStateChanged: (() -> Unit)? = null
    var onTrackEnded: (() -> Unit)? = null

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        createNotificationChannel()
        initMediaSession()
        restoreLastTrackState()
    }

    private fun restoreLastTrackState() {
        val lastUri = prefs.getString("last_uri", null)
        val lastTitle = prefs.getString("last_title", null)
        val lastArtist = prefs.getString("last_artist", null)
        val lastPos = prefs.getInt("last_position_ms", 0)

        if (!lastUri.isNullOrBlank()) {
            currentUriString = lastUri
            currentTitle = lastTitle?.takeIf { it.isNotBlank() } ?: "Q&R Music"
            currentArtist = lastArtist?.takeIf { it.isNotBlank() } ?: "ملف صوتي"
            pendingSeekMs = lastPos.coerceAtLeast(0)
            currentCover = buildDefaultCover(currentTitle)
            updateMediaSessionMetadata()
            updateMediaSessionPlaybackState(isPlaying = false, positionMs = pendingSeekMs.toLong())
        }
    }

    private fun initMediaSession() {
        val session = MediaSessionCompat(this, "QsyMusicSession")
        session.setCallback(object : MediaSessionCompat.Callback() {
            override fun onPlay() {
                resumePlayback()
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

            override fun onSeekTo(pos: Long) {
                seekTo(pos.toInt())
            }

            override fun onStop() {
                stopPlaybackAndService()
            }
        })
        session.isActive = true
        mediaSession = session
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
            ACTION_STOP -> {
                stopPlaybackAndService()
            }
        }
        return START_STICKY
    }

    fun playUri(
        context: Context,
        uriString: String,
        title: String,
        artist: String,
        coverBitmap: Bitmap?,
        startFromMs: Int = 0
    ) {
        currentUriString = uriString
        currentTitle = title.ifBlank { "مقطع صوتي" }
        currentArtist = artist.ifBlank { "ملف صوتي" }
        currentCover = coverBitmap ?: buildDefaultCover(currentTitle)
        pendingSeekMs = startFromMs.coerceAtLeast(0)
        shouldPlayAfterPrepare = true

        prefs.edit()
            .putString("last_uri", uriString)
            .putString("last_title", currentTitle)
            .putString("last_artist", currentArtist)
            .putInt("last_position_ms", pendingSeekMs)
            .apply()

        requestAudioFocus()
        releaseEffectsAndPlayer()

        val player = MediaPlayer().apply {
            setWakeMode(context.applicationContext, PowerManager.PARTIAL_WAKE_LOCK)
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            setOnPreparedListener { mp ->
                isPrepared = true
                attachAudioEffects(mp.audioSessionId)
                if (pendingSeekMs > 0) {
                    try {
                        mp.seekTo(pendingSeekMs)
                    } catch (_: Exception) {
                    }
                }
                applyPlaybackSpeed(mp)
                if (shouldPlayAfterPrepare) {
                    mp.start()
                }
                pushNotification()
                updateMediaSessionMetadata()
                updateMediaSessionPlaybackState(mp.isPlaying, mp.currentPosition.toLong())
                onStateChanged?.invoke()
            }
            setOnCompletionListener {
                saveCurrentPosition()
                updateMediaSessionPlaybackState(isPlaying = false, positionMs = 0L)
                onTrackEnded?.invoke()
                onStateChanged?.invoke()
            }
            setOnErrorListener { _, _, _ ->
                isPrepared = false
                onStateChanged?.invoke()
                true
            }
        }

        mediaPlayer = player
        isPrepared = false

        try {
            player.setDataSource(context.applicationContext, Uri.parse(uriString))
            player.prepareAsync()
        } catch (_: Exception) {
            isPrepared = false
            onStateChanged?.invoke()
        }

        pushNotification()
        updateMediaSessionMetadata()
        updateMediaSessionPlaybackState(isPlaying = true, positionMs = pendingSeekMs.toLong())
        onStateChanged?.invoke()
    }

    fun resumePlayback() {
        val mp = mediaPlayer
        if (mp != null && isPrepared) {
            requestAudioFocus()
            applyPlaybackSpeed(mp)
            try {
                if (!mp.isPlaying) {
                    mp.start()
                }
            } catch (_: Exception) {
            }
            pushNotification()
            updateMediaSessionPlaybackState(true, mp.currentPosition.toLong())
            onStateChanged?.invoke()
            return
        }

        val uri = currentUriString
        if (!uri.isNullOrBlank()) {
            val pos = prefs.getInt("last_position_ms", pendingSeekMs).coerceAtLeast(0)
            playUri(this, uri, currentTitle, currentArtist, currentCover, pos)
        }
    }

    fun pausePlayback() {
        val mp = mediaPlayer
        if (mp != null && isPrepared) {
            try {
                if (mp.isPlaying) {
                    mp.pause()
                }
            } catch (_: Exception) {
            }
            saveCurrentPosition()
            pushNotification()
            updateMediaSessionPlaybackState(false, mp.currentPosition.toLong())
            onStateChanged?.invoke()
        }
    }

    fun seekTo(positionMs: Int) {
        val safePos = positionMs.coerceAtLeast(0)
        pendingSeekMs = safePos
        prefs.edit().putInt("last_position_ms", safePos).apply()

        val mp = mediaPlayer
        if (mp != null && isPrepared) {
            try {
                mp.seekTo(safePos)
            } catch (_: Exception) {
            }
            updateMediaSessionPlaybackState(mp.isPlaying, safePos.toLong())
            pushNotification()
            onStateChanged?.invoke()
        }
    }

    fun isPlaying(): Boolean {
        val mp = mediaPlayer ?: return false
        if (!isPrepared) return false
        return try {
            mp.isPlaying
        } catch (_: Exception) {
            false
        }
    }

    fun getCurrentPosition(): Int {
        val mp = mediaPlayer
        if (mp != null && isPrepared) {
            return try {
                mp.currentPosition.coerceAtLeast(0)
            } catch (_: Exception) {
                pendingSeekMs
            }
        }
        return pendingSeekMs
    }

    fun getRestoredPosition(): Int {
        val live = getCurrentPosition()
        return if (live > 0) live else prefs.getInt("last_position_ms", 0).coerceAtLeast(0)
    }

    fun getDuration(): Int {
        val mp = mediaPlayer
        if (mp != null && isPrepared) {
            return try {
                mp.duration.coerceAtLeast(0)
            } catch (_: Exception) {
                0
            }
        }
        return 0
    }

    fun saveCurrentPosition() {
        val pos = getCurrentPosition()
        if (pos > 0 && !currentUriString.isNullOrBlank()) {
            prefs.edit().putInt("last_position_ms", pos).apply()
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        playbackSpeed = speed.coerceIn(0.5f, 2.0f)
        mediaPlayer?.let { mp ->
            if (isPrepared) applyPlaybackSpeed(mp)
        }
    }

    private fun applyPlaybackSpeed(mp: MediaPlayer) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val wasPlaying = mp.isPlaying
                mp.playbackParams = mp.playbackParams.setSpeed(playbackSpeed)
                if (!wasPlaying && mp.isPlaying) {
                    mp.pause()
                }
            } catch (_: Exception) {
            }
        }
    }

    fun setEqPreset(index: Int) {
        eqPresetIndex = index
        val eq = equalizer ?: return
        try {
            val count = eq.numberOfPresets.toInt()
            if (count > 0) {
                val target = ((index % count) + count) % count
                eq.usePreset(target.toShort())
            }
        } catch (_: Exception) {
        }
    }

    fun getEqPresetName(): String {
        val eq = equalizer ?: return "عادي"
        return try {
            val count = eq.numberOfPresets.toInt()
            if (count > 0) {
                val target = ((eqPresetIndex % count) + count) % count
                eq.getPresetName(target.toShort()) ?: "عادي"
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
            bassBoost?.enabled = depthStrength > 0
            bassBoost?.setStrength(depthStrength.toShort())
        } catch (_: Exception) {
        }
        try {
            reverb?.enabled = depthStrength > 0
            val wetMix = ((-2500 + ((depthStrength / 1000f) * 2000f)).toInt()).toShort()
            reverb?.wetLevel = wetMix
        } catch (_: Exception) {
        }
    }

    private fun attachAudioEffects(sessionId: Int) {
        releaseEffectsOnly()
        if (sessionId == 0) return
        try {
            equalizer = Equalizer(0, sessionId).apply { enabled = true }
            setEqPreset(eqPresetIndex)
        } catch (_: Exception) {
        }
        try {
            bassBoost = BassBoost(0, sessionId).apply {
                enabled = depthStrength > 0
                setStrength(depthStrength.toShort())
            }
        } catch (_: Exception) {
        }
        try {
            reverb = EnvironmentalReverb(0, sessionId).apply {
                enabled = depthStrength > 0
                reverbLevel = -900
                decayTime = 1400
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseEffectsOnly() {
        try { equalizer?.release() } catch (_: Exception) {}
        try { bassBoost?.release() } catch (_: Exception) {}
        try { reverb?.release() } catch (_: Exception) {}
        equalizer = null
        bassBoost = null
        reverb = null
    }

    private fun releaseEffectsAndPlayer() {
        releaseEffectsOnly()
        try {
            mediaPlayer?.stop()
        } catch (_: Exception) {
        }
        try {
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null
        isPrepared = false
    }

    private fun stopPlaybackAndService() {
        saveCurrentPosition()
        releaseEffectsAndPlayer()
        abandonAudioFocus()
        mediaSession?.isActive = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun requestAudioFocus() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setOnAudioFocusChangeListener { focusChange ->
                    when (focusChange) {
                        AudioManager.AUDIOFOCUS_LOSS,
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> pausePlayback()
                    }
                }
                .build()
            audioFocusRequest = req
            am.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        }
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            am.abandonAudioFocus(null)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "تشغيل الصوت الخلفي",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "التحكم في تشغيل المقاطع الصوتية"
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.createNotificationChannel(channel)
        }
    }

    private fun buildServicePendingIntent(action: String, reqCode: Int): PendingIntent {
        val intent = Intent(this, PlaybackService::class.java).apply {
            this.action = action
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        return PendingIntent.getService(this, reqCode, intent, flags)
    }

    private fun buildContentPendingIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        return PendingIntent.getActivity(this, 7099, intent, flags)
    }

    private fun pushNotification() {
        val playing = isPlaying()
        val playPauseIcon = if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val playPauseTitle = if (playing) "إيقاف مؤقت" else "تشغيل"

        val largeIcon = currentCover ?: buildDefaultCover(currentTitle)
        val token = mediaSession?.sessionToken

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_qsy_play)
            .setContentTitle(currentTitle)
            .setContentText(currentArtist)
            .setSubText("Q&R Music")
            .setLargeIcon(largeIcon)
            .setContentIntent(buildContentPendingIntent())
            .setOngoing(playing)
            .setShowWhen(false)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(android.R.drawable.ic_media_previous, "السابق", buildServicePendingIntent(ACTION_PREV, 7072))
            .addAction(playPauseIcon, playPauseTitle, buildServicePendingIntent(ACTION_PLAY_PAUSE, 7073))
            .addAction(android.R.drawable.ic_media_next, "التالي", buildServicePendingIntent(ACTION_NEXT, 7074))

        if (token != null) {
            builder.setStyle(
                MediaStyle()
                    .setMediaSession(token)
                    .setShowActionsInCompactView(0, 1, 2)
            )
        }

        val notification = builder.build()
        try {
            startForeground(NOTIFICATION_ID, notification)
        } catch (_: Exception) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.notify(NOTIFICATION_ID, notification)
        }
    }

    private fun updateMediaSessionMetadata() {
        val session = mediaSession ?: return
        val art = currentCover ?: buildDefaultCover(currentTitle)
        val dur = getDuration().toLong().coerceAtLeast(0L)
        val meta = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, currentTitle)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, currentArtist)
            .putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, art)
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, dur)
            .build()
        session.setMetadata(meta)
    }

    private fun updateMediaSessionPlaybackState(isPlaying: Boolean, positionMs: Long) {
        val session = mediaSession ?: return
        val state = if (isPlaying) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED
        val actions = PlaybackStateCompat.ACTION_PLAY or
            PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or
            PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
            PlaybackStateCompat.ACTION_SEEK_TO or
            PlaybackStateCompat.ACTION_STOP

        val pbState = PlaybackStateCompat.Builder()
            .setActions(actions)
            .setState(state, positionMs.coerceAtLeast(0L), if (isPlaying) playbackSpeed else 0f)
            .build()
        session.setPlaybackState(pbState)
    }

    private fun buildDefaultCover(label: String): Bitmap {
        val size = 256
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.parseColor("#111218"))

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E59A24")
            textSize = 28f
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        canvas.drawText(label.take(10).ifBlank { "Q&R" }, size / 2f, size / 2f + 10f, paint)
        return bmp
    }

    override fun onDestroy() {
        saveCurrentPosition()
        releaseEffectsAndPlayer()
        abandonAudioFocus()
        mediaSession?.release()
        mediaSession = null
        super.onDestroy()
    }
}
