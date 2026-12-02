package com.qsy.musicplayer

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.audiofx.BassBoost
import android.media.audiofx.EnvironmentalReverb
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.net.URLDecoder
import java.util.Locale
import kotlin.random.Random

enum class MediaTab {
    AUDIO, VIDEO_SOUND, FAVORITES
}

data class MediaItemTrack(
    val id: String,
    val title: String,
    val subtitle: String,
    val uri: Uri,
    val isVideo: Boolean
)

class MainActivity : AppCompatActivity() {

    private lateinit var tvCount: TextView
    private lateinit var tvCurrentTrack: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvElapsed: TextView
    private lateinit var tvDuration: TextView
    private lateinit var tvSpeedLabel: TextView
    private lateinit var tvDepthLabel: TextView

    private lateinit var btnTabAudio: Button
    private lateinit var btnTabVideos: Button
    private lateinit var btnTabFav: Button
    private lateinit var btnShuffleAll: Button
    private lateinit var btnFavCurrent: Button

    private lateinit var seekBar: SeekBar
    private lateinit var seekSpeed: SeekBar
    private lateinit var seekDepth: SeekBar
    private lateinit var etSearch: EditText

    private lateinit var btnShuffle: Button
    private lateinit var btnPrev: Button
    private lateinit var btnPlayPause: Button
    private lateinit var btnNext: Button
    private lateinit var btnRepeat: Button
    private lateinit var listTracks: ListView

    private val audioItems = mutableListOf<MediaItemTrack>()
    private val videoItems = mutableListOf<MediaItemTrack>()
    private val favoriteIds = mutableSetOf<String>()
    private val visibleItems = mutableListOf<MediaItemTrack>()
    private lateinit var adapter: ArrayAdapter<String>

    private var activeTab = MediaTab.AUDIO
    private var currentPlayingTrack: MediaItemTrack? = null
    private var currentIndex = -1

    private var mediaPlayer: MediaPlayer? = null
    private var bassBoost: BassBoost? = null
    private var reverb: EnvironmentalReverb? = null

    private var currentSpeed = 1.0f
    private var currentDepthProgress = 0
    private var isShuffle = false
    private var isRepeat = false
    private var isSeeking = false

    private val handler = Handler(Looper.getMainLooper())
    private val progressRunnable = object : Runnable {
        override fun run() {
            val mp = mediaPlayer
            if (mp != null && mp.isPlaying && !isSeeking) {
                val dur = mp.duration.coerceAtLeast(1)
                val pos = mp.currentPosition
                seekBar.max = dur
                seekBar.progress = pos
                tvElapsed.text = formatMillis(pos)
                tvDuration.text = formatMillis(dur)
            }
            handler.postDelayed(this, 500)
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        loadAllMedia()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        setupAdapter()
        setupControls()
        checkAndRequestMediaPermissions()
        handler.post(progressRunnable)
    }

    private fun bindViews() {
        tvCount = findViewById(R.id.tvCount)
        tvCurrentTrack = findViewById(R.id.tvCurrentTrack)
        tvStatus = findViewById(R.id.tvStatus)
        tvElapsed = findViewById(R.id.tvElapsed)
        tvDuration = findViewById(R.id.tvDuration)
        tvSpeedLabel = findViewById(R.id.tvSpeedLabel)
        tvDepthLabel = findViewById(R.id.tvDepthLabel)

        btnTabAudio = findViewById(R.id.btnTabAudio)
        btnTabVideos = findViewById(R.id.btnTabVideos)
        btnTabFav = findViewById(R.id.btnTabFav)
        btnShuffleAll = findViewById(R.id.btnShuffleAll)
        btnFavCurrent = findViewById(R.id.btnFavCurrent)

        seekBar = findViewById(R.id.seekBar)
        seekSpeed = findViewById(R.id.seekSpeed)
        seekDepth = findViewById(R.id.seekDepth)
        etSearch = findViewById(R.id.etSearch)

        btnShuffle = findViewById(R.id.btnShuffle)
        btnPrev = findViewById(R.id.btnPrev)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        btnNext = findViewById(R.id.btnNext)
        btnRepeat = findViewById(R.id.btnRepeat)
        listTracks = findViewById(R.id.listTracks)
    }

    private fun setupAdapter() {
        adapter = object : ArrayAdapter<String>(
            this,
            android.R.layout.simple_list_item_2,
            android.R.id.text1,
            mutableListOf()
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getView(position, convertView, parent)
                val titleView = view.findViewById<TextView>(android.R.id.text1)
                val subView = view.findViewById<TextView>(android.R.id.text2)

                val item = visibleItems.getOrNull(position)
                val isCurrent = item != null && item.id == currentPlayingTrack?.id
                val isFav = item != null && favoriteIds.contains(item.id)

                titleView.setTextColor(if (isCurrent) 0xFFE59A24.toInt() else 0xFFF4F4FA.toInt())
                titleView.textSize = 14f

                val prefix = if (item?.isVideo == true) "صوت فيديو • " else "مقطع صوتي • "
                val favTag = if (isFav) " ★" else ""
                subView.text = "$prefix${item?.subtitle.orEmpty()}$favTag"
                subView.setTextColor(if (isCurrent) 0xFFD49A3A.toInt() else 0xFF8E8E9C.toInt())
                subView.textSize = 11f
                return view
            }
        }
        listTracks.adapter = adapter
    }

    private fun cleanTitle(raw: String, fallbackIndex: Int): String {
        var decoded = raw
        repeat(2) {
            decoded = try {
                URLDecoder.decode(decoded, "UTF-8")
            } catch (_: Exception) {
                decoded
            }
        }

        val cleaned = decoded
            .replace(Regex("\\.(mp3|m4a|wav|ogg|flac|aac|opus|mp4|mkv|webm|3gp)$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\(\\d{2,3}k\\)", RegexOption.IGNORE_CASE), "")
            .replace(Regex("[_-]{2,}"), " ")
            .replace("_", " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (cleaned.isEmpty() || cleaned.count { it.isLetterOrDigit() } == 0) {
            return "ملف #${fallbackIndex + 1}"
        }
        return cleaned
    }

    private fun formatMillis(ms: Int): String {
        val totalSec = (ms / 1000).coerceAtLeast(0)
        val mins = totalSec / 60
        val secs = totalSec % 60
        return String.format(Locale.US, "%02d:%02d", mins, secs)
    }

    private fun updateTabStyles() {
        val activeBg = R.drawable.bg_pill_bronze
        val inactiveBg = R.drawable.bg_pill_dark
        val activeText = 0xFF070709.toInt()
        val inactiveText = 0xFFE2E2EC.toInt()

        btnTabAudio.setBackgroundResource(if (activeTab == MediaTab.AUDIO) activeBg else inactiveBg)
        btnTabAudio.setTextColor(if (activeTab == MediaTab.AUDIO) activeText else inactiveText)

        btnTabVideos.setBackgroundResource(if (activeTab == MediaTab.VIDEO_SOUND) activeBg else inactiveBg)
        btnTabVideos.setTextColor(if (activeTab == MediaTab.VIDEO_SOUND) activeText else inactiveText)

        btnTabFav.setBackgroundResource(if (activeTab == MediaTab.FAVORITES) activeBg else inactiveBg)
        btnTabFav.setTextColor(if (activeTab == MediaTab.FAVORITES) activeText else inactiveText)
    }

    private fun applyFilterAndTab() {
        updateTabStyles()
        val query = etSearch.text?.toString()?.trim()?.lowercase().orEmpty()

        val sourceList = when (activeTab) {
            MediaTab.AUDIO -> audioItems
            MediaTab.VIDEO_SOUND -> videoItems
            MediaTab.FAVORITES -> (audioItems + videoItems).filter { favoriteIds.contains(it.id) }
        }

        visibleItems.clear()
        if (query.isEmpty()) {
            visibleItems.addAll(sourceList)
        } else {
            visibleItems.addAll(
                sourceList.filter {
                    it.title.lowercase().contains(query) || it.subtitle.lowercase().contains(query)
                }
            )
        }

        currentIndex = visibleItems.indexOfFirst { it.id == currentPlayingTrack?.id }

        val titles = visibleItems.map { it.title }
        adapter.clear()
        adapter.addAll(titles)
        adapter.notifyDataSetChanged()

        val unitLabel = if (activeTab == MediaTab.VIDEO_SOUND) "فيديو" else "مقطع"
        tvCount.text = "${visibleItems.size} $unitLabel"
    }

    private fun setupControls() {
        btnTabAudio.setOnClickListener {
            activeTab = MediaTab.AUDIO
            applyFilterAndTab()
        }

        btnTabVideos.setOnClickListener {
            activeTab = MediaTab.VIDEO_SOUND
            applyFilterAndTab()
        }

        btnTabFav.setOnClickListener {
            activeTab = MediaTab.FAVORITES
            applyFilterAndTab()
        }

        btnShuffleAll.setOnClickListener {
            isShuffle = true
            btnShuffle.setTextColor(0xFFE59A24.toInt())
            if (visibleItems.isNotEmpty()) {
                playAt(Random.nextInt(visibleItems.size))
            }
        }

        btnFavCurrent.setOnClickListener {
            val item = currentPlayingTrack ?: return@setOnClickListener
            if (favoriteIds.contains(item.id)) {
                favoriteIds.remove(item.id)
                btnFavCurrent.text = "♡"
                tvStatus.text = "تمت الإزالة من المفضلة"
            } else {
                favoriteIds.add(item.id)
                btnFavCurrent.text = "♥"
                tvStatus.text = "تمت الإضافة إلى المفضلة"
            }
            applyFilterAndTab()
        }

        btnShuffle.setOnClickListener {
            isShuffle = !isShuffle
            btnShuffle.setTextColor(if (isShuffle) 0xFFE59A24.toInt() else 0xFFD4D4DF.toInt())
            tvStatus.text = if (isShuffle) "التشغيل العشوائي مفعّل" else "التشغيل العشوائي متوقف"
        }

        btnRepeat.setOnClickListener {
            isRepeat = !isRepeat
            btnRepeat.setTextColor(if (isRepeat) 0xFFE59A24.toInt() else 0xFFD4D4DF.toInt())
            mediaPlayer?.isLooping = isRepeat
            tvStatus.text = if (isRepeat) "تكرار المقطع مفعّل" else "تكرار المقطع متوقف"
        }

        btnPlayPause.setOnClickListener {
            val mp = mediaPlayer
            if (mp == null) {
                if (visibleItems.isNotEmpty()) {
                    playAt(if (currentIndex in visibleItems.indices) currentIndex else 0)
                }
                return@setOnClickListener
            }

            if (mp.isPlaying) {
                mp.pause()
                btnPlayPause.text = "تشغيل"
                tvStatus.text = "متوقف مؤقتاً"
            } else {
                applySpeed(mp, currentSpeed)
                mp.start()
                btnPlayPause.text = "إيقاف"
                tvStatus.text = if (currentPlayingTrack?.isVideo == true) {
                    "قيد التشغيل (صوت الفيديو فقط)"
                } else {
                    "قيد التشغيل"
                }
            }
        }

        btnNext.setOnClickListener {
            playNext()
        }

        btnPrev.setOnClickListener {
            if (visibleItems.isNotEmpty()) {
                val prev = if (currentIndex <= 0) visibleItems.lastIndex else currentIndex - 1
                playAt(prev)
            }
        }

        listTracks.setOnItemClickListener { _, _, position, _ ->
            playAt(position)
        }

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                applyFilterAndTab()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    mediaPlayer?.seekTo(progress)
                    tvElapsed.text = formatMillis(progress)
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
                tvSpeedLabel.text = String.format(Locale.US, "السرعة: %.1fx", speed)
                mediaPlayer?.let { mp ->
                    if (mp.isPlaying) {
                        applySpeed(mp, currentSpeed)
                    }
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekDepth.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                currentDepthProgress = progress
                val percent = (progress * 100) / 1000
                tvDepthLabel.text = "عمق الصوت: $percent%"
                applySoundDepth()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }

    private fun playNext() {
        if (visibleItems.isEmpty()) return
        val next = if (isShuffle && visibleItems.size > 1) {
            var candidate = Random.nextInt(visibleItems.size)
            if (candidate == currentIndex) {
                candidate = (candidate + 1) % visibleItems.size
            }
            candidate
        } else {
            if (currentIndex < 0) 0 else (currentIndex + 1) % visibleItems.size
        }
        playAt(next)
    }

    private fun applySpeed(mp: MediaPlayer, speed: Float) {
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

    private fun setupSoundEffects(sessionId: Int) {
        try {
            bassBoost?.release()
            reverb?.release()

            bassBoost = BassBoost(0, sessionId)
            reverb = EnvironmentalReverb(0, sessionId)
            applySoundDepth()
        } catch (_: Exception) {
            bassBoost = null
            reverb = null
        }
    }

    private fun applySoundDepth() {
        val enabled = currentDepthProgress > 0
        try {
            bassBoost?.apply {
                this.enabled = enabled
                setStrength(currentDepthProgress.toShort().coerceIn(0, 1000))
            }
        } catch (_: Exception) {
        }

        try {
            reverb?.apply {
                this.enabled = enabled
                val level = (-3500 + (currentDepthProgress * 2200) / 1000).toShort()
                reverbLevel = level
                decayTime = (600 + (currentDepthProgress * 1400) / 1000)
            }
        } catch (_: Exception) {
        }
    }

    private fun checkAndRequestMediaPermissions() {
        val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(
                Manifest.permission.READ_MEDIA_AUDIO,
                Manifest.permission.READ_MEDIA_VIDEO
            )
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

        val granted = perms.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }

        if (granted) {
            loadAllMedia()
        } else {
            permissionLauncher.launch(perms)
        }
    }

    private fun loadAllMedia() {
        audioItems.clear()
        videoItems.clear()

        loadAudioCollection()
        loadVideoCollection()

        applyFilterAndTab()
        tvStatus.text = if (audioItems.isEmpty() && videoItems.isEmpty()) {
            "لم يتم العثور على ملفات صوتية أو فيديو"
        } else {
            "جاهز • صوت: ${audioItems.size} | فيديو: ${videoItems.size}"
        }
    }

    private fun loadAudioCollection() {
        try {
            val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            } else {
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            }

            val projection = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.ARTIST
            )

            contentResolver.query(
                uri,
                projection,
                "${MediaStore.Audio.Media.IS_MUSIC} != 0",
                null,
                "${MediaStore.Audio.Media.TITLE} ASC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)

                var idx = 0
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val raw = cursor.getString(titleCol) ?: cursor.getString(nameCol) ?: ""
                    val artist = cursor.getString(artistCol)?.takeIf {
                        it.isNotBlank() && !it.equals("<unknown>", true)
                    } ?: "ملف صوتي"

                    val contentUri = Uri.withAppendedPath(uri, id.toString())
                    audioItems.add(
                        MediaItemTrack(
                            id = "aud_$id",
                            title = cleanTitle(raw, idx),
                            subtitle = artist,
                            uri = contentUri,
                            isVideo = false
                        )
                    )
                    idx++
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun loadVideoCollection() {
        try {
            val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            } else {
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            }

            val projection = arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.TITLE,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.DURATION
            )

            contentResolver.query(
                uri,
                projection,
                null,
                null,
                "${MediaStore.Video.Media.TITLE} ASC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.TITLE)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)

                var idx = 0
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val raw = cursor.getString(titleCol) ?: cursor.getString(nameCol) ?: ""
                    val durMs = cursor.getInt(durCol)
                    val durText = if (durMs > 0) formatMillis(durMs) else "فيديو"

                    val contentUri = Uri.withAppendedPath(uri, id.toString())
                    videoItems.add(
                        MediaItemTrack(
                            id = "vid_$id",
                            title = cleanTitle(raw, idx),
                            subtitle = durText,
                            uri = contentUri,
                            isVideo = true
                        )
                    )
                    idx++
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun playAt(index: Int) {
        if (index !in visibleItems.indices) return
        currentIndex = index
        val item = visibleItems[index]
        currentPlayingTrack = item

        try {
            mediaPlayer?.release()
            mediaPlayer = MediaPlayer().apply {
                setDataSource(applicationContext, item.uri)
                prepare()
                isLooping = isRepeat
                applySpeed(this, currentSpeed)
                setupSoundEffects(audioSessionId)
                start()
                setOnCompletionListener {
                    if (!isRepeat) {
                        playNext()
                    }
                }
            }

            tvCurrentTrack.text = item.title
            tvStatus.text = if (item.isVideo) {
                "قيد التشغيل • صوت الفيديو فقط"
            } else {
                "قيد التشغيل"
            }
            btnPlayPause.text = "إيقاف"
            btnFavCurrent.text = if (favoriteIds.contains(item.id)) "♥" else "♡"

            val dur = (mediaPlayer?.duration ?: 0).coerceAtLeast(1)
            seekBar.max = dur
            tvDuration.text = formatMillis(dur)
            adapter.notifyDataSetChanged()
        } catch (_: Exception) {
            tvStatus.text = "تعذر تشغيل صوت هذا الملف"
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(progressRunnable)
        bassBoost?.release()
        bassBoost = null
        reverb?.release()
        reverb = null
        mediaPlayer?.release()
        mediaPlayer = null
        super.onDestroy()
    }
}
