package com.qsy.musicplayer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlin.random.Random

class MusicPlaybackService : Service() {

    companion object {
        const val CHANNEL_ID = "qsy_music_playback_channel"
        const val NOTIFICATION_ID = 1001

        const val ACTION_PLAY_INDEX = "com.qsy.musicplayer.action.PLAY_INDEX"
        const val ACTION_TOGGLE_PLAY_PAUSE = "com.qsy.musicplayer.action.TOGGLE_PLAY_PAUSE"
        const val ACTION_NEXT = "com.qsy.musicplayer.action.NEXT"
        const val ACTION_PREV = "com.qsy.musicplayer.action.PREV"

        const val EXTRA_TRACK_INDEX = "extra_track_index"
        const val EXTRA_TRACK_URI = "extra_track_uri"
        const val EXTRA_TRACK_TITLE = "extra_track_title"
        const val EXTRA_TRACK_ARTIST = "extra_track_artist"
    }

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
    private var mediaPlayer: MediaPlayer? = null
    private var listener: PlaybackListener? = null

    private var trackUris: List<Uri> = emptyList()
    private var trackTitles: MutableList<String> = mutableListOf()
    private var trackArtists: List<String> = emptyList()

    private var currentIndex: Int = -1
    private var isPlayingState: Boolean = false
    private var shuffleEnabled: Boolean = false
    private var repeatOneEnabled: Boolean = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    fun setPlaybackListener(playbackListener: PlaybackListener?) {
        listener = playbackListener
        notifyListener()
    }

    fun updatePlaylist(uris: List<Uri>, titles: List<String>, artists: List<String>) {
        trackUris = uris
        trackTitles = titles.toMutableList()
        trackArtists = artists
    }

    fun updateTrackTitle(index: Int, newTitle: String) {
        if (index in trackTitles.indices) {
            trackTitles[index] = newTitle
            if (index == currentIndex) {
                showOrUpdateNotification()
                notifyListener()
            }
        }
    }

    fun setShuffleEnabled(enabled: Boolean) {
        shuffleEnabled = enabled
    }

    fun isShuffleEnabled(): Boolean = shuffleEnabled

    fun setRepeatOneEnabled(enabled: Boolean) {
        repeatOneEnabled = enabled
    }

    fun isRepeatOneEnabled(): Boolean = repeatOneEnabled

    fun seekToPosition(positionMs: Int) {
        val player = mediaPlayer ?: return
        try {
            val clamped = positionMs.coerceIn(0, player.duration.coerceAtLeast(0))
            player.seekTo(clamped)
            notifyListener()
        } catch (_: Exception) = Unit
    }

    fun playAt(index: Int) {
        if (index !in trackUris.indices) return
        currentIndex = index
        val uri = trackUris[index]
        val title = trackTitles.getOrElse(index) { "مقطع صوتي" }
        val artist = trackArtists.getOrElse(index) { "غير معروف" }

        try {
            mediaPlayer?.release()
            mediaPlayer = MediaPlayer().apply {
                setDataSource(applicationContext, uri)
                prepare()
                start()
                setOnCompletionListener {
                    if (repeatOneEnabled && currentIndex in trackUris.indices) {
                        playAt(currentIndex)
                    } else {
                        playNext()
                    }
                }
            }
            isPlayingState = true
            showOrUpdateNotification(title, artist)
            notifyListener()
        } catch (_: Exception) {
            isPlayingState = false
            notifyListener()
        }
    }

    fun togglePlayPause() {
        val player = mediaPlayer
        if (player == null) {
            if (trackUris.isNotEmpty()) {
                playAt(if (currentIndex in trackUris.indices) currentIndex else 0)
            }
            return
        }

        if (player.isPlaying) {
            player.pause()
            isPlayingState = false
        } else {
            player.start()
            isPlayingState = true
        }
        showOrUpdateNotification()
        notifyListener()
    }

    fun playNext() {
        if (trackUris.isEmpty()) return
        val nextIdx = if (shuffleEnabled && trackUris.size > 1) {
            var candidate = Random.nextInt(trackUris.size)
            if (candidate == currentIndex) {
                candidate = (currentIndex + 1) % trackUris.size
            }
            candidate
        } else if (currentIndex < 0) {
            0
        } else {
            (currentIndex + 1) % trackUris.size
        }
        playAt(nextIdx)
    }

    fun playPrev() {
        if (trackUris.isEmpty()) return
        val prevIdx = if (currentIndex <= 0) trackUris.lastIndex else currentIndex - 1
        playAt(prevIdx)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY_INDEX -> {
                val idx = intent.getIntExtra(EXTRA_TRACK_INDEX, -1)
                val uriStr = intent.getStringExtra(EXTRA_TRACK_URI)
                val title = intent.getStringExtra(EXTRA_TRACK_TITLE)
                val artist = intent.getStringExtra(EXTRA_TRACK_ARTIST)

                if (idx >= 0 && uriStr != null) {
                    val uri = Uri.parse(uriStr)
                    if (trackUris.isEmpty()) {
                        trackUris = listOf(uri)
                        trackTitles = mutableListOf(title ?: "مقطع صوتي")
                        trackArtists = listOf(artist ?: "غير معروف")
                        playAt(0)
                    } else if (idx in trackUris.indices) {
                        if (!title.isNullOrBlank()) {
                            trackTitles[idx] = title
                        }
                        playAt(idx)
                    }
                }
            }
            ACTION_TOGGLE_PLAY_PAUSE -> togglePlayPause()
            ACTION_NEXT -> playNext()
            ACTION_PREV -> playPrev()
        }
        return START_STICKY
    }

    fun notifyListener() {
        val title = if (currentIndex in trackTitles.indices) trackTitles[currentIndex] else "لا يوجد مقطع قيد التشغيل"
        val artist = if (currentIndex in trackArtists.indices) trackArtists[currentIndex] else "اضغط لفتح المشغل"
        val pos = try {
            mediaPlayer?.currentPosition ?: 0
        } catch (_: Exception) {
            0
        }
        val dur = try {
            mediaPlayer?.duration ?: 0
        } catch (_: Exception) {
            0
        }
        listener?.onPlaybackStateChanged(currentIndex, title, artist, isPlayingState, pos, dur)
    }

    private fun showOrUpdateNotification(
        customTitle: String? = null,
        customArtist: String? = null
    ) {
        val title = customTitle
            ?: if (currentIndex in trackTitles.indices) trackTitles[currentIndex] else "QSY Music"
        val artist = customArtist
            ?: if (currentIndex in trackArtists.indices) trackArtists[currentIndex] else "مشغل الصوت"

        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val prevIntent = Intent(this, MusicPlaybackService::class.java).apply {
            action = ACTION_PREV
        }
        val prevPendingIntent = PendingIntent.getService(
            this,
            3,
            prevIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleIntent = Intent(this, MusicPlaybackService::class.java).apply {
            action = ACTION_TOGGLE_PLAY_PAUSE
        }
        val togglePendingIntent = PendingIntent.getService(
            this,
            1,
            toggleIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val nextIntent = Intent(this, MusicPlaybackService::class.java).apply {
            action = ACTION_NEXT
        }
        val nextPendingIntent = PendingIntent.getService(
            this,
            2,
            nextIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val playPauseLabel = if (isPlayingState) "إيقاف" else "تشغيل"

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(artist)
            .setContentIntent(openPendingIntent)
            .setOngoing(isPlayingState)
            .setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_media_previous, "السابق", prevPendingIntent)
            .addAction(android.R.drawable.ic_media_play, playPauseLabel, togglePendingIntent)
            .addAction(android.R.drawable.ic_media_next, "التالي", nextPendingIntent)
            .build()

        startForeground(NOTIFICATION_ID, notification)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "تشغيل الصوت في الخلفية",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "إشعار التحكم بتشغيل المقاطع الصوتية"
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        mediaPlayer?.release()
        mediaPlayer = null
    }
}
