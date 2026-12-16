package com.gyama.generated.callrecording.engine

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.gyama.generated.callrecording.model.CallDirection

/**
 * Second detection path: watches WhatsApp call notifications.
 * When a call notification appears and auto-record is enabled, it
 * starts [RecordingService]; when the notification is removed
 * (call ended) it stops the recording.
 */
class WhatsAppNotificationListenerService : NotificationListenerService() {

    override fun onCreate() {
        super.onCreate()
        RecordingRepository.init(this)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val extras = sbn.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        val result = CallDetector.detect(sbn.packageName, title, text, null)
        if (!result.isWhatsAppCall) return

        val settings = RecordingRepository.settings.value
        if (!settings.consentGiven || !settings.autoRecordEnabled) return

        if (result.isEnded) {
            if (RecordingService.isRunning) {
                RecordingService.stop(this)
            }
            return
        }

        if (!RecordingService.isRunning) {
            RecordingService.start(this, result.contactName, result.direction)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (!CallDetector.isWhatsAppPackage(sbn.packageName)) return
        val extras = sbn.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        val result = CallDetector.detect(sbn.packageName, title, text, null)
        if (result.isWhatsAppCall && RecordingService.isRunning) {
            RecordingService.stop(this)
        }
    }
}
