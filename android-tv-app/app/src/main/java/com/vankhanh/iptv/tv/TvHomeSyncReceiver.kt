package com.vankhanh.iptv.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.vankhanh.iptv.data.PlaylistStore
import java.util.concurrent.Executors

class TvHomeSyncReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val pending = goAsync()
        Executors.newSingleThreadExecutor().execute {
            try {
                val store = PlaylistStore(context.applicationContext)
                val result = store.autoRefreshPlaylist()
                HomeChannelPublisher.sync(context.applicationContext, result.channels)
            } finally {
                pending.finish()
            }
        }
    }
}
