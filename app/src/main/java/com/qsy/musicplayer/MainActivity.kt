package com.qsy.musicplayer

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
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
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.Executors

data class MediaItem(
    val id: Long,
    val uriString: String,
    val rawTitle: String,
    val defaultTitle: String,
    val defaultArtist: String,
    val defaultAlbum: String,
    val folderName: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val dateAddedSec: Long,
    val isVideo: Boolean
)

data class GroupBucket(
    val key: String,
    val name: String,
    val subtitle: String,
    val items: List<MediaItem>
)

enum class TabMode {
    AUDIO, PLAYLISTS, ALBUMS, FOLDERS, VIDEOS, FAVORITES
}

enum class RepeatMode {
    NONE, ALL, ONE
}

enum class SortMode(val label: String) {
    DATE_DESC("الأحدث إضافة"),
    NAME_ASC("الاسم (أ - ي)"),
    NAME_DESC("الاسم (ي - أ)"),
    SIZE_DESC("الحجم (الأكبر - الأصغر)"),
    SIZE_ASC("الحجم (الأصغر - الأكبر)"),
    DURATION_DESC("المدة (الأطول - الأقصر)"),
    DURATION_ASC("المدة (الأقصر - الأطول)")
}

private enum class ImagePickTarget {
    WALLPAPER, TRACK_COVER, ALBUM_COVER
}

class MainActivity : AppCompatActivity() {

    private val prefs by lazy { getSharedPreferences("qsy_music_prefs", Context.MODE_PRIVATE) }
    private val handler = Handler(Looper.getMainLooper())
    private val thumbExecutor = Executors.newFixedThreadPool(3)

    private val thumbCache = object : LruCache<String, Bitmap>(160) {
        override fun sizeOf(key: String, value: Bitmap): Int = 1
    }

    private var playbackService: PlaybackService? = null
    private var isBound = false

    private var allAudio: List<MediaItem> = emptyList()
    private var allVideos: List<MediaItem> = emptyList()
    private var displayedItems: List<MediaItem> = emptyList()
    private var displayedAlbums: List<GroupBucket> = emptyList()
    private var displayedFolders: List<GroupBucket> = emptyList()
    private var displayedVideoFolders: List<GroupBucket> = emptyList()
    private var playlistNamesDisplay: List<String> = emptyList()

    private var currentTab: TabMode = TabMode.AUDIO
    private var selectedAlbumKey: String? = null
    private var selectedFolder: GroupBucket? = null
    private var selectedVideoFolder: GroupBucket? = null
    private var selectedCustomPlaylist: String? = null
    private var activeQueue: List<MediaItem> = emptyList()
    private var currentIndex: Int = -1
    private var currentPlayingItem: MediaItem? = null
    private var currentCoverBitmap: Bitmap? = null

    private var isShuffle: Boolean = false
    private var repeatMode: RepeatMode = RepeatMode.NONE
    private var sortMode: SortMode = SortMode.DATE_DESC
    private var isDarkTheme: Boolean = true
    private var isSoundPanelOpen: Boolean = false
    private var isWallpaperPanelOpen: Boolean = false
    private var isClassicDeckOpen: Boolean = false
    private var isUserSeeking: Boolean = false
    private var ambientAnimator: ObjectAnimator? = null

    private var pendingPickTarget: ImagePickTarget? = null
    private var pendingEditItem: MediaItem? = null
    private var pendingEditAlbumKey: String? = null
    private var pendingTrackCoverDraftPath: String? = null
    private var pendingAlbumCoverDraftPath: String? = null
    private var onDraftCoverPickedListener: ((String) -> Unit)? = null
    private var rawWallpaperBitmap: Bitmap? = null

    private lateinit var rootLayout: LinearLayout
    private lateinit var ivWallpaper: ImageView
    private lateinit var vWallpaperShade: View
    private lateinit var tvAppTitle: TextView
    private lateinit var btnWallpaperStudio: Button
    private lateinit var btnThemeToggle: Button
    private lateinit var tvCount: TextView

    private lateinit var wallpaperStudioPanel: LinearLayout
    private lateinit var btnPickWallpaper: Button
    private lateinit var btnClearWallpaper: Button
    private lateinit var tvShadeLabel: TextView
    private lateinit var seekWallpaperShade: SeekBar
    private lateinit var tvBlurLabel: TextView
    private lateinit var seekWallpaperBlur: SeekBar

    private lateinit var btnTabAudio: Button
    private lateinit var btnTabPlaylists: Button
    private lateinit var btnTabAlbums: Button
    private lateinit var btnTabFolders: Button
    private lateinit var btnTabVideos: Button
    private lateinit var btnTabFav: Button

    private lateinit var etSearch: EditText
    private lateinit var btnSort: Button
    private lateinit var btnShuffleAll: Button
    private lateinit var listTracks: ListView

    private lateinit var playerPanel: LinearLayout
    private lateinit var trackInfoClickArea: LinearLayout
    private lateinit var ivCover: ImageView
    private lateinit var tvCurrentTrack: TextView
    private lateinit var tvStatus: TextView
    private lateinit var btnOpenClassicDeck: Button
    private lateinit var btnFavCurrent: Button

    private lateinit var tvElapsed: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var tvDuration: TextView

    private lateinit var btnShuffle: ImageButton
    private lateinit var btnRewind10: ImageButton
    private lateinit var btnPrev: ImageButton
    private lateinit var btnPlayPause: ImageButton
    private lateinit var btnNext: ImageButton
    private lateinit var btnForward10: ImageButton
    private lateinit var btnRepeat: ImageButton

    private lateinit var soundStudioPanel: LinearLayout
    private lateinit var tvSpeedLabel: TextView
    private lateinit var seekSpeed: SeekBar
    private lateinit var btnEqPreset: Button
    private lateinit var tvDepthLabel: TextView
    private lateinit var seekDepth: SeekBar

    private lateinit var classicDeckOverlay: View
    private lateinit var deckAmbientGlow: View
    private lateinit var btnDeckBack: Button
    private lateinit var btnDeckEqToggle: Button
    private lateinit var ivDeckCover: ImageView
    private lateinit var tvDeckTitle: TextView
    private lateinit var tvDeckArtist: TextView
    private lateinit var btnDeckFav: Button
    private lateinit var tvDeckElapsed: TextView
    private lateinit var seekDeckBar: SeekBar
    private lateinit var tvDeckDuration: TextView
    private lateinit var btnDeckShuffle: ImageButton
    private lateinit var btnDeckPrev: ImageButton
    private lateinit var btnDeckPlayPause: ImageButton
    private lateinit var btnDeckNext: ImageButton
    private lateinit var btnDeckRepeat: ImageButton

    private val mediaControlReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                PlaybackService.ACTION_NEXT -> playNext()
                PlaybackService.ACTION_PREV -> playPrevious()
            }
        }
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? PlaybackService.LocalBinder ?: return
            playbackService = binder.getService()
            isBound = true
            playbackService?.onStateChanged = {
                runOnUiThread { refreshPlaybackUi() }
            }
            playbackService?.onTrackEnded = {
                runOnUiThread { handleTrackEnded() }
            }
            restoreSavedAudioSettings()
            syncCurrentTrackFromServiceOrPrefs()
            refreshPlaybackUi()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            playbackService = null
            isBound = false
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        loadLibrary()
        syncCurrentTrackFromServiceOrPrefs()
        refreshCurrentView()
    }

    private val galleryImagePicker = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        when (pendingPickTarget) {
            ImagePickTarget.WALLPAPER -> {
                val savedPath = copyUriToLocalFile(uri, "custom_wallpaper.jpg")
                if (savedPath != null) {
                    prefs.edit().putString("wallpaper_path", savedPath).apply()
                    rawWallpaperBitmap = decodeSampledBitmapFromFile(savedPath, 1080, 1920)
                    applyWallpaperAppearance()
                    Toast.makeText(this, "تم تعيين صورة الثيم", Toast.LENGTH_SHORT).show()
                }
            }
            ImagePickTarget.TRACK_COVER -> {
                val item = pendingEditItem ?: return@registerForActivityResult
                val fileName = "track_cover_${item.id}.jpg"
                val savedPath = copyUriToLocalFile(uri, fileName)
                if (savedPath != null) {
                    thumbCache.evictAll()
                    pendingTrackCoverDraftPath = savedPath
                    onDraftCoverPickedListener?.invoke(savedPath)
                }
            }
            ImagePickTarget.ALBUM_COVER -> {
                val albumKey = pendingEditAlbumKey ?: return@registerForActivityResult
                val safeKey = albumKey.hashCode().toString()
                val fileName = "album_cover_$safeKey.jpg"
                val savedPath = copyUriToLocalFile(uri, fileName)
                if (savedPath != null) {
                    thumbCache.evictAll()
                    pendingAlbumCoverDraftPath = savedPath
                    onDraftCoverPickedListener?.invoke(savedPath)
                }
            }
            null -> Unit
        }
        pendingPickTarget = null
    }

    private val progressTicker = object : Runnable {
        override fun run() {
            updateProgressUi()
            handler.postDelayed(this, 650)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        isDarkTheme = prefs.getBoolean("dark_theme", true)
        isShuffle = prefs.getBoolean("shuffle", false)
        repeatMode = RepeatMode.entries.getOrElse(prefs.getInt("repeat_mode", 0)) { RepeatMode.NONE }
        sortMode = SortMode.entries.getOrElse(prefs.getInt("sort_mode", 0)) { SortMode.DATE_DESC }

        bindViews()
        setupListeners()
        setupBackNavigation()
        restoreWallpaperSettings()
        applyTheme()
        registerMediaReceiver()
        bindAndStartService()

        checkPermissionsAndLoad()
        handler.post(progressTicker)
    }

    override fun onResume() {
        super.onResume()
        if (!isBound) {
            bindAndStartService()
        }
        tvCurrentTrack.isSelected = true
        tvDeckTitle.isSelected = true
        if (isClassicDeckOpen) {
            startAmbientGlowAnimation()
        }
        syncCurrentTrackFromServiceOrPrefs()
        refreshPlaybackUi()
    }

    override fun onPause() {
        super.onPause()
        stopAmbientGlowAnimation()
        playbackService?.saveCurrentPosition()
        currentPlayingItem?.let { item ->
            val pos = playbackService?.getCurrentPosition() ?: 0
            if (pos > 0) {
                prefs.edit()
                    .putString("last_uri", item.uriString)
                    .putString("last_title", getEffectiveTitle(item))
                    .putString("last_artist", getEffectiveArtist(item))
                    .putInt("last_position_ms", pos)
                    .apply()
            }
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    isClassicDeckOpen -> setClassicDeckVisible(false)
                    wallpaperStudioPanel.visibility == View.VISIBLE -> {
                        wallpaperStudioPanel.visibility = View.GONE
                        isWallpaperPanelOpen = false
                    }
                    selectedAlbumKey != null -> {
                        selectedAlbumKey = null
                        refreshCurrentView()
                    }
                    selectedFolder != null -> {
                        selectedFolder = null
                        refreshCurrentView()
                    }
                    selectedVideoFolder != null -> {
                        selectedVideoFolder = null
                        refreshCurrentView()
                    }
                    selectedCustomPlaylist != null -> {
                        selectedCustomPlaylist = null
                        refreshCurrentView()
                    }
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })
    }

    private fun bindViews() {
        rootLayout = findViewById(R.id.rootLayout)
        ivWallpaper = findViewById(R.id.ivWallpaper)
        vWallpaperShade = findViewById(R.id.vWallpaperShade)
        tvAppTitle = findViewById(R.id.tvAppTitle)
        btnWallpaperStudio = findViewById(R.id.btnWallpaperStudio)
        btnThemeToggle = findViewById(R.id.btnThemeToggle)
        tvCount = findViewById(R.id.tvCount)

        wallpaperStudioPanel = findViewById(R.id.wallpaperStudioPanel)
        btnPickWallpaper = findViewById(R.id.btnPickWallpaper)
        btnClearWallpaper = findViewById(R.id.btnClearWallpaper)
        tvShadeLabel = findViewById(R.id.tvShadeLabel)
        seekWallpaperShade = findViewById(R.id.seekWallpaperShade)
        tvBlurLabel = findViewById(R.id.tvBlurLabel)
        seekWallpaperBlur = findViewById(R.id.seekWallpaperBlur)

        btnTabAudio = findViewById(R.id.btnTabAudio)
        btnTabPlaylists = findViewById(R.id.btnTabPlaylists)
        btnTabAlbums = findViewById(R.id.btnTabAlbums)
        btnTabFolders = findViewById(R.id.btnTabFolders)
        btnTabVideos = findViewById(R.id.btnTabVideos)
        btnTabFav = findViewById(R.id.btnTabFav)

        etSearch = findViewById(R.id.etSearch)
        btnSort = findViewById(R.id.btnSort)
        btnShuffleAll = findViewById(R.id.btnShuffleAll)
        listTracks = findViewById(R.id.listTracks)

        playerPanel = findViewById(R.id.playerPanel)
        trackInfoClickArea = findViewById(R.id.trackInfoClickArea)
        ivCover = findViewById(R.id.ivCover)
        tvCurrentTrack = findViewById(R.id.tvCurrentTrack)
        tvStatus = findViewById(R.id.tvStatus)
        btnOpenClassicDeck = findViewById(R.id.btnOpenClassicDeck)
        btnFavCurrent = findViewById(R.id.btnFavCurrent)

        tvElapsed = findViewById(R.id.tvElapsed)
        seekBar = findViewById(R.id.seekBar)
        tvDuration = findViewById(R.id.tvDuration)

        btnShuffle = findViewById(R.id.btnShuffle)
        btnRewind10 = findViewById(R.id.btnRewind10)
        btnPrev = findViewById(R.id.btnPrev)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        btnNext = findViewById(R.id.btnNext)
        btnForward10 = findViewById(R.id.btnForward10)
        btnRepeat = findViewById(R.id.btnRepeat)

        soundStudioPanel = findViewById(R.id.soundStudioPanel)
        tvSpeedLabel = findViewById(R.id.tvSpeedLabel)
        seekSpeed = findViewById(R.id.seekSpeed)
        btnEqPreset = findViewById(R.id.btnEqPreset)
        tvDepthLabel = findViewById(R.id.tvDepthLabel)
        seekDepth = findViewById(R.id.seekDepth)

        classicDeckOverlay = findViewById(R.id.classicDeckOverlay)
        deckAmbientGlow = findViewById(R.id.deckAmbientGlow)
        btnDeckBack = findViewById(R.id.btnDeckBack)
        btnDeckEqToggle = findViewById(R.id.btnDeckEqToggle)
        ivDeckCover = findViewById(R.id.ivDeckCover)
        tvDeckTitle = findViewById(R.id.tvDeckTitle)
        tvDeckArtist = findViewById(R.id.tvDeckArtist)
        btnDeckFav = findViewById(R.id.btnDeckFav)
        tvDeckElapsed = findViewById(R.id.tvDeckElapsed)
        seekDeckBar = findViewById(R.id.seekDeckBar)
        tvDeckDuration = findViewById(R.id.tvDeckDuration)
        btnDeckShuffle = findViewById(R.id.btnDeckShuffle)
        btnDeckPrev = findViewById(R.id.btnDeckPrev)
        btnDeckPlayPause = findViewById(R.id.btnDeckPlayPause)
        btnDeckNext = findViewById(R.id.btnDeckNext)
        btnDeckRepeat = findViewById(R.id.btnDeckRepeat)

        tvCurrentTrack.isSelected = true
        tvDeckTitle.isSelected = true
    }

    private fun setupListeners() {
        btnWallpaperStudio.setOnClickListener {
            isWallpaperPanelOpen = !isWallpaperPanelOpen
            wallpaperStudioPanel.visibility = if (isWallpaperPanelOpen) View.VISIBLE else View.GONE
        }

        btnPickWallpaper.setOnClickListener {
            pendingPickTarget = ImagePickTarget.WALLPAPER
            galleryImagePicker.launch("image/*")
        }

        btnClearWallpaper.setOnClickListener {
            prefs.edit().remove("wallpaper_path").apply()
            rawWallpaperBitmap = null
            applyWallpaperAppearance()
            Toast.makeText(this, "تمت إزالة صورة الخلفية", Toast.LENGTH_SHORT).show()
        }

        seekWallpaperShade.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val pct = progress.coerceIn(1, 100)
                tvShadeLabel.text = "القتامة: $pct%"
                if (fromUser) {
                    prefs.edit().putInt("wallpaper_shade", pct).apply()
                    applyWallpaperShadeOnly(pct)
                }
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekWallpaperBlur.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val pct = progress.coerceIn(1, 100)
                tvBlurLabel.text = "الضبابية: $pct%"
                if (fromUser) {
                    prefs.edit().putInt("wallpaper_blur", pct).apply()
                    applyWallpaperBlurOnly(pct)
                }
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        btnThemeToggle.setOnClickListener {
            isDarkTheme = !isDarkTheme
            prefs.edit().putBoolean("dark_theme", isDarkTheme).apply()
            applyTheme()
            refreshCurrentView()
        }

        btnTabAudio.setOnClickListener { switchTab(TabMode.AUDIO) }
        btnTabPlaylists.setOnClickListener { switchTab(TabMode.PLAYLISTS) }
        btnTabAlbums.setOnClickListener { switchTab(TabMode.ALBUMS) }
        btnTabFolders.setOnClickListener { switchTab(TabMode.FOLDERS) }
        btnTabVideos.setOnClickListener { switchTab(TabMode.VIDEOS) }
        btnTabFav.setOnClickListener { switchTab(TabMode.FAVORITES) }

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                refreshCurrentView()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        btnSort.setOnClickListener {
            showSortDialog()
        }

        btnShuffleAll.setOnClickListener {
            val pool = when (currentTab) {
                TabMode.VIDEOS -> selectedVideoFolder?.items ?: allVideos
                TabMode.ALBUMS -> selectedAlbumKey?.let { getItemsForAlbumKey(it) } ?: allAudio
                TabMode.FOLDERS -> selectedFolder?.items ?: allAudio
                TabMode.PLAYLISTS -> getCurrentPlaylistItems() ?: allAudio
                TabMode.FAVORITES -> (allAudio + allVideos).filter { isFavorite(it.uriString) }
                TabMode.AUDIO -> allAudio
            }
            if (pool.isEmpty()) {
                Toast.makeText(this, "لا توجد مقاطع متاحة للخلط", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            isShuffle = true
            prefs.edit().putBoolean("shuffle", true).apply()
            activeQueue = pool.shuffled()
            playAtIndex(0, startFromMs = 0)
            updateModeButtonsUi()
        }

        listTracks.setOnItemClickListener { _, _, position, _ ->
            handleItemClick(position)
        }

        listTracks.setOnItemLongClickListener { _, _, position, _ ->
            handleItemLongClick(position)
            true
        }

        trackInfoClickArea.setOnClickListener { setClassicDeckVisible(true) }
        ivCover.setOnClickListener { setClassicDeckVisible(true) }
        btnOpenClassicDeck.setOnClickListener { setClassicDeckVisible(true) }
        btnDeckBack.setOnClickListener { setClassicDeckVisible(false) }

        btnDeckEqToggle.setOnClickListener {
            setClassicDeckVisible(false)
            isSoundPanelOpen = true
            soundStudioPanel.visibility = View.VISIBLE
        }

        btnFavCurrent.setOnClickListener { toggleCurrentFav() }
        btnDeckFav.setOnClickListener { toggleCurrentFav() }

        btnPlayPause.setOnClickListener { togglePlayPauseAction() }
        btnDeckPlayPause.setOnClickListener { togglePlayPauseAction() }

        btnNext.setOnClickListener { playNext() }
        btnDeckNext.setOnClickListener { playNext() }

        btnPrev.setOnClickListener { playPrevious() }
        btnDeckPrev.setOnClickListener { playPrevious() }

        btnRewind10.setOnClickListener {
            val svc = playbackService ?: return@setOnClickListener
            svc.seekTo((svc.getCurrentPosition() - 10_000).coerceAtLeast(0))
            updateProgressUi()
        }

        btnForward10.setOnClickListener {
            val svc = playbackService ?: return@setOnClickListener
            val dur = svc.getDuration()
            val target = if (dur > 0) (svc.getCurrentPosition() + 10_000).coerceAtMost(dur)
            else svc.getCurrentPosition() + 10_000
            svc.seekTo(target)
            updateProgressUi()
        }

        btnShuffle.setOnClickListener { toggleShuffleAction() }
        btnDeckShuffle.setOnClickListener { toggleShuffleAction() }

        btnRepeat.setOnClickListener { cycleRepeatAction() }
        btnDeckRepeat.setOnClickListener { cycleRepeatAction() }

        val seekChangeListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val text = formatTime(progress.toLong())
                    tvElapsed.text = text
                    tvDeckElapsed.text = text
                }
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {
                isUserSeeking = true
            }

            override fun onStopTrackingTouch(sb: SeekBar?) {
                isUserSeeking = false
                sb?.progress?.let { playbackService?.seekTo(it) }
            }
        }
        seekBar.setOnSeekBarChangeListener(seekChangeListener)
        seekDeckBar.setOnSeekBarChangeListener(seekChangeListener)

        seekSpeed.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val spd = 0.5f + (progress * 0.1f)
                tvSpeedLabel.text = String.format(Locale.US, "السرعة: %.1fx", spd)
                if (fromUser) {
                    prefs.edit().putFloat("playback_speed", spd).apply()
                    playbackService?.setPlaybackSpeed(spd)
                }
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        btnEqPreset.setOnClickListener {
            val nextPreset = prefs.getInt("eq_preset", 0) + 1
            prefs.edit().putInt("eq_preset", nextPreset).apply()
            playbackService?.setEqPreset(nextPreset)
            val eqName = playbackService?.getEqPresetName() ?: "عادي"
            btnEqPreset.text = "EQ: $eqName"
        }

        seekDepth.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val pct = (progress * 100) / 1000
                tvDepthLabel.text = "العمق: $pct%"
                if (fromUser) {
                    prefs.edit().putInt("sound_depth", progress).apply()
                    playbackService?.setDepth(progress)
                }
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }

    private fun restoreWallpaperSettings() {
        val shade = prefs.getInt("wallpaper_shade", 65).coerceIn(1, 100)
        val blur = prefs.getInt("wallpaper_blur", 25).coerceIn(1, 100)
        seekWallpaperShade.progress = shade
        seekWallpaperBlur.progress = blur
        tvShadeLabel.text = "القتامة: $shade%"
        tvBlurLabel.text = "الضبابية: $blur%"

        val path = prefs.getString("wallpaper_path", null)
        if (!path.isNullOrBlank()) {
            val file = File(path)
            if (file.exists()) {
                rawWallpaperBitmap = decodeSampledBitmapFromFile(path, 1080, 1920)
            }
        }
        applyWallpaperAppearance()
    }

    private fun applyWallpaperAppearance() {
        val shadePct = seekWallpaperShade.progress.coerceIn(1, 100)
        val blurPct = seekWallpaperBlur.progress.coerceIn(1, 100)
        val bmp = rawWallpaperBitmap

        if (bmp != null) {
            ivWallpaper.visibility = View.VISIBLE
            vWallpaperShade.visibility = View.VISIBLE
            applyWallpaperBlurOnly(blurPct)
            applyWallpaperShadeOnly(shadePct)
            rootLayout.setBackgroundColor(Color.TRANSPARENT)
        } else {
            ivWallpaper.visibility = View.GONE
            vWallpaperShade.visibility = View.GONE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ivWallpaper.setRenderEffect(null)
            }
            rootLayout.setBackgroundColor(
                if (isDarkTheme) Color.parseColor("#08080B") else Color.parseColor("#F4F4F8")
            )
        }
    }

    private fun applyWallpaperShadeOnly(shadePct: Int) {
        if (rawWallpaperBitmap == null) return
        vWallpaperShade.visibility = View.VISIBLE
        val alphaValue = ((shadePct / 100f) * 235f).toInt().coerceIn(2, 245)
        val baseColor = if (isDarkTheme) Color.parseColor("#08080B") else Color.parseColor("#F5F5FA")
        vWallpaperShade.setBackgroundColor(
            Color.argb(alphaValue, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor))
        )
    }

    private fun applyWallpaperBlurOnly(blurPct: Int) {
        val bmp = rawWallpaperBitmap ?: return
        ivWallpaper.visibility = View.VISIBLE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ivWallpaper.setImageBitmap(bmp)
            val radius = (blurPct / 100f) * 26f
            ivWallpaper.setRenderEffect(
                RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP)
            )
        } else {
            val factor = (1 + ((blurPct / 100f) * 12f).toInt()).coerceIn(1, 14)
            val targetW = (360 / factor).coerceAtLeast(18)
            val ratio = bmp.height.toFloat() / bmp.width.coerceAtLeast(1).toFloat()
            val targetH = (targetW * ratio).toInt().coerceAtLeast(18)
            val small = Bitmap.createScaledBitmap(bmp, targetW, targetH, true)
            ivWallpaper.setImageBitmap(Bitmap.createScaledBitmap(small, 360, (360 * ratio).toInt().coerceAtLeast(36), true))
        }
    }

    private fun decodeSampledBitmapFromFile(path: String, reqWidth: Int, reqHeight: Int): Bitmap? {
        return try {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, options)
            options.inSampleSize = calculateInSampleSize(options, reqWidth, reqHeight)
            options.inJustDecodeBounds = false
            BitmapFactory.decodeFile(path, options)
        } catch (_: Exception) {
            null
        }
    }

    private fun calculateInSampleSize(options: BitmapFactory.Options, reqWidth: Int, reqHeight: Int): Int {
        val height = options.outHeight
        val width = options.outWidth
        var inSampleSize = 1
        if (height > reqHeight || width > reqWidth) {
            val halfHeight = height / 2
            val halfWidth = width / 2
            while ((halfHeight / inSampleSize) >= reqHeight && (halfWidth / inSampleSize) >= reqWidth) {
                inSampleSize *= 2
            }
        }
        return inSampleSize.coerceAtLeast(1)
    }

    private fun copyUriToLocalFile(uri: Uri, targetName: String): String? {
        return try {
            val input = contentResolver.openInputStream(uri) ?: return null
            val outFile = File(filesDir, targetName)
            FileOutputStream(outFile).use { output ->
                input.copyTo(output)
            }
            input.close()
            outFile.absolutePath
        } catch (_: Exception) {
            null
        }
    }

    private fun getEffectiveTitle(item: MediaItem): String {
        val custom = prefs.getString("custom_title_${item.uriString}", null)?.trim()
        return if (!custom.isNullOrBlank()) custom else item.defaultTitle
    }

    private fun getEffectiveArtist(item: MediaItem): String {
        val custom = prefs.getString("custom_artist_${item.uriString}", null)?.trim()
        return if (!custom.isNullOrBlank()) custom else item.defaultArtist
    }

    private fun getEffectiveAlbum(item: MediaItem): String {
        val movedAlbum = prefs.getString("moved_album_${item.uriString}", null)?.trim()
        val baseAlbum = if (!movedAlbum.isNullOrBlank()) movedAlbum else item.defaultAlbum
        val renamedAlbum = prefs.getString("album_name_$baseAlbum", null)?.trim()
        return if (!renamedAlbum.isNullOrBlank()) renamedAlbum else baseAlbum
    }

    private fun getAlbumDisplayName(albumKey: String): String {
        val renamed = prefs.getString("album_name_$albumKey", null)?.trim()
        return if (!renamed.isNullOrBlank()) renamed else albumKey
    }

    private fun getTrackCoverBitmap(item: MediaItem, maxSize: Int = 512): Bitmap {
        val customCoverPath = prefs.getString("custom_cover_${item.uriString}", null)
        if (!customCoverPath.isNullOrBlank()) {
            val f = File(customCoverPath)
            if (f.exists()) {
                decodeSampledBitmapFromFile(customCoverPath, maxSize, maxSize)?.let { return it }
            }
        }
        val albumKey = getEffectiveAlbum(item)
        val albumCoverPath = prefs.getString("album_cover_$albumKey", null)
        if (!albumCoverPath.isNullOrBlank()) {
            val f = File(albumCoverPath)
            if (f.exists()) {
                decodeSampledBitmapFromFile(albumCoverPath, maxSize, maxSize)?.let { return it }
            }
        }
        return extractCoverBitmap(item.uriString, item.isVideo, maxSize)
            ?: generateClassicCover(getEffectiveTitle(item), maxSize)
    }

    private fun getAlbumCoverBitmap(albumKey: String, items: List<MediaItem>, maxSize: Int = 256): Bitmap {
        val albumCoverPath = prefs.getString("album_cover_$albumKey", null)
        if (!albumCoverPath.isNullOrBlank()) {
            val f = File(albumCoverPath)
            if (f.exists()) {
                decodeSampledBitmapFromFile(albumCoverPath, maxSize, maxSize)?.let { return it }
            }
        }
        val firstItem = items.firstOrNull()
        if (firstItem != null) {
            val trackPath = prefs.getString("custom_cover_${firstItem.uriString}", null)
            if (!trackPath.isNullOrBlank()) {
                val f = File(trackPath)
                if (f.exists()) {
                    decodeSampledBitmapFromFile(trackPath, maxSize, maxSize)?.let { return it }
                }
            }
            extractCoverBitmap(firstItem.uriString, firstItem.isVideo, maxSize)?.let { return it }
        }
        return generateClassicCover(getAlbumDisplayName(albumKey), maxSize)
    }

    private fun loadRowThumbnailAsync(
        cacheKey: String,
        targetView: ImageView,
        loader: () -> Bitmap
    ) {
        val cached = thumbCache.get(cacheKey)
        if (cached != null) {
            targetView.setImageBitmap(cached)
            return
        }
        val placeholder = generateClassicCover("Q&R", 128)
        targetView.setImageBitmap(placeholder)
        targetView.tag = cacheKey

        thumbExecutor.execute {
            val bmp = try {
                loader()
            } catch (_: Exception) {
                placeholder
            }
            thumbCache.put(cacheKey, bmp)
            runOnUiThread {
                if (targetView.tag == cacheKey) {
                    targetView.setImageBitmap(bmp)
                }
            }
        }
    }

    private fun showEditTrackDialog(item: MediaItem) {
        pendingEditItem = item
        pendingTrackCoverDraftPath = prefs.getString("custom_cover_${item.uriString}", null)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 20, 40, 10)
        }

        val etTitle = EditText(this).apply {
            setText(getEffectiveTitle(item))
            hint = "اسم الأغنية"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        val etArtist = EditText(this).apply {
            setText(getEffectiveArtist(item))
            hint = "اسم الفنان"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        val etAlbum = EditText(this).apply {
            setText(getEffectiveAlbum(item))
            hint = "اسم الألبوم"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }

        val ivPreview = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(180, 180).apply {
                topMargin = 16
            }
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageBitmap(getTrackCoverBitmap(item, 256))
        }

        val btnPickCover = Button(this).apply {
            text = "تغيير صورة الأغنية من الاستوديو"
            setOnClickListener {
                pendingPickTarget = ImagePickTarget.TRACK_COVER
                galleryImagePicker.launch("image/*")
            }
        }

        onDraftCoverPickedListener = { newPath ->
            decodeSampledBitmapFromFile(newPath, 256, 256)?.let { ivPreview.setImageBitmap(it) }
        }

        container.addView(etTitle)
        container.addView(etArtist)
        container.addView(etAlbum)
        container.addView(ivPreview)
        container.addView(btnPickCover)

        AlertDialog.Builder(this)
            .setTitle("تعديل بيانات الأغنية")
            .setView(container)
            .setPositiveButton("حفظ") { _, _ ->
                val newTitle = etTitle.text?.toString()?.trim().orEmpty()
                val newArtist = etArtist.text?.toString()?.trim().orEmpty()
                val newAlbum = etAlbum.text?.toString()?.trim().orEmpty()

                val editor = prefs.edit()
                if (newTitle.isNotEmpty() && newTitle != item.defaultTitle) {
                    editor.putString("custom_title_${item.uriString}", newTitle)
                } else {
                    editor.remove("custom_title_${item.uriString}")
                }

                if (newArtist.isNotEmpty() && newArtist != item.defaultArtist) {
                    editor.putString("custom_artist_${item.uriString}", newArtist)
                } else {
                    editor.remove("custom_artist_${item.uriString}")
                }

                if (newAlbum.isNotEmpty() && newAlbum != item.defaultAlbum) {
                    editor.putString("moved_album_${item.uriString}", newAlbum)
                } else {
                    editor.remove("moved_album_${item.uriString}")
                }

                pendingTrackCoverDraftPath?.let { path ->
                    editor.putString("custom_cover_${item.uriString}", path)
                }
                editor.apply()

                if (currentPlayingItem?.uriString == item.uriString) {
                    syncCurrentTrackFromServiceOrPrefs()
                }
                refreshCurrentView()
                Toast.makeText(this, "تم حفظ التعديلات", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("إلغاء") { _, _ ->
                onDraftCoverPickedListener = null
            }
            .show()
    }

    private fun showEditAlbumDialog(bucket: GroupBucket) {
        pendingEditAlbumKey = bucket.key
        pendingAlbumCoverDraftPath = prefs.getString("album_cover_${bucket.key}", null)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 20, 40, 10)
        }

        val etAlbumName = EditText(this).apply {
            setText(getAlbumDisplayName(bucket.key))
            hint = "اسم الألبوم"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }

        val ivPreview = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(180, 180).apply {
                topMargin = 16
            }
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageBitmap(getAlbumCoverBitmap(bucket.key, bucket.items, 256))
        }

        val btnPickCover = Button(this).apply {
            text = "تغيير صورة الألبوم من الاستوديو"
            setOnClickListener {
                pendingPickTarget = ImagePickTarget.ALBUM_COVER
                galleryImagePicker.launch("image/*")
            }
        }

        onDraftCoverPickedListener = { newPath ->
            decodeSampledBitmapFromFile(newPath, 256, 256)?.let { ivPreview.setImageBitmap(it) }
        }

        container.addView(etAlbumName)
        container.addView(ivPreview)
        container.addView(btnPickCover)

        AlertDialog.Builder(this)
            .setTitle("تعديل الألبوم")
            .setView(container)
            .setPositiveButton("حفظ") { _, _ ->
                val newName = etAlbumName.text?.toString()?.trim().orEmpty()
                val editor = prefs.edit()
                if (newName.isNotEmpty()) {
                    editor.putString("album_name_${bucket.key}", newName)
                }
                pendingAlbumCoverDraftPath?.let { path ->
                    editor.putString("album_cover_${bucket.key}", path)
                }
                editor.apply()

                if (currentPlayingItem != null && getEffectiveAlbum(currentPlayingItem!!) == (if (newName.isNotEmpty()) newName else bucket.key)) {
                    syncCurrentTrackFromServiceOrPrefs()
                }
                refreshCurrentView()
                Toast.makeText(this, "تم تحديث الألبوم", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("إلغاء") { _, _ ->
                onDraftCoverPickedListener = null
            }
            .show()
    }

    private fun setClassicDeckVisible(visible: Boolean) {
        isClassicDeckOpen = visible
        classicDeckOverlay.visibility = if (visible) View.VISIBLE else View.GONE
        if (visible) {
            startAmbientGlowAnimation()
        } else {
            stopAmbientGlowAnimation()
        }
        syncClassicDeckMetadata()
        refreshPlaybackUi()
    }

    private fun startAmbientGlowAnimation() {
        stopAmbientGlowAnimation()
        val moveX = PropertyValuesHolder.ofFloat(View.TRANSLATION_X, -38f, 38f)
        val moveY = PropertyValuesHolder.ofFloat(View.TRANSLATION_Y, -28f, 28f)
        val scaleX = PropertyValuesHolder.ofFloat(View.SCALE_X, 0.97f, 1.06f)
        val scaleY = PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.97f, 1.06f)
        ambientAnimator = ObjectAnimator.ofPropertyValuesHolder(deckAmbientGlow, moveX, moveY, scaleX, scaleY).apply {
            duration = 6500L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
    }

    private fun stopAmbientGlowAnimation() {
        ambientAnimator?.cancel()
        ambientAnimator = null
    }

    private fun syncClassicDeckMetadata() {
        val item = currentPlayingItem
        if (item != null) {
            val title = getEffectiveTitle(item)
            val artist = getEffectiveArtist(item)
            val album = getEffectiveAlbum(item)
            tvDeckTitle.text = title
            tvDeckTitle.isSelected = true
            tvDeckArtist.text = "$artist • $album"
            ivDeckCover.setImageBitmap(currentCoverBitmap ?: getTrackCoverBitmap(item, 640))
        } else {
            tvDeckTitle.text = "Q&R Music"
            tvDeckTitle.isSelected = true
            tvDeckArtist.text = "اختر مقطعاً للتشغيل"
            ivDeckCover.setImageBitmap(currentCoverBitmap ?: generateClassicCover("Q&R", 480))
        }
        updateFavButtonUi()
    }

    private fun toggleCurrentFav() {
        val item = currentPlayingItem ?: return
        toggleFavorite(item.uriString)
        updateFavButtonUi()
        if (currentTab == TabMode.FAVORITES || currentTab == TabMode.PLAYLISTS) {
            refreshCurrentView()
        }
    }

    private fun togglePlayPauseAction() {
        val svc = playbackService
        if (svc != null && svc.isPlaying()) {
            svc.pausePlayback()
            refreshPlaybackUi()
            return
        }

        if (currentPlayingItem != null) {
            val item = currentPlayingItem!!
            val title = getEffectiveTitle(item)
            val artist = getEffectiveArtist(item)
            val resumePos = svc?.getRestoredPosition() ?: prefs.getInt("last_position_ms", 0)
            val cover = currentCoverBitmap ?: getTrackCoverBitmap(item, 512)
            currentCoverBitmap = cover
            if (svc != null) {
                if (svc.getDuration() > 0) {
                    svc.resumePlayback()
                } else {
                    svc.playUri(this, item.uriString, title, artist, cover, resumePos)
                }
            } else {
                bindAndStartService()
                handler.postDelayed({
                    playbackService?.playUri(this, item.uriString, title, artist, cover, resumePos)
                }, 250)
            }
            refreshPlaybackUi()
            return
        }

        val fallbackList = if (displayedItems.isNotEmpty()) displayedItems else allAudio
        if (fallbackList.isNotEmpty()) {
            activeQueue = fallbackList
            playAtIndex(0, startFromMs = 0)
        }
        refreshPlaybackUi()
    }

    private fun toggleShuffleAction() {
        isShuffle = !isShuffle
        prefs.edit().putBoolean("shuffle", isShuffle).apply()
        updateModeButtonsUi()
        Toast.makeText(
            this,
            if (isShuffle) "التشغيل العشوائي: مفعّل" else "التشغيل العشوائي: متوقف",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun cycleRepeatAction() {
        repeatMode = when (repeatMode) {
            RepeatMode.NONE -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.NONE
        }
        prefs.edit().putInt("repeat_mode", repeatMode.ordinal).apply()
        updateModeButtonsUi()
        val msg = when (repeatMode) {
            RepeatMode.NONE -> "التكرار: متوقف"
            RepeatMode.ALL -> "التكرار: الكل"
            RepeatMode.ONE -> "التكرار: مقطع واحد"
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun syncCurrentTrackFromServiceOrPrefs() {
        val allMedia = allAudio + allVideos
        val lastUri = prefs.getString("last_uri", null)
        if (!lastUri.isNullOrBlank()) {
            val matched = allMedia.find { it.uriString == lastUri }
            if (matched != null) {
                currentPlayingItem = matched
                if (activeQueue.isEmpty() && allAudio.isNotEmpty()) {
                    activeQueue = allAudio
                    currentIndex = activeQueue.indexOfFirst { it.uriString == matched.uriString }.coerceAtLeast(0)
                }
                val title = getEffectiveTitle(matched)
                val artist = getEffectiveArtist(matched)
                val album = getEffectiveAlbum(matched)
                val cover = getTrackCoverBitmap(matched, 512)
                currentCoverBitmap = cover
                ivCover.setImageBitmap(cover)
                tvCurrentTrack.text = title
                tvCurrentTrack.isSelected = true
                tvStatus.text = "$artist • $album"
                val durText = formatTime(matched.durationMs)
                tvDuration.text = durText
                tvDeckDuration.text = durText

                val savedPos = playbackService?.getRestoredPosition() ?: prefs.getInt("last_position_ms", 0)
                if (!isUserSeeking) {
                    val maxDur = if (matched.durationMs > 0) matched.durationMs.toInt() else 100
                    val safePos = savedPos.coerceAtMost(maxDur)
                    val posText = formatTime(safePos.toLong())
                    seekBar.max = maxDur
                    seekBar.progress = safePos
                    tvElapsed.text = posText

                    seekDeckBar.max = maxDur
                    seekDeckBar.progress = safePos
                    tvDeckElapsed.text = posText
                }
                syncClassicDeckMetadata()
                updateFavButtonUi()
            }
        }
    }

    private fun showSortDialog() {
        val modes = SortMode.entries
        val labels = modes.map { it.label }.toTypedArray()
        val checked = modes.indexOf(sortMode).coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle("ترتيب المقاطع")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                sortMode = modes[which]
                prefs.edit().putInt("sort_mode", sortMode.ordinal).apply()
                btnSort.setTextColor(
                    if (sortMode != SortMode.DATE_DESC) Color.parseColor("#E59A24")
                    else if (isDarkTheme) Color.parseColor("#E2E2EC") else Color.parseColor("#1D1D24")
                )
                refreshCurrentView()
                dialog.dismiss()
            }
            .show()
    }

    private fun applySort(items: List<MediaItem>): List<MediaItem> {
        return when (sortMode) {
            SortMode.DATE_DESC -> items.sortedByDescending { it.dateAddedSec }
            SortMode.NAME_ASC -> items.sortedBy { getEffectiveTitle(it).lowercase(Locale.getDefault()) }
            SortMode.NAME_DESC -> items.sortedByDescending { getEffectiveTitle(it).lowercase(Locale.getDefault()) }
            SortMode.SIZE_DESC -> items.sortedByDescending { it.sizeBytes }
            SortMode.SIZE_ASC -> items.sortedBy { it.sizeBytes }
            SortMode.DURATION_DESC -> items.sortedByDescending { it.durationMs }
            SortMode.DURATION_ASC -> items.sortedBy { it.durationMs }
        }
    }

    private fun switchTab(tab: TabMode) {
        currentTab = tab
        if (tab != TabMode.ALBUMS) selectedAlbumKey = null
        if (tab != TabMode.FOLDERS) selectedFolder = null
        if (tab != TabMode.VIDEOS) selectedVideoFolder = null
        if (tab != TabMode.PLAYLISTS) selectedCustomPlaylist = null
        updateTabButtonsUi()
        refreshCurrentView()
    }

    private fun updateTabButtonsUi() {
        val tabs = listOf(
            TabMode.AUDIO to btnTabAudio,
            TabMode.PLAYLISTS to btnTabPlaylists,
            TabMode.ALBUMS to btnTabAlbums,
            TabMode.FOLDERS to btnTabFolders,
            TabMode.VIDEOS to btnTabVideos,
            TabMode.FAVORITES to btnTabFav
        )
        for ((mode, btn) in tabs) {
            if (mode == currentTab) {
                btn.setBackgroundResource(R.drawable.bg_pill_bronze)
                btn.setTextColor(Color.parseColor("#08080B"))
                btn.setTypeface(btn.typeface, Typeface.BOLD)
            } else {
                btn.setBackgroundResource(R.drawable.bg_pill_dark)
                btn.setTextColor(if (isDarkTheme) Color.parseColor("#E2E2EC") else Color.parseColor("#1D1D24"))
                btn.setTypeface(btn.typeface, Typeface.NORMAL)
            }
        }
    }

    private fun applyTheme() {
        if (isDarkTheme) {
            tvAppTitle.setTextColor(Color.WHITE)
            btnThemeToggle.text = "داكن"
            etSearch.setTextColor(Color.WHITE)
            etSearch.setHintTextColor(Color.parseColor("#8E8E9E"))
            tvCurrentTrack.setTextColor(Color.WHITE)
            tvStatus.setTextColor(Color.parseColor("#A4A4B2"))
            tvElapsed.setTextColor(Color.parseColor("#C2C2CE"))
            tvDuration.setTextColor(Color.parseColor("#C2C2CE"))
        } else {
            tvAppTitle.setTextColor(Color.parseColor("#111116"))
            btnThemeToggle.text = "فاتح"
            etSearch.setTextColor(Color.parseColor("#111116"))
            etSearch.setHintTextColor(Color.parseColor("#666675"))
            tvCurrentTrack.setTextColor(Color.parseColor("#111116"))
            tvStatus.setTextColor(Color.parseColor("#4B4B5A"))
            tvElapsed.setTextColor(Color.parseColor("#3B3B48"))
            tvDuration.setTextColor(Color.parseColor("#3B3B48"))
        }
        applyWallpaperAppearance()

        val iconColor = if (isDarkTheme) Color.WHITE else Color.parseColor("#111116")
        btnPrev.setColorFilter(iconColor, PorterDuff.Mode.SRC_IN)
        btnNext.setColorFilter(iconColor, PorterDuff.Mode.SRC_IN)
        btnRewind10.setColorFilter(iconColor, PorterDuff.Mode.SRC_IN)
        btnForward10.setColorFilter(iconColor, PorterDuff.Mode.SRC_IN)

        btnDeckPrev.setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
        btnDeckNext.setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)

        btnSort.setTextColor(
            if (sortMode != SortMode.DATE_DESC) Color.parseColor("#E59A24")
            else if (isDarkTheme) Color.parseColor("#E2E2EC") else Color.parseColor("#1D1D24")
        )
        updateTabButtonsUi()
        updateModeButtonsUi()
    }

    private fun updateModeButtonsUi() {
        val normalIconColor = if (isDarkTheme) Color.WHITE else Color.parseColor("#111116")
        val activeColor = Color.parseColor("#E59A24")

        val shuffleTint = if (isShuffle) activeColor else normalIconColor
        val repeatTint = if (repeatMode != RepeatMode.NONE) activeColor else normalIconColor

        btnShuffle.setColorFilter(shuffleTint, PorterDuff.Mode.SRC_IN)
        btnRepeat.setColorFilter(repeatTint, PorterDuff.Mode.SRC_IN)

        btnDeckShuffle.setColorFilter(
            if (isShuffle) activeColor else Color.WHITE,
            PorterDuff.Mode.SRC_IN
        )
        btnDeckRepeat.setColorFilter(
            if (repeatMode != RepeatMode.NONE) activeColor else Color.WHITE,
            PorterDuff.Mode.SRC_IN
        )
    }

    private fun checkPermissionsAndLoad() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_AUDIO)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.READ_MEDIA_AUDIO)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_VIDEO)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.READ_MEDIA_VIDEO)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        } else {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }

        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        } else {
            loadLibrary()
            syncCurrentTrackFromServiceOrPrefs()
            refreshCurrentView()
        }
    }

    private fun loadLibrary() {
        allAudio = queryMedia(isVideo = false)
        allVideos = queryMedia(isVideo = true)
    }

    private fun queryMedia(isVideo: Boolean): List<MediaItem> {
        val result = mutableListOf<MediaItem>()
        val collection = if (isVideo) {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }

        val projection = mutableListOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DURATION,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_ADDED
        )
        if (!isVideo) {
            projection.add(MediaStore.Audio.AudioColumns.TITLE)
            projection.add(MediaStore.Audio.AudioColumns.ARTIST)
            projection.add(MediaStore.Audio.AudioColumns.ALBUM)
        } else {
            projection.add(MediaStore.Video.VideoColumns.ARTIST)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            projection.add(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
        } else {
            @Suppress("DEPRECATION")
            projection.add(MediaStore.MediaColumns.DATA)
        }

        try {
            contentResolver.query(
                collection,
                projection.toTypedArray(),
                null,
                null,
                "${MediaStore.MediaColumns.DATE_ADDED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameCol = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                val titleCol = if (!isVideo) cursor.getColumnIndex(MediaStore.Audio.AudioColumns.TITLE) else -1
                val artistCol = if (!isVideo) {
                    cursor.getColumnIndex(MediaStore.Audio.AudioColumns.ARTIST)
                } else {
                    cursor.getColumnIndex(MediaStore.Video.VideoColumns.ARTIST)
                }
                val albumCol = if (!isVideo) cursor.getColumnIndex(MediaStore.Audio.AudioColumns.ALBUM) else -1
                val durCol = cursor.getColumnIndex(MediaStore.MediaColumns.DURATION)
                val sizeCol = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val dateCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED)
                val bucketCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
                } else {
                    @Suppress("DEPRECATION")
                    cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                }

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val displayName = if (nameCol >= 0) cursor.getString(nameCol) ?: "" else ""
                    val rawTitle = if (titleCol >= 0) {
                        cursor.getString(titleCol)?.takeIf { it.isNotBlank() } ?: displayName
                    } else {
                        displayName
                    }
                    val artistRaw = if (artistCol >= 0) cursor.getString(artistCol) ?: "" else ""
                    val albumRaw = if (albumCol >= 0) cursor.getString(albumCol) ?: "" else ""
                    val durationMs = if (durCol >= 0) cursor.getLong(durCol) else 0L
                    val sizeBytes = if (sizeCol >= 0) cursor.getLong(sizeCol) else 0L
                    val dateSec = if (dateCol >= 0) cursor.getLong(dateCol) else 0L

                    val folder = if (bucketCol >= 0) {
                        val rawBucket = cursor.getString(bucketCol) ?: "عام"
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            rawBucket.ifBlank { "عام" }
                        } else {
                            extractFolderFromPath(rawBucket)
                        }
                    } else {
                        "عام"
                    }

                    val contentUri = Uri.withAppendedPath(collection, id.toString())
                    val cleanedTitle = sanitizeMediaTitle(rawTitle.ifBlank { displayName })
                    val cleanedArtist = sanitizeArtistName(artistRaw, isVideo)
                    val cleanedAlbum = sanitizeAlbumName(albumRaw, folder, isVideo)

                    result.add(
                        MediaItem(
                            id = id,
                            uriString = contentUri.toString(),
                            rawTitle = rawTitle,
                            defaultTitle = cleanedTitle,
                            defaultArtist = cleanedArtist,
                            defaultAlbum = cleanedAlbum,
                            folderName = folder,
                            durationMs = durationMs,
                            sizeBytes = sizeBytes,
                            dateAddedSec = dateSec,
                            isVideo = isVideo
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }

        return result
    }

    private fun extractFolderFromPath(path: String): String {
        val parts = path.split('/').filter { it.isNotBlank() }
        return if (parts.size >= 2) parts[parts.size - 2] else "عام"
    }

    private fun sanitizeMediaTitle(input: String): String {
        var text = input.trim()
        repeat(2) {
            if (text.contains("%")) {
                try {
                    val decoded = URLDecoder.decode(text, "UTF-8")
                    if (decoded.isNotBlank()) text = decoded
                } catch (_: Exception) {
                }
            }
        }
        text = text.replace(Regex("\\.(mp3|m4a|wav|ogg|flac|aac|opus|mp4|mkv|webm|3gp)$", RegexOption.IGNORE_CASE), "")
        text = text.replace('_', ' ').replace('+', ' ')
        text = text.replace(Regex("%[0-9A-Fa-f]{0,2}$"), "")
        text = text.replace(Regex("\\s+"), " ").trim()

        val isMostlyEncoded = text.count { it == '%' } >= 3
        val isOnlyDigitsOrCode = text.matches(Regex("^[0-9A-Za-z_-]{7,}$")) && !text.contains(" ")
        if (text.isBlank() || isMostlyEncoded || isOnlyDigitsOrCode) {
            return "مقطع صوتي"
        }
        return text
    }

    private fun sanitizeArtistName(raw: String, isVideo: Boolean): String {
        var clean = raw.trim()
        if (clean.contains("%")) {
            try {
                clean = URLDecoder.decode(clean, "UTF-8")
            } catch (_: Exception) {
            }
        }
        if (clean.isBlank() || clean.equals("<unknown>", ignoreCase = true) || clean == "unknown") {
            return if (isVideo) "صوت فيديو" else "أغنية"
        }
        return clean
    }

    private fun sanitizeAlbumName(raw: String, fallbackFolder: String, isVideo: Boolean): String {
        var clean = raw.trim()
        if (clean.contains("%")) {
            try {
                clean = URLDecoder.decode(clean, "UTF-8")
            } catch (_: Exception) {
            }
        }
        if (clean.isBlank() || clean.equals("<unknown>", ignoreCase = true) || clean == "unknown") {
            return if (isVideo) fallbackFolder else "ألبوم عام"
        }
        return clean
    }

    private fun getItemsForAlbumKey(albumKey: String): List<MediaItem> {
        return (allAudio + allVideos).filter { item ->
            val moved = prefs.getString("moved_album_${item.uriString}", null)?.trim()
            val rawAlbum = if (!moved.isNullOrBlank()) moved else item.defaultAlbum
            val renamed = prefs.getString("album_name_$rawAlbum", null)?.trim()
            val effectiveKey = if (!renamed.isNullOrBlank()) renamed else rawAlbum
            effectiveKey == albumKey || rawAlbum == albumKey
        }
    }

    private fun refreshCurrentView() {
        val query = etSearch.text?.toString()?.trim()?.lowercase(Locale.getDefault()).orEmpty()

        when (currentTab) {
            TabMode.AUDIO -> {
                displayedItems = applySort(filterItems(allAudio, query))
                tvCount.text = "أغاني (${displayedItems.size})"
                showItemsList(displayedItems, showBackRow = false, allowEditItems = true)
            }

            TabMode.PLAYLISTS -> {
                val customName = selectedCustomPlaylist
                if (customName == null) {
                    val customLists = getCustomPlaylists()
                    val baseLists = listOf(
                        "مفضل",
                        "أضيف مؤخراً",
                        "الأكثر تشغيلاً",
                        "+ قائمة تشغيل جديدة"
                    )
                    val allEntries = baseLists + customLists
                    playlistNamesDisplay = if (query.isEmpty()) {
                        allEntries
                    } else {
                        allEntries.filter { it.lowercase(Locale.getDefault()).contains(query) }
                    }
                    displayedItems = emptyList()
                    tvCount.text = "${customLists.size + 3} قوائم"
                    showPlaylistsMenu(playlistNamesDisplay)
                } else {
                    val items = getItemsForPlaylistKey(customName)
                    displayedItems = applySort(filterItems(items, query))
                    val titleLabel = formatPlaylistDisplayTitle(customName)
                    tvCount.text = "$titleLabel (${displayedItems.size})"
                    showItemsList(
                        displayedItems,
                        showBackRow = true,
                        backLabel = "رجوع إلى قوائم التشغيل",
                        allowEditItems = true
                    )
                }
            }

            TabMode.ALBUMS -> {
                val activeKey = selectedAlbumKey
                if (activeKey == null) {
                    val grouped = (allAudio + allVideos)
                        .groupBy { item ->
                            val moved = prefs.getString("moved_album_${item.uriString}", null)?.trim()
                            val rawAlbum = if (!moved.isNullOrBlank()) moved else item.defaultAlbum
                            val renamed = prefs.getString("album_name_$rawAlbum", null)?.trim()
                            if (!renamed.isNullOrBlank()) renamed else rawAlbum
                        }
                        .map { (albumKey, items) ->
                            val sortedItems = applySort(items)
                            val mainArtist = sortedItems.firstOrNull()?.let { getEffectiveArtist(it) } ?: "ألبوم"
                            GroupBucket(
                                key = albumKey,
                                name = getAlbumDisplayName(albumKey),
                                subtitle = "$mainArtist • ${sortedItems.size} مقطع",
                                items = sortedItems
                            )
                        }
                        .sortedBy { it.name.lowercase(Locale.getDefault()) }

                    displayedAlbums = if (query.isEmpty()) {
                        grouped
                    } else {
                        grouped.filter {
                            it.name.lowercase(Locale.getDefault()).contains(query) ||
                                it.subtitle.lowercase(Locale.getDefault()).contains(query)
                        }
                    }
                    displayedItems = emptyList()
                    tvCount.text = "${displayedAlbums.size} ألبوم"
                    showAlbumBucketsList(displayedAlbums)
                } else {
                    val albumItems = getItemsForAlbumKey(activeKey)
                    displayedItems = applySort(filterItems(albumItems, query))
                    tvCount.text = "${getAlbumDisplayName(activeKey)} (${displayedItems.size})"
                    showItemsList(
                        displayedItems,
                        showBackRow = true,
                        backLabel = "رجوع إلى الألبومات",
                        allowEditItems = true
                    )
                }
            }

            TabMode.FOLDERS -> {
                val activeFolder = selectedFolder
                if (activeFolder == null) {
                    val grouped = (allAudio + allVideos)
                        .groupBy { it.folderName }
                        .map { (name, items) ->
                            val sortedItems = applySort(items)
                            GroupBucket(
                                key = name,
                                name = name,
                                subtitle = "${sortedItems.size} مقطع",
                                items = sortedItems
                            )
                        }
                        .sortedBy { it.name.lowercase(Locale.getDefault()) }

                    displayedFolders = if (query.isEmpty()) {
                        grouped
                    } else {
                        grouped.filter { it.name.lowercase(Locale.getDefault()).contains(query) }
                    }
                    displayedItems = emptyList()
                    tvCount.text = "${displayedFolders.size} مجلد"
                    showBucketsList(displayedFolders, tagLabel = "مجلد")
                } else {
                    displayedItems = applySort(filterItems(activeFolder.items, query))
                    tvCount.text = "${activeFolder.name} (${displayedItems.size})"
                    showItemsList(
                        displayedItems,
                        showBackRow = true,
                        backLabel = "رجوع إلى المجلدات",
                        allowEditItems = true
                    )
                }
            }

            TabMode.VIDEOS -> {
                val activeVideoFolder = selectedVideoFolder
                if (activeVideoFolder == null) {
                    val foldersGrouped = allVideos
                        .groupBy { it.folderName }
                        .map { (folder, vids) ->
                            val sortedVids = applySort(vids)
                            GroupBucket(
                                key = folder,
                                name = folder,
                                subtitle = "${sortedVids.size} فيديو • تشغيل صوتي متتالي أو عشوائي",
                                items = sortedVids
                            )
                        }
                        .sortedBy { it.name.lowercase(Locale.getDefault()) }

                    displayedVideoFolders = if (query.isEmpty()) {
                        foldersGrouped
                    } else {
                        foldersGrouped.filter { it.name.lowercase(Locale.getDefault()).contains(query) }
                    }

                    val filteredVideos = applySort(filterItems(allVideos, query))
                    displayedItems = filteredVideos
                    tvCount.text = "${filteredVideos.size} فيديو (${displayedVideoFolders.size} مجلد)"
                    showVideoTabList(displayedVideoFolders, filteredVideos)
                } else {
                    displayedItems = applySort(filterItems(activeVideoFolder.items, query))
                    tvCount.text = "${activeVideoFolder.name} (${displayedItems.size})"
                    showItemsList(
                        displayedItems,
                        showBackRow = true,
                        backLabel = "رجوع إلى مجلدات الفيديو",
                        allowEditItems = true
                    )
                }
            }

            TabMode.FAVORITES -> {
                val favs = (allAudio + allVideos).filter { isFavorite(it.uriString) }
                displayedItems = applySort(filterItems(favs, query))
                tvCount.text = "${displayedItems.size} مفضلة"
                showItemsList(displayedItems, showBackRow = false, allowEditItems = true)
            }
        }
    }

    private fun showAlbumBucketsList(albums: List<GroupBucket>) {
        val rows = albums.mapIndexed { idx, bucket ->
            RowEntry(
                primary = bucket.name,
                secondary = bucket.subtitle,
                thumbKey = "album_${bucket.key}_${prefs.getString("album_cover_${bucket.key}", "")}",
                albumBucket = bucket,
                showEditButton = true,
                albumBucketIndex = idx
            )
        }
        listTracks.adapter = buildCardAdapter(rows, videoFolderCount = 0)
    }

    private fun showVideoTabList(folders: List<GroupBucket>, videos: List<MediaItem>) {
        val rows = mutableListOf<RowEntry>()
        for (f in folders) {
            rows.add(
                RowEntry(
                    primary = "مجلد: ${f.name} (${f.items.size})",
                    secondary = "فتح مجلد الفيديوهات للتشغيل المتتالي أو العشوائي",
                    isVideoFolderRow = true
                )
            )
        }
        for (item in videos) {
            val favMark = if (isFavorite(item.uriString)) " • مفضلة" else ""
            val sizeText = formatSize(item.sizeBytes)
            val title = getEffectiveTitle(item)
            val thumbKey = "media_${item.uriString}_${prefs.getString("custom_cover_${item.uriString}", "")}"
            rows.add(
                RowEntry(
                    primary = "$title$favMark",
                    secondary = "${formatTime(item.durationMs)} • ${item.folderName} • $sizeText",
                    thumbKey = thumbKey,
                    showEditButton = true,
                    mediaItem = item
                )
            )
        }
        listTracks.adapter = buildCardAdapter(rows, videoFolderCount = folders.size)
    }

    private fun formatPlaylistDisplayTitle(key: String): String {
        return when (key) {
            "__FAV__" -> "مفضل"
            "__RECENT__" -> "أضيف مؤخراً"
            "__TOP__" -> "الأكثر تشغيلاً"
            else -> key
        }
    }

    private fun filterItems(source: List<MediaItem>, query: String): List<MediaItem> {
        if (query.isEmpty()) return source
        return source.filter { item ->
            val title = getEffectiveTitle(item).lowercase(Locale.getDefault())
            val artist = getEffectiveArtist(item).lowercase(Locale.getDefault())
            val album = getEffectiveAlbum(item).lowercase(Locale.getDefault())
            val folder = item.folderName.lowercase(Locale.getDefault())
            title.contains(query) || artist.contains(query) || album.contains(query) || folder.contains(query)
        }
    }

    private data class RowEntry(
        val primary: String,
        val secondary: String,
        val thumbKey: String? = null,
        val isBack: Boolean = false,
        val isCreatePlaylist: Boolean = false,
        val isVideoFolderRow: Boolean = false,
        val showEditButton: Boolean = false,
        val mediaItem: MediaItem? = null,
        val albumBucket: GroupBucket? = null,
        val albumBucketIndex: Int = -1
    )

    private fun showItemsList(
        items: List<MediaItem>,
        showBackRow: Boolean,
        backLabel: String = "رجوع",
        allowEditItems: Boolean = false
    ) {
        val rows = mutableListOf<RowEntry>()
        if (showBackRow) {
            rows.add(RowEntry(backLabel, "اضغط للعودة", isBack = true))
        }
        for (item in items) {
            val favMark = if (isFavorite(item.uriString)) " • مفضلة" else ""
            val sizeText = formatSize(item.sizeBytes)
            val title = getEffectiveTitle(item)
            val artist = getEffectiveArtist(item)
            val thumbKey = "media_${item.uriString}_${prefs.getString("custom_cover_${item.uriString}", "")}"
            rows.add(
                RowEntry(
                    primary = "$title$favMark",
                    secondary = "${formatTime(item.durationMs)} • $artist • $sizeText",
                    thumbKey = thumbKey,
                    showEditButton = allowEditItems,
                    mediaItem = item
                )
            )
        }
        listTracks.adapter = buildCardAdapter(rows, videoFolderCount = 0)
    }

    private fun showBucketsList(buckets: List<GroupBucket>, tagLabel: String) {
        val rows = buckets.map { bucket ->
            RowEntry(
                primary = "$tagLabel: ${bucket.name}",
                secondary = bucket.subtitle
            )
        }
        listTracks.adapter = buildCardAdapter(rows, videoFolderCount = 0)
    }

    private fun showPlaylistsMenu(entries: List<String>) {
        val customLists = getCustomPlaylists()
        val rows = entries.map { entry ->
            when {
                entry == "+ قائمة تشغيل جديدة" -> RowEntry(entry, "أنشئ قائمة كلاسيكية خاصة بك", isCreatePlaylist = true)
                entry == "مفضل" -> {
                    val count = (allAudio + allVideos).count { isFavorite(it.uriString) }
                    RowEntry("مفضل", "$count مقطع")
                }
                entry == "أضيف مؤخراً" -> {
                    val count = getRecentlyAddedItems().size
                    RowEntry("أضيف مؤخراً", "$count مقطع")
                }
                entry == "الأكثر تشغيلاً" -> {
                    val count = getMostPlayedItems().size
                    RowEntry("الأكثر تشغيلاً", "$count مقطع")
                }
                else -> {
                    val count = customLists.find { it == entry }?.let { getPlaylistUris(it).size } ?: 0
                    RowEntry(entry, "$count مقطع")
                }
            }
        }
        listTracks.adapter = buildCardAdapter(rows, videoFolderCount = 0)
    }

    private class CardViewHolder(view: View) {
        val ivThumb: ImageView = view.findViewById(R.id.ivRowThumb)
        val t1: TextView = view.findViewById(R.id.tvRowTitle)
        val t2: TextView = view.findViewById(R.id.tvRowSubtitle)
        val btnEdit: Button = view.findViewById(R.id.btnRowEdit)
    }

    private fun buildCardAdapter(rows: List<RowEntry>, videoFolderCount: Int): ArrayAdapter<RowEntry> {
        return object : ArrayAdapter<RowEntry>(this, R.layout.item_media_card, rows) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val holder: CardViewHolder
                val view: View
                if (convertView == null) {
                    view = LayoutInflater.from(context).inflate(R.layout.item_media_card, parent, false)
                    holder = CardViewHolder(view)
                    view.tag = holder
                } else {
                    view = convertView
                    holder = view.tag as CardViewHolder
                }

                val row = rows[position]
                holder.t1.text = row.primary
                holder.t2.text = row.secondary

                val key = row.thumbKey
                if (key != null) {
                    holder.ivThumb.visibility = View.VISIBLE
                    when {
                        row.mediaItem != null -> {
                            loadRowThumbnailAsync(key, holder.ivThumb) {
                                getTrackCoverBitmap(row.mediaItem, 144)
                            }
                        }
                        row.albumBucket != null -> {
                            loadRowThumbnailAsync(key, holder.ivThumb) {
                                getAlbumCoverBitmap(row.albumBucket.key, row.albumBucket.items, 144)
                            }
                        }
                        else -> holder.ivThumb.visibility = View.GONE
                    }
                } else {
                    holder.ivThumb.visibility = View.GONE
                }

                if (row.showEditButton) {
                    holder.btnEdit.visibility = View.VISIBLE
                    holder.btnEdit.setOnClickListener {
                        when {
                            row.mediaItem != null -> showEditTrackDialog(row.mediaItem)
                            row.albumBucketIndex >= 0 -> {
                                displayedAlbums.getOrNull(row.albumBucketIndex)?.let { showEditAlbumDialog(it) }
                            }
                        }
                    }
                } else {
                    holder.btnEdit.visibility = View.GONE
                    holder.btnEdit.setOnClickListener(null)
                }

                val activeUri = currentPlayingItem?.uriString
                val itemIndex = if (hasBackRow()) {
                    position - 1
                } else if (currentTab == TabMode.VIDEOS && selectedVideoFolder == null) {
                    position - videoFolderCount
                } else {
                    position
                }

                val isCurrentPlayingRow = !row.isBack &&
                    !row.isCreatePlaylist &&
                    !row.isVideoFolderRow &&
                    currentTab != TabMode.ALBUMS &&
                    currentTab != TabMode.FOLDERS &&
                    (currentTab != TabMode.PLAYLISTS || selectedCustomPlaylist != null) &&
                    itemIndex >= 0 &&
                    displayedItems.getOrNull(itemIndex)?.uriString == activeUri

                if (isCurrentPlayingRow) {
                    holder.t1.setTextColor(Color.parseColor("#E59A24"))
                    holder.t2.setTextColor(Color.parseColor("#E59A24"))
                } else if (row.isVideoFolderRow) {
                    holder.t1.setTextColor(Color.parseColor("#F3B340"))
                    holder.t2.setTextColor(if (isDarkTheme) Color.parseColor("#B2B2C0") else Color.parseColor("#4B4B5A"))
                } else if (isDarkTheme) {
                    holder.t1.setTextColor(Color.WHITE)
                    holder.t2.setTextColor(Color.parseColor("#B2B2C0"))
                } else {
                    holder.t1.setTextColor(Color.parseColor("#111116"))
                    holder.t2.setTextColor(Color.parseColor("#4B4B5A"))
                }
                return view
            }
        }
    }

    private fun hasBackRow(): Boolean {
        return (currentTab == TabMode.ALBUMS && selectedAlbumKey != null) ||
            (currentTab == TabMode.FOLDERS && selectedFolder != null) ||
            (currentTab == TabMode.VIDEOS && selectedVideoFolder != null) ||
            (currentTab == TabMode.PLAYLISTS && selectedCustomPlaylist != null)
    }

    private fun handleItemClick(position: Int) {
        when (currentTab) {
            TabMode.ALBUMS -> {
                if (selectedAlbumKey == null) {
                    val album = displayedAlbums.getOrNull(position) ?: return
                    selectedAlbumKey = album.key
                    refreshCurrentView()
                } else {
                    if (position == 0) {
                        selectedAlbumKey = null
                        refreshCurrentView()
                        return
                    }
                    val item = displayedItems.getOrNull(position - 1) ?: return
                    startPlaybackFromList(displayedItems, item)
                }
            }

            TabMode.FOLDERS -> {
                if (selectedFolder == null) {
                    val folder = displayedFolders.getOrNull(position) ?: return
                    selectedFolder = folder
                    refreshCurrentView()
                } else {
                    if (position == 0) {
                        selectedFolder = null
                        refreshCurrentView()
                        return
                    }
                    val item = displayedItems.getOrNull(position - 1) ?: return
                    startPlaybackFromList(displayedItems, item)
                }
            }

            TabMode.VIDEOS -> {
                if (selectedVideoFolder == null) {
                    val folderCount = displayedVideoFolders.size
                    if (position < folderCount) {
                        val pickedFolder = displayedVideoFolders.getOrNull(position) ?: return
                        selectedVideoFolder = pickedFolder
                        refreshCurrentView()
                    } else {
                        val vidItem = displayedItems.getOrNull(position - folderCount) ?: return
                        startPlaybackFromList(displayedItems, vidItem)
                    }
                } else {
                    if (position == 0) {
                        selectedVideoFolder = null
                        refreshCurrentView()
                        return
                    }
                    val item = displayedItems.getOrNull(position - 1) ?: return
                    startPlaybackFromList(displayedItems, item)
                }
            }

            TabMode.PLAYLISTS -> {
                if (selectedCustomPlaylist == null) {
                    val entry = playlistNamesDisplay.getOrNull(position) ?: return
                    when (entry) {
                        "+ قائمة تشغيل جديدة" -> showCreatePlaylistDialog()
                        "مفضل" -> {
                            selectedCustomPlaylist = "__FAV__"
                            refreshCurrentView()
                        }
                        "أضيف مؤخراً" -> {
                            selectedCustomPlaylist = "__RECENT__"
                            refreshCurrentView()
                        }
                        "الأكثر تشغيلاً" -> {
                            selectedCustomPlaylist = "__TOP__"
                            refreshCurrentView()
                        }
                        else -> {
                            selectedCustomPlaylist = entry
                            refreshCurrentView()
                        }
                    }
                } else {
                    if (position == 0) {
                        selectedCustomPlaylist = null
                        refreshCurrentView()
                        return
                    }
                    val item = displayedItems.getOrNull(position - 1) ?: return
                    startPlaybackFromList(displayedItems, item)
                }
            }

            TabMode.AUDIO, TabMode.FAVORITES -> {
                val item = displayedItems.getOrNull(position) ?: return
                startPlaybackFromList(displayedItems, item)
            }
        }
    }

    private fun handleItemLongClick(position: Int) {
        if (currentTab == TabMode.ALBUMS && selectedAlbumKey == null) {
            displayedAlbums.getOrNull(position)?.let { showEditAlbumDialog(it) }
            return
        }
        if (currentTab == TabMode.FOLDERS && selectedFolder == null) return
        if (currentTab == TabMode.PLAYLISTS && selectedCustomPlaylist == null) return

        val itemIndex = if (hasBackRow()) {
            if (position == 0) return
            position - 1
        } else if (currentTab == TabMode.VIDEOS && selectedVideoFolder == null) {
            val folderCount = displayedVideoFolders.size
            if (position < folderCount) return
            position - folderCount
        } else {
            position
        }

        val item = displayedItems.getOrNull(itemIndex) ?: return
        showItemOptionsDialog(item)
    }

    private fun showItemOptionsDialog(item: MediaItem) {
        val customLists = getCustomPlaylists()
        val options = mutableListOf<String>()
        options.add("تعديل الاسم / الفنان / الغلاف")
        options.add(if (isFavorite(item.uriString)) "إزالة من المفضلة" else "إضافة إلى المفضلة")
        options.add("+ قائمة جديدة...")
        options.addAll(customLists)

        AlertDialog.Builder(this)
            .setTitle(getEffectiveTitle(item))
            .setItems(options.toTypedArray()) { _, which ->
                when (which) {
                    0 -> showEditTrackDialog(item)
                    1 -> {
                        toggleFavorite(item.uriString)
                        updateFavButtonUi()
                        refreshCurrentView()
                    }
                    2 -> showCreatePlaylistDialog()
                    else -> {
                        val listName = customLists.getOrNull(which - 3) ?: return@setItems
                        addUriToPlaylist(listName, item.uriString)
                        Toast.makeText(this, "تمت الإضافة إلى ($listName)", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

    private fun showCreatePlaylistDialog() {
        val input = EditText(this).apply {
            hint = "مثال: أغاني كلاسيك"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        AlertDialog.Builder(this)
            .setTitle("إنشاء قائمة تشغيل جديدة")
            .setView(input)
            .setPositiveButton("حفظ") { _, _ ->
                val name = input.text?.toString()?.trim().orEmpty()
                if (name.isNotEmpty()) {
                    val lists = getCustomPlaylists().toMutableList()
                    if (!lists.contains(name)) {
                        lists.add(name)
                        saveCustomPlaylists(lists)
                    }
                    refreshCurrentView()
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun startPlaybackFromList(sourceList: List<MediaItem>, clickedItem: MediaItem) {
        if (sourceList.isEmpty()) return
        activeQueue = if (isShuffle) {
            val rest = sourceList.filter { it.uriString != clickedItem.uriString }.shuffled()
            listOf(clickedItem) + rest
        } else {
            sourceList
        }
        val idx = activeQueue.indexOfFirst { it.uriString == clickedItem.uriString }.coerceAtLeast(0)
        playAtIndex(idx, startFromMs = 0)
    }

    private fun playAtIndex(index: Int, startFromMs: Int = 0) {
        if (activeQueue.isEmpty() || index !in activeQueue.indices) return
        currentIndex = index
        val item = activeQueue[index]
        currentPlayingItem = item
        incrementPlayCount(item.uriString)

        val title = getEffectiveTitle(item)
        val artist = getEffectiveArtist(item)
        val album = getEffectiveAlbum(item)

        prefs.edit()
            .putString("last_uri", item.uriString)
            .putString("last_title", title)
            .putString("last_artist", artist)
            .putInt("last_position_ms", startFromMs)
            .apply()

        val cover = getTrackCoverBitmap(item, 512)
        currentCoverBitmap = cover
        ivCover.setImageBitmap(cover)
        tvCurrentTrack.text = title
        tvCurrentTrack.isSelected = true
        tvStatus.text = "$artist • $album"
        syncClassicDeckMetadata()
        updateFavButtonUi()

        val svc = playbackService
        if (svc != null) {
            svc.playUri(this, item.uriString, title, artist, cover, startFromMs)
        } else {
            bindAndStartService()
            handler.postDelayed({
                playbackService?.playUri(this, item.uriString, title, artist, cover, startFromMs)
            }, 250)
        }

        refreshPlaybackUi()
        if (listTracks.adapter is ArrayAdapter<*>) {
            (listTracks.adapter as ArrayAdapter<*>).notifyDataSetChanged()
        }
    }

    private fun playNext() {
        if (activeQueue.isEmpty()) return
        val nextIdx = if (currentIndex + 1 < activeQueue.size) {
            currentIndex + 1
        } else if (repeatMode == RepeatMode.ALL) {
            0
        } else {
            return
        }
        playAtIndex(nextIdx, startFromMs = 0)
    }

    private fun playPrevious() {
        val svc = playbackService
        if (svc != null && svc.getCurrentPosition() > 4000) {
            svc.seekTo(0)
            return
        }
        if (activeQueue.isEmpty()) return
        val prevIdx = if (currentIndex - 1 >= 0) {
            currentIndex - 1
        } else if (repeatMode == RepeatMode.ALL) {
            activeQueue.lastIndex
        } else {
            0
        }
        playAtIndex(prevIdx, startFromMs = 0)
    }

    private fun handleTrackEnded() {
        when (repeatMode) {
            RepeatMode.ONE -> playAtIndex(currentIndex, startFromMs = 0)
            RepeatMode.ALL -> playNext()
            RepeatMode.NONE -> {
                if (currentIndex + 1 < activeQueue.size) {
                    playNext()
                } else {
                    refreshPlaybackUi()
                }
            }
        }
    }

    private fun refreshPlaybackUi() {
        val playing = playbackService?.isPlaying() == true
        val playIcon = if (playing) R.drawable.ic_qsy_pause else R.drawable.ic_qsy_play
        btnPlayPause.setImageResource(playIcon)
        btnDeckPlayPause.setImageResource(playIcon)
        updateProgressUi()
    }

    private fun updateProgressUi() {
        val svc = playbackService ?: return
        val pos = svc.getCurrentPosition().coerceAtLeast(0)
        val dur = svc.getDuration().coerceAtLeast(0)
        val activeDur = if (dur > 0) dur else (currentPlayingItem?.durationMs?.toInt() ?: 0)

        if (!isUserSeeking) {
            val maxVal = if (activeDur > 0) activeDur else 100
            val safePos = pos.coerceAtMost(maxVal)
            val posText = formatTime(safePos.toLong())

            seekBar.max = maxVal
            seekBar.progress = safePos
            tvElapsed.text = posText

            if (isClassicDeckOpen) {
                seekDeckBar.max = maxVal
                seekDeckBar.progress = safePos
                tvDeckElapsed.text = posText
            }
        }
        if (activeDur > 0) {
            val durText = formatTime(activeDur.toLong())
            tvDuration.text = durText
            if (isClassicDeckOpen) {
                tvDeckDuration.text = durText
            }
        }
        val playIcon = if (svc.isPlaying()) R.drawable.ic_qsy_pause else R.drawable.ic_qsy_play
        btnPlayPause.setImageResource(playIcon)
        if (isClassicDeckOpen) {
            btnDeckPlayPause.setImageResource(playIcon)
        }
    }

    private fun restoreSavedAudioSettings() {
        val savedSpeed = prefs.getFloat("playback_speed", 1.0f).coerceIn(0.5f, 2.0f)
        val speedProgress = ((savedSpeed - 0.5f) / 0.1f).toInt().coerceIn(0, 15)
        seekSpeed.progress = speedProgress
        tvSpeedLabel.text = String.format(Locale.US, "السرعة: %.1fx", savedSpeed)
        playbackService?.setPlaybackSpeed(savedSpeed)

        val savedEq = prefs.getInt("eq_preset", 0)
        playbackService?.setEqPreset(savedEq)
        btnEqPreset.text = "EQ: ${playbackService?.getEqPresetName() ?: "عادي"}"

        val savedDepth = prefs.getInt("sound_depth", 0).coerceIn(0, 1000)
        seekDepth.progress = savedDepth
        tvDepthLabel.text = "العمق: ${(savedDepth * 100) / 1000}%"
        playbackService?.setDepth(savedDepth)
    }

    private fun extractCoverBitmap(uriString: String, isVideo: Boolean, maxSize: Int = 512): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(this, Uri.parse(uriString))
            val pic = retriever.embeddedPicture
            if (pic != null) {
                decodeSampledBytes(pic, maxSize, maxSize)
            } else if (isVideo) {
                retriever.frameAtTime?.let { scaleBitmapDown(it, maxSize) }
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun decodeSampledBytes(bytes: ByteArray, reqWidth: Int, reqHeight: Int): Bitmap? {
        return try {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            options.inSampleSize = calculateInSampleSize(options, reqWidth, reqHeight)
            options.inJustDecodeBounds = false
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        } catch (_: Exception) {
            null
        }
    }

    private fun scaleBitmapDown(src: Bitmap, maxDim: Int): Bitmap {
        val maxSide = maxOf(src.width, src.height)
        if (maxSide <= maxDim) return src
        val ratio = maxDim.toFloat() / maxSide.toFloat()
        val w = (src.width * ratio).toInt().coerceAtLeast(1)
        val h = (src.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, w, h, true)
    }

    private fun generateClassicCover(label: String, size: Int = 260): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.parseColor("#111218"))

        val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E59A24")
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.02f).coerceAtLeast(2f)
        }
        canvas.drawRoundRect(
            size * 0.06f,
            size * 0.06f,
            size * 0.94f,
            size * 0.94f,
            size * 0.1f,
            size * 0.1f,
            framePaint
        )

        val reelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1D1F2A")
            style = Paint.Style.FILL
        }
        val reelBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F3B340")
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.015f).coerceAtLeast(2f)
        }
        val leftReelX = size * 0.34f
        val rightReelX = size * 0.66f
        val reelY = size * 0.44f
        val reelR = size * 0.085f

        canvas.drawCircle(leftReelX, reelY, reelR, reelPaint)
        canvas.drawCircle(leftReelX, reelY, reelR, reelBorder)
        canvas.drawCircle(rightReelX, reelY, reelR, reelPaint)
        canvas.drawCircle(rightReelX, reelY, reelR, reelBorder)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F3B340")
            textSize = (size * 0.11f).coerceAtLeast(14f)
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        val displayTag = label.take(12).ifBlank { "Q&R" }
        canvas.drawText(displayTag, size / 2f, size * 0.78f, textPaint)
        return bmp
    }

    private fun formatTime(ms: Long): String {
        val totalSec = (ms / 1000).coerceAtLeast(0)
        val mins = totalSec / 60
        val secs = totalSec % 60
        return String.format(Locale.US, "%02d:%02d", mins, secs)
    }

    private fun formatSize(bytes: Long): String {
        if (bytes <= 0L) return "0 MB"
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024.0) {
            String.format(Locale.US, "%.2f GB", mb / 1024.0)
        } else {
            String.format(Locale.US, "%.1f MB", mb)
        }
    }

    private fun isFavorite(uri: String): Boolean {
        val set = prefs.getStringSet("favorites_set", emptySet()).orEmpty()
        return set.contains(uri)
    }

    private fun toggleFavorite(uri: String) {
        val set = prefs.getStringSet("favorites_set", emptySet()).orEmpty().toMutableSet()
        if (set.contains(uri)) set.remove(uri) else set.add(uri)
        prefs.edit().putStringSet("favorites_set", set).apply()
    }

    private fun updateFavButtonUi() {
        val item = currentPlayingItem
        val fav = item != null && isFavorite(item.uriString)
        val glyph = if (fav) "♥" else "♡"
        btnFavCurrent.text = glyph
        btnDeckFav.text = glyph
    }

    private fun incrementPlayCount(uri: String) {
        val current = prefs.getInt("play_count_$uri", 0)
        prefs.edit().putInt("play_count_$uri", current + 1).apply()
    }

    private fun getMostPlayedItems(): List<MediaItem> {
        return (allAudio + allVideos)
            .filter { prefs.getInt("play_count_${it.uriString}", 0) > 0 }
            .sortedByDescending { prefs.getInt("play_count_${it.uriString}", 0) }
            .take(40)
    }

    private fun getRecentlyAddedItems(): List<MediaItem> {
        return (allAudio + allVideos)
            .sortedByDescending { it.dateAddedSec }
            .take(40)
    }

    private fun getCustomPlaylists(): List<String> {
        val raw = prefs.getString("custom_playlists_csv", "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.split("||").map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun saveCustomPlaylists(lists: List<String>) {
        prefs.edit().putString("custom_playlists_csv", lists.joinToString("||")).apply()
    }

    private fun getPlaylistUris(playlistName: String): Set<String> {
        return prefs.getStringSet("playlist_items_$playlistName", emptySet()).orEmpty()
    }

    private fun addUriToPlaylist(playlistName: String, uri: String) {
        val set = getPlaylistUris(playlistName).toMutableSet()
        set.add(uri)
        prefs.edit().putStringSet("playlist_items_$playlistName", set).apply()
    }

    private fun getCurrentPlaylistItems(): List<MediaItem>? {
        val key = selectedCustomPlaylist ?: return null
        return getItemsForPlaylistKey(key)
    }

    private fun getItemsForPlaylistKey(key: String): List<MediaItem> {
        return when (key) {
            "__FAV__" -> (allAudio + allVideos).filter { isFavorite(it.uriString) }
            "__TOP__" -> getMostPlayedItems()
            "__RECENT__" -> getRecentlyAddedItems()
            else -> {
                val uris = getPlaylistUris(key)
                (allAudio + allVideos).filter { uris.contains(it.uriString) }
            }
        }
    }

    private fun bindAndStartService() {
        val intent = Intent(this, PlaybackService::class.java)
        try {
            startService(intent)
        } catch (_: Exception) {
        }
        bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    private fun registerMediaReceiver() {
        val filter = IntentFilter().apply {
            addAction(PlaybackService.ACTION_NEXT)
            addAction(PlaybackService.ACTION_PREV)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(mediaControlReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(mediaControlReceiver, filter)
        }
    }

    override fun onDestroy() {
        stopAmbientGlowAnimation()
        handler.removeCallbacks(progressTicker)
        thumbExecutor.shutdownNow()
        try {
            unregisterReceiver(mediaControlReceiver)
        } catch (_: Exception) {
        }
        if (isBound) {
            try {
                unbindService(serviceConnection)
            } catch (_: Exception) {
            }
            isBound = false
        }
        super.onDestroy()
    }
}
