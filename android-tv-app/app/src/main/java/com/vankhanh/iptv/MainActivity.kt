package com.vankhanh.iptv

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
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
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.vankhanh.iptv.data.PlaylistStore
import com.vankhanh.iptv.data.XtreamClient
import com.vankhanh.iptv.databinding.ActivityMainBinding
import com.vankhanh.iptv.databinding.DialogAboutBinding
import com.vankhanh.iptv.databinding.DialogAddSourceBinding
import com.vankhanh.iptv.model.Channel
import com.vankhanh.iptv.player.PlayerEngine
import com.vankhanh.iptv.tv.HomeChannelPublisher
import com.vankhanh.iptv.ui.ChannelAdapter
import com.vankhanh.iptv.ui.GroupAdapter
import com.vankhanh.iptv.ui.ImageLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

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
    private var pendingDeepLinkChannelId: String? = null

    private var splashFinished: Boolean = false
    private var loadStartMs: Long = 0L
    private var lastBackPressMs: Long = 0L

    private val hideZapBannerRunnable = Runnable {
        binding.zapInfoBanner.visibility = View.GONE
    }

    private val hideOsdRunnable = Runnable {
        if (binding.osdBar.visibility == View.VISIBLE && engine.player.isPlaying) {
            binding.osdBar.visibility = View.GONE
        }
    }

    private val clockTickRunnable = object : Runnable {
        override fun run() {
            updateClockViews()
            uiHandler.postDelayed(this, 15_000L)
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

        pendingDeepLinkChannelId = extractChannelIdFromIntent(intent)

        setupRecyclerViews()
        setupPlayerListeners()
        setupButtons()
        updateClockViews()
        uiHandler.post(clockTickRunnable)

        // Khoi dong: Hien bang thong tin nha phat trien vai giay + tu dong cap nhat danh sach song song
        startSplashAndAutoUpdate()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val deepId = extractChannelIdFromIntent(intent)
        if (!deepId.isNullOrBlank()) {
            if (splashFinished && allChannels.isNotEmpty()) {
                val target = allChannels.firstOrNull { it.id == deepId }
                if (target != null) {
                    hideDrawer()
                    tuneChannel(target)
                }
            } else {
                pendingDeepLinkChannelId = deepId
            }
        }
    }

    private fun extractChannelIdFromIntent(intent: Intent?): String? {
        val data = intent?.data ?: return null
        if (data.scheme == "xemtv" && data.host == "play") {
            return data.getQueryParameter("id")
        }
        return null
    }

    private fun startSplashAndAutoUpdate() {
        splashFinished = false
        binding.splashOverlay.visibility = View.VISIBLE
        binding.splashStatus.text = "Đang tự động cập nhật danh sách kênh..."

        scope.launch {
            val syncDoneMessage = java.util.concurrent.atomic.AtomicReference<String?>(null)

            val refreshJob = async(Dispatchers.IO) {
                val result = store.autoRefreshPlaylist()
                HomeChannelPublisher.sync(applicationContext, result.channels)
                syncDoneMessage.set(result.message)
                result
            }

            // Hien bang thong tin nha phat trien 4 giay truoc khi vao xem
            for (sec in 4 downTo 1) {
                binding.splashCountdown.text = "Vào xem sau ${sec}s..."
                syncDoneMessage.get()?.let { binding.splashStatus.text = it }
                delay(1000L)
            }

            val result = refreshJob.await()
            binding.splashStatus.text = result.message
            splashFinished = true
            binding.splashOverlay.visibility = View.GONE

            val targetId = pendingDeepLinkChannelId
            pendingDeepLinkChannelId = null
            loadChannels(result.channels, preferredChannelId = targetId)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enableImmersiveFullscreen()
    }

    override fun onStart() {
        super.onStart()
        if (splashFinished && activeChannel != null && !engine.player.isPlaying) {
            engine.player.play()
        }
    }

    private fun enableImmersiveFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, binding.root)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun updateClockViews() {
        val now = Date()
        val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(now)
        val cal = Calendar.getInstance()
        val dayName = when (cal.get(Calendar.DAY_OF_WEEK)) {
            Calendar.SUNDAY -> "CN"
            Calendar.MONDAY -> "Th 2"
            Calendar.TUESDAY -> "Th 3"
            Calendar.WEDNESDAY -> "Th 4"
            Calendar.THURSDAY -> "Th 5"
            Calendar.FRIDAY -> "Th 6"
            Calendar.SATURDAY -> "Th 7"
            else -> ""
        }
        val dateStr = "$dayName, ${SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(now)}"
        binding.homeClockTime.text = timeStr
        binding.homeClockDate.text = dateStr
        binding.zapClock.text = timeStr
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
            hideDrawer()
            tuneChannel(channel)
        }
        val screenDpWidth = resources.configuration.screenWidthDp
        val spanCount = when {
            screenDpWidth >= 840 -> 4
            screenDpWidth >= 560 -> 3
            else -> 2
        }
        binding.channelRecyclerView.layoutManager = GridLayoutManager(this, spanCount)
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
                        updateTelemetry(sec)
                    }
                    Player.STATE_ENDED, Player.STATE_IDLE -> {
                        binding.loadingOverlay.visibility = View.GONE
                    }
                }
                syncPlayPauseLabel()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                syncPlayPauseLabel()
            }

            override fun onTracksChanged(tracks: Tracks) {
                updateTelemetry(null)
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
            if (!splashFinished) return@setOnClickListener
            if (binding.channelDrawer.visibility == View.VISIBLE) {
                hideDrawer()
            } else if (binding.osdBar.visibility == View.VISIBLE) {
                binding.osdBar.visibility = View.GONE
            } else {
                showOsd(requestFocus = false)
            }
        }

        binding.btnDrawerSync.setOnClickListener { triggerManualSync() }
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
        binding.btnOsdSync.setOnClickListener { triggerManualSync() }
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

    private fun triggerManualSync() {
        Toast.makeText(this, "Đang cập nhật danh sách kênh...", Toast.LENGTH_SHORT).show()
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                val r = store.autoRefreshPlaylist()
                HomeChannelPublisher.sync(applicationContext, r.channels)
                r
            }
            Toast.makeText(this@MainActivity, res.message, Toast.LENGTH_SHORT).show()
            if (res.channels.isNotEmpty()) {
                loadChannels(res.channels, preferredChannelId = activeChannel?.id)
            }
        }
    }

    private fun loadChannels(channels: List<Channel>, preferredChannelId: String? = null) {
        allChannels = channels
        activeGroup = "ALL"
        applyFilter()
        if (channels.isNotEmpty()) {
            val target = if (!preferredChannelId.isNullOrBlank()) {
                channels.firstOrNull { it.id == preferredChannelId } ?: channels.first()
            } else {
                channels.first()
            }
            hideDrawer()
            tuneChannel(target)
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
        binding.sectionLabel.text = if (activeGroup == "ALL") {
            "KÊNH NỔI BẬT (${filteredChannels.size})"
        } else {
            "${activeGroup.uppercase(Locale.getDefault())} (${filteredChannels.size})"
        }
        channelAdapter.submit(filteredChannels, activeChannel?.id)
    }

    private fun tuneChannel(channel: Channel) {
        activeChannel = channel
        loadStartMs = SystemClock.elapsedRealtime()
        channelAdapter.setActive(channel.id)

        binding.errorOverlay.visibility = View.GONE
        binding.osdBar.visibility = View.GONE
        binding.loadingOverlay.visibility = View.VISIBLE
        binding.loadingText.text = "Đang mở ${channel.name}..."

        val chTag = if (channel.chno.isNotBlank()) "CH ${channel.chno}" else "LIVE"
        val techTag = buildString {
            append(channel.streamType.uppercase(Locale.getDefault()))
            if (channel.licenseType == "clearkey") append(" · ClearKey")
        }

        // Cap nhat ca Bang thong tin (Zap Banner) lan thanh OSD
        binding.zapChno.text = chTag
        binding.zapGroup.text = channel.group
        binding.zapTitle.text = channel.name
        binding.zapTelemetry.text = techTag
        ImageLoader.loadChannelLogo(
            url = channel.logo,
            fallbackLabel = channel.name.take(3).uppercase(Locale.getDefault()),
            imageView = binding.zapLogoImg,
            fallbackView = binding.zapLogoFallback
        )

        binding.osdChno.text = chTag
        binding.osdTitle.text = channel.name
        binding.btnOsdQuality.text = "Chất lượng: AUTO"
        binding.osdTelemetry.text = techTag

        engine.playChannel(channel)
        showZapBannerTemporarily()
    }

    private fun showZapBannerTemporarily() {
        updateClockViews()
        binding.osdBar.visibility = View.GONE
        binding.zapInfoBanner.visibility = View.VISIBLE
        uiHandler.removeCallbacks(hideZapBannerRunnable)
        uiHandler.postDelayed(hideZapBannerRunnable, 4000L)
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

    private fun updateTelemetry(startupSec: Float?) {
        val res = engine.getActiveResolutionSummary()
        val isAuto = !engine.hasManualQualityOverride()
        val shortQuality = res.substringBefore(" ·")
        binding.btnOsdQuality.text = if (isAuto) "Chất lượng: AUTO ($shortQuality)" else "Chất lượng: $shortQuality"
        val speedPart = if (startupSec != null && startupSec in 0.05f..30f) {
            String.format(Locale.US, " · %.2fs", startupSec)
        } else ""
        val combined = "$res$speedPart"
        binding.osdTelemetry.text = combined
        binding.zapTelemetry.text = combined
    }

    private fun showDrawer() {
        updateClockViews()
        binding.osdBar.visibility = View.GONE
        binding.zapInfoBanner.visibility = View.GONE
        binding.channelDrawer.visibility = View.VISIBLE
        val idx = filteredChannels.indexOfFirst { it.id == activeChannel?.id }.coerceAtLeast(0)
        binding.channelRecyclerView.scrollToPosition(idx)
        binding.channelRecyclerView.post {
            binding.channelRecyclerView.findViewHolderForAdapterPosition(idx)?.itemView?.requestFocus()
                ?: binding.btnDrawerSync.requestFocus()
        }
    }

    private fun hideDrawer() {
        binding.channelDrawer.visibility = View.GONE
    }

    private fun showOsd(requestFocus: Boolean) {
        binding.zapInfoBanner.visibility = View.GONE
        binding.osdBar.visibility = View.VISIBLE
        if (requestFocus) {
            binding.btnOsdQuality.requestFocus()
        }
        scheduleHideOsd()
    }

    private fun scheduleHideOsd() {
        uiHandler.removeCallbacks(hideOsdRunnable)
        uiHandler.postDelayed(hideOsdRunnable, 5000L)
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
                updateTelemetry(null)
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
                    runCatching { store.saveFromM3uUrl(url, raw) }
                        .onSuccess { list ->
                            withContext(Dispatchers.IO) { HomeChannelPublisher.sync(applicationContext, list) }
                            Toast.makeText(this@MainActivity, "Đã nạp ${list.size} kênh (tự cập nhật khi mở app).", Toast.LENGTH_SHORT).show()
                            loadChannels(list)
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
                    runCatching { store.saveFromXtream(server, user, pass, "m3u8", m3u) }
                        .onSuccess { list ->
                            withContext(Dispatchers.IO) { HomeChannelPublisher.sync(applicationContext, list) }
                            Toast.makeText(this@MainActivity, "Xtream: đã nạp ${list.size} kênh!", Toast.LENGTH_SHORT).show()
                            loadChannels(list)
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
            runCatching { store.saveRawPaste(raw) }
                .onSuccess { list ->
                    scope.launch(Dispatchers.IO) { HomeChannelPublisher.sync(applicationContext, list) }
                    Toast.makeText(this, "Đã lưu ${list.size} kênh.", Toast.LENGTH_SHORT).show()
                    loadChannels(list)
                    dialog.dismiss()
                }
                .onFailure { Toast.makeText(this, it.message, Toast.LENGTH_LONG).show() }
        }

        dBinding.btnResetDefault.setOnClickListener {
            val list = store.resetToDefault()
            scope.launch(Dispatchers.IO) { HomeChannelPublisher.sync(applicationContext, list) }
            Toast.makeText(this, "Đã khôi phục ${list.size} kênh mặc định.", Toast.LENGTH_SHORT).show()
            loadChannels(list)
            dialog.dismiss()
        }

        dialog.show()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            // Trong luc hien bang thong tin nha phat trien khoi dong: chan nut dieu huong de hien du thoi gian
            if (!splashFinished) {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                    finish()
                }
                return true
            }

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
                    if (binding.zapInfoBanner.visibility == View.VISIBLE) {
                        binding.zapInfoBanner.visibility = View.GONE
                        return true
                    }
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastBackPressMs < 2000L) {
                        finish()
                    } else {
                        lastBackPressMs = now
                        Toast.makeText(this, "Bấm Quay lại lần nữa để thoát Xem TV", Toast.LENGTH_SHORT).show()
                    }
                    return true
                }

                KeyEvent.KEYCODE_CHANNEL_UP -> {
                    hideDrawer()
                    stepChannel(-1)
                    return true
                }

                KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                    hideDrawer()
                    stepChannel(1)
                    return true
                }

                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    if (engine.player.isPlaying) engine.player.pause() else engine.player.play()
                    showZapBannerTemporarily()
                    return true
                }

                KeyEvent.KEYCODE_MENU -> {
                    if (drawerOpen) hideDrawer() else showDrawer()
                    return true
                }
            }

            // Khi OSD dang mo: bam LEN / XUONG cung chuyen kenh ngay (giong remote TV that)
            if (osdOpen && !drawerOpen && !errorOpen) {
                if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    stepChannel(-1)
                    return true
                }
                if (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    stepChannel(1)
                    return true
                }
            }

            // Khi dang xem toan man hinh (ke ca khi zapInfoBanner dang hien):
            // Bam LEN / XUONG chuyen kenh lien tuc khong bi chan, hien bang thong tin 4 giay!
            if (!drawerOpen && !osdOpen && !errorOpen) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        stepChannel(-1)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        stepChannel(1)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        showDrawer()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        showQualityDialog()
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
