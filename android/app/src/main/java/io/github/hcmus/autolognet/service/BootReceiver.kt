package io.github.hcmus.autolognet.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val cfg = AppContainer.store(context).loadConfig()
        if (cfg.startOnBoot && cfg.autoLogin && cfg.termsAccepted) {
            WifiWatchService.startOrStop(context)
        }
    }
}
