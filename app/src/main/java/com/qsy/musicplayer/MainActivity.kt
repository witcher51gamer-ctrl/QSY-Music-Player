package com.qsy.musicplayer

import android.Manifest
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import kotlin.random.Random

class MainActivity : AppCompatActivity(), MusicPlaybackService.PlaybackListener {

    private enum class LibraryTab {
        SONGS, FOLDERS, FAVORITES
    }

    data class AudioTrack(
        val id: Long,
        val uri: Uri,
        var title: String,
        val artist: String,
        val folderName: String,
        val durationMs: Long,
        var isFavorite: Boolean = false
    )

    private data class RowEntry(
        val title: String,
        val subtitle: String,
        val isFolder: Boolean,
        val trackIndex: Int = -1,
        val folderKey: String = ""
    )

    private class CardViewHolder(view: View) {
        val ivThumb: ImageView = view.findViewById(R.id.ivRowThumb)
        val tvTitle: TextView = view.findViewById(R.id.tvRowTitle)
        val tvSubtitle: TextView = view.findViewById(R.id.tvRowSubtitle)
        val btnEdit: ImageButton = view.findViewById(R.id.btnRowEdit)
    }

    private lateinit var tvStatusInfo: TextView
    private lateinit var btnRefreshSongs: Button
    private lateinit var btnTabSongs: Button
    private lateinit var btnTabFolders: Button
    private lateinit var btnTabFavorites: Button
    private lateinit var etSearchQuery: EditText
    private lateinit var btnPlayAll: ImageButton
    private lateinit var btnShufflePlay: ImageButton
    private lateinit var lvMediaItems: ListView

    private lateinit var miniTrackInfoArea: View
    private lateinit var tvCurrentSong: TextView
    private lateinit var tvCurrentArtist: TextView
    private lateinit var btnPrevTrack: ImageButton
    private lateinit var btnPlayPause: ImageButton
    private lateinit var btnNextTrack: ImageButton

    private lateinit var fullPlayerOverlay: View
    private lateinit var btnCloseFullPlayer: ImageButton
    private lateinit var btnFullFavorite: ImageButton
    private lateinit var tvFullTitle: TextView
    private lateinit var tvFullArtist: TextView
    private lateinit var sbTrackProgress: SeekBar
    private lateinit var tvElapsedTime: TextView
    private lateinit var tvTotalTime: TextView
    private lateinit var btnFullShuffle: ImageButton
    private lateinit var btnFullPrev: ImageButton
    private lateinit var btnFullPlayPause: ImageButton
    private lateinit var btnFullNext: ImageButton
    private lateinit var btnFullRepeat: ImageButton

    private val prefs by lazy {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val allTracks = mutableListOf<AudioTrack>()
    private var activeTab = LibraryTab.SONGS
    private var selectedFolder: String? = null
    private var currentTrackIndex = -1
    private var isCurrentlyPlaying = false
    private var isUserSeeking = false
    private var isProgressLoopRunning = false

    private var playbackService: MusicPlaybackService? = null
    private var isBound = false

    private val progressHandler = Handler(Looper.getMainLooper())
    private val progressRunnable = object : Runnable {
        override fun run() {
            if (!isBound || playbackService == null || !isCurrentlyPlaying) {
                isProgressLoopRunning = false
                return
            }
            if (!isUserSeeking) {
                playbackService?.notifyListener()
            }
            progressHandler.postDelayed(this, 600L)
        }
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? MusicPlaybackService.LocalBinder ?: return
            playbackService = binder.getService()
            isBound = true
            playbackService?.setPlaybackListener(this@MainActivity)
            syncPlaylistToService()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            stopProgressLoop()
            playbackService?.setPlaybackListener(null)
            playbackService = null
            isBound = false
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        if (hasAudioPermission()) {
            loadDeviceAudioTracks()
        } else {
            tvStatusInfo.text = "يرجى منح صلاحية الوصول للصوتيات لعرض المقاطع"
            Toast.makeText(this, "تم رفض صلاحية الصوتيات", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        setupListeners()
        updateTabVisuals()
        requestNeededPermissionsOnce()
    }

    override fun onStart() {
        super.onStart()
        try {
            val intent = Intent(this, MusicPlaybackService::class.java)
            bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
        } catch (_: Exception) {
            // تجاهل خطأ الربط المؤقت
        }
        if (isCurrentlyPlaying) {
            startProgressLoop()
        }
    }

    override fun onStop() {
        super.onStop()
        stopProgressLoop()
        if (isBound) {
            try {
                playbackService?.setPlaybackListener(null)
                unbindService(serviceConnection)
            } catch (_: Exception) {
                // تجاهل خطأ فك الربط
            }
            isBound = false
        }
    }

    private fun startProgressLoop() {
        if (isProgressLoopRunning || !isCurrentlyPlaying || !isBound) return
        isProgressLoopRunning = true
        progressHandler.removeCallbacks(progressRunnable)
        progressHandler.postDelayed(progressRunnable, 600L)
    }

    private fun stopProgressLoop() {
        isProgressLoopRunning = false
        progressHandler.removeCallbacks(progressRunnable)
    }

    private fun requiredAudioPermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    private fun hasAudioPermission(): Boolean {
        return requiredAudioPermissions().any { perm ->
            ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requestNeededPermissionsOnce() {
        if (hasAudioPermission()) {
            loadDeviceAudioTracks()
        }

        val missingPermissions = mutableListOf<String>()
        if (!hasAudioPermission()) {
            missingPermissions.addAll(requiredAudioPermissions())
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val notifGranted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!notifGranted) {
                missingPermissions.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        if (missingPermissions.isNotEmpty()) {
            permissionLauncher.launch(missingPermissions.toTypedArray())
        }
    }

    private fun bindViews() {
        tvStatusInfo = findViewById(R.id.tvStatusInfo)
        btnRefreshSongs = findViewById(R.id.btnRefreshSongs)
        btnTabSongs = findViewById(R.id.btnTabSongs)
        btnTabFolders = findViewById(R.id.btnTabFolders)
        btnTabFavorites = findViewById(R.id.btnTabFavorites)
        etSearchQuery = findViewById(R.id.etSearchQuery)
        btnPlayAll = findViewById(R.id.btnPlayAll)
        btnShufflePlay = findViewById(R.id.btnShufflePlay)
        lvMediaItems = findViewById(R.id.lvMediaItems)

        miniTrackInfoArea = findViewById(R.id.miniTrackInfoArea)
        tvCurrentSong = findViewById(R.id.tvCurrentSong)
        tvCurrentArtist = findViewById(R.id.tvCurrentArtist)
        btnPrevTrack = findViewById(R.id.btnPrevTrack)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        btnNextTrack = findViewById(R.id.btnNextTrack)

        fullPlayerOverlay = findViewById(R.id.fullPlayerOverlay)
        btnCloseFullPlayer = findViewById(R.id.btnCloseFullPlayer)
        btnFullFavorite = findViewById(R.id.btnFullFavorite)
        tvFullTitle = findViewById(R.id.tvFullTitle)
        tvFullArtist = findViewById(R.id.tvFullArtist)
        sbTrackProgress = findViewById(R.id.sbTrackProgress)
        tvElapsedTime = findViewById(R.id.tvElapsedTime)
        tvTotalTime = findViewById(R.id.tvTotalTime)
        btnFullShuffle = findViewById(R.id.btnFullShuffle)
        btnFullPrev = findViewById(R.id.btnFullPrev)
        btnFullPlayPause = findViewById(R.id.btnFullPlayPause)
        btnFullNext = findViewById(R.id.btnFullNext)
        btnFullRepeat = findViewById(R.id.btnFullRepeat)
    }

    private fun setupListeners() {
        btnRefreshSongs.setOnClickListener {
            requestNeededPermissionsOnce()
        }

        btnTabSongs.setOnClickListener {
            activeTab = LibraryTab.SONGS
            selectedFolder = null
            updateTabVisuals()
            refreshList()
        }

        btnTabFolders.setOnClickListener {
            activeTab = LibraryTab.FOLDERS
            selectedFolder = null
            updateTabVisuals()
            refreshList()
        }

        btnTabFavorites.setOnClickListener {
            activeTab = LibraryTab.FAVORITES
            selectedFolder = null
            updateTabVisuals()
            refreshList()
        }

        etSearchQuery.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                refreshList()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        btnPlayAll.setOnClickListener {
            if (allTracks.isNotEmpty()) {
                playbackService?.setShuffleEnabled(false)
                updateControlButtonsState()
                playTrackAt(0)
            }
        }

        btnShufflePlay.setOnClickListener {
            if (allTracks.isNotEmpty()) {
                playbackService?.setShuffleEnabled(true)
                updateControlButtonsState()
                playTrackAt(Random.nextInt(allTracks.size))
            }
        }

        miniTrackInfoArea.setOnClickListener {
            fullPlayerOverlay.visibility = View.VISIBLE
            refreshFavoriteButtonIcon()
        }

        btnCloseFullPlayer.setOnClickListener {
            fullPlayerOverlay.visibility = View.GONE
        }

        btnFullFavorite.setOnClickListener {
            val track = allTracks.getOrNull(currentTrackIndex)
            if (track == null) {
                Toast.makeText(this, "لا يوجد مقطع قيد التشغيل", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            track.isFavorite = !track.isFavorite
            saveFavoriteState(track.id, track.isFavorite)
            refreshFavoriteButtonIcon()
            Toast.makeText(
                this,
                if (track.isFavorite) "أُضيف إلى المفضلة" else "أُزيل من المفضلة",
                Toast.LENGTH_SHORT
            ).show()
            if (activeTab == LibraryTab.FAVORITES) {
                refreshList()
            }
        }

        btnFullShuffle.setOnClickListener {
            val nextShuffle = !(playbackService?.isShuffleEnabled() ?: false)
            playbackService?.setShuffleEnabled(nextShuffle)
            updateControlButtonsState()
        }

        btnFullRepeat.setOnClickListener {
            val nextRepeat = !(playbackService?.isRepeatOneEnabled() ?: false)
            playbackService?.setRepeatOneEnabled(nextRepeat)
            updateControlButtonsState()
        }

        sbTrackProgress.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    tvElapsedTime.text = formatDuration(progress.toLong())
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isUserSeeking = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isUserSeeking = false
                val target = seekBar?.progress ?: 0
                playbackService?.seekToPosition(target)
            }
        })

        val toggleAction = View.OnClickListener {
            if (isBound && playbackService != null) {
                playbackService?.togglePlayPause()
            } else {
                startServiceAction(MusicPlaybackService.ACTION_TOGGLE_PLAY_PAUSE)
            }
        }
        btnPlayPause.setOnClickListener(toggleAction)
        btnFullPlayPause.setOnClickListener(toggleAction)

        val nextAction = View.OnClickListener {
            if (isBound && playbackService != null) {
                playbackService?.playNext()
            } else {
                startServiceAction(MusicPlaybackService.ACTION_NEXT)
            }
        }
        btnNextTrack.setOnClickListener(nextAction)
        btnFullNext.setOnClickListener(nextAction)

        val prevAction = View.OnClickListener {
            if (isBound && playbackService != null) {
                playbackService?.playPrev()
            } else {
                startServiceAction(MusicPlaybackService.ACTION_PREV)
            }
        }
        btnPrevTrack.setOnClickListener(prevAction)
        btnFullPrev.setOnClickListener(prevAction)
    }

    private fun saveFavoriteState(trackId: Long, isFavorite: Boolean) {
        prefs.edit().putBoolean("$KEY_FAV_PREFIX$trackId", isFavorite).apply()
    }

    private fun isFavoriteSaved(trackId: Long): Boolean {
        return prefs.getBoolean("$KEY_FAV_PREFIX$trackId", false)
    }

    private fun saveCustomTitle(trackId: Long, customTitle: String) {
        prefs.edit().putString("$KEY_TITLE_PREFIX$trackId", customTitle).apply()
    }

    private fun getSavedTitleOrDefault(trackId: Long, defaultTitle: String): String {
        val saved = prefs.getString("$KEY_TITLE_PREFIX$trackId", null)?.trim()
        return if (!saved.isNullOrEmpty()) saved else defaultTitle
    }

    private fun updateTabVisuals() {
        btnTabSongs.setBackgroundResource(if (activeTab == LibraryTab.SONGS) R.drawable.bg_pill_bronze else R.drawable.bg_pill_dark)
        btnTabFolders.setBackgroundResource(if (activeTab == LibraryTab.FOLDERS) R.drawable.bg_pill_bronze else R.drawable.bg_pill_dark)
        btnTabFavorites.setBackgroundResource(if (activeTab == LibraryTab.FAVORITES) R.drawable.bg_pill_bronze else R.drawable.bg_pill_dark)
    }

    private fun updateControlButtonsState() {
        val shuffled = playbackService?.isShuffleEnabled() ?: false
        val repeated = playbackService?.isRepeatOneEnabled() ?: false
        btnFullShuffle.setBackgroundResource(if (shuffled) R.drawable.bg_pill_bronze else R.drawable.bg_pill_dark)
        btnFullRepeat.setBackgroundResource(if (repeated) R.drawable.bg_pill_bronze else R.drawable.bg_pill_dark)
    }

    private fun refreshFavoriteButtonIcon() {
        val track = allTracks.getOrNull(currentTrackIndex)
        btnFullFavorite.setImageResource(
            if (track?.isFavorite == true) android.R.drawable.btn_star_big_on
            else android.R.drawable.btn_star_big_off
        )
    }

    private fun loadDeviceAudioTracks() {
        val previousTrackId = allTracks.getOrNull(currentTrackIndex)?.id
        allTracks.clear()
        try {
            val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            } else {
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            }

            val projection = mutableListOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.DURATION
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                projection.add(MediaStore.Audio.Media.RELATIVE_PATH)
            }

            val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
            val sortOrder = "${MediaStore.Audio.Media.TITLE} ASC"

            contentResolver.query(
                collection,
                projection.toTypedArray(),
                selection,
                null,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val relPathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                } else {
                    -1
                }

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val rawTitle = cursor.getString(titleCol)?.trim().orEmpty()
                    val baseTitle = if (rawTitle.isNotEmpty()) rawTitle else "مقطع صوتي #$id"
                    val title = getSavedTitleOrDefault(id, baseTitle)
                    val artist = cursor.getString(artistCol)?.trim().takeUnless {
                        it.isNullOrEmpty() || it == "<unknown>"
                    } ?: "غير معروف"
                    val duration = cursor.getLong(durationCol)

                    val folderName = if (relPathCol >= 0) {
                        val rel = cursor.getString(relPathCol)?.trim('/').orEmpty()
                        if (rel.isEmpty()) "Audio" else rel.substringAfterLast('/')
                    } else {
                        "Audio"
                    }

                    val uri = ContentUris.withAppendedId(collection, id)
                    allTracks.add(
                        AudioTrack(
                            id = id,
                            uri = uri,
                            title = title,
                            artist = artist,
                            folderName = folderName,
                            durationMs = duration,
                            isFavorite = isFavoriteSaved(id)
                        )
                    )
                }
            }
        } catch (_: Exception) {
            tvStatusInfo.text = "تعذر قراءة الملفات الصوتية"
        }

        currentTrackIndex = if (previousTrackId != null) {
            allTracks.indexOfFirst { it.id == previousTrackId }
        } else {
            -1
        }

        tvStatusInfo.text = "المسارات: ${allTracks.size}"
        syncPlaylistToService()
        refreshList()
    }

    private fun syncPlaylistToService() {
        if (allTracks.isEmpty()) return
        playbackService?.updatePlaylist(
            uris = allTracks.map { it.uri },
            titles = allTracks.map { it.title },
            artists = allTracks.map { it.artist }
        )
    }

    private fun refreshList() {
        val query = etSearchQuery.text?.toString()?.trim()?.lowercase().orEmpty()
        val rows = mutableListOf<RowEntry>()

        if (activeTab == LibraryTab.FOLDERS && selectedFolder == null) {
            val grouped = allTracks.groupBy { it.folderName }
            grouped.keys.sorted().forEach { folder ->
                val count = grouped[folder]?.size ?: 0
                if (query.isEmpty() || folder.lowercase().contains(query)) {
                    rows.add(
                        RowEntry(
                            title = folder,
                            subtitle = "$count من المسارات",
                            isFolder = true,
                            folderKey = folder
                        )
                    )
                }
            }
        } else {
            allTracks.forEachIndexed { index, track ->
                val matchesFolder = selectedFolder == null || track.folderName == selectedFolder
                val matchesFavorite = activeTab != LibraryTab.FAVORITES || track.isFavorite
                val matchesQuery = query.isEmpty() ||
                    track.title.lowercase().contains(query) ||
                    track.artist.lowercase().contains(query) ||
                    track.folderName.lowercase().contains(query)

                if (matchesFolder && matchesFavorite && matchesQuery) {
                    rows.add(
                        RowEntry(
                            title = track.title,
                            subtitle = "${track.artist} • ${formatDuration(track.durationMs)}",
                            isFolder = false,
                            trackIndex = index
                        )
                    )
                }
            }
        }

        lvMediaItems.adapter = buildCardAdapter(rows)
        lvMediaItems.setOnItemClickListener { _, _, position, _ ->
            val item = rows.getOrNull(position) ?: return@setOnItemClickListener
            if (item.isFolder) {
                selectedFolder = item.folderKey
                activeTab = LibraryTab.SONGS
                updateTabVisuals()
                refreshList()
            } else if (item.trackIndex >= 0) {
                playTrackAt(item.trackIndex)
            }
        }
    }

    private fun buildCardAdapter(rows: List<RowEntry>): ArrayAdapter<RowEntry> {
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

                val row = getItem(position) ?: return view
                holder.tvTitle.text = row.title
                holder.tvSubtitle.text = row.subtitle

                if (row.isFolder) {
                    holder.ivThumb.setImageResource(android.R.drawable.ic_menu_agenda)
                    holder.btnEdit.visibility = View.GONE
                } else {
                    holder.ivThumb.setImageResource(R.drawable.ic_qsy_play)
                    holder.btnEdit.visibility = View.VISIBLE
                    holder.btnEdit.isFocusable = false
                    holder.btnEdit.isFocusableInTouchMode = false
                    holder.btnEdit.setOnClickListener {
                        showRenameDialog(row.trackIndex)
                    }
                }

                return view
            }
        }
    }

    private fun showRenameDialog(trackIndex: Int) {
        val track = allTracks.getOrNull(trackIndex) ?: return
        val input = EditText(this).apply {
            setText(track.title)
            setSelection(text.length)
        }

        AlertDialog.Builder(this)
            .setTitle("تعديل اسم المقطع")
            .setView(input)
            .setPositiveButton("حفظ") { _, _ ->
                val newTitle = input.text?.toString()?.trim().orEmpty()
                if (newTitle.isNotEmpty()) {
                    track.title = newTitle
                    saveCustomTitle(track.id, newTitle)
                    playbackService?.updateTrackTitle(trackIndex, newTitle)
                    if (currentTrackIndex == trackIndex) {
                        tvCurrentSong.text = newTitle
                        tvFullTitle.text = newTitle
                    }
                    refreshList()
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun playTrackAt(index: Int) {
        val track = allTracks.getOrNull(index) ?: return
        currentTrackIndex = index
        syncPlaylistToService()
        refreshFavoriteButtonIcon()

        if (isBound && playbackService != null) {
            playbackService?.playAt(index)
        } else {
            try {
                val intent = Intent(this, MusicPlaybackService::class.java).apply {
                    action = MusicPlaybackService.ACTION_PLAY_INDEX
                    putExtra(MusicPlaybackService.EXTRA_TRACK_INDEX, index)
                    putExtra(MusicPlaybackService.EXTRA_TRACK_URI, track.uri.toString())
                    putExtra(MusicPlaybackService.EXTRA_TRACK_TITLE, track.title)
                    putExtra(MusicPlaybackService.EXTRA_TRACK_ARTIST, track.artist)
                }
                ContextCompat.startForegroundService(this, intent)
            } catch (_: Exception) {
                Toast.makeText(this, "تعذر تشغيل خدمة الصوت", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun startServiceAction(actionName: String) {
        try {
            val intent = Intent(this, MusicPlaybackService::class.java).apply {
                action = actionName
            }
            ContextCompat.startForegroundService(this, intent)
        } catch (_: Exception) {
            // تجاهل خطأ بدء الخدمة
        }
    }

    override fun onPlaybackStateChanged(
        trackIndex: Int,
        title: String,
        artist: String,
        isPlaying: Boolean,
        positionMs: Int,
        durationMs: Int
    ) {
        runOnUiThread {
            currentTrackIndex = trackIndex
            isCurrentlyPlaying = isPlaying
            tvCurrentSong.text = title
            tvCurrentArtist.text = artist
            tvFullTitle.text = title
            tvFullArtist.text = artist

            val playIcon = if (isPlaying) {
                R.drawable.ic_qsy_pause
            } else {
                R.drawable.ic_qsy_play
            }
            btnPlayPause.setImageResource(playIcon)
            btnFullPlayPause.setImageResource(playIcon)

            val safeDur = durationMs.coerceAtLeast(0)
            val safePos = positionMs.coerceIn(0, safeDur.coerceAtLeast(0))
            if (!isUserSeeking) {
                sbTrackProgress.max = safeDur
                sbTrackProgress.progress = safePos
                tvElapsedTime.text = formatDuration(safePos.toLong())
                tvTotalTime.text = formatDuration(safeDur.toLong())
            }
            refreshFavoriteButtonIcon()
            updateControlButtonsState()

            if (isPlaying) {
                startProgressLoop()
            } else {
                stopProgressLoop()
            }
        }
    }

    private fun formatDuration(durationMs: Long): String {
        val totalSeconds = (durationMs / 1000).coerceAtLeast(0)
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        return String.format("%02d:%02d", minutes, seconds)
    }

    @Deprecated("Use OnBackPressedDispatcher instead")
    override fun onBackPressed() {
        if (fullPlayerOverlay.visibility == View.VISIBLE) {
            fullPlayerOverlay.visibility = View.GONE
            return
        }
        if (selectedFolder != null) {
            selectedFolder = null
            refreshList()
            return
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    companion object {
        private const val PREFS_NAME = "qsy_music_prefs"
        private const val KEY_FAV_PREFIX = "fav_"
        private const val KEY_TITLE_PREFIX = "title_"
    }
}
