package com.vankhanh.iptv.data

import android.util.Base64
import com.vankhanh.iptv.model.Channel
import org.json.JSONObject
import java.net.URLDecoder
import java.security.MessageDigest

object PlaylistParser {
    private val ATTR_RE = Regex("""([a-zA-Z0-9_-]+)="([^"]*)"""")
    private val MD_LINK_RE = Regex("""\[(https?://[^\]]+)]\((https?://[^)]+)\)""")
    private val HEX_PAIR_RE = Regex("""\b([0-9a-fA-F]{32}):([0-9a-fA-F]{32})\b""")
    private val URL_RE = Regex("""(?:https?|udp|rtp|rtsp|rtmp)://[^\s"'<>]+""", RegexOption.IGNORE_CASE)
    private val SUPPORTED_SCHEMES = listOf("http://", "https://", "udp://", "rtp://", "rtsp://", "rtmp://")

    fun parse(rawText: String): List<Channel> {
        if (!rawText.contains("#EXTINF:") && !rawText.contains("#EXTM3U")) {
            val txtGenre = parseTxtGenreFormat(rawText)
            if (txtGenre.isNotEmpty()) return txtGenre
            val shorthand = parseShorthandBlocks(rawText)
            if (shorthand.isNotEmpty()) return shorthand
        }

        val lines = normalizeLines(rawText)
        val channels = mutableListOf<Channel>()

        var pendingAttrs = emptyMap<String, String>()
        var pendingName = ""
        val pendingHeaders = linkedMapOf<String, String>()
        var pendingLicenseType = ""
        val pendingClearKeys = linkedMapOf<String, String>()
        var pendingLicenseUrl = ""

        fun resetPending() {
            pendingAttrs = emptyMap()
            pendingName = ""
            pendingHeaders.clear()
            pendingLicenseType = ""
            pendingClearKeys.clear()
            pendingLicenseUrl = ""
        }

        for (line in lines) {
            if (line.startsWith("#EXTM3U")) continue

            if (line.startsWith("#EXTINF:")) {
                resetPending()
                val attrs = linkedMapOf<String, String>()
                ATTR_RE.findAll(line).forEach { m ->
                    attrs[m.groupValues[1].lowercase()] = m.groupValues[2]
                }
                pendingAttrs = attrs
                pendingName = extractExtinfName(line).ifBlank { attrs["tvg-name"].orEmpty() }
                continue
            }

            if (line.startsWith("#EXTVLCOPT:")) {
                val opt = line.removePrefix("#EXTVLCOPT:").trim()
                val eq = opt.indexOf('=')
                if (eq > 0) {
                    val k = opt.substring(0, eq).trim().lowercase()
                    val v = opt.substring(eq + 1).trim()
                    when (k) {
                        "http-user-agent" -> pendingHeaders["User-Agent"] = v
                        "http-referrer" -> pendingHeaders["Referer"] = v
                        "http-origin" -> pendingHeaders["Origin"] = v
                    }
                }
                continue
            }

            if (line.startsWith("#KODIPROP:")) {
                val prop = line.removePrefix("#KODIPROP:").trim()
                val eq = prop.indexOf('=')
                if (eq > 0) {
                    val k = prop.substring(0, eq).trim().lowercase()
                    val v = prop.substring(eq + 1).trim()
                    when (k) {
                        "inputstream.adaptive.license_type" -> {
                            val lv = v.lowercase()
                            pendingLicenseType = when {
                                lv.contains("clearkey") -> "clearkey"
                                lv.contains("widevine") -> "widevine"
                                else -> lv
                            }
                        }
                        "inputstream.adaptive.license_key" -> {
                            val (ck, licUrl) = parseLicenseKey(v)
                            if (ck.isNotEmpty()) {
                                pendingClearKeys.putAll(ck)
                                if (pendingLicenseType.isBlank()) pendingLicenseType = "clearkey"
                            }
                            if (licUrl.isNotBlank()) pendingLicenseUrl = licUrl
                        }
                        "inputstream.adaptive.stream_headers" -> {
                            v.split("&").forEach { part ->
                                val idx = part.indexOf('=')
                                if (idx > 0) {
                                    val hk = runCatching { URLDecoder.decode(part.substring(0, idx), "UTF-8") }
                                        .getOrDefault(part.substring(0, idx)).trim()
                                    val hv = runCatching { URLDecoder.decode(part.substring(idx + 1), "UTF-8") }
                                        .getOrDefault(part.substring(idx + 1)).trim()
                                    if (hk.isNotEmpty()) pendingHeaders[hk] = hv
                                }
                            }
                        }
                    }
                }
                continue
            }

            if (line.startsWith("#")) continue

            val streamUrl = cleanUrl(line)
            if (SUPPORTED_SCHEMES.none { streamUrl.lowercase().startsWith(it) }) continue

            val name = pendingName.ifBlank { "Kênh ${channels.size + 1}" }
            val chno = pendingAttrs["tvg-chno"].orEmpty().trim()
            val group = pendingAttrs["group-title"].orEmpty().trim().ifBlank { "Chưa phân loại" }
            val logo = cleanUrl(pendingAttrs["tvg-logo"].orEmpty())
            val tvgId = pendingAttrs["tvg-id"].orEmpty().trim()

            val cid = sha1Short("${channels.size}:$chno:$name:$streamUrl")
            channels.add(
                Channel(
                    id = cid,
                    name = name,
                    url = streamUrl,
                    chno = chno,
                    tvgId = tvgId,
                    logo = logo,
                    group = group,
                    streamType = detectStreamType(streamUrl),
                    licenseType = pendingLicenseType,
                    clearKeys = pendingClearKeys.toMap(),
                    licenseUrl = pendingLicenseUrl,
                    headers = pendingHeaders.toMap()
                )
            )
            resetPending()
        }

        return channels
    }

    /**
     * Ho tro file list .txt dang pho bien:
     *   Ten Nhom,#genre#
     *   VTV1 HD,http://.../vtv1.m3u8
     *   TringSport 1,https://.../playlist.mpd
     *   0e5905...:cabec9...
     */
    private fun parseTxtGenreFormat(rawText: String): List<Channel> {
        val lines = rawText.replace("\r\n", "\n").replace("\r", "\n")
            .split("\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val channels = mutableListOf<Channel>()
        var currentGroup = "Danh sách TXT"
        var lastIdx = -1

        for (line in lines) {
            if (line.startsWith("#")) continue
            if (line.lowercase().contains(",#genre#")) {
                val grp = line.substringBefore(",").trim()
                if (grp.isNotEmpty()) currentGroup = grp
                lastIdx = -1
                continue
            }

            if (lastIdx >= 0 && !line.contains("://") && HEX_PAIR_RE.containsMatchIn(line)) {
                val prev = channels[lastIdx]
                val mergedKeys = prev.clearKeys.toMutableMap()
                HEX_PAIR_RE.findAll(line).forEach { pm ->
                    mergedKeys[pm.groupValues[1].lowercase()] = pm.groupValues[2].lowercase()
                }
                channels[lastIdx] = prev.copy(licenseType = "clearkey", clearKeys = mergedKeys)
                continue
            }

            val commaIdx = line.indexOf(',')
            if (commaIdx > 0) {
                val namePart = line.substring(0, commaIdx).trim()
                val rest = line.substring(commaIdx + 1).trim()
                val urlClean = cleanUrl(rest)
                if (SUPPORTED_SCHEMES.any { urlClean.lowercase().startsWith(it) }) {
                    val name = namePart.ifBlank { "Kênh ${channels.size + 1}" }
                    channels.add(
                        Channel(
                            id = sha1Short("txt:${channels.size}:$name:$urlClean"),
                            name = name,
                            url = urlClean,
                            chno = "${channels.size + 1}",
                            group = currentGroup,
                            streamType = detectStreamType(urlClean)
                        )
                    )
                    lastIdx = channels.lastIndex
                    continue
                }
            }
            lastIdx = -1
        }
        return channels
    }

    private fun parseShorthandBlocks(rawText: String): List<Channel> {
        val cleaned = MD_LINK_RE.replace(rawText.replace("\r\n", "\n").replace("\r", "\n"), "$1")
        val matches = URL_RE.findAll(cleaned).toList()
        if (matches.isEmpty()) return emptyList()

        val channels = mutableListOf<Channel>()
        var prevTailEnd = 0

        for (idx in matches.indices) {
            val match = matches[idx]
            val url = cleanUrl(match.value)
            var nameChunk = cleaned.substring(prevTailEnd, match.range.first).trim()
            nameChunk = HEX_PAIR_RE.replace(nameChunk, "").trim(' ', '-', '|', ',', '\n', '\t')
            val name = nameChunk.replace(Regex("\\s+"), " ").ifBlank { "Kênh ${idx + 1}" }

            val nextStart = if (idx + 1 < matches.size) matches[idx + 1].range.first else cleaned.length
            val afterUrl = cleaned.substring(match.range.last + 1, nextStart)

            val clearKeys = linkedMapOf<String, String>()
            var lastPairEnd = 0
            HEX_PAIR_RE.findAll(afterUrl).forEach { pm ->
                clearKeys[pm.groupValues[1].lowercase()] = pm.groupValues[2].lowercase()
                lastPairEnd = pm.range.last + 1
            }

            prevTailEnd = match.range.last + 1 + lastPairEnd

            channels.add(
                Channel(
                    id = sha1Short("sh:$idx:$name:$url"),
                    name = name,
                    url = url,
                    group = "Nhập nhanh",
                    streamType = detectStreamType(url),
                    licenseType = if (clearKeys.isNotEmpty()) "clearkey" else "",
                    clearKeys = clearKeys
                )
            )
        }
        return channels
    }

    private fun normalizeLines(rawText: String): List<String> {
        var text = rawText.replace("\r\n", "\n").replace("\r", "\n")
        text = MD_LINK_RE.replace(text, "$1")
        text = text.replace(Regex("""\s+(?=#(?:EXTINF|KODIPROP|EXTVLCOPT|EXTM3U)\b)"""), "\n")
        text = text.replace(
            Regex("""(\})\s+((?:https?|udp|rtp|rtsp|rtmp)://)""", RegexOption.IGNORE_CASE),
            "$1\n$2"
        )
        return text.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun extractExtinfName(line: String): String {
        var inQuotes = false
        var commaIdx = -1
        for (i in line.indices) {
            when (line[i]) {
                '"' -> inQuotes = !inQuotes
                ',' -> if (!inQuotes) commaIdx = i
            }
        }
        return if (commaIdx != -1) line.substring(commaIdx + 1).trim() else ""
    }

    private fun cleanUrl(rawUrl: String): String {
        var url = rawUrl.trim()
        if (url.isEmpty()) return ""
        url = MD_LINK_RE.replace(url, "$1")
        val qIdx = url.indexOf('?')
        if (qIdx != -1) {
            val base = url.substring(0, qIdx)
            val query = url.substring(qIdx + 1)
                .split("&")
                .filter { it.isNotEmpty() && !it.lowercase().startsWith("fbclid=") }
                .joinToString("&")
            url = if (query.isEmpty()) base else "$base?$query"
        }
        return url
    }

    private fun parseLicenseKey(rawValue: String): Pair<Map<String, String>, String> {
        val v = rawValue.trim()
        if (v.isEmpty()) return emptyMap<String, String>() to ""
        if (v.startsWith("http://") || v.startsWith("https://")) {
            return emptyMap<String, String>() to cleanUrl(v)
        }
        if (v.startsWith("{")) {
            return runCatching {
                val obj = JSONObject(v)
                val map = linkedMapOf<String, String>()
                if (obj.has("keys")) {
                    val arr = obj.getJSONArray("keys")
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        val kidB64 = item.optString("kid")
                        val kB64 = item.optString("k")
                        if (kidB64.isNotEmpty() && kB64.isNotEmpty()) {
                            map[b64UrlToHex(kidB64)] = b64UrlToHex(kB64)
                        }
                    }
                } else {
                    val it = obj.keys()
                    while (it.hasNext()) {
                        val key = it.next()
                        val value = obj.optString(key)
                        if (key.isNotBlank() && value.isNotBlank()) {
                            map[key.trim().lowercase()] = value.trim().lowercase()
                        }
                    }
                }
                map to ""
            }.getOrDefault(emptyMap<String, String>() to "")
        }

        val map = linkedMapOf<String, String>()
        v.split(Regex("""[\s,]+""")).forEach { pair ->
            val colon = pair.indexOf(':')
            if (colon > 0) {
                val kid = pair.substring(0, colon).trim().lowercase()
                val key = pair.substring(colon + 1).trim().lowercase()
                if (kid.isNotEmpty() && key.isNotEmpty()) map[kid] = key
            }
        }
        return map to ""
    }

    private fun b64UrlToHex(b64: String): String {
        val bytes = Base64.decode(b64, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun detectStreamType(url: String): String {
        val low = url.lowercase()
        return when {
            low.startsWith("udp://") || low.startsWith("rtp://") -> "udp"
            low.startsWith("rtsp://") -> "rtsp"
            low.startsWith("rtmp://") -> "rtmp"
            low.contains(".mpd") || low.contains("/dash") || low.contains("manifest") -> "dash"
            low.contains(".m3u8") || low.contains("/hls") -> "hls"
            low.contains(".flv") -> "flv"
            low.contains(".ts") || low.endsWith("/ts") -> "ts"
            low.contains(".mp4") || low.contains(".mkv") -> "direct"
            else -> "unknown"
        }
    }

    private fun sha1Short(input: String): String {
        val md = MessageDigest.getInstance("SHA-1")
        return md.digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(12)
    }
}
