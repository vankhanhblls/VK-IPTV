package com.vankhanh.iptv.data

import android.content.Context
import com.vankhanh.iptv.model.Channel
import java.io.File

data class RefreshResult(
    val channels: List<Channel>,
    val updatedFromRemote: Boolean,
    val message: String
)

class PlaylistStore(private val context: Context) {
    companion object {
        const val DEFAULT_REMOTE_M3U =
            "https://raw.githubusercontent.com/vankhanhblls/VK-IPTV/main/playlists/default.m3u"

        private const val PREFS_NAME = "xemtv_source_prefs"
        private const val KEY_SOURCE_TYPE = "source_type"
        private const val KEY_M3U_URL = "m3u_url"
        private const val KEY_XTREAM_SERVER = "xtream_server"
        private const val KEY_XTREAM_USER = "xtream_user"
        private const val KEY_XTREAM_PASS = "xtream_pass"
        private const val KEY_XTREAM_FMT = "xtream_fmt"

        const val SOURCE_DEFAULT_REMOTE = "default_remote"
        const val SOURCE_M3U_URL = "m3u_url"
        const val SOURCE_XTREAM = "xtream"
        const val SOURCE_RAW_PASTE = "raw_paste"
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val cachedFile: File
        get() = File(context.filesDir, "active_playlist.m3u")

    fun loadLocalChannels(): List<Channel> {
        val raw = if (cachedFile.exists()) {
            cachedFile.readText(Charsets.UTF_8)
        } else {
            loadBundledRaw()
        }
        val parsed = PlaylistParser.parse(raw)
        return if (parsed.isNotEmpty()) parsed else PlaylistParser.parse(loadBundledRaw())
    }

    /**
     * Tu dong cap nhat danh sach kenh tu xa moi khi mo app.
     * Neu mat mang se giu nguyen ban luu cuc bo (khong lam mat kenh).
     */
    fun autoRefreshPlaylist(): RefreshResult {
        val sourceType = prefs.getString(KEY_SOURCE_TYPE, SOURCE_DEFAULT_REMOTE) ?: SOURCE_DEFAULT_REMOTE
        val remoteAttempt: Result<String> = when (sourceType) {
            SOURCE_M3U_URL -> {
                val url = prefs.getString(KEY_M3U_URL, "").orEmpty()
                if (url.isNotBlank()) runCatching { XtreamClient.httpGet(url) }
                else Result.failure(IllegalStateException("Chưa có URL M3U"))
            }
            SOURCE_XTREAM -> {
                val server = prefs.getString(KEY_XTREAM_SERVER, "").orEmpty()
                val user = prefs.getString(KEY_XTREAM_USER, "").orEmpty()
                val pass = prefs.getString(KEY_XTREAM_PASS, "").orEmpty()
                val fmt = prefs.getString(KEY_XTREAM_FMT, "m3u8").orEmpty()
                if (server.isNotBlank() && user.isNotBlank() && pass.isNotBlank()) {
                    runCatching { XtreamClient.fetchAsM3u(server, user, pass, fmt) }
                } else {
                    Result.failure(IllegalStateException("Thiếu cấu hình Xtream"))
                }
            }
            SOURCE_RAW_PASTE -> {
                val local = loadLocalChannels()
                return RefreshResult(local, false, "Đã nạp ${local.size} kênh đã lưu")
            }
            else -> {
                runCatching { XtreamClient.httpGet(DEFAULT_REMOTE_M3U) }
            }
        }

        remoteAttempt.onSuccess { raw ->
            val parsed = PlaylistParser.parse(raw)
            if (parsed.isNotEmpty()) {
                cachedFile.writeText(raw, Charsets.UTF_8)
                return RefreshResult(parsed, true, "Đã cập nhật ${parsed.size} kênh mới nhất")
            }
        }

        val fallback = loadLocalChannels()
        return RefreshResult(fallback, false, "Đang dùng ${fallback.size} kênh đã lưu (ngoại tuyến)")
    }

    fun saveFromM3uUrl(url: String, rawM3u: String): List<Channel> {
        val parsed = PlaylistParser.parse(rawM3u)
        require(parsed.isNotEmpty()) { "Không tìm thấy kênh hợp lệ từ URL này." }
        cachedFile.writeText(rawM3u, Charsets.UTF_8)
        prefs.edit()
            .putString(KEY_SOURCE_TYPE, SOURCE_M3U_URL)
            .putString(KEY_M3U_URL, url.trim())
            .apply()
        return parsed
    }

    fun saveFromXtream(server: String, user: String, pass: String, format: String, rawM3u: String): List<Channel> {
        val parsed = PlaylistParser.parse(rawM3u)
        require(parsed.isNotEmpty()) { "Không tìm thấy kênh hợp lệ từ Xtream." }
        cachedFile.writeText(rawM3u, Charsets.UTF_8)
        prefs.edit()
            .putString(KEY_SOURCE_TYPE, SOURCE_XTREAM)
            .putString(KEY_XTREAM_SERVER, server.trim())
            .putString(KEY_XTREAM_USER, user.trim())
            .putString(KEY_XTREAM_PASS, pass.trim())
            .putString(KEY_XTREAM_FMT, format)
            .apply()
        return parsed
    }

    fun saveRawPaste(rawM3u: String): List<Channel> {
        val parsed = PlaylistParser.parse(rawM3u)
        require(parsed.isNotEmpty()) { "Không tìm thấy kênh hợp lệ trong nội dung đã dán." }
        cachedFile.writeText(rawM3u, Charsets.UTF_8)
        prefs.edit()
            .putString(KEY_SOURCE_TYPE, SOURCE_RAW_PASTE)
            .apply()
        return parsed
    }

    fun resetToDefault(): List<Channel> {
        if (cachedFile.exists()) cachedFile.delete()
        prefs.edit()
            .putString(KEY_SOURCE_TYPE, SOURCE_DEFAULT_REMOTE)
            .apply()
        return PlaylistParser.parse(loadBundledRaw())
    }

    private fun loadBundledRaw(): String {
        return context.assets.open("default.m3u").bufferedReader(Charsets.UTF_8).use { it.readText() }
    }
}
