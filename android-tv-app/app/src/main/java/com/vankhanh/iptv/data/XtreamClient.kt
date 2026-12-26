package com.vankhanh.iptv.data

import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object XtreamClient {
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/124.0.0.0 Safari/537.36"

    fun fetchAsM3u(
        serverRaw: String,
        username: String,
        password: String,
        format: String = "m3u8"
    ): String {
        val server = serverRaw.trim().trimEnd('/')
        val uEnc = URLEncoder.encode(username.trim(), "UTF-8")
        val pEnc = URLEncoder.encode(password.trim(), "UTF-8")

        val catMap = mutableMapOf<String, String>()
        runCatching {
            val catJson = httpGet("$server/player_api.php?username=$uEnc&password=$pEnc&action=get_live_categories")
            val arr = JSONArray(catJson)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("category_id")
                val name = obj.optString("category_name", "Live TV")
                if (id.isNotEmpty()) catMap[id] = name
            }
        }

        val streamsJson = httpGet("$server/player_api.php?username=$uEnc&password=$pEnc&action=get_live_streams")
        val arr = JSONArray(streamsJson)
        if (arr.length() == 0) {
            throw IllegalStateException("Không tìm thấy kênh Live TV nào trên tài khoản Xtream.")
        }

        val ext = if (format == "ts") "ts" else "m3u8"
        val sb = StringBuilder("#EXTM3U\n")
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val streamId = item.optString("stream_id")
            if (streamId.isEmpty()) continue
            val name = item.optString("name", "Channel ${i + 1}").replace("\n", " ").trim()
            val logo = item.optString("stream_icon", "").replace("\"", "").trim()
            val epg = item.optString("epg_channel_id", "").replace("\"", "").trim()
            val catId = item.optString("category_id", "")
            val group = (catMap[catId] ?: "Xtream Live").replace("\"", "").trim()
            val num = item.optString("num", "${i + 1}")
            val streamUrl = "$server/live/${username.trim()}/${password.trim()}/$streamId.$ext"

            sb.append("""#EXTINF:-1 tvg-chno="$num" tvg-id="$epg" tvg-logo="$logo" group-title="$group", $name""")
            sb.append('\n')
            sb.append(streamUrl)
            sb.append('\n')
        }
        return sb.toString()
    }

    fun httpGet(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 12000
            readTimeout = 20000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", UA)
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code từ máy chủ")
            }
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
