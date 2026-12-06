package com.mayraa.data.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.mayraa.data.jarvis.JarvisPreferences
import com.mayraa.data.jarvis.JarvisService
import com.mayraa.ui.components.PermissionUtils

/**
 * Runs after a reboot and after Mayra itself is updated. Android has killed the app by then, so the services the
 * user relies on are started again instead of waiting for the app to be opened:
 *  - the phone service (terminal, local bridge, wake locks), when notifications are allowed;
 *  - hands-free listening, when the user had it on. Android can refuse a microphone foreground service right after
 *    boot (a microphone service may not start at boot on newer versions); starting it is then tried again the next
 *    time Mayra is opened, so nothing crashes or stays half-started.
 */
class KeepAliveReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON" -> Unit
            else -> return
        }
        val app = context.applicationContext
        val pending = goAsync()
        Thread {
            try {
                JarvisPreferences.init(app)
                if (JarvisPreferences.enabled.value) {
                    if (PermissionUtils.hasNotificationPermission(app)) {
                        runCatching { MayraService.start(app) }
                            .onFailure { Log.w(TAG, "phone service did not restart: ${it.message}") }
                    }
                    if (JarvisPreferences.voiceAssistant.value && JarvisPreferences.handsFree.value) {
                        runCatching { JarvisService.start(app) }
                            .onFailure { Log.w(TAG, "hands-free did not restart: ${it.message}") }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "keep alive failed: ${e.message}")
            } finally {
                pending.finish()
            }
        }.start()
    }

    private companion object {
        const val TAG = "KeepAliveReceiver"
    }
}
