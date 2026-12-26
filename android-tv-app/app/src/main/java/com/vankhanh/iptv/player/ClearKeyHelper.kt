package com.vankhanh.iptv.player

import android.util.Base64
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.DrmSessionManager
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.LocalMediaDrmCallback
import org.json.JSONArray
import org.json.JSONObject

@OptIn(UnstableApi::class)
object ClearKeyHelper {
    fun buildClearKeyDrmManager(clearKeys: Map<String, String>): DrmSessionManager {
        val keysArray = JSONArray()
        for ((kidHex, keyHex) in clearKeys) {
            val kidB64 = hexToBase64Url(kidHex)
            val keyB64 = hexToBase64Url(keyHex)
            if (kidB64.isNotEmpty() && keyB64.isNotEmpty()) {
                val entry = JSONObject().apply {
                    put("kty", "oct")
                    put("kid", kidB64)
                    put("k", keyB64)
                }
                keysArray.put(entry)
            }
        }
        val jwk = JSONObject().apply {
            put("keys", keysArray)
            put("type", "temporary")
        }.toString()

        val callback = LocalMediaDrmCallback(jwk.toByteArray(Charsets.UTF_8))
        return DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(C.CLEARKEY_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
            .setMultiSession(true)
            .build(callback)
    }

    private fun hexToBase64Url(hex: String): String {
        val clean = hex.trim().replace("-", "")
        if (clean.length % 2 != 0 || clean.isEmpty()) return ""
        val bytes = ByteArray(clean.length / 2)
        for (i in bytes.indices) {
            bytes[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }
}
