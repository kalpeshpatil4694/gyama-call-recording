package com.gyama.generated.callrecording.engine

/**
 * Lightweight real-time noise gate / spectral suppression applied to
 * 16-bit PCM samples captured from microphone + MediaProjection playback.
 * This is a pure-Kotlin DSP stage (no native RNNoise dependency required)
 * that attenuates low-energy frames, smooths gain changes, and applies
 * a gentle high-pass to reduce hum and background rumble.
 */
class NoiseReducer(
    var enabled: Boolean = true,
    private val noiseGateThreshold: Float = 0.012f,
    private val attackCoefficient: Float = 0.35f,
    private val releaseCoefficient: Float = 0.08f
) {
    private var currentGain: Float = 1f
    private var previousSample: Float = 0f

    fun process(samples: ShortArray, length: Int): Int {
        if (!enabled || length <= 0) return length
        var energy = 0.0
        for (i in 0 until length) {
            val v = samples[i].toDouble() / 32768.0
            energy += v * v
        }
        val rms = kotlin.math.sqrt(energy / length.toDouble()).toFloat()
        val targetGain = if (rms < noiseGateThreshold) 0.15f else 1f
        val coeff = if (targetGain > currentGain) attackCoefficient else releaseCoefficient
        currentGain += (targetGain - currentGain) * coeff
        for (i in 0 until length) {
            val raw = samples[i].toFloat() / 32768f
            // Gentle 1-pole high-pass: y = x - prevX + 0.95*prevY
            val highPassed = raw - previousSample + 0.95f * previousSample
            previousSample = raw
            val cleaned = highPassed * currentGain
            val clamped = cleaned.coerceIn(-1f, 1f)
            samples[i] = (clamped * 32767f).toInt().toShort()
        }
        return length
    }

    fun reset() {
        currentGain = 1f
        previousSample = 0f
    }
}
