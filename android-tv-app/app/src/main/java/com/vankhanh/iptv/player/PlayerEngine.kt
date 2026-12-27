package com.vankhanh.iptv.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import com.vankhanh.iptv.data.SettingsManager
import com.vankhanh.iptv.model.Channel
import java.util.Locale

data class QualityOption(
    val label: String,
    val height: Int,
    val bitrate: Int,
    val group: Tracks.Group,
    val trackIndex: Int,
    val isSelected: Boolean
)

data class AudioOption(
    val label: String,
    val group: Tracks.Group,
    val trackIndex: Int,
    val isSelected: Boolean
)

@OptIn(UnstableApi::class)
class PlayerEngine(
    private val context: Context,
    private val settings: SettingsManager
) {
    companion object {
        private const val DEFAULT_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    }

    lateinit var trackSelector: DefaultTrackSelector
        private set

    lateinit var player: ExoPlayer
        private set

    init {
        buildPlayerInstance()
    }

    private fun buildPlayerInstance() {
        trackSelector = DefaultTrackSelector(context).apply {
            parameters = buildUponParameters()
                .setAllowVideoMixedMimeTypeAdaptiveness(true)
                .setAllowAudioMixedMimeTypeAdaptiveness(true)
                .build()
        }

        val extMode = if (settings.decoderMode == SettingsManager.DECODER_COMPAT) {
            DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
        } else {
            DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
        }

        val renderersFactory = DefaultRenderersFactory(context)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(extMode)

        val (minBuf, maxBuf, playBuf, rebuf) = when (settings.bufferProfile) {
            SettingsManager.BUFFER_BALANCED -> intArrayOf(4000, 20000, 1500, 2500)
            SettingsManager.BUFFER_STABLE -> intArrayOf(8000, 30000, 3000, 4500)
            else -> intArrayOf(1500, 12000, 500, 1000)
        }

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(minBuf, maxBuf, playBuf, rebuf)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        player = ExoPlayer.Builder(context, renderersFactory)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .build()
        player.playWhenReady = true
    }

    fun rebuildPlayer(listener: Player.Listener): ExoPlayer {
        player.removeListener(listener)
        player.release()
        buildPlayerInstance()
        player.addListener(listener)
        return player
    }

    fun playChannel(channel: Channel) {
        trackSelector.parameters = trackSelector.buildUponParameters()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .build()

        val mediaSource = buildMediaSource(channel)
        player.setMediaSource(mediaSource)
        player.prepare()
        player.playWhenReady = true
    }

    private fun buildMediaSource(channel: Channel): MediaSource {
        val url = channel.url.trim()
        val lower = url.lowercase(Locale.ROOT)

        if (lower.startsWith("udp://") || lower.startsWith("rtp://")) {
            val udpFactory = MulticastUdpDataSource.Factory(context)
            val extractors = DefaultExtractorsFactory()
                .setTsExtractorFlags(
                    DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                        DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
                )
            return ProgressiveMediaSource.Factory(udpFactory, extractors)
                .createMediaSource(MediaItem.fromUri(url))
        }

        if (lower.startsWith("rtsp://")) {
            return RtspMediaSource.Factory()
                .setForceUseRtpTcp(true)
                .createMediaSource(MediaItem.fromUri(url))
        }

        val ua = channel.headers["User-Agent"] ?: DEFAULT_UA
        val extraHeaders = channel.headers.filterKeys { !it.equals("User-Agent", ignoreCase = true) }

        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(ua)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(8000)
            .setReadTimeoutMs(12000)
            .apply {
                if (extraHeaders.isNotEmpty()) {
                    setDefaultRequestProperties(extraHeaders)
                }
            }

        val mediaItemBuilder = MediaItem.Builder().setUri(url)
        if (channel.licenseType == "widevine" && channel.licenseUrl.isNotBlank()) {
            mediaItemBuilder.setDrmConfiguration(
                MediaItem.DrmConfiguration.Builder(C.WIDEVINE_UUID)
                    .setLicenseUri(channel.licenseUrl)
                    .setMultiSession(true)
                    .build()
            )
        }
        val mediaItem = mediaItemBuilder.build()

        val hasClearKey = channel.clearKeys.isNotEmpty()
        val isDash = channel.streamType == "dash" || lower.contains(".mpd") || hasClearKey
        val isHls = channel.streamType == "hls" || lower.contains(".m3u8")

        return when {
            isDash -> {
                val factory = DashMediaSource.Factory(httpFactory)
                if (hasClearKey) {
                    val drmManager = ClearKeyHelper.buildClearKeyDrmManager(channel.clearKeys)
                    factory.setDrmSessionManagerProvider { drmManager }
                }
                factory.createMediaSource(mediaItem)
            }
            isHls -> {
                HlsMediaSource.Factory(httpFactory)
                    .setAllowChunklessPreparation(true)
                    .createMediaSource(mediaItem)
            }
            else -> {
                val extractors = DefaultExtractorsFactory()
                    .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES)
                ProgressiveMediaSource.Factory(httpFactory, extractors)
                    .createMediaSource(mediaItem)
            }
        }
    }

    fun getVideoQualities(): List<QualityOption> {
        val result = mutableListOf<QualityOption>()
        for (group in player.currentTracks.groups) {
            if (group.type != C.TRACK_TYPE_VIDEO) continue
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val fmt = group.getTrackFormat(i)
                val h = fmt.height
                if (h <= 0) continue
                val tier = when {
                    h >= 2160 -> "4K Siêu nét (${h}p)"
                    h >= 1080 -> "Full HD (${h}p)"
                    h >= 720 -> "HD Nét (${h}p)"
                    h >= 480 -> "Tiêu chuẩn (${h}p)"
                    else -> "Tiết kiệm mạng (${h}p)"
                }
                val fps = if (fmt.frameRate >= 45f) " · Mượt ${fmt.frameRate.toInt()}fps" else ""
                result.add(
                    QualityOption(
                        label = "$tier$fps",
                        height = h,
                        bitrate = fmt.bitrate,
                        group = group,
                        trackIndex = i,
                        isSelected = group.isTrackSelected(i)
                    )
                )
            }
        }
        return result
            .sortedWith(compareByDescending<QualityOption> { it.height }.thenByDescending { it.bitrate })
            .distinctBy { "${it.height}-${it.bitrate / 200_000}" }
    }

    fun selectQuality(option: QualityOption?) {
        val builder = trackSelector.buildUponParameters()
        if (option == null) {
            builder.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
        } else {
            builder.setOverrideForType(TrackSelectionOverride(option.group.mediaTrackGroup, option.trackIndex))
        }
        trackSelector.parameters = builder.build()
    }

    fun hasManualQualityOverride(): Boolean {
        return trackSelector.parameters.overrides.values.any { it.type == C.TRACK_TYPE_VIDEO }
    }

    fun getAudioTracks(): List<AudioOption> {
        val result = mutableListOf<AudioOption>()
        for (group in player.currentTracks.groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val fmt = group.getTrackFormat(i)
                val lang = (fmt.language ?: fmt.label ?: "Kênh tiếng ${result.size + 1}").uppercase(Locale.ROOT)
                val ch = if (fmt.channelCount > 0) " (${fmt.channelCount}ch)" else ""
                result.add(
                    AudioOption(
                        label = "$lang$ch",
                        group = group,
                        trackIndex = i,
                        isSelected = group.isTrackSelected(i)
                    )
                )
            }
        }
        return result
    }

    fun selectAudio(option: AudioOption) {
        trackSelector.parameters = trackSelector.buildUponParameters()
            .setOverrideForType(TrackSelectionOverride(option.group.mediaTrackGroup, option.trackIndex))
            .build()
    }

    fun getActiveResolutionSummary(): String {
        val fmt = player.videoFormat ?: return "Đang phát trực tiếp"
        val h = fmt.height
        return when {
            h >= 2160 -> "4K · ${h}p"
            h >= 1080 -> "Full HD · ${h}p"
            h >= 720 -> "HD · ${h}p"
            h > 0 -> "SD · ${h}p"
            else -> "Đang phát trực tiếp"
        }
    }

    fun getDetailedStreamInfo(channel: Channel): String {
        val vFmt = player.videoFormat
        val aFmt = player.audioFormat
        val res = if (vFmt != null && vFmt.width > 0) "${vFmt.width}×${vFmt.height}" else "Đang nhận..."
        val fps = if (vFmt != null && vFmt.frameRate > 0f) String.format(Locale.US, "%.1f fps", vFmt.frameRate) else "—"
        val vCodec = vFmt?.sampleMimeType ?: "—"
        val vBr = if (vFmt != null && vFmt.bitrate > 0) String.format(Locale.US, "%.2f Mbps", vFmt.bitrate / 1_000_000f) else "—"
        val aCodec = aFmt?.sampleMimeType ?: "—"
        val aCh = if (aFmt != null && aFmt.channelCount > 0) "${aFmt.channelCount} kênh · ${aFmt.sampleRate} Hz" else "—"
        val drm = when {
            channel.clearKeys.isNotEmpty() -> "ClearKey (${channel.clearKeys.size} khóa)"
            channel.licenseType.isNotBlank() -> channel.licenseType.uppercase(Locale.ROOT)
            else -> "Không mã hóa"
        }
        return buildString {
            appendLine("Kênh: ${channel.name} (${channel.chno.ifBlank { "—" }})")
            appendLine("Nhóm: ${channel.group}")
            appendLine("Giao thức: ${channel.streamType.uppercase(Locale.ROOT)}  |  DRM: $drm")
            appendLine("Hình ảnh: $res · $fps · $vBr")
            appendLine("Video Codec: $vCodec")
            appendLine("Âm thanh: $aCodec ($aCh)")
            appendLine("Bộ đệm: ${settings.bufferLabel()}  |  Giải mã: ${settings.decoderLabel()}")
            append("URL: ${channel.url}")
        }
    }

    fun release() {
        player.release()
    }
}
