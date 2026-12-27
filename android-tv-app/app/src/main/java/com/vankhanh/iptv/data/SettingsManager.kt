package com.vankhanh.iptv.data

import android.content.Context

class SettingsManager(context: Context) {
    companion object {
        private const val PREFS = "xemtv_app_settings"

        private const val KEY_AUTO_BOOT = "auto_start_on_boot"
        private const val KEY_RESUME_LAST = "resume_last_channel"
        private const val KEY_AUTO_UPDATE = "auto_update_playlist"
        private const val KEY_SYNC_TV_HOME = "sync_tv_home_channels"
        private const val KEY_ZAP_BANNER_SEC = "zap_banner_seconds"
        private const val KEY_ASPECT_MODE = "aspect_ratio_mode"
        private const val KEY_DECODER_MODE = "decoder_mode"
        private const val KEY_BUFFER_PROFILE = "buffer_profile"
        private const val KEY_AUTO_RECONNECT = "auto_reconnect"
        private const val KEY_CORNER_CLOCK = "show_corner_clock"
        private const val KEY_INVERT_UP_DOWN = "invert_up_down_zap"

        private const val KEY_LAST_CHANNEL_ID = "last_channel_id"
        private const val KEY_LAST_CHANNEL_URL = "last_channel_url"
        private const val KEY_FAVORITES = "favorite_channel_ids"

        const val ASPECT_FIT = 0
        const val ASPECT_ZOOM = 1
        const val ASPECT_STRETCH = 2

        const val DECODER_HARDWARE = 0
        const val DECODER_COMPAT = 1

        const val BUFFER_FAST = 0      // 500ms playback start
        const val BUFFER_BALANCED = 1  // 1500ms playback start
        const val BUFFER_STABLE = 2    // 3000ms playback start
    }

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var autoStartOnBoot: Boolean
        get() = prefs.getBoolean(KEY_AUTO_BOOT, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_BOOT, value).apply()

    var resumeLastChannel: Boolean
        get() = prefs.getBoolean(KEY_RESUME_LAST, true)
        set(value) = prefs.edit().putBoolean(KEY_RESUME_LAST, value).apply()

    var autoUpdateOnLaunch: Boolean
        get() = prefs.getBoolean(KEY_AUTO_UPDATE, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_UPDATE, value).apply()

    var syncTvHomeChannels: Boolean
        get() = prefs.getBoolean(KEY_SYNC_TV_HOME, true)
        set(value) = prefs.edit().putBoolean(KEY_SYNC_TV_HOME, value).apply()

    var zapBannerSeconds: Int
        get() = prefs.getInt(KEY_ZAP_BANNER_SEC, 4)
        set(value) = prefs.edit().putInt(KEY_ZAP_BANNER_SEC, value).apply()

    var aspectMode: Int
        get() = prefs.getInt(KEY_ASPECT_MODE, ASPECT_FIT)
        set(value) = prefs.edit().putInt(KEY_ASPECT_MODE, value).apply()

    var decoderMode: Int
        get() = prefs.getInt(KEY_DECODER_MODE, DECODER_HARDWARE)
        set(value) = prefs.edit().putInt(KEY_DECODER_MODE, value).apply()

    var bufferProfile: Int
        get() = prefs.getInt(KEY_BUFFER_PROFILE, BUFFER_FAST)
        set(value) = prefs.edit().putInt(KEY_BUFFER_PROFILE, value).apply()

    var autoReconnect: Boolean
        get() = prefs.getBoolean(KEY_AUTO_RECONNECT, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_RECONNECT, value).apply()

    var showCornerClock: Boolean
        get() = prefs.getBoolean(KEY_CORNER_CLOCK, false)
        set(value) = prefs.edit().putBoolean(KEY_CORNER_CLOCK, value).apply()

    var invertUpDownZap: Boolean
        get() = prefs.getBoolean(KEY_INVERT_UP_DOWN, false)
        set(value) = prefs.edit().putBoolean(KEY_INVERT_UP_DOWN, value).apply()

    var lastChannelId: String?
        get() = prefs.getString(KEY_LAST_CHANNEL_ID, null)
        set(value) = prefs.edit().putString(KEY_LAST_CHANNEL_ID, value).apply()

    var lastChannelUrl: String?
        get() = prefs.getString(KEY_LAST_CHANNEL_URL, null)
        set(value) = prefs.edit().putString(KEY_LAST_CHANNEL_URL, value).apply()

    fun saveLastChannel(id: String, url: String) {
        prefs.edit()
            .putString(KEY_LAST_CHANNEL_ID, id)
            .putString(KEY_LAST_CHANNEL_URL, url)
            .apply()
    }

    fun getFavorites(): Set<String> {
        return prefs.getStringSet(KEY_FAVORITES, emptySet())?.toSet() ?: emptySet()
    }

    fun isFavorite(channelId: String): Boolean = getFavorites().contains(channelId)

    fun toggleFavorite(channelId: String): Boolean {
        val current = getFavorites().toMutableSet()
        val added = if (current.contains(channelId)) {
            current.remove(channelId)
            false
        } else {
            current.add(channelId)
            true
        }
        prefs.edit().putStringSet(KEY_FAVORITES, current).apply()
        return added
    }

    fun clearFavorites() {
        prefs.edit().remove(KEY_FAVORITES).apply()
    }

    fun resetAllSettings() {
        val favs = getFavorites()
        val lastId = lastChannelId
        val lastUrl = lastChannelUrl
        prefs.edit().clear().apply()
        if (favs.isNotEmpty()) prefs.edit().putStringSet(KEY_FAVORITES, favs).apply()
        if (lastId != null && lastUrl != null) saveLastChannel(lastId, lastUrl)
    }

    fun aspectLabel(): String = when (aspectMode) {
        ASPECT_ZOOM -> "Đầy màn hình (Zoom)"
        ASPECT_STRETCH -> "Kéo giãn (Fill)"
        else -> "Vừa khung (Fit)"
    }

    fun decoderLabel(): String = when (decoderMode) {
        DECODER_COMPAT -> "Tương thích (Fallback)"
        else -> "Phần cứng (Nhanh)"
    }

    fun bufferLabel(): String = when (bufferProfile) {
        BUFFER_BALANCED -> "Cân bằng (1.5s)"
        BUFFER_STABLE -> "Ổn định mạng yếu (3.0s)"
        else -> "Siêu nhanh (0.5s)"
    }
}
