package com.ahmed.zaghlolremote.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Auto-start the remote server after the TV boots, so the family remote
 * works without opening the app after every restart.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            RemoteService.start(context)
        }
    }
}
