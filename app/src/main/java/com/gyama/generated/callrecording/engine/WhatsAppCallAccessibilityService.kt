package com.gyama.generated.callrecording.engine

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.gyama.generated.callrecording.model.CallDirection

/**
 * Watches WhatsApp windows for call screens. When a call is detected and
 * auto-record + consent are enabled, starts [RecordingService]; when the
 * call ends, stops it so the recording is encrypted and saved.
 */
class WhatsAppCallAccessibilityService : AccessibilityService() {

    private var inCall = false
    private var currentContact = "WhatsApp contact"
    private var currentDirection = CallDirection.INCOMING

    override fun onServiceConnected() {
        super.onServiceConnected()
        RecordingRepository.init(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val packageName = event.packageName?.toString() ?: return
        if (!CallDetector.isWhatsAppPackage(packageName)) return

        val texts = collectTexts(event.source)
        val title = texts.firstOrNull()
        val text = texts.drop(1).joinToString(" ")
        val className = event.className?.toString()
        val result = CallDetector.detect(packageName, title, text, className)

        if (result.isWhatsAppCall && !result.isEnded) {
            currentContact = result.contactName
            currentDirection = result.direction
            if (!inCall) {
                inCall = true
                maybeStartRecording()
            }
        } else if (result.isEnded && inCall) {
            inCall = false
            if (RecordingService.isRunning) {
                RecordingService.stop(this)
            }
        }
    }

    private fun maybeStartRecording() {
        val settings = RecordingRepository.settings.value
        if (!settings.consentGiven || !settings.autoRecordEnabled) return
        if (RecordingService.isRunning) return
        RecordingService.start(this, currentContact, currentDirection)
    }

    private fun collectTexts(root: AccessibilityNodeInfo?): List<String> {
        if (root == null) return emptyList()
        val out = mutableListOf<String>()
        val stack = mutableListOf<AccessibilityNodeInfo>()
        stack.add(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < 120) {
            val node = stack.removeAt(stack.lastIndex)
            visited++
            val nodeText = node.text?.toString()?.trim()
            if (!nodeText.isNullOrBlank()) out.add(nodeText)
            val desc = node.contentDescription?.toString()?.trim()
            if (!desc.isNullOrBlank()) out.add(desc)
            for (i in 0 until node.childCount) {
                val child = node.getChild(i)
                if (child != null) stack.add(child)
            }
            node.recycle()
        }
        return out
    }

    override fun onInterrupt() {
        // Nothing to interrupt; recording lifecycle is owned by RecordingService.
    }
}
