package dev.originbridge

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.notification.NotificationListenerService

/** Android 15+ запрещает запускать медиаслужбу прямо при загрузке, поэтому будим только слушателя. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == Intent.ACTION_BOOT_COMPLETED) {
            NotificationListenerService.requestRebind(ComponentName(context, SessionListenerService::class.java))
        }
    }
}
