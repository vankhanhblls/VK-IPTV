package com.vankhanh.iptv

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.widget.EditText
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
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.vankhanh.iptv.data.PlaylistStore
import com.vankhanh.iptv.data.RefreshResult
import com.vankhanh.iptv.data.SettingsManager
import com.vankhanh.iptv.data.XtreamClient
import com.vankhanh.iptv.databinding.ActivityMainBinding
import com.vankhanh.iptv.databinding.DialogAboutBinding
import com.vankhanh.iptv.databinding.DialogAddSourceBinding
import com.vankhanh.iptv.databinding.DialogSettingsBinding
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
import java.util.concurrent.atomic.AtomicReference

@OptIn(UnstableApi::class)
class MainActivity : AppCompatActivity() {

    companion object {
        private const val GROUP_ALL = "ALL"
        private const val GROUP_FAV = "★ Yêu thích"
        private const val MAX_AUTO_RECONNECT = 5
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var settings: SettingsManager
    private lateinit var engine: PlayerEngine
    private lateinit var store: PlaylistStore
    private lateinit var channelAdapter: ChannelAdapter
    private lateinit var groupAdapter: GroupAdapter
    private lateinit var playerListener: Player.Listener

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val uiHandler = Handler(Looper.getMainLooper())

    private var allChannels: List<Channel> = emptyList()
    private var filteredChannels: List<Channel> = emptyList()
    private var activeGroup: String = GROUP_ALL
    private var searchQuery: String = ""
    private var activeChannel: Channel? = null
    private var previousChannel: Channel? = null
    private var pendingDeepLinkChannelId: String? = null

    private var splashFinished: Boolean = false
    private var loadStartMs: Long = 0L
    private var lastBackPressMs: Long = 0L
    private var reconnectAttempts: Int = 0
    private var sleepMinutesRemaining: Int = 0

    // Bo dem nhap so kenh bang phim 0-9 tren dieu khien TV
    private val numericBuffer = StringBuilder()

    private val hideZapBannerRunnable = Runnable {
        binding.zapInfoBanner.visibility = View.GONE
    }

    private val hideOsdRunnable = Runnable {
        if (binding.osdBar.visibility == View.VISIBLE && engine.player.isPlaying) {
            binding.osdBar.visibility = View.GONE
        }
    }

    private val commitNumericZapRunnable = Runnable {
        commitNumericZap()
    }

    private val reconnectRunnable = Runnable {
        activeChannel?.let { ch ->
            binding.errorOverlay.visibility = View.GONE
            binding.loadingOverlay.visibility = View.VISIBLE
            binding.loadingText.text = "Đang kết nối lại ${ch.name} ($reconnectAttempts/$MAX_AUTO_RECONNECT)..."
            engine.playChannel(ch)
        }
    }

    private val sleepTimerRunnable = Runnable {
        sleepMinutesRemaining = 0
        Toast.makeText(this, "Hết hẹn giờ tắt — Xem TV đang đóng.", Toast.LENGTH_LONG).show()
        engine.player.pause()
        finish()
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

        settings = SettingsManager(this)
        store = PlaylistStore(this)
        engine = PlayerEngine(this, settings)
        binding.playerView.player = engine.player

        applyVisualSettings()
        pendingDeepLinkChannelId = extractChannelIdFromIntent(intent)

        setupRecyclerViews()
        setupPlayerListeners()
        setupButtons()
        updateClockViews()
        uiHandler.post(clockTickRunnable)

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

    override fun onStop() {
        super.onStop()
        activeChannel?.let { settings.saveLastChannel(it.id, it.url) }
        engine.player.pause()
    }

    override fun onDestroy() {
        uiHandler.removeCallbacksAndMessages(null)
        scope.cancel()
        engine.release()
        super.onDestroy()
    }

    private fun extractChannelIdFromIntent(intent: Intent?): String? {
        val data = intent?.data ?: return null
        if (data.scheme == "xemtv" && data.host == "play") {
            return data.getQueryParameter("id")
        }
        return null
    }

    private fun applyVisualSettings() {
        binding.playerView.resizeMode = when (settings.aspectMode) {
            SettingsManager.ASPECT_ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            SettingsManager.ASPECT_STRETCH -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
        binding.btnOsdAspect.text = when (settings.aspectMode) {
            SettingsManager.ASPECT_ZOOM -> "Tỷ lệ: Zoom"
            SettingsManager.ASPECT_STRETCH -> "Tỷ lệ: Fill"
            else -> "Tỷ lệ: Fit"
        }
        binding.cornerClock.visibility = if (settings.showCornerClock && splashFinished) View.VISIBLE else View.GONE
    }

    private fun startSplashAndAutoUpdate() {
        splashFinished = false
        binding.splashOverlay.visibility = View.VISIBLE
        binding.cornerClock.visibility = View.GONE
        binding.splashStatus.text = if (settings.autoUpdateOnLaunch) {
            "Đang tự động cập nhật danh sách kênh..."
        } else {
            "Đang nạp danh sách kênh đã lưu..."
        }

        scope.launch {
            val syncDoneMessage = AtomicReference<String?>(null)

            val refreshJob = async(Dispatchers.IO) {
                val result = if (settings.autoUpdateOnLaunch) {
                    store.autoRefreshPlaylist()
                } else {
                    val local = store.loadLocalChannels()
                    RefreshResult(local, false, "Đã nạp ${local.size} kênh đã lưu")
                }
                if (settings.syncTvHomeChannels) {
                    HomeChannelPublisher.sync(applicationContext, result.channels)
                }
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
            applyVisualSettings()

            val targetId = pendingDeepLinkChannelId
            pendingDeepLinkChannelId = null
            loadChannels(result.channels, preferredChannelId = targetId, allowResumeLast = true)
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
        binding.cornerClock.text = timeStr
    }

    private fun setupRecyclerViews() {
        groupAdapter = GroupAdapter { group ->
            activeGroup = group
            searchQuery = ""
            applyFilter()
        }
        binding.groupRecyclerView.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.groupRecyclerView.adapter = groupAdapter

        channelAdapter = ChannelAdapter(
            onSelect = { channel ->
                hideDrawer()
                tuneChannel(channel)
            },
            onToggleFavorite = { channel ->
                toggleChannelFavorite(channel)
            }
        )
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
        playerListener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> {
                        binding.loadingOverlay.visibility = View.VISIBLE
                        binding.loadingText.text = "Đang mở luồng..."
                    }
                    Player.STATE_READY -> {
                        reconnectAttempts = 0
                        uiHandler.removeCallbacks(reconnectRunnable)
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
                val detail = error.cause?.localizedMessage
                    ?: error.localizedMessage
                    ?: "Luồng đang gián đoạn, sai khóa ClearKey hoặc chặn vùng."

                if (settings.autoReconnect && activeChannel != null && reconnectAttempts < MAX_AUTO_RECONNECT) {
                    reconnectAttempts++
                    binding.errorOverlay.visibility = View.VISIBLE
                    binding.errorTitle.text = "Mất tín hiệu (${error.errorCodeName})"
                    binding.errorMessage.text = "$detail\n\nTự động kết nối lại sau 3 giây (lần $reconnectAttempts/$MAX_AUTO_RECONNECT)..."
                    uiHandler.removeCallbacks(reconnectRunnable)
                    uiHandler.postDelayed(reconnectRunnable, 3000L)
                    if (binding.channelDrawer.visibility != View.VISIBLE) {
                        binding.btnErrorRetry.requestFocus()
                    }
                } else {
                    binding.errorOverlay.visibility = View.VISIBLE
                    binding.errorTitle.text = "Không phát được kênh (${error.errorCodeName})"
                    binding.errorMessage.text = detail
                    if (binding.channelDrawer.visibility != View.VISIBLE) {
                        binding.btnErrorRetry.requestFocus()
                    }
                }
            }
        }
        engine.player.addListener(playerListener)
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

        // Nut trong giao dien luoi kenh
        binding.btnDrawerSearch.setOnClickListener { showSearchDialog() }
        binding.btnDrawerSettings.setOnClickListener { showSettingsDialog() }
        binding.btnDrawerSync.setOnClickListener { triggerManualSync() }
        binding.btnDrawerAdd.setOnClickListener { showAddSourceDialog() }
        binding.btnDrawerAbout.setOnClickListener { showAboutDialog() }

        // Nut trong thanh OSD
        binding.btnOsdChannels.setOnClickListener { showDrawer() }
        binding.btnOsdPrevRecall.setOnClickListener { recallPreviousChannel() }
        binding.btnOsdFavorite.setOnClickListener {
            activeChannel?.let { toggleChannelFavorite(it) }
            scheduleHideOsd()
        }
        binding.btnOsdQuality.setOnClickListener { showQualityDialog() }
        binding.btnOsdAspect.setOnClickListener {
            cycleAspectMode()
            scheduleHideOsd()
        }
        binding.btnOsdAudio.setOnClickListener { showAudioDialog() }
        binding.btnOsdPlayPause.setOnClickListener {
            if (engine.player.isPlaying) engine.player.pause() else engine.player.play()
            scheduleHideOsd()
        }
        binding.btnOsdReload.setOnClickListener {
            activeChannel?.let { tuneChannel(it) }
        }
        binding.btnOsdStats.setOnClickListener { showStreamStatsDialog() }
        binding.btnOsdSettings.setOnClickListener { showSettingsDialog() }
        binding.btnOsdSync.setOnClickListener { triggerManualSync() }
        binding.btnOsdAddSource.setOnClickListener { showAddSourceDialog() }
        binding.btnOsdAbout.setOnClickListener { showAboutDialog() }

        binding.btnErrorRetry.setOnClickListener {
            uiHandler.removeCallbacks(reconnectRunnable)
            reconnectAttempts = 0
            activeChannel?.let { tuneChannel(it) }
        }
        binding.btnErrorChannels.setOnClickListener {
            uiHandler.removeCallbacks(reconnectRunnable)
            binding.errorOverlay.visibility = View.GONE
            showDrawer()
        }
    }

    private fun cycleAspectMode() {
        settings.aspectMode = (settings.aspectMode + 1) % 3
        applyVisualSettings()
        Toast.makeText(this, "Tỷ lệ khung hình: ${settings.aspectLabel()}", Toast.LENGTH_SHORT).show()
    }

    private fun toggleChannelFavorite(channel: Channel) {
        val added = settings.toggleFavorite(channel.id)
        val msg = if (added) "Đã thêm ★ ${channel.name} vào Yêu thích" else "Đã bỏ ${channel.name} khỏi Yêu thích"
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        syncFavoriteButton()
        applyFilter()
    }

    private fun syncFavoriteButton() {
        val isFav = activeChannel?.let { settings.isFavorite(it.id) } == true
        binding.btnOsdFavorite.text = if (isFav) "★ Đã thích" else "☆ Yêu thích"
    }

    private fun recallPreviousChannel() {
        val prev = previousChannel
        if (prev != null && prev.id != activeChannel?.id) {
            hideDrawer()
            tuneChannel(prev)
        } else {
            Toast.makeText(this, "Chưa có kênh vừa xem trước đó.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun triggerManualSync() {
        Toast.makeText(this, "Đang cập nhật danh sách kênh...", Toast.LENGTH_SHORT).show()
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                val r = store.autoRefreshPlaylist()
                if (settings.syncTvHomeChannels) {
                    HomeChannelPublisher.sync(applicationContext, r.channels)
                }
                r
            }
            Toast.makeText(this@MainActivity, res.message, Toast.LENGTH_SHORT).show()
            if (res.channels.isNotEmpty()) {
                loadChannels(res.channels, preferredChannelId = activeChannel?.id, allowResumeLast = false)
            }
        }
    }

    private fun loadChannels(
        channels: List<Channel>,
        preferredChannelId: String? = null,
        allowResumeLast: Boolean = false
    ) {
        allChannels = channels
        activeGroup = GROUP_ALL
        searchQuery = ""
        applyFilter()

        if (channels.isEmpty()) {
            showDrawer()
            return
        }

        var target: Channel? = null
        // 1. Uu tien kenh duoc bam tu man hinh chinh Android TV (deep-link)
        if (!preferredChannelId.isNullOrBlank()) {
            target = channels.firstOrNull { it.id == preferredChannelId }
        }
        // 2. Tu phat kenh cuoi cung truoc khi tat (khop theo ID hoac URL phong truong hop cap nhat M3U)
        if (target == null && allowResumeLast && settings.resumeLastChannel) {
            val savedId = settings.lastChannelId
            val savedUrl = settings.lastChannelUrl
            if (!savedId.isNullOrBlank()) {
                target = channels.firstOrNull { it.id == savedId }
            }
            if (target == null && !savedUrl.isNullOrBlank()) {
                target = channels.firstOrNull { it.url == savedUrl }
            }
        }
        // 3. Mac dinh kenh dau tien
        val finalTarget = target ?: channels.first()
        hideDrawer()
        tuneChannel(finalTarget)
    }

    private fun applyFilter() {
        val favs = settings.getFavorites()
        val groups = buildList {
            add(GROUP_ALL)
            if (favs.isNotEmpty()) add(GROUP_FAV)
            allChannels.map { it.group }.distinct().forEach { add(it) }
        }
        if (activeGroup == GROUP_FAV && favs.isEmpty()) {
            activeGroup = GROUP_ALL
        }
        groupAdapter.submit(groups, activeGroup)

        var list = when (activeGroup) {
            GROUP_ALL -> allChannels
            GROUP_FAV -> allChannels.filter { favs.contains(it.id) }
            else -> allChannels.filter { it.group == activeGroup }
        }

        if (searchQuery.isNotBlank()) {
            val q = searchQuery.trim().lowercase(Locale.getDefault())
            list = list.filter {
                it.name.lowercase(Locale.getDefault()).contains(q) ||
                    it.chno.lowercase(Locale.getDefault()).contains(q) ||
                    it.group.lowercase(Locale.getDefault()).contains(q)
            }
        }

        filteredChannels = list
        binding.sectionLabel.text = when {
            searchQuery.isNotBlank() -> "KẾT QUẢ TÌM \"$searchQuery\" (${filteredChannels.size})"
            activeGroup == GROUP_ALL -> "KÊNH NỔI BẬT (${filteredChannels.size})"
            else -> "${activeGroup.uppercase(Locale.getDefault())} (${filteredChannels.size})"
        }
        channelAdapter.submit(filteredChannels, activeChannel?.id, favs)
    }

    private fun tuneChannel(channel: Channel) {
        if (activeChannel != null && activeChannel?.id != channel.id) {
            previousChannel = activeChannel
        }
        activeChannel = channel
        settings.saveLastChannel(channel.id, channel.url)

        reconnectAttempts = 0
        uiHandler.removeCallbacks(reconnectRunnable)
        loadStartMs = SystemClock.elapsedRealtime()
        channelAdapter.setActive(channel.id)
        syncFavoriteButton()

        binding.errorOverlay.visibility = View.GONE
        binding.osdBar.visibility = View.GONE
        binding.loadingOverlay.visibility = View.VISIBLE
        binding.loadingText.text = "Đang mở ${channel.name}..."

        val chTag = if (channel.chno.isNotBlank()) "CH ${channel.chno}" else "LIVE"
        val techTag = buildString {
            append(channel.streamType.uppercase(Locale.ROOT))
            if (channel.licenseType == "clearkey") append(" · ClearKey")
        }

        binding.zapChno.text = chTag
        binding.zapGroup.text = channel.group
        binding.zapTitle.text = if (settings.isFavorite(channel.id)) "★ ${channel.name}" else channel.name
        binding.zapTelemetry.text = techTag
        ImageLoader.loadChannelLogo(
            url = channel.logo,
            fallbackLabel = channel.name.take(3).uppercase(Locale.ROOT),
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
        val durationMs = settings.zapBannerSeconds.coerceIn(2, 12) * 1000L
        uiHandler.postDelayed(hideZapBannerRunnable, durationMs)
    }

    private fun stepChannel(delta: Int) {
        val list = if (filteredChannels.isNotEmpty()) filteredChannels else allChannels
        if (list.isEmpty()) return
        val currentIdx = list.indexOfFirst { it.id == activeChannel?.id }
        val nextIdx = if (currentIdx == -1) {
            0
        } else {
            (currentIdx + delta + list.size) % list.size
        }
        tuneChannel(list[nextIdx])
    }

    /* ---- Chuyen kenh nhanh bang phim so 0-9 tren dieu khien TV ---- */
    private fun handleNumericDigit(digit: Char) {
        if (numericBuffer.length >= 4) numericBuffer.clear()
        numericBuffer.append(digit)
        val typed = numericBuffer.toString()

        val match = findChannelByNumber(typed)
        binding.numericZapBox.visibility = View.VISIBLE
        binding.numericZapDigits.text = typed
        binding.numericZapPreview.text = match?.name ?: "Không tìm thấy kênh số $typed"

        uiHandler.removeCallbacks(commitNumericZapRunnable)
        uiHandler.postDelayed(commitNumericZapRunnable, 1600L)
    }

    private fun commitNumericZap() {
        val typed = numericBuffer.toString()
        numericBuffer.clear()
        binding.numericZapBox.visibility = View.GONE
        if (typed.isEmpty()) return

        // Bam 00 de quay nhanh ve kenh vua xem truoc do
        if (typed == "00") {
            recallPreviousChannel()
            return
        }

        val match = findChannelByNumber(typed)
        if (match != null) {
            hideDrawer()
            tuneChannel(match)
        } else {
            Toast.makeText(this, "Không có kênh số $typed", Toast.LENGTH_SHORT).show()
        }
    }

    private fun findChannelByNumber(numStr: String): Channel? {
        if (allChannels.isEmpty()) return null
        // 1. Khop chinh xac tvg-chno (vd "81", "81.1")
        allChannels.firstOrNull { it.chno.equals(numStr, ignoreCase = true) }?.let { return it }
        // 2. Khop tien to tvg-chno (vd go "82" -> chon "82.1")
        allChannels.firstOrNull { it.chno.startsWith("$numStr.") }?.let { return it }
        // 3. Khop so thu tu 1..N trong danh sach
        val idx = numStr.toIntOrNull()
        if (idx != null && idx in 1..allChannels.size) {
            return allChannels[idx - 1]
        }
        return null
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
                ?: binding.btnDrawerSettings.requestFocus()
        }
    }

    private fun hideDrawer() {
        binding.channelDrawer.visibility = View.GONE
    }

    private fun showOsd(requestFocus: Boolean) {
        binding.zapInfoBanner.visibility = View.GONE
        binding.osdBar.visibility = View.VISIBLE
        syncFavoriteButton()
        if (requestFocus) {
            binding.btnOsdQuality.requestFocus()
        }
        scheduleHideOsd()
    }

    private fun scheduleHideOsd() {
        uiHandler.removeCallbacks(hideOsdRunnable)
        uiHandler.postDelayed(hideOsdRunnable, 5500L)
    }

    /* ---- Menu Cai Dat Day Du (100% dieu khien TV) ---- */
    private fun showSettingsDialog() {
        val d = DialogSettingsBinding.inflate(layoutInflater)
        var engineNeedsRebuild = false

        fun refreshLabels() {
            d.valAutoBoot.text = if (settings.autoStartOnBoot) "BẬT" else "TẮT"
            val canOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)
            d.valOverlayPerm.text = if (canOverlay) "ĐÃ CẤP" else "CHƯA CẤP → MỞ"
            d.valResumeLast.text = if (settings.resumeLastChannel) "BẬT" else "TẮT"
            d.valAutoUpdate.text = if (settings.autoUpdateOnLaunch) "BẬT" else "TẮT"
            d.valSyncHome.text = if (settings.syncTvHomeChannels) "BẬT" else "TẮT"
            d.valZapSec.text = "${settings.zapBannerSeconds} giây"
            d.valAspect.text = settings.aspectLabel()
            d.valBuffer.text = settings.bufferLabel()
            d.valDecoder.text = settings.decoderLabel()
            d.valReconnect.text = if (settings.autoReconnect) "BẬT" else "TẮT"
            d.valCornerClock.text = if (settings.showCornerClock) "BẬT" else "TẮT"
            d.valInvertZap.text = if (settings.invertUpDownZap) "▲ Kênh sau / ▼ Kênh trước" else "▲ Kênh trước / ▼ Kênh sau"
            d.valSleepTimer.text = if (sleepMinutesRemaining > 0) "Còn ${sleepMinutesRemaining} phút" else "TẮT"
            d.valFavCount.text = "${settings.getFavorites().size} kênh"
        }

        refreshLabels()

        d.rowAutoBoot.setOnClickListener {
            settings.autoStartOnBoot = !settings.autoStartOnBoot
            refreshLabels()
        }

        d.rowOverlayPerm.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                runCatching {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    startActivity(intent)
                }.onFailure {
                    Toast.makeText(this, "Thiết bị không hỗ trợ mục cấp quyền này (vẫn hoạt động bình thường).", Toast.LENGTH_LONG).show()
                }
            } else {
                Toast.makeText(this, "Phiên bản Android này không cần cấp thêm quyền.", Toast.LENGTH_SHORT).show()
            }
        }

        d.rowResumeLast.setOnClickListener {
            settings.resumeLastChannel = !settings.resumeLastChannel
            refreshLabels()
        }

        d.rowAutoUpdate.setOnClickListener {
            settings.autoUpdateOnLaunch = !settings.autoUpdateOnLaunch
            refreshLabels()
        }

        d.rowSyncHome.setOnClickListener {
            settings.syncTvHomeChannels = !settings.syncTvHomeChannels
            refreshLabels()
            if (settings.syncTvHomeChannels && allChannels.isNotEmpty()) {
                scope.launch(Dispatchers.IO) { HomeChannelPublisher.sync(applicationContext, allChannels) }
                Toast.makeText(this, "Đang đồng bộ hàng kênh ra màn hình chính TV...", Toast.LENGTH_SHORT).show()
            }
        }

        d.rowZapSec.setOnClickListener {
            val options = listOf(3, 4, 6, 8)
            val idx = options.indexOf(settings.zapBannerSeconds)
            settings.zapBannerSeconds = options[(idx + 1) % options.size]
            refreshLabels()
        }

        d.rowAspect.setOnClickListener {
            settings.aspectMode = (settings.aspectMode + 1) % 3
            applyVisualSettings()
            refreshLabels()
        }

        d.rowBuffer.setOnClickListener {
            settings.bufferProfile = (settings.bufferProfile + 1) % 3
            engineNeedsRebuild = true
            refreshLabels()
        }

        d.rowDecoder.setOnClickListener {
            settings.decoderMode = (settings.decoderMode + 1) % 2
            engineNeedsRebuild = true
            refreshLabels()
        }

        d.rowReconnect.setOnClickListener {
            settings.autoReconnect = !settings.autoReconnect
            refreshLabels()
        }

        d.rowCornerClock.setOnClickListener {
            settings.showCornerClock = !settings.showCornerClock
            applyVisualSettings()
            refreshLabels()
        }

        d.rowInvertZap.setOnClickListener {
            settings.invertUpDownZap = !settings.invertUpDownZap
            refreshLabels()
        }

        d.rowSleepTimer.setOnClickListener {
            val steps = listOf(0, 15, 30, 60, 90, 120)
            val idx = steps.indexOf(sleepMinutesRemaining)
            val next = steps[(idx + 1) % steps.size]
            setSleepTimer(next)
            refreshLabels()
        }

        d.rowClearFavs.setOnClickListener {
            settings.clearFavorites()
            syncFavoriteButton()
            applyFilter()
            refreshLabels()
            Toast.makeText(this, "Đã xóa danh sách kênh yêu thích.", Toast.LENGTH_SHORT).show()
        }

        d.rowResetSettings.setOnClickListener {
            settings.resetAllSettings()
            setSleepTimer(0)
            engineNeedsRebuild = true
            applyVisualSettings()
            refreshLabels()
            Toast.makeText(this, "Đã khôi phục cài đặt mặc định.", Toast.LENGTH_SHORT).show()
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("Cài đặt Xem TV")
            .setView(d.root)
            .setPositiveButton("Xong", null)
            .create()

        dialog.setOnShowListener {
            d.rowAutoBoot.requestFocus()
        }
        dialog.setOnDismissListener {
            if (engineNeedsRebuild) {
                val newPlayer = engine.rebuildPlayer(playerListener)
                binding.playerView.player = newPlayer
                activeChannel?.let { tuneChannel(it) }
                Toast.makeText(this, "Đã áp dụng cấu hình trình phát mới.", Toast.LENGTH_SHORT).show()
            }
        }
        dialog.show()
    }

    private fun setSleepTimer(minutes: Int) {
        uiHandler.removeCallbacks(sleepTimerRunnable)
        sleepMinutesRemaining = minutes
        if (minutes > 0) {
            uiHandler.postDelayed(sleepTimerRunnable, minutes * 60_000L)
            Toast.makeText(this, "Hẹn giờ tắt ứng dụng sau $minutes phút.", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "Đã tắt hẹn giờ.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showSearchDialog() {
        val input = EditText(this).apply {
            hint = "Nhập tên kênh hoặc số kênh (vd: GO3, Tring, 81)..."
            setText(searchQuery)
            setSingleLine(true)
            setPadding(36, 28, 36, 28)
        }
        AlertDialog.Builder(this)
            .setTitle("Tìm kiếm kênh")
            .setView(input)
            .setPositiveButton("Tìm") { _, _ ->
                searchQuery = input.text.toString().trim()
                applyFilter()
                binding.channelRecyclerView.post {
                    binding.channelRecyclerView.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
                }
            }
            .setNeutralButton("Xóa lọc") { _, _ ->
                searchQuery = ""
                applyFilter()
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun showStreamStatsDialog() {
        val ch = activeChannel
        if (ch == null) {
            Toast.makeText(this, "Chưa có kênh đang phát.", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Thông số kỹ thuật luồng")
            .setMessage(engine.getDetailedStreamInfo(ch))
            .setPositiveButton("Đóng", null)
            .show()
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
                            if (settings.syncTvHomeChannels) {
                                withContext(Dispatchers.IO) { HomeChannelPublisher.sync(applicationContext, list) }
                            }
                            Toast.makeText(this@MainActivity, "Đã nạp ${list.size} kênh (tự cập nhật khi mở app).", Toast.LENGTH_SHORT).show()
                            loadChannels(list, allowResumeLast = false)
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
                            if (settings.syncTvHomeChannels) {
                                withContext(Dispatchers.IO) { HomeChannelPublisher.sync(applicationContext, list) }
                            }
                            Toast.makeText(this@MainActivity, "Xtream: đã nạp ${list.size} kênh!", Toast.LENGTH_SHORT).show()
                            loadChannels(list, allowResumeLast = false)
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
                    if (settings.syncTvHomeChannels) {
                        scope.launch(Dispatchers.IO) { HomeChannelPublisher.sync(applicationContext, list) }
                    }
                    Toast.makeText(this, "Đã lưu ${list.size} kênh.", Toast.LENGTH_SHORT).show()
                    loadChannels(list, allowResumeLast = false)
                    dialog.dismiss()
                }
                .onFailure { Toast.makeText(this, it.message, Toast.LENGTH_LONG).show() }
        }

        dBinding.btnResetDefault.setOnClickListener {
            val list = store.resetToDefault()
            if (settings.syncTvHomeChannels) {
                scope.launch(Dispatchers.IO) { HomeChannelPublisher.sync(applicationContext, list) }
            }
            Toast.makeText(this, "Đã khôi phục ${list.size} kênh mặc định.", Toast.LENGTH_SHORT).show()
            loadChannels(list, allowResumeLast = false)
            dialog.dismiss()
        }

        dialog.show()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (!splashFinished) {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) finish()
                return true
            }

            val drawerOpen = binding.channelDrawer.visibility == View.VISIBLE
            val osdOpen = binding.osdBar.visibility == View.VISIBLE
            val errorOpen = binding.errorOverlay.visibility == View.VISIBLE

            if (osdOpen) scheduleHideOsd()

            // Ho tro phim so 0-9 tren dieu khien TV de nhap so kenh truc tiep (00 = kenh vua xem)
            if (!drawerOpen && event.keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) {
                val digit = ('0' + (event.keyCode - KeyEvent.KEYCODE_0))
                handleNumericDigit(digit)
                return true
            }
            if (numericBuffer.isNotEmpty() && (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER)) {
                uiHandler.removeCallbacks(commitNumericZapRunnable)
                commitNumericZap()
                return true
            }

            val upDelta = if (settings.invertUpDownZap) 1 else -1
            val downDelta = -upDelta

            when (event.keyCode) {
                KeyEvent.KEYCODE_BACK -> {
                    if (numericBuffer.isNotEmpty()) {
                        numericBuffer.clear()
                        uiHandler.removeCallbacks(commitNumericZapRunnable)
                        binding.numericZapBox.visibility = View.GONE
                        return true
                    }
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
                    stepChannel(upDelta)
                    return true
                }

                KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                    hideDrawer()
                    stepChannel(downDelta)
                    return true
                }

                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    if (engine.player.isPlaying) engine.player.pause() else engine.player.play()
                    showZapBannerTemporarily()
                    return true
                }

                KeyEvent.KEYCODE_INFO -> {
                    showStreamStatsDialog()
                    return true
                }

                KeyEvent.KEYCODE_BOOKMARK, KeyEvent.KEYCODE_PROG_YELLOW -> {
                    activeChannel?.let { toggleChannelFavorite(it) }
                    return true
                }

                KeyEvent.KEYCODE_PROG_RED -> {
                    cycleAspectMode()
                    return true
                }

                KeyEvent.KEYCODE_PROG_BLUE -> {
                    showSettingsDialog()
                    return true
                }

                KeyEvent.KEYCODE_MENU -> {
                    if (drawerOpen) hideDrawer() else showDrawer()
                    return true
                }
            }

            // Khi OSD dang mo: bam LEN / XUONG chuyen kenh ngay
            if (osdOpen && !drawerOpen && !errorOpen) {
                if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    stepChannel(upDelta)
                    return true
                }
                if (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    stepChannel(downDelta)
                    return true
                }
            }

            // Dang xem toan man hinh: LEN/XUONG chuyen kenh + hien bang thong tin; TRAI danh sach; PHAI chat luong; OK menu
            if (!drawerOpen && !osdOpen && !errorOpen) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        stepChannel(upDelta)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        stepChannel(downDelta)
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
}
