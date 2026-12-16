package com.gyama.generated.callrecording.model

/**
 * Immutable recording metadata.
 * [filePath] is RELATIVE only: "recordings/<uuid>.enc" — never an absolute
 * path and never derived from [contactName]. UI must never display it.
 * [checksumSha256] is over the PLAINTEXT WAV bytes, verified on playback/export.
 */
data class Recording(
    val id: String,
    val filePath: String,
    val timestamp: Long,
    val direction: CallDirection = CallDirection.UNKNOWN,
    val contactName: String? = null,
    val durationMs: Long = 0L,
    val durationSec: Long = 0L,
    val sizeBytes: Long = 0L,
    val checksumSha256: String = "",
    val state: RecordingState = RecordingState.COMPLETED,
    val noiseReductionApplied: Boolean = false,
    val noiseReduced: Boolean = false
) {
    val effectiveDurationMs: Long
        get() = if (durationMs > 0L) durationMs else durationSec * 1000L
    val effectiveNoiseReduced: Boolean
        get() = noiseReductionApplied || noiseReduced
}
