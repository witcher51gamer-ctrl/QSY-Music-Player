package com.qsy.musicplayer

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.File
import java.net.URLDecoder
import java.util.Locale
import kotlin.random.Random

enum class MediaTab {
    AUDIO, VIDEO_SOUND, FOLDERS, FAVORITES
}

data class MediaItemTrack(
    val id: String,
    val title: String,
    val subtitle: String,
    val folderName: String,
    val uri: Uri,
    val isVideo: Boolean
)

class MainActivity : AppCompatActivity(), PlaybackService.Listener {

    private companion object {
        const val PREFS_NAME = "qsy_music_prefs"
        const val KEY_FAVORITES = "favorites_ids"
        const val KEY_IS_LIGHT = "is_light_theme"
        const val KEY_SPEED = "playback_speed"
        const val KEY_DEPTH = "sound_depth"
        const val KEY_EQ_INDEX = "eq_preset_index"
        const val KEY_SHUFFLE = "is_shuffle"
        const val KEY_REPEAT = "is_repeat"
        const val KEY_LAST_TRACK_ID = "last_track_id"
        const val KEY_LAST_POS_MS = "last_pos_ms"
    }

    private lateinit var rootLayout: LinearLayout
    private lateinit var listContainer: LinearLayout
    private lateinit var playerPanel: LinearLayout
    private lateinit var tvAppTitle: TextView
    private lateinit var tvCount: TextView
    private lateinit var tvCurrentTrack: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvElapsed: TextView
    private lateinit var tvDuration: TextView
    private lateinit var tvSpeedLabel: TextView
    private lateinit var tvDepthLabel: TextView
    private lateinit var ivCover: ImageView

    private lateinit var btnThemeToggle: Button
    private lateinit var btnTabAudio: Button
    private lateinit var btnTabVideos: Button
    private lateinit var btnTabFolders: Button
    private lateinit var btnTabFav: Button
    private lateinit var btnShuffleAll: Button
    private lateinit var btnFavCurrent: Button
    private lateinit var btnEqPreset: Button

    private lateinit var seekBar: SeekBar
    private lateinit var seekSpeed: SeekBar
    private lateinit var seekDepth: SeekBar
    private lateinit var etSearch: EditText

    private lateinit var btnShuffle: Button
    private lateinit var btnRewind10: Button
    private lateinit var btnPrev: Button
    private lateinit var btnPlayPause: Button
    private lateinit var btnNext: Button
    private lateinit var btnForward10: Button
    private lateinit var btnRepeat: Button
    private lateinit var listTracks: ListView

    private val audioItems = mutableListOf<MediaItemTrack>()
    private val videoItems = mutableListOf<MediaItemTrack>()
    private val favoriteIds = mutableSetOf<String>()
    private val visibleItems = mutableListOf<MediaItemTrack>()
    private lateinit var adapter: ArrayAdapter<String>

    private var activeTab = MediaTab.AUDIO
    private var selectedFolderFilter: String? = null
    private var currentPlayingTrack: MediaItemTrack? = null
    private var currentIndex = -1

    private var isLightTheme = false
    private var currentSpeed = 1.0f
    private var currentDepthProgress = 0
    private var isShuffle = false
    private var isRepeat = false
    private var isSeeking = false

    private var lastSavedTrackId: String? = null
    private var lastSavedPosMs: Int = 0
    private var pendingRestoreTrack: MediaItemTrack? = null
    private var pendingRestorePosMs: Int = 0

    private var playbackService: PlaybackService? = null
    private var isBound = false

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? PlaybackService.LocalBinder ?: return
            val svc = binder.getService()
            playbackService = svc
            isBound = true
            svc.setListener(this@MainActivity)

            svc.setPlaybackSpeed(currentSpeed)
            svc.setSoundDepth(currentDepthProgress)
            svc.setLoopingTrack(isRepeat)

            val savedEq = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(KEY_EQ_INDEX, 0)
            if (savedEq > 0) {
                svc.applySavedEqPreset(savedEq)
                btnEqPreset.text = "EQ: ${svc.eqPresetName}"
            }

            svc.currentTrack?.let { active ->
                currentPlayingTrack = active
                currentIndex = visibleItems.indexOfFirst { it.id == active.id }
                tvCurrentTrack.text = active.title
                tvStatus.text = if (svc.isPlaying()) {
                    "قيد التشغيل"
                } else {
                    "متوقف مؤقتاً"
                }
                btnPlayPause.text = if (svc.isPlaying()) "إيقاف" else "تشغيل"
                btnFavCurrent.text = if (favoriteIds.contains(active.id)) "♥" else "♡"
                updateCoverView(active, svc.currentCover)
                adapter.notifyDataSetChanged()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            playbackService?.setListener(null)
            playbackService = null
            isBound = false
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val progressRunnable = object : Runnable {
        override fun run() {
            val svc = playbackService
            if (svc != null && svc.currentTrack != null && !isSeeking) {
                val dur = svc.durationMs().coerceAtLeast(1)
                val pos = svc.currentPositionMs().coerceIn(0, dur)
                seekBar.max = dur
                seekBar.progress = pos
                tvElapsed.text = formatMillis(pos)
                tvDuration.text = formatMillis(dur)

                if (svc.isPlaying()) {
                    lastSavedTrackId = svc.currentTrack?.id
                    lastSavedPosMs = pos
                }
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

        loadPreferences()
        bindViews()
        setupAdapter()
        applyThemeColors()
        setupControls()
        checkAndRequestMediaPermissions()
        bindPlaybackService()
        handler.post(progressRunnable)
    }

    private fun loadPreferences() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        isLightTheme = prefs.getBoolean(KEY_IS_LIGHT, false)
        currentSpeed = prefs.getFloat(KEY_SPEED, 1.0f).coerceIn(0.5f, 2.0f)
        currentDepthProgress = prefs.getInt(KEY_DEPTH, 0).coerceIn(0, 1000)
        isShuffle = prefs.getBoolean(KEY_SHUFFLE, false)
        isRepeat = prefs.getBoolean(KEY_REPEAT, false)
        lastSavedTrackId = prefs.getString(KEY_LAST_TRACK_ID, null)
        lastSavedPosMs = prefs.getInt(KEY_LAST_POS_MS, 0).coerceAtLeast(0)

        favoriteIds.clear()
        prefs.getStringSet(KEY_FAVORITES, emptySet())?.let {
            favoriteIds.addAll(it)
        }
    }

    private fun savePreferences() {
        try {
            val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val activeId = currentPlayingTrack?.id ?: lastSavedTrackId
            val activePos = playbackService?.currentPositionMs() ?: lastSavedPosMs

            prefs.edit()
                .putStringSet(KEY_FAVORITES, favoriteIds.toSet())
                .putBoolean(KEY_IS_LIGHT, isLightTheme)
                .putFloat(KEY_SPEED, currentSpeed)
                .putInt(KEY_DEPTH, currentDepthProgress)
                .putInt(KEY_EQ_INDEX, playbackService?.eqPresetIndex ?: 0)
                .putBoolean(KEY_SHUFFLE, isShuffle)
                .putBoolean(KEY_REPEAT, isRepeat)
                .putString(KEY_LAST_TRACK_ID, activeId)
                .putInt(KEY_LAST_POS_MS, activePos.coerceAtLeast(0))
                .apply()
        } catch (_: Exception) {
        }
    }

    private fun bindPlaybackService() {
        try {
            val intent = Intent(this, PlaybackService::class.java)
            startService(intent)
            bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
        } catch (_: Exception) {
        }
    }

    private fun bindViews() {
        rootLayout = findViewById(R.id.rootLayout)
        listContainer = findViewById(R.id.listContainer)
        playerPanel = findViewById(R.id.playerPanel)
        tvAppTitle = findViewById(R.id.tvAppTitle)
        tvCount = findViewById(R.id.tvCount)
        tvCurrentTrack = findViewById(R.id.tvCurrentTrack)
        tvStatus = findViewById(R.id.tvStatus)
        tvElapsed = findViewById(R.id.tvElapsed)
        tvDuration = findViewById(R.id.tvDuration)
        tvSpeedLabel = findViewById(R.id.tvSpeedLabel)
        tvDepthLabel = findViewById(R.id.tvDepthLabel)
        ivCover = findViewById(R.id.ivCover)

        btnThemeToggle = findViewById(R.id.btnThemeToggle)
        btnTabAudio = findViewById(R.id.btnTabAudio)
        btnTabVideos = findViewById(R.id.btnTabVideos)
        btnTabFolders = findViewById(R.id.btnTabFolders)
        btnTabFav = findViewById(R.id.btnTabFav)
        btnShuffleAll = findViewById(R.id.btnShuffleAll)
        btnFavCurrent = findViewById(R.id.btnFavCurrent)
        btnEqPreset = findViewById(R.id.btnEqPreset)

        seekBar = findViewById(R.id.seekBar)
        seekSpeed = findViewById(R.id.seekSpeed)
        seekDepth = findViewById(R.id.seekDepth)
        etSearch = findViewById(R.id.etSearch)

        btnShuffle = findViewById(R.id.btnShuffle)
        btnRewind10 = findViewById(R.id.btnRewind10)
        btnPrev = findViewById(R.id.btnPrev)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        btnNext = findViewById(R.id.btnNext)
        btnForward10 = findViewById(R.id.btnForward10)
        btnRepeat = findViewById(R.id.btnRepeat)
        listTracks = findViewById(R.id.listTracks)

        val speedProgress = ((currentSpeed - 0.5f) / 0.1f).toInt().coerceIn(0, 15)
        seekSpeed.progress = speedProgress
        tvSpeedLabel.text = String.format(Locale.US, "السرعة: %.1fx", currentSpeed)

        seekDepth.progress = currentDepthProgress
        tvDepthLabel.text = "العمق: ${(currentDepthProgress * 100) / 1000}%"

        btnShuffle.setTextColor(if (isShuffle) 0xFFE59A24.toInt() else 0xFFD4D4DF.toInt())
        btnRepeat.setTextColor(if (isRepeat) 0xFFE59A24.toInt() else 0xFFD4D4DF.toInt())
        ivCover.setImageBitmap(createDefaultCoverBitmap())
    }

    private fun createDefaultCoverBitmap(): Bitmap {
        val size = 128
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isLightTheme) Color.parseColor("#EFECE6") else Color.parseColor("#181820")
        }
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bgPaint)

        val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E59A24")
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }
        canvas.drawCircle(size / 2f, size / 2f, 38f, circlePaint)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E59A24")
            textSize = 26f
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        canvas.drawText("QSY", size / 2f, size / 2f + 9f, textPaint)
        return bmp
    }

    private fun extractCoverBitmap(track: MediaItemTrack): Bitmap? {
        return try {
            val retriever = MediaMetadataRetriever()
            retriever.setDataSource(applicationContext, track.uri)
            val embedded = retriever.embeddedPicture
            retriever.release()
            if (embedded != null && embedded.isNotEmpty()) {
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = 2
                }
                BitmapFactory.decodeByteArray(embedded, 0, embedded.size, opts)
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun updateCoverView(track: MediaItemTrack?, preloaded: Bitmap? = null) {
        if (track == null) {
            ivCover.setImageBitmap(createDefaultCoverBitmap())
            return
        }
        val bmp = preloaded ?: extractCoverBitmap(track)
        ivCover.setImageBitmap(bmp ?: createDefaultCoverBitmap())
    }

    private fun makeCardDrawable(fillColor: Int, strokeColor: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 28f
            setColor(fillColor)
            setStroke(2, strokeColor)
        }
    }

    private fun makePillDrawable(fillColor: Int, strokeColor: Int? = null): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 999f
            setColor(fillColor)
            if (strokeColor != null) {
                setStroke(2, strokeColor)
            }
        }
    }

    private fun applyThemeColors() {
        if (isLightTheme) {
            rootLayout.setBackgroundColor(0xFFF6F5F2.toInt())
            val cardBg = makeCardDrawable(0xFFFFFFFF.toInt(), 0xFFE2DFD7.toInt())
            listContainer.background = cardBg
            playerPanel.background = cardBg
            etSearch.background = makeCardDrawable(0xFFF0EDE6.toInt(), 0xFFD9D4C7.toInt())

            tvAppTitle.setTextColor(0xFF141418.toInt())
            tvCurrentTrack.setTextColor(0xFF141418.toInt())
            tvStatus.setTextColor(0xFF5D5D6A.toInt())
            tvElapsed.setTextColor(0xFF4A4A55.toInt())
            tvDuration.setTextColor(0xFF4A4A55.toInt())
            etSearch.setTextColor(0xFF141418.toInt())
            etSearch.setHintTextColor(0xFF848492.toInt())
            btnThemeToggle.text = "فاتح"

            val lightPill = makePillDrawable(0xFFECE9E2.toInt(), 0xFFD5D0C5.toInt())
            btnThemeToggle.background = lightPill
            tvCount.background = lightPill
            btnShuffleAll.background = lightPill
            btnFavCurrent.background = lightPill
            btnEqPreset.background = lightPill
            listOf(btnShuffle, btnRewind10, btnPrev, btnNext, btnForward10, btnRepeat).forEach {
                it.background = lightPill
                it.setTextColor(0xFF1A1A22.toInt())
            }
        } else {
            rootLayout.setBackgroundColor(0xFF070709.toInt())
            val darkCard = makeCardDrawable(0xFF111117.toInt(), 0xFF22222E.toInt())
            listContainer.background = darkCard
            playerPanel.background = darkCard
            etSearch.background = makeCardDrawable(0xFF14141C.toInt(), 0xFF262634.toInt())

            tvAppTitle.setTextColor(0xFFFFFFFF.toInt())
            tvCurrentTrack.setTextColor(0xFFFFFFFF.toInt())
            tvStatus.setTextColor(0xFF9A9AA6.toInt())
            tvElapsed.setTextColor(0xFFB8B8C4.toInt())
            tvDuration.setTextColor(0xFFB8B8C4.toInt())
            etSearch.setTextColor(0xFFFFFFFF.toInt())
            etSearch.setHintTextColor(0xFF7A7A88.toInt())
            btnThemeToggle.text = "داكن"

            val darkPill = makePillDrawable(0xFF1B1B24.toInt(), 0xFF2C2C3A.toInt())
            btnThemeToggle.background = darkPill
            tvCount.background = darkPill
            btnShuffleAll.background = darkPill
            btnFavCurrent.background = darkPill
            btnEqPreset.background = darkPill
            listOf(btnShuffle, btnRewind10, btnPrev, btnNext, btnForward10, btnRepeat).forEach {
                it.background = darkPill
                it.setTextColor(0xFFD4D4DF.toInt())
            }
        }

        if (isShuffle) btnShuffle.setTextColor(0xFFE59A24.toInt())
        if (isRepeat) btnRepeat.setTextColor(0xFFE59A24.toInt())
        updateTabStyles()
        updateCoverView(currentPlayingTrack, playbackService?.currentCover)
        adapter.notifyDataSetChanged()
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

                val defaultTitleColor = if (isLightTheme) 0xFF141418.toInt() else 0xFFF4F4FA.toInt()
                val defaultSubColor = if (isLightTheme) 0xFF686876.toInt() else 0xFF8E8E9C.toInt()

                titleView.setTextColor(if (isCurrent) 0xFFE59A24.toInt() else defaultTitleColor)
                titleView.textSize = 13.5f

                val prefix = if (item?.isVideo == true) "صوت فيديو" else "مقطع صوتي"
                val folderTag = item?.folderName?.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
                val favTag = if (isFav) " ★" else ""
                subView.text = "$prefix • ${item?.subtitle.orEmpty()}$folderTag$favTag"
                subView.setTextColor(if (isCurrent) 0xFFD49A3A.toInt() else defaultSubColor)
                subView.textSize = 10.5f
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

    private fun extractFolderName(pathOrName: String?): String {
        if (pathOrName.isNullOrBlank()) return "عام"
        return try {
            val cleanPath = pathOrName.trim('/')
            val parts = cleanPath.split('/')
            if (parts.size >= 2) {
                parts[parts.size - 2].ifBlank { "عام" }
            } else {
                File(cleanPath).parentFile?.name?.ifBlank { "عام" } ?: "عام"
            }
        } catch (_: Exception) {
            "عام"
        }
    }

    private fun formatMillis(ms: Int): String {
        val totalSec = (ms / 1000).coerceAtLeast(0)
        val mins = totalSec / 60
        val secs = totalSec % 60
        return String.format(Locale.US, "%02d:%02d", mins, secs)
    }

    private fun updateTabStyles() {
        val activeBg = makePillDrawable(0xFFE59A24.toInt(), null)
        val inactiveBg = if (isLightTheme) {
            makePillDrawable(0xFFECE9E2.toInt(), 0xFFD5D0C5.toInt())
        } else {
            makePillDrawable(0xFF1B1B24.toInt(), 0xFF2C2C3A.toInt())
        }
        val activeText = 0xFF070709.toInt()
        val inactiveText = if (isLightTheme) 0xFF22222A.toInt() else 0xFFE2E2EC.toInt()

        val tabs = listOf(
            btnTabAudio to MediaTab.AUDIO,
            btnTabVideos to MediaTab.VIDEO_SOUND,
            btnTabFolders to MediaTab.FOLDERS,
            btnTabFav to MediaTab.FAVORITES
        )

        tabs.forEach { (btn, tab) ->
            val selected = activeTab == tab
            btn.background = if (selected) activeBg else inactiveBg
            btn.setTextColor(if (selected) activeText else inactiveText)
        }
    }

    private fun applyFilterAndTab() {
        updateTabStyles()
        val query = etSearch.text?.toString()?.trim()?.lowercase().orEmpty()
        val allMedia = audioItems + videoItems

        val sourceList = when (activeTab) {
            MediaTab.AUDIO -> audioItems
            MediaTab.VIDEO_SOUND -> videoItems
            MediaTab.FOLDERS -> {
                val filter = selectedFolderFilter
                if (filter != null) {
                    allMedia.filter { it.folderName.equals(filter, ignoreCase = true) }
                } else {
                    allMedia
                }
            }
            MediaTab.FAVORITES -> allMedia.filter { favoriteIds.contains(it.id) }
        }

        visibleItems.clear()
        if (query.isEmpty()) {
            visibleItems.addAll(sourceList)
        } else {
            visibleItems.addAll(
                sourceList.filter {
                    it.title.lowercase().contains(query) ||
                        it.subtitle.lowercase().contains(query) ||
                        it.folderName.lowercase().contains(query)
                }
            )
        }

        currentIndex = visibleItems.indexOfFirst { it.id == currentPlayingTrack?.id }

        val titles = visibleItems.map { it.title }
        adapter.clear()
        adapter.addAll(titles)
        adapter.notifyDataSetChanged()

        val label = when (activeTab) {
            MediaTab.AUDIO -> "${visibleItems.size} مقطع"
            MediaTab.VIDEO_SOUND -> "${visibleItems.size} فيديو"
            MediaTab.FOLDERS -> selectedFolderFilter?.let { "$it (${visibleItems.size})" }
                ?: "${visibleItems.size} ملف"
            MediaTab.FAVORITES -> "${visibleItems.size} مفضل"
        }
        tvCount.text = label
    }

    private fun setupControls() {
        btnThemeToggle.setOnClickListener {
            isLightTheme = !isLightTheme
            applyThemeColors()
            savePreferences()
        }

        btnTabAudio.setOnClickListener {
            selectedFolderFilter = null
            activeTab = MediaTab.AUDIO
            applyFilterAndTab()
        }

        btnTabVideos.setOnClickListener {
            selectedFolderFilter = null
            activeTab = MediaTab.VIDEO_SOUND
            applyFilterAndTab()
        }

        btnTabFolders.setOnClickListener {
            activeTab = MediaTab.FOLDERS
            val folders = (audioItems + videoItems)
                .map { it.folderName }
                .distinct()
                .sorted()
            if (folders.isNotEmpty()) {
                val currentIdx = folders.indexOfFirst { it.equals(selectedFolderFilter, ignoreCase = true) }
                val nextFolder = if (currentIdx < 0) folders.first() else folders[(currentIdx + 1) % folders.size]
                selectedFolderFilter = nextFolder
                tvStatus.text = "مجلد: $nextFolder (اضغط المجلدات للتبديل)"
            }
            applyFilterAndTab()
        }

        btnTabFav.setOnClickListener {
            selectedFolderFilter = null
            activeTab = MediaTab.FAVORITES
            applyFilterAndTab()
        }

        btnShuffleAll.setOnClickListener {
            isShuffle = true
            btnShuffle.setTextColor(0xFFE59A24.toInt())
            savePreferences()
            if (visibleItems.isNotEmpty()) {
                playTrackAt(Random.nextInt(visibleItems.size), 0)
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
            savePreferences()
            applyFilterAndTab()
        }

        btnShuffle.setOnClickListener {
            isShuffle = !isShuffle
            btnShuffle.setTextColor(if (isShuffle) 0xFFE59A24.toInt() else 0xFFD4D4DF.toInt())
            tvStatus.text = if (isShuffle) "التشغيل العشوائي مفعّل" else "التشغيل العشوائي متوقف"
            savePreferences()
        }

        btnRewind10.setOnClickListener {
            playbackService?.seekBy(-10_000)
            tvStatus.text = "رجوع 10 ثوانٍ"
        }

        btnForward10.setOnClickListener {
            playbackService?.seekBy(10_000)
            tvStatus.text = "تقديم 10 ثوانٍ"
        }

        btnRepeat.setOnClickListener {
            isRepeat = !isRepeat
            btnRepeat.setTextColor(if (isRepeat) 0xFFE59A24.toInt() else 0xFFD4D4DF.toInt())
            playbackService?.setLoopingTrack(isRepeat)
            tvStatus.text = if (isRepeat) "تكرار المقطع مفعّل" else "تكرار المقطع متوقف"
            savePreferences()
        }

        btnPlayPause.setOnClickListener {
            val svc = playbackService
            if (svc?.currentTrack == null) {
                val targetTrack = pendingRestoreTrack
                if (targetTrack != null) {
                    val idx = visibleItems.indexOfFirst { it.id == targetTrack.id }
                    if (idx >= 0) {
                        playTrackAt(idx, pendingRestorePosMs)
                        pendingRestoreTrack = null
                        pendingRestorePosMs = 0
                        return@setOnClickListener
                    }
                }
                if (visibleItems.isNotEmpty()) {
                    playTrackAt(if (currentIndex in visibleItems.indices) currentIndex else 0, 0)
                }
                return@setOnClickListener
            }

            svc.togglePlayPause()
        }

        btnNext.setOnClickListener {
            playNextTrack()
        }

        btnPrev.setOnClickListener {
            val svc = playbackService
            if (svc != null && svc.currentPositionMs() > 3000) {
                svc.seekTo(0)
                tvStatus.text = "إعادة من البداية"
                return@setOnClickListener
            }
            if (visibleItems.isNotEmpty()) {
                val prev = if (currentIndex <= 0) visibleItems.lastIndex else currentIndex - 1
                playTrackAt(prev, 0)
            }
        }

        btnEqPreset.setOnClickListener {
            val svc = playbackService
            if (svc != null) {
                val presetName = svc.cycleEqPreset()
                btnEqPreset.text = "EQ: $presetName"
                tvStatus.text = "معادل الصوت: $presetName"
                savePreferences()
            }
        }

        listTracks.setOnItemClickListener { _, _, position, _ ->
            playTrackAt(position, 0)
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
                    playbackService?.seekTo(progress)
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
                playbackService?.setPlaybackSpeed(speed)
                savePreferences()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekDepth.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                currentDepthProgress = progress
                val percent = (progress * 100) / 1000
                tvDepthLabel.text = "العمق: $percent%"
                playbackService?.setSoundDepth(progress)
                savePreferences()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }

    private fun playNextTrack() {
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
        playTrackAt(next, 0)
    }

    private fun playTrackAt(index: Int, startPositionMs: Int) {
        if (index !in visibleItems.indices) return
        val item = visibleItems[index]
        currentIndex = index
        currentPlayingTrack = item
        lastSavedTrackId = item.id
        lastSavedPosMs = startPositionMs

        val cover = extractCoverBitmap(item)
        updateCoverView(item, cover)

        tvCurrentTrack.text = item.title
        btnFavCurrent.text = if (favoriteIds.contains(item.id)) "♥" else "♡"
        adapter.notifyDataSetChanged()
        savePreferences()

        val svc = playbackService
        if (svc != null) {
            svc.setPlaybackSpeed(currentSpeed)
            svc.setSoundDepth(currentDepthProgress)
            svc.setLoopingTrack(isRepeat)
            svc.playTrack(item, index, cover, startPositionMs)
        } else {
            bindPlaybackService()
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
        restoreLastSavedTrackState()

        tvStatus.text = if (audioItems.isEmpty() && videoItems.isEmpty()) {
            "لم يتم العثور على ملفات صوتية أو فيديو"
        } else {
            "جاهز • صوت: ${audioItems.size} | فيديو: ${videoItems.size}"
        }
    }

    private fun restoreLastSavedTrackState() {
        val savedId = lastSavedTrackId ?: return
        val found = (audioItems + videoItems).firstOrNull { it.id == savedId } ?: return
        pendingRestoreTrack = found
        pendingRestorePosMs = lastSavedPosMs
        if (currentPlayingTrack == null) {
            currentPlayingTrack = found
            tvCurrentTrack.text = found.title
            btnFavCurrent.text = if (favoriteIds.contains(found.id)) "♥" else "♡"
            tvElapsed.text = formatMillis(lastSavedPosMs)
            updateCoverView(found, null)
            adapter.notifyDataSetChanged()
        }
    }

    private fun loadAudioCollection() {
        try {
            val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            } else {
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            }

            val hasRelativePath = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
            val projection = if (hasRelativePath) {
                arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.DISPLAY_NAME,
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.RELATIVE_PATH
                )
            } else {
                arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.DISPLAY_NAME,
                    MediaStore.Audio.Media.ARTIST
                )
            }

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
                val relCol = if (hasRelativePath) {
                    cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                } else {
                    -1
                }

                var idx = 0
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val raw = cursor.getString(titleCol) ?: cursor.getString(nameCol) ?: ""
                    val artist = cursor.getString(artistCol)?.takeIf {
                        it.isNotBlank() && !it.equals("<unknown>", true)
                    } ?: "ملف صوتي"
                    val folder = if (relCol >= 0) {
                        extractFolderName(cursor.getString(relCol))
                    } else {
                        "Audio"
                    }

                    val contentUri = Uri.withAppendedPath(uri, id.toString())
                    audioItems.add(
                        MediaItemTrack(
                            id = "aud_$id",
                            title = cleanTitle(raw, idx),
                            subtitle = artist,
                            folderName = folder,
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

            val hasRelativePath = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
            val projection = if (hasRelativePath) {
                arrayOf(
                    MediaStore.Video.Media._ID,
                    MediaStore.Video.Media.TITLE,
                    MediaStore.Video.Media.DISPLAY_NAME,
                    MediaStore.Video.Media.DURATION,
                    MediaStore.Video.Media.RELATIVE_PATH
                )
            } else {
                arrayOf(
                    MediaStore.Video.Media._ID,
                    MediaStore.Video.Media.TITLE,
                    MediaStore.Video.Media.DISPLAY_NAME,
                    MediaStore.Video.Media.DURATION
                )
            }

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
                val relCol = if (hasRelativePath) {
                    cursor.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
                } else {
                    -1
                }

                var idx = 0
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val raw = cursor.getString(titleCol) ?: cursor.getString(nameCol) ?: ""
                    val durMs = cursor.getInt(durCol)
                    val durText = if (durMs > 0) formatMillis(durMs) else "فيديو"
                    val folder = if (relCol >= 0) {
                        extractFolderName(cursor.getString(relCol))
                    } else {
                        "Video"
                    }

                    val contentUri = Uri.withAppendedPath(uri, id.toString())
                    videoItems.add(
                        MediaItemTrack(
                            id = "vid_$id",
                            title = cleanTitle(raw, idx),
                            subtitle = durText,
                            folderName = folder,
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

    override fun onTrackChanged(track: MediaItemTrack?, index: Int) {
        runOnUiThread {
            currentPlayingTrack = track
            currentIndex = visibleItems.indexOfFirst { it.id == track?.id }
            tvCurrentTrack.text = track?.title ?: "QSY Music"
            btnFavCurrent.text = if (track != null && favoriteIds.contains(track.id)) "♥" else "♡"
            val dur = playbackService?.durationMs() ?: 1
            seekBar.max = dur
            tvDuration.text = formatMillis(dur)
            updateCoverView(track, playbackService?.currentCover)
            adapter.notifyDataSetChanged()
            savePreferences()
        }
    }

    override fun onPlaybackStateChanged(isPlaying: Boolean) {
        runOnUiThread {
            btnPlayPause.text = if (isPlaying) "إيقاف" else "تشغيل"
            val isVid = currentPlayingTrack?.isVideo == true
            tvStatus.text = when {
                isPlaying && isVid -> "قيد التشغيل • صوت الفيديو فقط"
                isPlaying -> "قيد التشغيل • خلفية وسماعات"
                currentPlayingTrack != null -> "متوقف مؤقتاً"
                else -> "جاهز"
            }
            savePreferences()
        }
    }

    override fun onTrackCompleted() {
        runOnUiThread {
            playNextTrack()
        }
    }

    override fun onError(message: String) {
        runOnUiThread {
            tvStatus.text = message
        }
    }

    override fun onPause() {
        savePreferences()
        super.onPause()
    }

    override fun onDestroy() {
        savePreferences()
        handler.removeCallbacks(progressRunnable)
        if (isBound) {
            try {
                playbackService?.setListener(null)
                unbindService(serviceConnection)
            } catch (_: Exception) {
            }
            isBound = false
        }
        super.onDestroy()
    }
}
