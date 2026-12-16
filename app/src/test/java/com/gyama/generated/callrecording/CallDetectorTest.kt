package com.gyama.generated.callrecording

import com.gyama.generated.callrecording.engine.CallDetector
import com.gyama.generated.callrecording.model.CallDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallDetectorTest {

    @Test
    fun detectsIncomingWhatsAppCall() {
        val result = CallDetector.detect(
            "com.whatsapp",
            "Priya Sharma",
            "Incoming voice call",
            "com.whatsapp.voipcalling.CallActivity"
        )
        assertTrue(result.isWhatsAppCall)
        assertFalse(result.isEnded)
        assertEquals(CallDirection.INCOMING, result.direction)
        assertEquals("Priya Sharma", result.contactName)
    }

    @Test
    fun detectsOutgoingWhatsAppCall() {
        val result = CallDetector.detect(
            "com.whatsapp.w4b",
            "Rahul Verma",
            "Calling…",
            "com.whatsapp.voipcalling.CallActivity"
        )
        assertTrue(result.isWhatsAppCall)
        assertEquals(CallDirection.OUTGOING, result.direction)
    }

    @Test
    fun ignoresNonWhatsAppPackages() {
        val result = CallDetector.detect(
            "com.example.other",
            "Someone",
            "Incoming voice call",
            "CallActivity"
        )
        assertFalse(result.isWhatsAppCall)
    }

    @Test
    fun detectsEndedCall() {
        val result = CallDetector.detect(
            "com.whatsapp",
            "Priya Sharma",
            "Call ended",
            "com.whatsapp.voipcalling.CallActivity"
        )
        assertTrue(result.isWhatsAppCall)
        assertTrue(result.isEnded)
    }

    @Test
    fun sanitizesFileComponents() {
        assertEquals("Priya_Sharma", CallDetector.sanitizeFileComponent("Priya Sharma"))
        assertEquals("unknown", CallDetector.sanitizeFileComponent("///"))
    }
}
