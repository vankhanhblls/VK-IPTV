package com.vankhanh.iptv.data

import android.content.Context
import com.vankhanh.iptv.model.Channel
import java.io.File

class PlaylistStore(private val context: Context) {
    private val customFile: File
        get() = File(context.filesDir, "custom_playlist.m3u")

    fun loadActiveChannels(): List<Channel> {
        val raw = if (customFile.exists()) {
            customFile.readText(Charsets.UTF_8)
        } else {
            loadDefaultRaw()
        }
        val parsed = PlaylistParser.parse(raw)
        return if (parsed.isNotEmpty()) parsed else PlaylistParser.parse(loadDefaultRaw())
    }

    fun saveCustomPlaylist(rawM3u: String): List<Channel> {
        val parsed = PlaylistParser.parse(rawM3u)
        require(parsed.isNotEmpty()) { "Không tìm thấy kênh hợp lệ trong nội dung đã nhập." }
        customFile.writeText(rawM3u, Charsets.UTF_8)
        return parsed
    }

    fun resetToDefault(): List<Channel> {
        if (customFile.exists()) customFile.delete()
        return PlaylistParser.parse(loadDefaultRaw())
    }

    private fun loadDefaultRaw(): String {
        return context.assets.open("default.m3u").bufferedReader(Charsets.UTF_8).use { it.readText() }
    }
}
