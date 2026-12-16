package com.gyama.generated.callrecording.model

data class RecordingSettings(
    val autoRecordEnabled: Boolean = true,
    val noiseReductionEnabled: Boolean = true,
    val consentGiven: Boolean = false,
    val exportToUserLocation: Boolean = false,
    val qualityLabel: String = "High (44.1 kHz)"
)
