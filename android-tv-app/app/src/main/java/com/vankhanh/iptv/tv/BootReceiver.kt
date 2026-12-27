package com.vankhanh.iptv.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.vankhanh.iptv.MainActivity
import com.vankhanh.iptv.data.SettingsManager

/**
 * Tu dong mo ung dung Xem TV khi Android TV / TV Box khoi dong xong.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val isBootAction = action == Intent.ACTION_BOOT_COMPLETED ||
            action == "android.intent.action.QUICKBOOT_POWERON" ||
            action == "com.htc.intent.action.QUICKBOOT_POWERON"

        if (!isBootAction) return

        runCatching {
            val settings = SettingsManager(context.applicationContext)
            if (!settings.autoStartOnBoot) return

            val launchIntent = Intent(context.applicationContext, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
                putExtra("from_boot", true)
            }
            context.applicationContext.startActivity(launchIntent)
        }
    }
}
