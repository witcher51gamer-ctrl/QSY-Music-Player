package com.qsy.musicplayer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlin.random.Random

class MusicPlaybackService : android.app.Service() {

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

    private val playlistUris = mutableListOf<Uri>()
    private val playlistTitles = mutableListOf<String>()
    private val playlistArtists = mutableListOf<String>()

    private var currentIndex = -1
    private var isShuffle = false
    private var isRepeatOne = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY_INDEX -> {
                val index = intent.getIntExtra(EXTRA_TRACK_INDEX, -1)
                val uriStr = intent.getStringExtra(EXTRA_TRACK_URI)
                val title = intent.getStringExtra(EXTRA_TRACK_TITLE)
                val artist = intent.getStringExtra(EXTRA_TRACK_ARTIST)

                if (index >= 0 && index < playlistUris.size) {
                    if (!title.isNullOrBlank()) playlistTitles[index] = title
                    if (!artist.isNullOrBlank()) playlistArtists[index] = artist
                    playAt(index)
                } else if (!uriStr.isNullOrBlank()) {
                    val uri = Uri.parse(uriStr)
                    playlistUris.clear()
                    playlistTitles.clear()
                    playlistArtists.clear()
                    playlistUris.add(uri)
                    playlistTitles.add(title ?: "مقطع صوتي")
                    playlistArtists.add(artist ?: "غير معروف")
                    playAt(0)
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
        playlistUris.clear()
        playlistTitles.clear()
        playlistArtists.clear()

        playlistUris.addAll(uris)
        playlistTitles.addAll(titles)
        playlistArtists.addAll(artists)

        if (currentIndex >= playlistUris.size) {
            currentIndex = -1
        }
        notifyListener()
    }

    fun updateTrackTitle(index: Int, newTitle: String) {
        if (index in playlistTitles.indices && newTitle.isNotBlank()) {
            playlistTitles[index] = newTitle
            if (index == currentIndex) {
                pushForegroundNotification()
            }
            notifyListener()
        }
    }

    fun playAt(index: Int) {
        if (index !in playlistUris.indices) return
        currentIndex = index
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
                    mp.start()
                    pushForegroundNotification()
                    notifyListener()
                }
                setOnCompletionListener {
                    if (isRepeatOne) {
                        seekTo(0)
                        start()
                        pushForegroundNotification()
                        notifyListener()
                    } else {
                        playNext()
                    }
                }
                setOnErrorListener { _, _, _ ->
                    notifyListener()
                    true
                }
                prepareAsync()
            }
            mediaPlayer = player
            pushForegroundNotification()
            notifyListener()
        } catch (_: Exception) {
            notifyListener()
        }
    }

    fun togglePlayPause() {
        val player = mediaPlayer
        if (player == null) {
            if (playlistUris.isNotEmpty()) {
                val startIdx = if (currentIndex in playlistUris.indices) currentIndex else 0
                playAt(startIdx)
            }
            return
        }

        if (player.isPlaying) {
            player.pause()
        } else {
            player.start()
        }
        pushForegroundNotification()
        notifyListener()
    }

    fun playNext() {
        if (playlistUris.isEmpty()) return
        val nextIndex = if (isShuffle && playlistUris.size > 1) {
            var candidate = Random.nextInt(playlistUris.size)
            if (candidate == currentIndex) {
                candidate = (currentIndex + 1) % playlistUris.size
            }
            candidate
        } else {
            if (currentIndex < 0) 0 else (currentIndex + 1) % playlistUris.size
        }
        playAt(nextIndex)
    }

    fun playPrev() {
        if (playlistUris.isEmpty()) return
        val player = mediaPlayer
        if (player != null && player.isPlaying && player.currentPosition > 3000) {
            player.seekTo(0)
            notifyListener()
            return
        }

        val prevIndex = if (currentIndex <= 0) {
            playlistUris.lastIndex
        } else {
            currentIndex - 1
        }
        playAt(prevIndex)
    }

    fun seekToPosition(positionMs: Int) {
        val player = mediaPlayer ?: return
        try {
            val safePos = positionMs.coerceIn(0, player.duration.coerceAtLeast(0))
            player.seekTo(safePos)
            notifyListener()
        } catch (_: Exception) = Unit
    }

    fun isShuffleEnabled(): Boolean = isShuffle

    fun setShuffleEnabled(enabled: Boolean) {
        isShuffle = enabled
    }

    fun isRepeatOneEnabled(): Boolean = isRepeatOne

    fun setRepeatOneEnabled(enabled: Boolean) {
        isRepeatOne = enabled
    }

    fun notifyListener() {
        val title = playlistTitles.getOrNull(currentIndex) ?: "لا يوجد مقطع قيد التشغيل"
        val artist = playlistArtists.getOrNull(currentIndex) ?: "غير معروف"
        val playing = mediaPlayer?.isPlaying == true
        val pos = try {
            mediaPlayer?.currentPosition ?: 0
        } catch (_: Exception) {
            0
        }
        val dur = try {
            mediaPlayer?.duration?.coerceAtLeast(0) ?: 0
        } catch (_: Exception) {
            0
        }
        listener?.onPlaybackStateChanged(currentIndex, title, artist, playing, pos, dur)
    }

    private fun pushForegroundNotification() {
        val title = playlistTitles.getOrNull(currentIndex) ?: "QSY Music"
        val artist = playlistArtists.getOrNull(currentIndex) ?: "قيد التشغيل"
        val playing = mediaPlayer?.isPlaying == true

        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openAppPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val prevPendingIntent = actionPendingIntent(ACTION_PREV, 1)
        val togglePendingIntent = actionPendingIntent(ACTION_TOGGLE_PLAY_PAUSE, 2)
        val nextPendingIntent = actionPendingIntent(ACTION_NEXT, 3)

        val toggleIcon = if (playing) R.drawable.ic_qsy_pause else R.drawable.ic_qsy_play[span_1](start_span)[span_1](end_span)

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_qsy_play)[span_2](start_span)[span_2](end_span)
            .setContentTitle(title)
            .setContentText(artist)
            .setContentIntent(openAppPendingIntent)
            .setOngoing(playing)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(R.drawable.ic_qsy_prev, "السابق", prevPendingIntent)[span_3](start_span)[span_3](end_span)
            .addAction(toggleIcon, "تشغيل/إيقاف", togglePendingIntent)
            .addAction(R.drawable.ic_qsy_next, "التالي", nextPendingIntent)[span_4](start_span)[span_4](end_span)
            .build()

        ContextCompat.startForegroundService(this, Intent(this, MusicPlaybackService::class.java))
        startForeground(NOTIFICATION_ID, notification)
    }

    private fun actionPendingIntent(actionName: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, MusicPlaybackService::class.java).apply {
            action = actionName
        }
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
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun stopPlaybackAndService() {
        releasePlayer()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun releasePlayer() {
        mediaPlayer?.run {
            try {
                if (isPlaying) stop()
            } catch (_: Exception) = Unit
            reset()
            release()
        }
        mediaPlayer = null
    }

    override fun onDestroy() {
        releasePlayer()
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
