package com.vankhanh.iptv

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.recyclerview.widget.LinearLayoutManager
import com.vankhanh.iptv.data.PlaylistStore
import com.vankhanh.iptv.data.XtreamClient
import com.vankhanh.iptv.databinding.ActivityMainBinding
import com.vankhanh.iptv.databinding.DialogAboutBinding
import com.vankhanh.iptv.databinding.DialogAddSourceBinding
import com.vankhanh.iptv.model.Channel
import com.vankhanh.iptv.player.PlayerEngine
import com.vankhanh.iptv.ui.ChannelAdapter
import com.vankhanh.iptv.ui.GroupAdapter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(UnstableApi::class)
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var engine: PlayerEngine
    private lateinit var store: PlaylistStore
    private lateinit var channelAdapter: ChannelAdapter
    private lateinit var groupAdapter: GroupAdapter

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val uiHandler = Handler(Looper.getMainLooper())

    private var allChannels: List<Channel> = emptyList()
    private var filteredChannels: List<Channel> = emptyList()
    private var activeGroup: String = "ALL"
    private var activeChannel: Channel? = null
    private var loadStartMs: Long = 0L
    private var lastBackPressMs: Long = 0L

    private val hideOsdRunnable = Runnable {
        if (binding.osdBar.visibility == View.VISIBLE && engine.player.isPlaying) {
            binding.osdBar.visibility = View.GONE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        enableImmersiveFullscreen()

        store = PlaylistStore(this)
        engine = PlayerEngine(this)
        binding.playerView.player = engine.player

        setupRecyclerViews()
        setupPlayerListeners()
        setupButtons()

        loadChannels(store.loadActiveChannels(), autoPlayFirst = true)
    }

    private fun enableImmersiveFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, binding.root)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun setupRecyclerViews() {
        groupAdapter = GroupAdapter { group ->
            activeGroup = group
            applyFilter()
        }
        binding.groupRecyclerView.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.groupRecyclerView.adapter = groupAdapter

        channelAdapter = ChannelAdapter { channel ->
            tuneChannel(channel)
            hideDrawer()
        }
        binding.channelRecyclerView.layoutManager = LinearLayoutManager(this)
        binding.channelRecyclerView.adapter = channelAdapter
    }

    private fun setupPlayerListeners() {
        engine.player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> {
                        binding.loadingOverlay.visibility = View.VISIBLE
                        binding.loadingText.text = "Đang mở luồng..."
                    }
                    Player.STATE_READY -> {
                        binding.loadingOverlay.visibility = View.GONE
                        binding.errorOverlay.visibility = View.GONE
                        val sec = ((SystemClock.elapsedRealtime() - loadStartMs) / 1000f)
                        updateOsdTelemetry(sec)
                    }
                    Player.STATE_ENDED -> {
                        binding.loadingOverlay.visibility = View.GONE
                    }
                    Player.STATE_IDLE -> {
                        binding.loadingOverlay.visibility = View.GONE
                    }
                }
                syncPlayPauseLabel()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                syncPlayPauseLabel()
            }

            override fun onTracksChanged(tracks: Tracks) {
                updateOsdTelemetry(null)
            }

            override fun onPlayerError(error: PlaybackException) {
                binding.loadingOverlay.visibility = View.GONE
                binding.errorOverlay.visibility = View.VISIBLE
                binding.errorTitle.text = "Không phát được kênh (${error.errorCodeName})"
                binding.errorMessage.text =
                    error.cause?.localizedMessage
                        ?: error.localizedMessage
                        ?: "Luồng có thể đang gián đoạn, sai khóa ClearKey hoặc chặn IP."
                binding.btnErrorRetry.requestFocus()
            }
        })
    }

    private fun setupButtons() {
        binding.playerView.setOnClickListener {
            if (binding.channelDrawer.visibility == View.VISIBLE) {
                hideDrawer()
            } else if (binding.osdBar.visibility == View.VISIBLE) {
                binding.osdBar.visibility = View.GONE
            } else {
                showOsd(requestFocus = false)
            }
        }

        binding.btnDrawerAdd.setOnClickListener { showAddSourceDialog() }
        binding.btnDrawerAbout.setOnClickListener { showAboutDialog() }

        binding.btnOsdChannels.setOnClickListener { showDrawer() }
        binding.btnOsdPlayPause.setOnClickListener {
            if (engine.player.isPlaying) engine.player.pause() else engine.player.play()
            scheduleHideOsd()
        }
        binding.btnOsdQuality.setOnClickListener { showQualityDialog() }
        binding.btnOsdAudio.setOnClickListener { showAudioDialog() }
        binding.btnOsdReload.setOnClickListener {
            activeChannel?.let { tuneChannel(it) }
            scheduleHideOsd()
        }
        binding.btnOsdAddSource.setOnClickListener { showAddSourceDialog() }
        binding.btnOsdAbout.setOnClickListener { showAboutDialog() }

        binding.btnErrorRetry.setOnClickListener {
            activeChannel?.let { tuneChannel(it) }
        }
        binding.btnErrorChannels.setOnClickListener {
            binding.errorOverlay.visibility = View.GONE
            showDrawer()
        }
    }

    private fun loadChannels(channels: List<Channel>, autoPlayFirst: Boolean) {
        allChannels = channels
        activeGroup = "ALL"
        applyFilter()
        if (autoPlayFirst && channels.isNotEmpty()) {
            tuneChannel(channels.first())
            hideDrawer()
        } else {
            showDrawer()
        }
    }

    private fun applyFilter() {
        val groups = buildList {
            add("ALL")
            allChannels.map { it.group }.distinct().forEach { add(it) }
        }
        groupAdapter.submit(groups, activeGroup)
        filteredChannels = if (activeGroup == "ALL") {
            allChannels
        } else {
            allChannels.filter { it.group == activeGroup }
        }
        channelAdapter.submit(filteredChannels, activeChannel?.id)
    }

    private fun tuneChannel(channel: Channel) {
        activeChannel = channel
        loadStartMs = SystemClock.elapsedRealtime()
        channelAdapter.setActive(channel.id)

        binding.errorOverlay.visibility = View.GONE
        binding.loadingOverlay.visibility = View.VISIBLE
        binding.loadingText.text = "Đang mở ${channel.name}..."

        binding.osdChno.text = if (channel.chno.isNotBlank()) "CH ${channel.chno}" else "LIVE"
        binding.osdTitle.text = channel.name
        binding.btnOsdQuality.text = "Chất lượng: AUTO"
        binding.osdTelemetry.text = channel.streamType.uppercase()

        engine.playChannel(channel)
        showOsd(requestFocus = false)
    }

    private fun stepChannel(delta: Int) {
        if (filteredChannels.isEmpty()) return
        val currentIdx = filteredChannels.indexOfFirst { it.id == activeChannel?.id }
        val nextIdx = if (currentIdx == -1) {
            0
        } else {
            (currentIdx + delta + filteredChannels.size) % filteredChannels.size
        }
        tuneChannel(filteredChannels[nextIdx])
    }

    private fun syncPlayPauseLabel() {
        binding.btnOsdPlayPause.text = if (engine.player.isPlaying) "Tạm dừng" else "Phát tiếp"
    }

    private fun updateOsdTelemetry(startupSec: Float?) {
        val res = engine.getActiveResolutionSummary()
        val isAuto = !engine.hasManualQualityOverride()
        val shortQuality = res.substringBefore(" ·")
        binding.btnOsdQuality.text = if (isAuto) "Chất lượng: AUTO ($shortQuality)" else "Chất lượng: $shortQuality"
        val speedPart = if (startupSec != null && startupSec in 0.05f..30f) {
            String.format(" · %.2fs", startupSec)
        } else ""
        binding.osdTelemetry.text = "$res$speedPart"
    }

    private fun showDrawer() {
        binding.osdBar.visibility = View.GONE
        binding.channelDrawer.visibility = View.VISIBLE
        val idx = filteredChannels.indexOfFirst { it.id == activeChannel?.id }.coerceAtLeast(0)
        binding.channelRecyclerView.scrollToPosition(idx)
        binding.channelRecyclerView.post {
            binding.channelRecyclerView.findViewHolderForAdapterPosition(idx)?.itemView?.requestFocus()
                ?: binding.btnDrawerAdd.requestFocus()
        }
    }

    private fun hideDrawer() {
        binding.channelDrawer.visibility = View.GONE
    }

    private fun showOsd(requestFocus: Boolean) {
        binding.osdBar.visibility = View.VISIBLE
        if (requestFocus) {
            binding.btnOsdQuality.requestFocus()
        }
        scheduleHideOsd()
    }

    private fun scheduleHideOsd() {
        uiHandler.removeCallbacks(hideOsdRunnable)
        uiHandler.postDelayed(hideOsdRunnable, 4800L)
    }

    private fun showQualityDialog() {
        val qualities = engine.getVideoQualities()
        val isAuto = !engine.hasManualQualityOverride()
        val labels = mutableListOf("Tự động (ABR - Nhanh nhất)")
        qualities.forEach { labels.add(it.label) }
        val checked = if (isAuto) 0 else (qualities.indexOfFirst { it.isSelected } + 1).coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle("Chọn chất lượng phát")
            .setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, which ->
                if (which == 0) {
                    engine.selectQuality(null)
                    Toast.makeText(this, "Đã chọn: Tự động (ABR)", Toast.LENGTH_SHORT).show()
                } else {
                    val chosen = qualities[which - 1]
                    engine.selectQuality(chosen)
                    Toast.makeText(this, "Đã chọn: ${chosen.label}", Toast.LENGTH_SHORT).show()
                }
                updateOsdTelemetry(null)
                dialog.dismiss()
                scheduleHideOsd()
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun showAudioDialog() {
        val tracks = engine.getAudioTracks()
        if (tracks.isEmpty()) {
            Toast.makeText(this, "Luồng chỉ có 1 kênh âm thanh mặc định.", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = tracks.map { it.label }.toTypedArray()
        val checked = tracks.indexOfFirst { it.isSelected }.coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle("Chọn kênh âm thanh")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                engine.selectAudio(tracks[which])
                Toast.makeText(this, "Âm thanh: ${tracks[which].label}", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
                scheduleHideOsd()
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun showAboutDialog() {
        val dBinding = DialogAboutBinding.inflate(layoutInflater)
        AlertDialog.Builder(this)
            .setView(dBinding.root)
            .setPositiveButton("Sao chép STK MB Bank") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("MB Bank", "0325456250"))
                Toast.makeText(this, "Đã sao chép STK MB Bank: 0325456250", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun showAddSourceDialog() {
        val dBinding = DialogAddSourceBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(this)
            .setTitle("Thêm nguồn phát (M3U / Xtream / UDP / FLV)")
            .setView(dBinding.root)
            .setNegativeButton("Đóng", null)
            .create()

        dBinding.btnLoadUrl.setOnClickListener {
            val url = dBinding.edtM3uUrl.text.toString().trim()
            if (url.isEmpty()) {
                Toast.makeText(this, "Hãy nhập URL danh sách M3U.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            Toast.makeText(this, "Đang tải M3U...", Toast.LENGTH_SHORT).show()
            scope.launch {
                val res = withContext(Dispatchers.IO) { runCatching { XtreamClient.httpGet(url) } }
                res.onSuccess { raw ->
                    runCatching { store.saveCustomPlaylist(raw) }
                        .onSuccess { list ->
                            Toast.makeText(this@MainActivity, "Đã nạp ${list.size} kênh.", Toast.LENGTH_SHORT).show()
                            loadChannels(list, autoPlayFirst = true)
                            dialog.dismiss()
                        }
                        .onFailure { Toast.makeText(this@MainActivity, it.message, Toast.LENGTH_LONG).show() }
                }.onFailure {
                    Toast.makeText(this@MainActivity, "Lỗi tải URL: ${it.message}", Toast.LENGTH_LONG).show()
                }
            }
        }

        dBinding.btnLoadXtream.setOnClickListener {
            val server = dBinding.edtXtreamServer.text.toString().trim()
            val user = dBinding.edtXtreamUser.text.toString().trim()
            val pass = dBinding.edtXtreamPass.text.toString().trim()
            if (server.isEmpty() || user.isEmpty() || pass.isEmpty()) {
                Toast.makeText(this, "Nhập đủ Server, Username và Password Xtream.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            Toast.makeText(this, "Đang kết nối Xtream Codes...", Toast.LENGTH_SHORT).show()
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching { XtreamClient.fetchAsM3u(server, user, pass, "m3u8") }
                }
                res.onSuccess { m3u ->
                    runCatching { store.saveCustomPlaylist(m3u) }
                        .onSuccess { list ->
                            Toast.makeText(this@MainActivity, "Xtream: đã nạp ${list.size} kênh!", Toast.LENGTH_SHORT).show()
                            loadChannels(list, autoPlayFirst = true)
                            dialog.dismiss()
                        }
                        .onFailure { Toast.makeText(this@MainActivity, it.message, Toast.LENGTH_LONG).show() }
                }.onFailure {
                    Toast.makeText(this@MainActivity, "Lỗi Xtream: ${it.message}", Toast.LENGTH_LONG).show()
                }
            }
        }

        dBinding.btnLoadRaw.setOnClickListener {
            val raw = dBinding.edtRawM3u.text.toString().trim()
            if (raw.isEmpty()) {
                Toast.makeText(this, "Hãy dán nội dung M3U, UDP hoặc link + key.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            runCatching { store.saveCustomPlaylist(raw) }
                .onSuccess { list ->
                    Toast.makeText(this, "Đã lưu ${list.size} kênh.", Toast.LENGTH_SHORT).show()
                    loadChannels(list, autoPlayFirst = true)
                    dialog.dismiss()
                }
                .onFailure { Toast.makeText(this, it.message, Toast.LENGTH_LONG).show() }
        }

        dBinding.btnResetDefault.setOnClickListener {
            val list = store.resetToDefault()
            Toast.makeText(this, "Đã khôi phục ${list.size} kênh mặc định.", Toast.LENGTH_SHORT).show()
            loadChannels(list, autoPlayFirst = true)
            dialog.dismiss()
        }

        dialog.show()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val drawerOpen = binding.channelDrawer.visibility == View.VISIBLE
            val osdOpen = binding.osdBar.visibility == View.VISIBLE
            val errorOpen = binding.errorOverlay.visibility == View.VISIBLE

            if (osdOpen) scheduleHideOsd()

            when (event.keyCode) {
                KeyEvent.KEYCODE_BACK -> {
                    if (drawerOpen) {
                        hideDrawer()
                        return true
                    }
                    if (osdOpen) {
                        binding.osdBar.visibility = View.GONE
                        return true
                    }
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastBackPressMs < 2000L) {
                        finish()
                    } else {
                        lastBackPressMs = now
                        Toast.makeText(this, "Bấm Quay lại lần nữa để thoát VK IPTV", Toast.LENGTH_SHORT).show()
                    }
                    return true
                }

                KeyEvent.KEYCODE_CHANNEL_UP -> {
                    stepChannel(-1)
                    return true
                }

                KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                    stepChannel(1)
                    return true
                }

                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    if (engine.player.isPlaying) engine.player.pause() else engine.player.play()
                    showOsd(requestFocus = false)
                    return true
                }

                KeyEvent.KEYCODE_MENU -> {
                    if (drawerOpen) hideDrawer() else showDrawer()
                    return true
                }
            }

            // Dieu khien nhanh khi dang xem toan man hinh (Drawer & OSD dang an)
            if (!drawerOpen && !osdOpen && !errorOpen) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        showDrawer()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        showQualityDialog()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        stepChannel(-1)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        stepChannel(1)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        showOsd(requestFocus = true)
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onStop() {
        super.onStop()
        engine.player.pause()
    }

    override fun onDestroy() {
        uiHandler.removeCallbacksAndMessages(null)
        scope.cancel()
        engine.release()
        super.onDestroy()
    }
}
