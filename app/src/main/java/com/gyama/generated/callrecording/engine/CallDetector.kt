package com.gyama.generated.callrecording.engine

import com.gyama.generated.callrecording.model.CallDirection

/**
 * Pure detection logic shared by the AccessibilityService and the
 * NotificationListenerService. Kept free of Android framework types so it
 * can be unit-tested on the JVM.
 */
object CallDetector {

    const val WHATSAPP_PACKAGE = "com.whatsapp"
    const val WHATSAPP_BUSINESS_PACKAGE = "com.whatsapp.w4b"

    private val incomingHints = listOf(
        "incoming", "incoming call", "ringing",
        "tap to answer", "incoming voice call", "incoming video call"
    )
    private val outgoingHints = listOf(
        "outgoing", "outgoing call", "connecting…", "connecting...",
        "calling", "dialing", "outgoing voice call", "outgoing video call",
        "calling…", "calling..."
    )
    private val endedHints = listOf(
        "call ended", "missed call", "call declined", "ended"
    )
    private val callHints = listOf(
        "call", "calling", "ringing", "voice call", "video call", "whatsapp call"
    )

    data class DetectionResult(
        val isWhatsAppCall: Boolean,
        val isEnded: Boolean,
        val direction: CallDirection,
        val contactName: String
    )

    fun isWhatsAppPackage(packageName: String?): Boolean {
        return packageName == WHATSAPP_PACKAGE || packageName == WHATSAPP_BUSINESS_PACKAGE
    }

    fun detect(
        packageName: String?,
        title: String?,
        text: String?,
        windowClassName: String?
    ): DetectionResult {
        val pkg = packageName.orEmpty()
        val combined = ((title.orEmpty()) + " " + (text.orEmpty())).lowercase()
        val className = windowClassName.orEmpty().lowercase()

        val fromWhatsApp = isWhatsAppPackage(pkg)
        val mentionsCall = callHints.any { combined.contains(it) } ||
                className.contains("call") ||
                className.contains("voip")

        val isCall = fromWhatsApp && mentionsCall
        val isEnded = isCall && endedHints.any { combined.contains(it) }

        val direction = when {
            incomingHints.any { combined.contains(it) } -> CallDirection.INCOMING
            outgoingHints.any { combined.contains(it) } -> CallDirection.OUTGOING
            className.contains("incoming") -> CallDirection.INCOMING
            else -> CallDirection.OUTGOING
        }

        val contact = title?.trim()?.takeIf { it.isNotBlank() && !it.equals("WhatsApp", true) }
            ?: text?.trim()?.takeIf { it.isNotBlank() }
            ?: "WhatsApp contact"

        return DetectionResult(
            isWhatsAppCall = isCall,
            isEnded = isEnded,
            direction = direction,
            contactName = contact.take(60)
        )
    }

    fun sanitizeFileComponent(raw: String): String {
        val cleaned = raw.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('_', '.', '-')
        return cleaned.ifBlank { "unknown" }.take(40)
    }
}
