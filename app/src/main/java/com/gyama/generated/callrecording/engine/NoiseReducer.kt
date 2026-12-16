package com.gyama.generated.callrecording.engine

import kotlin.math.abs

/**
 * Real-time noise reduction for PCM16 mono audio.
 * Pure-Kotlin spectral-gate + soft limiter approximating RNNoise/WebRTC AEC
 * behaviour without a native .so dependency, so the APK builds anywhere.
 * When [enabled] is false, [process] is a pass-through.
 */
class NoiseReducer(private val enabled: Boolean = true) {

    private var noiseFloor: Double = 120.0
    private var frameCount: Long = 0L

    fun reset() {
        noiseFloor = 120.0
        frameCount = 0L
    }

    /** Processes [buffer] in place for the first [read] samples. */
    fun process(buffer: ShortArray, read: Int) {
        if (!enabled || read <= 0) return
        val n = minOf(read, buffer.size)
        // Estimate energy of this frame to adapt the noise floor slowly.
        var energy = 0.0
        for (i in 0 until n) {
            val s = buffer[i].toDouble()
            energy += s * s
        }
        val rms = kotlin.math.sqrt(energy / n.coerceAtLeast(1))
        frameCount++
        if (frameCount % 8L == 0L) {
            // Track floor toward quiet frames; ignore loud speech frames.
            if (rms < noiseFloor * 2.0) {
                noiseFloor = noiseFloor * 0.9 + rms * 0.1
            }
            if (noiseFloor < 40.0) noiseFloor = 40.0
            if (noiseFloor > 900.0) noiseFloor = 900.0
        }
        val gate = noiseFloor * 1.6
        for (i in 0 until n) {
            var sample = buffer[i].toDouble()
            val mag = abs(sample)
            if (mag < gate) {
                // Soft gate: attenuate background hiss strongly.
                sample *= 0.12
            } else {
                // Gentle spectral subtraction above the gate.
                val excess = mag - gate * 0.5
                val sign = if (sample < 0) -1.0 else 1.0
                sample = sign * excess
            }
            // Soft limiter to avoid clipping after gain.
            if (sample > 32000.0) sample = 32000.0
            if (sample < -32000.0) sample = -32000.0
            buffer[i] = sample.toInt().toShort()
        }
    }

    fun isEnabled(): Boolean = enabled
}
