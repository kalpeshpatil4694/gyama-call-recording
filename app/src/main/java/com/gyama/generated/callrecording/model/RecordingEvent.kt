package com.gyama.generated.callrecording.model

import java.util.UUID

enum class CallDirection {
    INCOMING,
    OUTGOING
}

enum class RecordingStatus {
    IDLE,
    DETECTED,
    RECORDING,
    STOPPED,
    ERROR
}

data class RecordingEvent(
    val uuid: String = UUID.randomUUID().toString(),
    val timestamp: Long = System.currentTimeMillis(),
    val direction: CallDirection = CallDirection.INCOMING,
    val contactName: String = "Unknown",
    val status: RecordingStatus = RecordingStatus.IDLE,
    val filePath: String? = null,
    val durationSeconds: Long = 0,
    val errorMessage: String? = null
)
