package com.vankhanh.iptv.tv

import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import androidx.tvprovider.media.tv.Channel
import androidx.tvprovider.media.tv.ChannelLogoUtils
import androidx.tvprovider.media.tv.PreviewProgram
import androidx.tvprovider.media.tv.TvContractCompat
import com.vankhanh.iptv.R
import com.vankhanh.iptv.model.Channel as AppChannel

/**
 * Day hang "Xem TV — Kenh noi bat" truc tiep ra Man hinh chinh Android TV (API 26+)
 * voi the ty le 16:9 co logo kenh va deep-link xemtv://play?id=...
 */
object HomeChannelPublisher {
    private const val PREFS = "xemtv_home_channel_prefs"
    private const val KEY_HOME_CHANNEL_ID = "home_channel_id"
    private const val INTERNAL_ID = "xemtv_featured_row"

    @SuppressLint("RestrictedApi")
    fun sync(context: Context, channels: List<AppChannel>) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (channels.isEmpty()) return

        runCatching {
            val appCtx = context.applicationContext
            val resolver = appCtx.contentResolver
            val channelId = getOrCreateHomeChannel(appCtx) ?: return

            // Xoa chuong trinh cu cua hang kenh nay bang query tung ID (tuong thich moi Android TV)
            resolver.query(
                TvContractCompat.PreviewPrograms.CONTENT_URI,
                arrayOf(
                    TvContractCompat.PreviewPrograms._ID,
                    TvContractCompat.PreviewPrograms.COLUMN_CHANNEL_ID
                ),
                null,
                null,
                null
            )?.use { cursor ->
                val idCol = cursor.getColumnIndex(TvContractCompat.PreviewPrograms._ID)
                val chCol = cursor.getColumnIndex(TvContractCompat.PreviewPrograms.COLUMN_CHANNEL_ID)
                while (cursor.moveToNext()) {
                    if (idCol >= 0 && chCol >= 0 && cursor.getLong(chCol) == channelId) {
                        val progId = cursor.getLong(idCol)
                        resolver.delete(TvContractCompat.buildPreviewProgramUri(progId), null, null)
                    }
                }
            }

            val fallbackPoster = Uri.parse(
                "android.resource://${appCtx.packageName}/${R.drawable.tv_banner}"
            )

            channels.take(30).forEachIndexed { idx, ch ->
                val posterUri = if (ch.logo.startsWith("http", ignoreCase = true)) {
                    Uri.parse(ch.logo)
                } else {
                    fallbackPoster
                }
                val deepLink = Uri.parse("xemtv://play?id=${Uri.encode(ch.id)}")
                val subtitle = buildString {
                    if (ch.chno.isNotBlank()) append("CH ${ch.chno} · ")
                    append(ch.group)
                }

                val program = PreviewProgram.Builder()
                    .setChannelId(channelId)
                    .setType(TvContractCompat.PreviewPrograms.TYPE_CHANNEL)
                    .setTitle(ch.name)
                    .setDescription(subtitle)
                    .setPosterArtUri(posterUri)
                    .setPosterArtAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_16_9)
                    .setIntentUri(deepLink)
                    .setInternalProviderId(ch.id)
                    .setWeight(channels.size - idx)
                    .setLive(true)
                    .build()

                resolver.insert(TvContractCompat.PreviewPrograms.CONTENT_URI, program.toContentValues())
            }
        }
    }

    @SuppressLint("RestrictedApi")
    private fun getOrCreateHomeChannel(context: Context): Long? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val savedId = prefs.getLong(KEY_HOME_CHANNEL_ID, -1L)

        if (savedId != -1L) {
            val uri = TvContractCompat.buildChannelUri(savedId)
            val exists = context.contentResolver.query(
                uri,
                arrayOf(TvContractCompat.Channels._ID),
                null,
                null,
                null
            )?.use { it.moveToFirst() } == true
            if (exists) {
                TvContractCompat.requestChannelBrowsable(context, savedId)
                return savedId
            }
        }

        val builder = Channel.Builder()
            .setType(TvContractCompat.Channels.TYPE_PREVIEW)
            .setDisplayName("Xem TV — Kênh nổi bật")
            .setAppLinkIntentUri(Uri.parse("xemtv://play"))
            .setInternalProviderId(INTERNAL_ID)

        val inserted = context.contentResolver.insert(
            TvContractCompat.Channels.CONTENT_URI,
            builder.build().toContentValues()
        ) ?: return null

        val newId = ContentUris.parseId(inserted)
        prefs.edit().putLong(KEY_HOME_CHANNEL_ID, newId).apply()

        runCatching {
            val logoBmp = BitmapFactory.decodeResource(context.resources, R.drawable.vk_logo)
            if (logoBmp != null) {
                ChannelLogoUtils.storeChannelLogo(context, newId, logoBmp)
            }
        }
        TvContractCompat.requestChannelBrowsable(context, newId)
        return newId
    }
}
