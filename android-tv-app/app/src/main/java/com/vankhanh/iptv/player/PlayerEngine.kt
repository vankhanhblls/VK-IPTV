package com.vankhanh.iptv.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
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
import com.vankhanh.iptv.model.Channel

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
class PlayerEngine(private val context: Context) {
    companion object {
        private const val DEFAULT_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    }

    val trackSelector = DefaultTrackSelector(context).apply {
        parameters = buildUponParameters()
            .setAllowVideoMixedMimeTypeAdaptiveness(true)
            .setAllowAudioMixedMimeTypeAdaptiveness(true)
            .build()
    }

    val player: ExoPlayer

    init {
        val renderersFactory = DefaultRenderersFactory(context)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)

        // Giam buffer khoi chay xuong 500ms de mo kenh nhanh tren Android TV & di dong
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 1500,
                /* maxBufferMs = */ 12000,
                /* bufferForPlaybackMs = */ 500,
                /* bufferForPlaybackAfterRebufferMs = */ 1000
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        player = ExoPlayer.Builder(context, renderersFactory)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .build()
        player.playWhenReady = true
    }

    fun playChannel(channel: Channel) {
        // Dat lai chon chat luong ve Tu dong moi khi chuyen kenh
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
        val lower = url.lowercase()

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
                // Ho tro FLV, MPEG-TS (.ts), MP4, MKV bang DefaultExtractorsFactory cua Media3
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
                val mbps = if (fmt.bitrate > 0) String.format(" · %.1f Mbps", fmt.bitrate / 1_000_000f) else ""
                val fps = if (fmt.frameRate >= 45f) " · ${fmt.frameRate.toInt()}fps" else ""
                result.add(
                    QualityOption(
                        label = "${h}p$fps$mbps",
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
                val lang = (fmt.language ?: fmt.label ?: "Kênh tiếng ${result.size + 1}").uppercase()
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
        val fmt = player.videoFormat ?: return "AUTO"
        val h = fmt.height
        val mbps = if (fmt.bitrate > 0) String.format(" · %.1f Mbps", fmt.bitrate / 1_000_000f) else ""
        return if (h > 0) "${h}p$mbps" else "LIVE"
    }

    fun release() {
        player.release()
    }
}
