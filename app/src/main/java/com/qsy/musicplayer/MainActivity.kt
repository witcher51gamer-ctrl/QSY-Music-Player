package com.qsy.musicplayer

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.audiofx.BassBoost
import android.media.audiofx.EnvironmentalReverb
import android.media.audiofx.PresetReverb
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import kotlin.random.Random

data class AudioTrack(
    val title: String,
    val path: String
)

class MainActivity : AppCompatActivity() {

    private lateinit var tvCurrentSong: TextView
    private lateinit var tvAudioStatus: TextView
    private lateinit var tvCurrentTime: TextView
    private lateinit var tvTotalTime: TextView
    private lateinit var tvVolumePercent: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var seekVolume: SeekBar
    private lateinit var btnPlayPause: MaterialButton
    private lateinit var btnPrev: MaterialButton
    private lateinit var btnNext: MaterialButton
    private lateinit var btnSpeedDown: MaterialButton
    private lateinit var btnSpeedUp: MaterialButton
    private lateinit var btnToggleList: ImageButton
    private lateinit var btnEffectsQuick: ImageButton
    private lateinit var btnFavorite: ImageButton
    private lateinit var btnRepeat: ImageButton
    private lateinit var btnShuffle: ImageButton
    private lateinit var btnAudioFx: ImageButton
    private lateinit var btnExit: ImageButton
    private lateinit var etSearch: EditText
    private lateinit var lvSongs: ListView

    private val tracks = mutableListOf<AudioTrack>()
    private val favorites = mutableSetOf<String>()
    private var showOnlyFavorites = false
    private var currentIndex = -1
    private var isShuffle = false
    private var repeatMode = 0 // 0 = off, 1 = all, 2 = one
    private var playbackSpeed = 1.0f
    private var bassStrength = 0 // 0..1000
    private var reverbPreset: Short = PresetReverb.PRESET_NONE

    private var mediaPlayer: MediaPlayer? = null
    private var bassBoost: BassBoost? = null
    private var presetReverb: PresetReverb? = null
    private var envReverb: EnvironmentalReverb? = null

    private val handler = Handler(Looper.getMainLooper())
    private var isSeeking = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result.values.any { it }
        if (granted) {
            loadLocalAudio()
        } else {
            Toast.makeText(this, "يلزم منح صلاحية الوصول للملفات الصوتية", Toast.LENGTH_LONG).show()
        }
    }

    private val progressRunnable = object : Runnable {
        override fun run() {
            val mp = mediaPlayer
            if (mp != null && !isSeeking) {
                try {
                    if (mp.isPlaying) {
                        val pos = mp.currentPosition
                        val dur = mp.duration.coerceAtLeast(1)
                        seekBar.max = dur
                        seekBar.progress = pos
                        tvCurrentTime.text = formatTime(pos)
                        tvTotalTime.text = formatTime(dur)
                    }
                } catch (_: Exception) {
                }
            }
            handler.postDelayed(this, 400)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        loadSavedPrefs()
        bindViews()
        setupListeners()
        checkPermissionAndLoad()
        handler.post(progressRunnable)
    }

    private fun loadSavedPrefs() {
        val prefs = getSharedPreferences("qsy_player_prefs", MODE_PRIVATE)
        val savedFavs = prefs.getStringSet("favorites", emptySet()) ?: emptySet()
        favorites.clear()
        favorites.addAll(savedFavs)
        isShuffle = prefs.getBoolean("shuffle", false)
        repeatMode = prefs.getInt("repeat_mode", 0)
        playbackSpeed = prefs.getFloat("speed", 1.0f).coerceIn(0.5f, 2.0f)
        bassStrength = prefs.getInt("bass", 0).coerceIn(0, 1000)
        reverbPreset = prefs.getInt("reverb", PresetReverb.PRESET_NONE.toInt()).toShort()
    }

    private fun savePrefs() {
        val prefs = getSharedPreferences("qsy_player_prefs", MODE_PRIVATE)
        prefs.edit()
            .putStringSet("favorites", favorites.toSet())
            .putBoolean("shuffle", isShuffle)
            .putInt("repeat_mode", repeatMode)
            .putFloat("speed", playbackSpeed)
            .putInt("bass", bassStrength)
            .putInt("reverb", reverbPreset.toInt())
            .apply()
    }

    private fun bindViews() {
        tvCurrentSong = findViewById(R.id.tvCurrentSong)
        tvAudioStatus = findViewById(R.id.tvAudioStatus)
        tvCurrentTime = findViewById(R.id.tvCurrentTime)
        tvTotalTime = findViewById(R.id.tvTotalTime)
        tvVolumePercent = findViewById(R.id.tvVolumePercent)
        seekBar = findViewById(R.id.seekBar)
        seekVolume = findViewById(R.id.seekVolume)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        btnPrev = findViewById(R.id.btnPrev)
        btnNext = findViewById(R.id.btnNext)
        btnSpeedDown = findViewById(R.id.btnSpeedDown)
        btnSpeedUp = findViewById(R.id.btnSpeedUp)
        btnToggleList = findViewById(R.id.btnToggleList)
        btnEffectsQuick = findViewById(R.id.btnEffectsQuick)
        btnFavorite = findViewById(R.id.btnFavorite)
        btnRepeat = findViewById(R.id.btnRepeat)
        btnShuffle = findViewById(R.id.btnShuffle)
        btnAudioFx = findViewById(R.id.btnAudioFx)
        btnExit = findViewById(R.id.btnExit)
        etSearch = findViewById(R.id.etSearch)
        lvSongs = findViewById(R.id.lvSongs)

        updateModeIcons()
        updateAudioStatusText()
    }

    private fun setupListeners() {
        btnPlayPause.setOnClickListener {
            val mp = mediaPlayer
            if (mp == null) {
                if (tracks.isNotEmpty()) {
                    playTrack(if (currentIndex in tracks.indices) currentIndex else 0)
                } else {
                    Toast.makeText(this, "لا توجد ملفات صوتية على الجهاز", Toast.LENGTH_SHORT).show()
                }
                return@setOnClickListener
            }

            if (mp.isPlaying) {
                mp.pause()
                btnPlayPause.text = "▶"
            } else {
                applyPlaybackSpeed()
                mp.start()
                btnPlayPause.text = "❚❚"
            }
        }

        btnNext.setOnClickListener { playNextTrack(manual = true) }
        btnPrev.setOnClickListener { playPreviousTrack() }

        btnSpeedDown.setOnClickListener {
            playbackSpeed = ((playbackSpeed - 0.1f) * 10f).toInt() / 10f
            if (playbackSpeed < 0.5f) playbackSpeed = 0.5f
            applyPlaybackSpeed()
            updateAudioStatusText()
            savePrefs()
        }

        btnSpeedUp.setOnClickListener {
            playbackSpeed = ((playbackSpeed + 0.1f) * 10f).toInt() / 10f
            if (playbackSpeed > 2.0f) playbackSpeed = 2.0f
            applyPlaybackSpeed()
            updateAudioStatusText()
            savePrefs()
        }

        seekVolume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val vol = (progress / 100f).coerceIn(0f, 1f)
                tvVolumePercent.text = "$progress%"
                mediaPlayer?.setVolume(vol, vol)
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    tvCurrentTime.text = formatTime(progress)
                }
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {
                isSeeking = true
            }

            override fun onStopTrackingTouch(sb: SeekBar?) {
                isSeeking = false
                mediaPlayer?.seekTo(sb?.progress ?: 0)
            }
        })

        btnShuffle.setOnClickListener {
            isShuffle = !isShuffle
            updateModeIcons()
            savePrefs()
            Toast.makeText(
                this,
                if (isShuffle) "التشغيل العشوائي مفعّل" else "التشغيل العشوائي متوقف",
                Toast.LENGTH_SHORT
            ).show()
        }

        btnRepeat.setOnClickListener {
            repeatMode = (repeatMode + 1) % 3
            updateModeIcons()
            savePrefs()
            val msg = when (repeatMode) {
                1 -> "تكرار جميع المقاطع"
                2 -> "تكرار المقطع الحالي"
                else -> "إيقاف التكرار"
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }

        btnFavorite.setOnClickListener {
            if (currentIndex !in tracks.indices) return@setOnClickListener
            val path = tracks[currentIndex].path
            if (favorites.contains(path)) {
                favorites.remove(path)
                Toast.makeText(this, "تمت الإزالة من المفضلة", Toast.LENGTH_SHORT).show()
            } else {
                favorites.add(path)
                Toast.makeText(this, "تمت الإضافة إلى المفضلة", Toast.LENGTH_SHORT).show()
            }
            updateFavoriteIcon()
            savePrefs()
            refreshListAdapter(etSearch.text?.toString() ?: "")
        }

        btnToggleList.setOnClickListener {
            showOnlyFavorites = !showOnlyFavorites
            btnToggleList.setColorFilter(
                if (showOnlyFavorites) 0xFFE59A24.toInt() else 0xFFD0D5E0.toInt()
            )
            refreshListAdapter(etSearch.text?.toString() ?: "")
            Toast.makeText(
                this,
                if (showOnlyFavorites) "عرض المفضلة فقط" else "عرض جميع المقاطع",
                Toast.LENGTH_SHORT
            ).show()
        }

        btnAudioFx.setOnClickListener { showAudioEffectsDialog() }
        btnEffectsQuick.setOnClickListener { showAudioEffectsDialog() }

        btnExit.setOnClickListener {
            releasePlayer()
            finishAffinity()
        }

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                refreshListAdapter(s?.toString() ?: "")
            }

            override fun afterTextChanged(s: Editable?) {}
        })

        lvSongs.setOnItemClickListener { _, _, position, _ ->
            val displayed = getDisplayedTracks(etSearch.text?.toString() ?: "")
            val selected = displayed.getOrNull(position) ?: return@setOnItemClickListener
            val realIndex = tracks.indexOfFirst { it.path == selected.path }
            if (realIndex != -1) {
                playTrack(realIndex)
            }
        }
    }

    private fun showAudioEffectsDialog() {
        val bassLevels = arrayOf("عادي (0%)", "متوسط (45%)", "عميق (75%)", "أقصى عمق (100%)")
        val bassValues = intArrayOf(0, 450, 750, 1000)

        AlertDialog.Builder(this)
            .setTitle("مؤثرات الصوت الاحترافية (DSP)")
            .setItems(bassLevels) { _, which ->
                bassStrength = bassValues[which]
                applyAudioEffects()
                updateAudioStatusText()
                savePrefs()
                showReverbDialog()
            }
            .setNeutralButton("إعادة ضبط الكل") { _, _ ->
                playbackSpeed = 1.0f
                bassStrength = 0
                reverbPreset = PresetReverb.PRESET_NONE
                applyPlaybackSpeed()
                applyAudioEffects()
                updateAudioStatusText()
                savePrefs()
            }
            .show()
    }

    private fun showReverbDialog() {
        val reverbNames = arrayOf(
            "بدون صداء",
            "غرفة صغيرة (Small Room)",
            "قاعة متوسطة (Medium Hall)",
            "قاعة كبيرة (Large Hall)",
            "استوديو / صفيحة (Plate)"
        )
        val reverbPresets = shortArrayOf(
            PresetReverb.PRESET_NONE,
            PresetReverb.PRESET_SMALLROOM,
            PresetReverb.PRESET_MEDIUMHALL,
            PresetReverb.PRESET_LARGEHALL,
            PresetReverb.PRESET_PLATE
        )

        AlertDialog.Builder(this)
            .setTitle("اختر نمط الصداء (Reverb)")
            .setItems(reverbNames) { _, which ->
                reverbPreset = reverbPresets[which]
                applyAudioEffects()
                updateAudioStatusText()
                savePrefs()
            }
            .show()
    }

    private fun playTrack(index: Int) {
        if (index !in tracks.indices) return
        currentIndex = index
        val track = tracks[index]
        tvCurrentSong.text = track.title
        updateFavoriteIcon()
        refreshListAdapter(etSearch.text?.toString() ?: "")

        releasePlayer()

        try {
            val mp = MediaPlayer().apply {
                setDataSource(track.path)
                val vol = (seekVolume.progress / 100f).coerceIn(0f, 1f)
                setVolume(vol, vol)
                setOnPreparedListener {
                    setupAudioEffectsForSession(audioSessionId)
                    applyPlaybackSpeed()
                    applyAudioEffects()
                    seekBar.max = duration.coerceAtLeast(1)
                    tvTotalTime.text = formatTime(duration)
                    start()
                    btnPlayPause.text = "❚❚"
                }
                setOnCompletionListener {
                    if (repeatMode == 2) {
                        playTrack(currentIndex)
                    } else {
                        playNextTrack(manual = false)
                    }
                }
                setOnErrorListener { _, _, _ ->
                    Toast.makeText(this@MainActivity, "تعذر تشغيل هذا الملف", Toast.LENGTH_SHORT).show()
                    btnPlayPause.text = "▶"
                    true
                }
                prepareAsync()
            }
            mediaPlayer = mp
        } catch (_: Exception) {
            Toast.makeText(this, "خطأ في فتح الملف الصوتي", Toast.LENGTH_SHORT).show()
            btnPlayPause.text = "▶"
        }
    }

    private fun playNextTrack(manual: Boolean) {
        if (tracks.isEmpty()) return
        if (isShuffle) {
            val nextIdx = if (tracks.size == 1) 0 else Random.nextInt(tracks.size)
            playTrack(nextIdx)
            return
        }
        val next = currentIndex + 1
        if (next in tracks.indices) {
            playTrack(next)
        } else if (repeatMode == 1 || manual) {
            playTrack(0)
        } else {
            btnPlayPause.text = "▶"
        }
    }

    private fun playPreviousTrack() {
        if (tracks.isEmpty()) return
        val prev = if (currentIndex - 1 >= 0) currentIndex - 1 else tracks.lastIndex
        playTrack(prev)
    }

    private fun setupAudioEffectsForSession(sessionId: Int) {
        releaseEffects()
        if (sessionId <= 0) return
        try {
            bassBoost = BassBoost(0, sessionId).apply { enabled = true }
        } catch (_: Exception) {
        }
        try {
            presetReverb = PresetReverb(0, sessionId).apply { enabled = true }
        } catch (_: Exception) {
        }
        try {
            envReverb = EnvironmentalReverb(0, sessionId).apply {
                enabled = false
                roomLevel = -1000
                decayTime = 1400
            }
        } catch (_: Exception) {
        }
    }

    private fun applyAudioEffects() {
        try {
            bassBoost?.apply {
                enabled = bassStrength > 0
                setStrength(bassStrength.toShort())
            }
        } catch (_: Exception) {
        }
        try {
            presetReverb?.apply {
                enabled = reverbPreset != PresetReverb.PRESET_NONE
                preset = reverbPreset
            }
        } catch (_: Exception) {
        }
    }

    private fun applyPlaybackSpeed() {
        val mp = mediaPlayer ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val wasPlaying = mp.isPlaying
                val params = mp.playbackParams.apply {
                    speed = playbackSpeed
                    pitch = 1.0f
                }
                mp.playbackParams = params
                if (!wasPlaying && mp.isPlaying) {
                    mp.pause()
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun updateAudioStatusText() {
        val bassLabel = when {
            bassStrength >= 900 -> "عمق أقصى"
            bassStrength >= 600 -> "عمق قوي"
            bassStrength > 0 -> "عمق خفيف"
            else -> "عمق عادي"
        }
        val reverbLabel = when (reverbPreset) {
            PresetReverb.PRESET_SMALLROOM -> "صداء غرفة"
            PresetReverb.PRESET_MEDIUMHALL -> "صداء قاعة"
            PresetReverb.PRESET_LARGEHALL -> "صداء قاعة كبيرة"
            PresetReverb.PRESET_PLATE -> "صداء استوديو"
            else -> "بدون صداء"
        }
        val speedText = String.format("%.1fx", playbackSpeed)
        tvAudioStatus.text = "السرعة $speedText • $bassLabel • $reverbLabel"
    }

    private fun updateModeIcons() {
        btnShuffle.setColorFilter(if (isShuffle) 0xFF5ACEC6.toInt() else 0xFFD0D5E0.toInt())
        btnRepeat.setColorFilter(if (repeatMode > 0) 0xFF5ACEC6.toInt() else 0xFFD0D5E0.toInt())
    }

    private fun updateFavoriteIcon() {
        val isFav = currentIndex in tracks.indices && favorites.contains(tracks[currentIndex].path)
        btnFavorite.setImageResource(
            if (isFav) android.R.drawable.btn_star_big_on else android.R.drawable.btn_star_big_off
        )
    }

    private fun getDisplayedTracks(query: String = ""): List<AudioTrack> {
        val base = if (showOnlyFavorites) tracks.filter { favorites.contains(it.path) } else tracks
        if (query.isBlank()) return base
        return base.filter { it.title.contains(query, ignoreCase = true) }
    }

    private fun refreshListAdapter(query: String = "") {
        val displayed = getDisplayedTracks(query)
        val activePath = if (currentIndex in tracks.indices) tracks[currentIndex].path else null
        lvSongs.adapter = object : ArrayAdapter<AudioTrack>(this, R.layout.item_song, displayed) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = convertView ?: LayoutInflater.from(context).inflate(R.layout.item_song, parent, false)
                val item = displayed[position]
                val tvTitle = view.findViewById<TextView>(R.id.tvItemTitle)
                tvTitle.text = item.title
                val isPlayingItem = item.path == activePath
                tvTitle.setTextColor(if (isPlayingItem) 0xFF5ACEC6.toInt() else 0xFFF5F3EF.toInt())
                return view
            }
        }
    }

    private fun checkPermissionAndLoad() {
        val permissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

        val allGranted = permissions.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }

        if (allGranted) {
            loadLocalAudio()
        } else {
            permissionLauncher.launch(permissions)
        }
    }

    private fun loadLocalAudio() {
        tracks.clear()
        val collection: Uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }

        val projection = arrayOf(
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.IS_MUSIC
        )

        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 OR ${MediaStore.Audio.Media.DATA} LIKE '%.mp3' OR ${MediaStore.Audio.Media.DATA} LIKE '%.m4a' OR ${MediaStore.Audio.Media.DATA} LIKE '%.wav'"
        val sortOrder = "${MediaStore.Audio.Media.TITLE} ASC"

        try {
            contentResolver.query(collection, projection, selection, null, sortOrder)?.use { cursor ->
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val dataCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)

                while (cursor.moveToNext()) {
                    val path = cursor.getString(dataCol) ?: continue
                    if (path.isBlank()) continue
                    val rawTitle = cursor.getString(titleCol)?.takeIf { it.isNotBlank() }
                        ?: cursor.getString(nameCol)
                        ?: "مقطع صوتي"
                    tracks.add(AudioTrack(title = rawTitle, path = path))
                }
            }
        } catch (_: Exception) {
        }

        refreshListAdapter(etSearch.text?.toString() ?: "")
        if (tracks.isEmpty()) {
            tvCurrentSong.text = "لم يتم العثور على ملفات صوتية"
        } else {
            tvCurrentSong.text = "تم العثور على ${tracks.size} مقطع صوتي"
        }
    }

    private fun formatTime(ms: Int): String {
        val totalSeconds = (ms / 1000).coerceAtLeast(0)
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        return String.format("%02d:%02d", minutes, seconds)
    }

    private fun releaseEffects() {
        try {
            bassBoost?.release()
        } catch (_: Exception) {
        }
        bassBoost = null

        try {
            presetReverb?.release()
        } catch (_: Exception) {
        }
        presetReverb = null

        try {
            envReverb?.release()
        } catch (_: Exception) {
        }
        envReverb = null
    }

    private fun releasePlayer() {
        releaseEffects()
        try {
            mediaPlayer?.stop()
        } catch (_: Exception) {
        }
        try {
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null
        btnPlayPause.text = "▶"
    }

    override fun onDestroy() {
        handler.removeCallbacks(progressRunnable)
        releasePlayer()
        super.onDestroy()
    }
}
