package com.qsy.musicplayer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlin.random.Random

class MusicPlaybackService : Service() {

    interface PlaybackListener {
        fun onPlaybackStateChanged(
            trackIndex: Int,
            title: String,
            artist: String,
            isPlaying: Boolean,
            positionMs: Int,
            durationMs: Int
        )
    }

    inner class LocalBinder : Binder() {
        fun getService(): MusicPlaybackService = this@MusicPlaybackService
    }

    private val binder = LocalBinder()
    private var listener: PlaybackListener? = null
    private var mediaPlayer: MediaPlayer? = null

    private val audioManager by lazy {
        getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }
    private var audioFocusRequest: AudioFocusRequest? = null
    private var hasAudioFocus = false
    private var pausedByLoss = false

    private val playlistUris = mutableListOf<Uri>()
    private val playlistTitles = mutableListOf<String>()
    private val playlistArtists = mutableListOf<String>()

    private var currentIndex = -1
    private var isShuffle = false
    private var isRepeatOne = false

    private val audioFocusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasAudioFocus = false
                pausedByLoss = false
                if (mediaPlayer?.isPlaying == true) {
                    mediaPlayer?.pause()
                    pushForegroundNotification()
                    notifyListener()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                hasAudioFocus = false
                if (mediaPlayer?.isPlaying == true) {
                    pausedByLoss = true
                    mediaPlayer?.pause()
                    pushForegroundNotification()
                    notifyListener()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                mediaPlayer?.setVolume(0.25f, 0.25f)
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasAudioFocus = true
                mediaPlayer?.setVolume(1.0f, 1.0f)
                if (pausedByLoss && mediaPlayer != null && mediaPlayer?.isPlaying == false) {
                    pausedByLoss = false
                    mediaPlayer?.start()
                    pushForegroundNotification()
                    notifyListener()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        pushForegroundNotification()

        when (intent?.action) {
            ACTION_PLAY_INDEX -> {
                val index = intent.getIntExtra(EXTRA_TRACK_INDEX, -1)
                val uriStr = intent.getStringExtra(EXTRA_TRACK_URI)
                val title = intent.getStringExtra(EXTRA_TRACK_TITLE)
                val artist = intent.getStringExtra(EXTRA_TRACK_ARTIST)

                if (index in playlistUris.indices) {
                    if (!title.isNullOrBlank()) playlistTitles[index] = title
                    if (!artist.isNullOrBlank()) playlistArtists[index] = artist
                    playAt(index)
                } else if (!uriStr.isNullOrBlank()) {
                    try {
                        val uri = Uri.parse(uriStr)
                        val existing = playlistUris.indexOf(uri)
                        if (existing >= 0) {
                            if (!title.isNullOrBlank()) playlistTitles[existing] = title
                            if (!artist.isNullOrBlank()) playlistArtists[existing] = artist
                            playAt(existing)
                        } else {
                            playlistUris.clear()
                            playlistTitles.clear()
                            playlistArtists.clear()
                            playlistUris.add(uri)
                            playlistTitles.add(title?.takeIf { it.isNotBlank() } ?: "مقطع صوتي")
                            playlistArtists.add(artist?.takeIf { it.isNotBlank() } ?: "غير معروف")
                            playAt(0)
                        }
                    } catch (_: Exception) {
                        notifyListener()
                    }
                }
            }
            ACTION_TOGGLE_PLAY_PAUSE -> togglePlayPause()
            ACTION_NEXT -> playNext()
            ACTION_PREV -> playPrev()
            ACTION_STOP -> stopPlaybackAndService()
        }
        return START_STICKY
    }

    fun setPlaybackListener(playbackListener: PlaybackListener?) {
        listener = playbackListener
        notifyListener()
    }

    fun updatePlaylist(uris: List<Uri>, titles: List<String>, artists: List<String>) {
        val activeUri = playlistUris.getOrNull(currentIndex)
        playlistUris.clear()
        playlistTitles.clear()
        playlistArtists.clear()
        playlistUris.addAll(uris)
        playlistTitles.addAll(titles)
        playlistArtists.addAll(artists)

        currentIndex = if (activeUri != null) {
            playlistUris.indexOf(activeUri)
        } else if (currentIndex >= playlistUris.size) {
            -1
        } else {
            currentIndex
        }
        notifyListener()
    }

    fun updateTrackTitle(index: Int, newTitle: String) {
        if (index in playlistTitles.indices && newTitle.isNotBlank()) {
            playlistTitles[index] = newTitle
            if (index == currentIndex) pushForegroundNotification()
            notifyListener()
        }
    }

    fun playAt(index: Int) {
        if (index !in playlistUris.indices) return
        pushForegroundNotification()
        if (!requestAudioFocus()) {
            notifyListener()
            return
        }

        currentIndex = index
        pausedByLoss = false
        val uri = playlistUris[index]

        try {
            releasePlayer()
            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .build()
                )
                setDataSource(applicationContext, uri)
                setOnPreparedListener { mp ->
                    try {
                        if (hasAudioFocus) mp.start()
                    } catch (_: Exception) {}
                    pushForegroundNotification()
                    notifyListener()
                }
                setOnCompletionListener {
                    if (isRepeatOne) {
                        try {
                            seekTo(0)
                            if (hasAudioFocus || requestAudioFocus()) start()
                        } catch (_: Exception) {}
                        pushForegroundNotification()
                        notifyListener()
                    } else {
                        playNext()
                    }
                }
                setOnErrorListener { _, _, _ ->
                    pushForegroundNotification()
                    notifyListener()
                    true
                }
                prepareAsync()
            }
            mediaPlayer = player
            pushForegroundNotification()
            notifyListener()
        } catch (_: Exception) {
            pushForegroundNotification()
            notifyListener()
        }
    }

    fun togglePlayPause() {
        val player = mediaPlayer
        if (player == null) {
            if (playlistUris.isNotEmpty()) {
                val startIdx = if (currentIndex in playlistUris.indices) currentIndex else 0
                playAt(startIdx)
            } else {
                pushForegroundNotification()
            }
            return
        }

        try {
            if (player.isPlaying) {
                pausedByLoss = false
                player.pause()
            } else if (requestAudioFocus()) {
                pausedByLoss = false
                player.start()
            }
        } catch (_: Exception) {}
        pushForegroundNotification()
        notifyListener()
    }

    fun playNext() {
        if (playlistUris.isEmpty()) return
        val nextIndex = if (isShuffle && playlistUris.size > 1) {
            var candidate = Random.nextInt(playlistUris.size)
            if (candidate == currentIndex) candidate = (currentIndex + 1) % playlistUris.size
            candidate
        } else {
            if (currentIndex < 0) 0 else (currentIndex + 1) % playlistUris.size
        }
        playAt(nextIndex)
    }

    fun playPrev() {
        if (playlistUris.isEmpty()) return
        try {
            if (mediaPlayer?.isPlaying == true && (mediaPlayer?.currentPosition ?: 0) > 3000) {
                mediaPlayer?.seekTo(0)
                notifyListener()
                return
            }
        } catch (_: Exception) {}

        val prevIndex = if (currentIndex <= 0) playlistUris.lastIndex else currentIndex - 1
        playAt(prevIndex)
    }

    fun seekToPosition(positionMs: Int) {
        val player = mediaPlayer ?: return
        try {
            val safePos = positionMs.coerceIn(0, player.duration.coerceAtLeast(0))
            player.seekTo(safePos)
            notifyListener()
        } catch (_: Exception) {}
    }

    fun isShuffleEnabled(): Boolean = isShuffle
    fun setShuffleEnabled(enabled: Boolean) { isShuffle = enabled }
    fun isRepeatOneEnabled(): Boolean = isRepeatOne
    fun setRepeatOneEnabled(enabled: Boolean) { isRepeatOne = enabled }

    fun notifyListener() {
        val title = playlistTitles.getOrNull(currentIndex) ?: "لا يوجد مقطع قيد التشغيل"
        val artist = playlistArtists.getOrNull(currentIndex) ?: "غير معروف"
        val playing = try { mediaPlayer?.isPlaying == true } catch (_: Exception) { false }
        val pos = try { mediaPlayer?.currentPosition ?: 0 } catch (_: Exception) { 0 }
        val dur = try { mediaPlayer?.duration?.coerceAtLeast(0) ?: 0 } catch (_: Exception) { 0 }
        listener?.onPlaybackStateChanged(currentIndex, title, artist, playing, pos, dur)
    }

    private fun requestAudioFocus(): Boolean {
        if (hasAudioFocus) return true
        val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attrs)
                .setAcceptsDelayedFocusGain(true)
                .setOnAudioFocusChangeListener(audioFocusChangeListener)
                .build()
            audioFocusRequest = req
            audioManager.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                audioFocusChangeListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            )
        }
        hasAudioFocus = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED ||
            result == AudioManager.AUDIOFOCUS_REQUEST_DELAYED
        return hasAudioFocus
    }

    private fun abandonAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(audioFocusChangeListener)
        }
        hasAudioFocus = false
        pausedByLoss = false
    }

    private fun pushForegroundNotification() {
        try {
            val title = playlistTitles.getOrNull(currentIndex) ?: "QSY Music"
            val artist = playlistArtists.getOrNull(currentIndex) ?: "قيد التشغيل"
            val playing = try { mediaPlayer?.isPlaying == true } catch (_: Exception) { false }

            val openIntent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openPending = PendingIntent.getActivity(
                this,
                0,
                openIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            val toggleIcon = if (playing) R.drawable.ic_qsy_pause else R.drawable.ic_qsy_play

            val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_qsy_play)
                .setContentTitle(title)
                .setContentText(artist)
                .setContentIntent(openPending)
                .setOngoing(playing)
                .setOnlyAlertOnce(true)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .addAction(R.drawable.ic_qsy_prev, "السابق", actionPendingIntent(ACTION_PREV, 1))
                .addAction(toggleIcon, "تشغيل/إيقاف", actionPendingIntent(ACTION_TOGGLE_PLAY_PAUSE, 2))
                .addAction(R.drawable.ic_qsy_next, "التالي", actionPendingIntent(ACTION_NEXT, 3))
                .build()

            startForeground(NOTIFICATION_ID, notification)
        } catch (_: Exception) {}
    }

    private fun actionPendingIntent(actionName: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, MusicPlaybackService::class.java).apply { action = actionName }
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "تشغيل الموسيقى",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "التحكم في تشغيل المقاطع الصوتية"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun stopPlaybackAndService() {
        releasePlayer()
        abandonAudioFocus()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    private fun releasePlayer() {
        mediaPlayer?.run {
            try { if (isPlaying) stop() } catch (_: Exception) {}
            reset()
            release()
        }
        mediaPlayer = null
    }

    override fun onDestroy() {
        releasePlayer()
        abandonAudioFocus()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "qsy_music_playback_channel"
        const val NOTIFICATION_ID = 1001

        const val ACTION_PLAY_INDEX = "com.qsy.musicplayer.action.PLAY_INDEX"
        const val ACTION_TOGGLE_PLAY_PAUSE = "com.qsy.musicplayer.action.TOGGLE_PLAY_PAUSE"
        const val ACTION_NEXT = "com.qsy.musicplayer.action.NEXT"
        const val ACTION_PREV = "com.qsy.musicplayer.action.PREV"
        const val ACTION_STOP = "com.qsy.musicplayer.action.STOP"

        const val EXTRA_TRACK_INDEX = "com.qsy.musicplayer.extra.TRACK_INDEX"
        const val EXTRA_TRACK_URI = "com.qsy.musicplayer.extra.TRACK_URI"
        const val EXTRA_TRACK_TITLE = "com.qsy.musicplayer.extra.TRACK_TITLE"
        const val EXTRA_TRACK_ARTIST = "com.qsy.musicplayer.extra.TRACK_ARTIST"
    }
}
