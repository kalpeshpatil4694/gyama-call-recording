package com.gyama.generated.callrecording.engine

import com.gyama.generated.callrecording.model.CallDirection

/**
 * Pure-JVM WhatsApp call detection logic.
 *
 * Used by both the AccessibilityService and the NotificationListenerService.
 * All inputs are treated as untrusted: null-safe, trimmed and length-capped.
 */
object CallDetector {

    const val WHATSAPP_PACKAGE = "com.whatsapp"
    const val WHATSAPP_BUSINESS_PACKAGE = "com.whatsapp.w4b"

    data class DetectionResult(
        val isWhatsAppCall: Boolean,
        val isEnded: Boolean,
        val direction: CallDirection,
        val contactName: String
    ) {
        companion object {
            val NONE = DetectionResult(false, false, CallDirection.UNKNOWN, "")
        }
    }

    fun isWhatsAppPackage(packageName: String?): Boolean {
        val pkg = packageName.orEmpty().trim()
        return pkg == WHATSAPP_PACKAGE || pkg == WHATSAPP_BUSINESS_PACKAGE
    }

    fun detect(
        packageName: String?,
        title: String?,
        text: String?,
        windowClassName: String?
    ): DetectionResult {
        if (!isWhatsAppPackage(packageName)) return DetectionResult.NONE

        val safeTitle = title.orEmpty().trim().take(60)
        val safeText = text.orEmpty().trim().take(120)
        val safeWindow = windowClassName.orEmpty().trim().take(120)
        val combined = "$safeTitle $safeText $safeWindow".lowercase()

        val looksLikeCallWindow = safeWindow.contains("call", ignoreCase = true) ||
            safeWindow.contains("voip", ignoreCase = true)
        val mentionsCall = combined.contains("call") ||
            combined.contains("calling") ||
            combined.contains("ringing") ||
            combined.contains("voip") ||
            combined.contains("llamada") ||
            combined.contains("anruf") ||
            combined.contains("appel")

        if (!looksLikeCallWindow && !mentionsCall) return DetectionResult.NONE

        val isEnded = combined.contains("call ended") ||
            combined.contains("ended") ||
            combined.contains("missed") ||
            combined.contains("declined") ||
            combined.contains("no answer") ||
            combined.contains("ended call")

        val direction = when {
            combined.contains("incoming") ||
                combined.contains("ringing") ||
                combined.contains("incoming voice") ||
                combined.contains("incoming video") -> CallDirection.INCOMING
            combined.contains("outgoing") ||
                combined.contains("calling") ||
                combined.contains("calling…") ||
                combined.contains("calling...") -> CallDirection.OUTGOING
            else -> CallDirection.UNKNOWN
        }

        // Contact name: prefer a title that is not itself a call-status phrase.
        val contactName = when {
            safeTitle.isNotBlank() && !isStatusPhrase(safeTitle) -> safeTitle
            safeText.isNotBlank() && !isStatusPhrase(safeText) -> safeText.take(60)
            else -> ""
        }

        return DetectionResult(
            isWhatsAppCall = true,
            isEnded = isEnded,
            direction = direction,
            contactName = contactName
        )
    }

    private fun isStatusPhrase(value: String): Boolean {
        val v = value.lowercase().trim()
        return v.contains("incoming") || v.contains("outgoing") ||
            v.contains("calling") || v.contains("ringing") ||
            v.contains("call ended") || v == "whatsapp" ||
            v.contains("voice call") || v.contains("video call") ||
            v.contains("missed call")
    }

    /**
     * Sanitizes a string for use as a file-name component.
     * Never used to derive the stored recording filename (that is a UUID),
     * only for user-visible export names.
     */
    fun sanitizeFileComponent(raw: String): String {
        val cleaned = raw.trim().take(60)
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .replace(Regex("_+"), "_")
            .trim('_', '.', '-')
        return cleaned.ifBlank { "unknown" }
    }
}
