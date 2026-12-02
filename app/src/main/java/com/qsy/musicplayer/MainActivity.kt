package com.qsy.musicplayer

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.audiofx.BassBoost
import android.media.audiofx.PresetReverb
import android.media.audiofx.Virtualizer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import java.util.concurrent.TimeUnit
import kotlin.random.Random

data class AudioTrack(val title: String, val path: String)

class MainActivity : AppCompatActivity() {

    private var mediaPlayer: MediaPlayer? = null
    private var bassBoost: BassBoost? = null
    private var reverb: PresetReverb? = null
    private var virtualizer: Virtualizer? = null

    private val tracks = mutableListOf<AudioTrack>()
    private val favorites = mutableSetOf<String>()
    private var currentIndex = -1

    private var playbackSpeed = 1.0f
    private var bassStrength: Short = 0
    private var virtualizerStrength: Short = 0
    private var reverbPreset: Short = PresetReverb.PRESET_NONE

    private var isRepeat = false
    private var isShuffle = false
    private var showOnlyFavorites = false

    private lateinit var audioManager: AudioManager
    private lateinit var tvCurrentSong: TextView
    private lateinit var tvAudioStatus: TextView
    private lateinit var tvCurrentTime: TextView
    private lateinit var tvTotalTime: TextView
    private lateinit var tvVolumePercent: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var seekVolume: SeekBar
    private lateinit var btnPlayPause: MaterialButton
    private lateinit var btnFavorite: ImageButton
    private lateinit var btnRepeat: ImageButton
    private lateinit var btnShuffle: ImageButton
    private lateinit var lvSongs: ListView

    private val handler = Handler(Looper.getMainLooper())
    private val updateSeekBar = object : Runnable {
        override fun run() {
            mediaPlayer?.let { player ->
                if (player.isPlaying) {
                    seekBar.progress = player.currentPosition
                    tvCurrentTime.text = formatTime(player.currentPosition)
                }
            }
            handler.postDelayed(this, 400)
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) loadAudioFiles()
        else Toast.makeText(this, "يلزم منح صلاحية الوصول للصوتيات", Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        tvCurrentSong = findViewById(R.id.tvCurrentSong)
        tvAudioStatus = findViewById(R.id.tvAudioStatus)
        tvCurrentTime = findViewById(R.id.tvCurrentTime)
        tvTotalTime = findViewById(R.id.tvTotalTime)
        tvVolumePercent = findViewById(R.id.tvVolumePercent)
        seekBar = findViewById(R.id.seekBar)
        seekVolume = findViewById(R.id.seekVolume)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        btnFavorite = findViewById(R.id.btnFavorite)
        btnRepeat = findViewById(R.id.btnRepeat)
        btnShuffle = findViewById(R.id.btnShuffle)
        lvSongs = findViewById(R.id.lvSongs)

        val btnPrev: MaterialButton = findViewById(R.id.btnPrev)
        val btnNext: MaterialButton = findViewById(R.id.btnNext)
        val btnSpeedDown: MaterialButton = findViewById(R.id.btnSpeedDown)
        val btnSpeedUp: MaterialButton = findViewById(R.id.btnSpeedUp)
        val btnAudioFx: ImageButton = findViewById(R.id.btnAudioFx)
        val btnEffectsQuick: ImageButton = findViewById(R.id.btnEffectsQuick)
        val btnToggleList: ImageButton = findViewById(R.id.btnToggleList)
        val btnExit: ImageButton = findViewById(R.id.btnExit)

        setupVolumeControl()

        btnPlayPause.setOnClickListener {
            mediaPlayer?.let { player ->
                if (player.isPlaying) {
                    player.pause()
                    btnPlayPause.text = "▶"
                } else {
                    player.start()
                    applyPlaybackParams()
                    btnPlayPause.text = "❚❚"
                }
            } ?: run {
                if (tracks.isNotEmpty()) playTrack(0)
            }
        }

        btnNext.setOnClickListener { playNextTrack() }
        btnPrev.setOnClickListener { playPrevTrack() }

        btnSpeedDown.setOnClickListener {
            playbackSpeed = ((playbackSpeed - 0.1f).coerceAtLeast(0.5f) * 10).toInt() / 10f
            applyPlaybackParams()
            updateStatusText()
        }

        btnSpeedUp.setOnClickListener {
            playbackSpeed = ((playbackSpeed + 0.1f).coerceAtMost(2.0f) * 10).toInt() / 10f
            applyPlaybackParams()
            updateStatusText()
        }

        btnAudioFx.setOnClickListener { showAudioEffectsDialog() }
        btnEffectsQuick.setOnClickListener { showAudioEffectsDialog() }

        btnFavorite.setOnClickListener {
            if (currentIndex in tracks.indices) {
                val path = tracks[currentIndex].path
                if (favorites.contains(path)) favorites.remove(path) else favorites.add(path)
                updateFavoriteIcon()
            }
        }

        btnRepeat.setOnClickListener {
            isRepeat = !isRepeat
            btnRepeat.alpha = if (isRepeat) 1.0f else 0.45f
            Toast.makeText(this, if (isRepeat) "التكرار مفعل" else "التكرار متوقف", Toast.LENGTH_SHORT).show()
        }

        btnShuffle.setOnClickListener {
            isShuffle = !isShuffle
            btnShuffle.alpha = if (isShuffle) 1.0f else 0.45f
            Toast.makeText(this, if (isShuffle) "التشغيل العشوائي مفعل" else "التشغيل العشوائي متوقف", Toast.LENGTH_SHORT).show()
        }

        btnToggleList.setOnClickListener {
            showOnlyFavorites = !showOnlyFavorites
            Toast.makeText(this, if (showOnlyFavorites) "عرض المفضلة" else "عرض كل المقاطع", Toast.LENGTH_SHORT).show()
            refreshListAdapter()
        }

        btnExit.setOnClickListener { finishAffinity() }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    mediaPlayer?.seekTo(progress)
                    tvCurrentTime.text = formatTime(progress)
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        lvSongs.setOnItemClickListener { _, _, position, _ ->
            val selected = getDisplayedTracks().getOrNull(position) ?: return@setOnItemClickListener
            val realIndex = tracks.indexOfFirst { it.path == selected.path }
            if (realIndex != -1) playTrack(realIndex)
        }

        btnRepeat.alpha = 0.45f
        btnShuffle.alpha = 0.45f
        updateStatusText()
        checkAndRequestPermission()
        handler.post(updateSeekBar)
    }

    private fun setupVolumeControl() {
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val initialPercent = if (maxVol > 0) (curVol * 100) / maxVol else 100
        seekVolume.progress = initialPercent
        tvVolumePercent.text = "$initialPercent%"

        seekVolume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                tvVolumePercent.text = "$progress%"
                if (fromUser && maxVol > 0) {
                    val targetVol = (progress * maxVol) / 100
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }

    private fun showAudioEffectsDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 16)
            setBackgroundColor(0xFF141312.toInt())
        }

        val tvSpeedLabel = TextView(this).apply {
            text = "سرعة التشغيل: ${playbackSpeed}x"
            setTextColor(0xFFE59A24.toInt())
        }
        val seekSpeed = SeekBar(this).apply {
            max = 150 // represents 0.5x to 2.0x -> (50 + progress) / 100f
            progress = ((playbackSpeed - 0.5f) * 100).toInt().coerceIn(0, 150)
        }

        val tvBassLabel = TextView(this).apply {
            text = "عمق الصوت (Bass): ${bassStrength / 10}%"
            setTextColor(0xFFE59A24.toInt())
            setPadding(0, 24, 0, 0)
        }
        val seekBass = SeekBar(this).apply {
            max = 1000
            progress = bassStrength.toInt().coerceIn(0, 1000)
        }

        val tvVirtLabel = TextView(this).apply {
            text = "عمق المجسم (3D): ${virtualizerStrength / 10}%"
            setTextColor(0xFFE59A24.toInt())
            setPadding(0, 24, 0, 0)
        }
        val seekVirt = SeekBar(this).apply {
            max = 1000
            progress = virtualizerStrength.toInt().coerceIn(0, 1000)
        }

        val reverbNames = arrayOf("بدون صداء", "غرفة صغيرة", "غرفة متوسطة", "قاعة كبيرة", "مسرح", "ممر")
        val reverbPresets = shortArrayOf(
            PresetReverb.PRESET_NONE,
            PresetReverb.PRESET_SMALLROOM,
            PresetReverb.PRESET_MEDIUMROOM,
            PresetReverb.PRESET_LARGEHALL,
            PresetReverb.PRESET_PLATE,
            PresetReverb.PRESET_ALLEY
        )
        val selectedPresetIndex = reverbPresets.indexOfFirst { it == reverbPreset }.coerceAtLeast(0)

        val spinnerReverb = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, reverbNames)
            setSelection(selectedPresetIndex)
        }

        seekSpeed.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                playbackSpeed = (((50 + p) / 100f) * 10).toInt() / 10f
                tvSpeedLabel.text = "سرعة التشغيل: ${playbackSpeed}x"
                applyPlaybackParams()
                updateStatusText()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekBass.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                bassStrength = p.toShort()
                tvBassLabel.text = "عمق الصوت (Bass): ${p / 10}%"
                applyAudioEffects()
                updateStatusText()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekVirt.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                virtualizerStrength = p.toShort()
                tvVirtLabel.text = "عمق المجسم (3D): ${p / 10}%"
                applyAudioEffects()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        spinnerReverb.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                reverbPreset = reverbPresets[pos]
                applyAudioEffects()
                updateStatusText()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        container.addView(tvSpeedLabel)
        container.addView(seekSpeed)
        container.addView(tvBassLabel)
        container.addView(seekBass)
        container.addView(tvVirtLabel)
        container.addView(seekVirt)
        container.addView(TextView(this).apply {
            text = "الصداء (Reverb):"
            setTextColor(0xFFE59A24.toInt())
            setPadding(0, 24, 0, 8)
        })
        container.addView(spinnerReverb)

        AlertDialog.Builder(this)
            .setTitle("تحكم السرعة، العمق، والصداء")
            .setView(container)
            .setPositiveButton("تم", null)
            .show()
    }

    private fun applyPlaybackParams() {
        mediaPlayer?.let { player ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                try {
                    val wasPlaying = player.isPlaying
                    player.playbackParams = player.playbackParams.setSpeed(playbackSpeed)
                    if (!wasPlaying) player.pause()
                } catch (_: Exception) {}
            }
        }
    }

    private fun setupAudioEffects(sessionId: Int) {
        releaseAudioEffects()
        try {
            bassBoost = BassBoost(0, sessionId).apply { enabled = true }
            virtualizer = Virtualizer(0, sessionId).apply { enabled = true }
            reverb = PresetReverb(0, sessionId).apply { enabled = true }
            mediaPlayer?.attachAuxEffect(reverb?.id ?: 0)
            applyAudioEffects()
        } catch (_: Exception) {}
    }

    private fun applyAudioEffects() {
        try {
            bassBoost?.setStrength(bassStrength)
            virtualizer?.setStrength(virtualizerStrength)
            reverb?.preset = reverbPreset
            mediaPlayer?.setAuxEffectSendLevel(if (reverbPreset == PresetReverb.PRESET_NONE) 0f else 1f)
        } catch (_: Exception) {}
    }

    private fun releaseAudioEffects() {
        bassBoost?.release()
        bassBoost = null
        virtualizer?.release()
        virtualizer = null
        reverb?.release()
        reverb = null
    }

    private fun updateStatusText() {
        val bassText = if (bassStrength > 0) "عمق ${bassStrength / 10}%" else "عمق عادي"
        val reverbText = if (reverbPreset != PresetReverb.PRESET_NONE) "صداء مفعل" else "بدون صداء"
        tvAudioStatus.text = "السرعة ${playbackSpeed}x • $bassText • $reverbText"
    }

    private fun updateFavoriteIcon() {
        val isFav = currentIndex in tracks.indices && favorites.contains(tracks[currentIndex].path)
        btnFavorite.setImageResource(
            if (isFav) android.R.drawable.btn_star_big_on else android.R.drawable.btn_star_big_off
        )
    }

    private fun checkAndRequestPermission() {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

        if (ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED) {
            loadAudioFiles()
        } else {
            permissionLauncher.launch(permission)
        }
    }

    private fun loadAudioFiles() {
        tracks.clear()
        val projection = arrayOf(MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.DATA)
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"

        contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            projection, selection, null, "${MediaStore.Audio.Media.TITLE} ASC"
        )?.use { cursor ->
            val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val dataCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
            while (cursor.moveToNext()) {
                val title = cursor.getString(titleCol) ?: "مقطع غير معروف"
                val path = cursor.getString(dataCol) ?: continue
                tracks.add(AudioTrack(title, path))
            }
        }
        refreshListAdapter()
    }

    private fun getDisplayedTracks(): List<AudioTrack> {
        return if (showOnlyFavorites) tracks.filter { favorites.contains(it.path) } else tracks
    }

    private fun refreshListAdapter() {
        val displayed = getDisplayedTracks()
        lvSongs.adapter = object : ArrayAdapter<AudioTrack>(this, R.layout.item_song, displayed) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = convertView ?: LayoutInflater.from(context).inflate(R.layout.item_song, parent, false)
                view.findViewById<TextView>(R.id.tvItemTitle).text = displayed[position].title
                return view
            }
        }
    }

    private fun playTrack(index: Int) {
        if (index !in tracks.indices) return
        currentIndex = index
        val track = tracks[index]
        stopPlayback()

        try {
            mediaPlayer = MediaPlayer().apply {
                setDataSource(track.path)
                prepare()
                setupAudioEffects(audioSessionId)
                start()
                applyPlaybackParams()
                seekBar.max = duration
                tvTotalTime.text = formatTime(duration)
                setOnCompletionListener {
                    if (isRepeat) {
                        playTrack(currentIndex)
                    } else {
                        playNextTrack()
                    }
                }
            }
            tvCurrentSong.text = track.title
            btnPlayPause.text = "❚❚"
            updateFavoriteIcon()
        } catch (e: Exception) {
            Toast.makeText(this, "تعذر تشغيل المقطع", Toast.LENGTH_SHORT).show()
        }
    }

    private fun playNextTrack() {
        if (tracks.isEmpty()) return
        val nextIndex = if (isShuffle) Random.nextInt(tracks.size) else (currentIndex + 1
