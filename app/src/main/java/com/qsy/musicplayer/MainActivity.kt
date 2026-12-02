package com.qsy.musicplayer

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

data class AudioTrack(
    val title: String,
    val uri: Uri
)

class MainActivity : AppCompatActivity() {

    private lateinit var tvCurrentTrack: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvSpeedLabel: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var seekSpeed: SeekBar
    private lateinit var btnPrev: Button
    private lateinit var btnPlayPause: Button
    private lateinit var btnNext: Button
    private lateinit var listTracks: ListView

    private val tracks = mutableListOf<AudioTrack>()
    private var currentIndex = -1
    private var mediaPlayer: MediaPlayer? = null
    private var currentSpeed = 1.0f
    private var isSeeking = false

    private val handler = Handler(Looper.getMainLooper())
    private val progressRunnable = object : Runnable {
        override fun run() {
            val mp = mediaPlayer
            if (mp != null && mp.isPlaying && !isSeeking) {
                seekBar.max = mp.duration.coerceAtLeast(1)
                seekBar.progress = mp.currentPosition
            }
            handler.postDelayed(this, 500)
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        loadAudioTracks()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvCurrentTrack = findViewById(R.id.tvCurrentTrack)
        tvStatus = findViewById(R.id.tvStatus)
        tvSpeedLabel = findViewById(R.id.tvSpeedLabel)
        seekBar = findViewById(R.id.seekBar)
        seekSpeed = findViewById(R.id.seekSpeed)
        btnPrev = findViewById(R.id.btnPrev)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        btnNext = findViewById(R.id.btnNext)
        listTracks = findViewById(R.id.listTracks)

        setupControls()
        checkAndRequestAudioPermission()
        handler.post(progressRunnable)
    }

    private fun setupControls() {
        btnPlayPause.setOnClickListener {
            val mp = mediaPlayer
            if (mp == null) {
                if (tracks.isNotEmpty()) {
                    playTrackAt(if (currentIndex >= 0) currentIndex else 0)
                } else {
                    tvStatus.text = "لا توجد ملفات صوتية على الجهاز"
                }
                return@setOnClickListener
            }

            if (mp.isPlaying) {
                mp.pause()
                btnPlayPause.text = "تشغيل"
                tvStatus.text = "متوقف مؤقتاً"
            } else {
                applyPlaybackSpeed(mp, currentSpeed)
                mp.start()
                btnPlayPause.text = "إيقاف"
                tvStatus.text = "قيد التشغيل"
            }
        }

        btnNext.setOnClickListener {
            if (tracks.isNotEmpty()) {
                val nextIndex = if (currentIndex < 0) 0 else (currentIndex + 1) % tracks.size
                playTrackAt(nextIndex)
            }
        }

        btnPrev.setOnClickListener {
            if (tracks.isNotEmpty()) {
                val prevIndex = if (currentIndex <= 0) tracks.lastIndex else currentIndex - 1
                playTrackAt(prevIndex)
            }
        }

        listTracks.setOnItemClickListener { _, _, position, _ ->
            playTrackAt(position)
        }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    mediaPlayer?.seekTo(progress)
                }
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {
                isSeeking = true
            }

            override fun onStopTrackingTouch(sb: SeekBar?) {
                isSeeking = false
            }
        })

        seekSpeed.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val speed = (0.5f + progress * 0.1f).coerceIn(0.5f, 2.0f)
                currentSpeed = speed
                tvSpeedLabel.text = String.format("السرعة: %.1fx", speed)
                mediaPlayer?.let { mp ->
                    if (mp.isPlaying) {
                        applyPlaybackSpeed(mp, currentSpeed)
                    }
                }
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }

    private fun applyPlaybackSpeed(mp: MediaPlayer, speed: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val wasPlaying = mp.isPlaying
                val params = mp.playbackParams
                params.speed = speed
                mp.playbackParams = params
                if (!wasPlaying) {
                    mp.pause()
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun checkAndRequestAudioPermission() {
        val neededPermissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

        val allGranted = neededPermissions.all { perm ->
            ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED
        }

        if (allGranted) {
            loadAudioTracks()
        } else {
            permissionLauncher.launch(neededPermissions)
        }
    }

    private fun loadAudioTracks() {
        tracks.clear()
        try {
            val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            } else {
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            }

            val projection = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.DISPLAY_NAME
            )

            contentResolver.query(
                collection,
                projection,
                "${MediaStore.Audio.Media.IS_MUSIC} != 0",
                null,
                "${MediaStore.Audio.Media.TITLE} ASC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val title = cursor.getString(titleCol)
                        ?: cursor.getString(nameCol)
                        ?: "مقطع صوتي"
                    val contentUri = Uri.withAppendedPath(collection, id.toString())
                    tracks.add(AudioTrack(title, contentUri))
                }
            }
        } catch (_: Exception) {
        }

        val titles = tracks.map { it.title }
        listTracks.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_list_item_1,
            titles
        )

        tvStatus.text = if (tracks.isEmpty()) {
            "لم يتم العثور على مقاطع موسيقية (تأكد من منح الإذن أو وجود ملفات صوتية)"
        } else {
            "تم العثور على ${tracks.size} مقطع"
        }
    }

    private fun playTrackAt(index: Int) {
        if (index !in tracks.indices) return
        currentIndex = index
        val track = tracks[index]

        try {
            mediaPlayer?.release()
            mediaPlayer = MediaPlayer().apply {
                setDataSource(applicationContext, track.uri)
                prepare()
                applyPlaybackSpeed(this, currentSpeed)
                start()
                setOnCompletionListener {
                    val next = (currentIndex + 1) % tracks.size
                    playTrackAt(next)
                }
            }
            tvCurrentTrack.text = track.title
            tvStatus.text = "قيد التشغيل"
            btnPlayPause.text = "إيقاف"
            seekBar.max = (mediaPlayer?.duration ?: 0).coerceAtLeast(1)
        } catch (_: Exception) {
            tvStatus.text = "تعذر تشغيل هذا المقطع"
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(progressRunnable)
        mediaPlayer?.release()
        mediaPlayer = null
        super.onDestroy()
    }
}
