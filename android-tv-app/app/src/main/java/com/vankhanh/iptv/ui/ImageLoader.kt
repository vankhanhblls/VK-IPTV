package com.vankhanh.iptv.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

object ImageLoader {
    private val cache = object : LruCache<String, Bitmap>(24) {}
    private val executor = Executors.newFixedThreadPool(4)
    private val mainHandler = Handler(Looper.getMainLooper())

    fun loadChannelLogo(
        url: String,
        fallbackLabel: String,
        imageView: ImageView,
        fallbackView: TextView
    ) {
        imageView.tag = url
        fallbackView.text = fallbackLabel

        if (url.isBlank() || !url.startsWith("http", ignoreCase = true)) {
            imageView.setImageDrawable(null)
            imageView.visibility = View.GONE
            fallbackView.visibility = View.VISIBLE
            return
        }

        val cached = cache.get(url)
        if (cached != null) {
            imageView.setImageBitmap(cached)
            imageView.visibility = View.VISIBLE
            fallbackView.visibility = View.GONE
            return
        }

        imageView.setImageDrawable(null)
        imageView.visibility = View.GONE
        fallbackView.visibility = View.VISIBLE

        executor.execute {
            val bmp = fetchBitmap(url)
            if (bmp != null) {
                cache.put(url, bmp)
                mainHandler.post {
                    if (imageView.tag == url) {
                        imageView.setImageBitmap(bmp)
                        imageView.visibility = View.VISIBLE
                        fallbackView.visibility = View.GONE
                    }
                }
            }
        }
    }

    private fun fetchBitmap(urlStr: String): Bitmap? {
        return runCatching {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 6000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            try {
                if (conn.responseCode !in 200..299) return null
                conn.inputStream.use { stream ->
                    BitmapFactory.decodeStream(stream)
                }
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }
}
