package com.gyama.generated.callrecording.engine

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioAttributes
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.media.MediaRecorder
import android.os.Build
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

/**
 * Captures both sides of a call:
 *  - Microphone via AudioRecord (VOICE_COMMUNICATION source)
 *  - Remote party via AudioPlaybackCapture (API 29+) using the
 *    MediaProjection token granted by the user, falling back to
 *    microphone-only on older devices or when capture is declined.
 * Both streams are written as WAV, noise-reduced, then mixed.
 */
class AudioCaptureManager(private val context: Context) {

    private val sampleRate = 44100
    private val channelConfig = AudioFormat.CHANNEL_IN_MONO
    private val audioEncoding = AudioFormat.ENCODING_PCM_16BIT

    private var micRecord: AudioRecord? = null
    private var playbackRecord: AudioRecord? = null
    private var projection: MediaProjection? = null
    private var micThread: Thread? = null
    private var playbackThread: Thread? = null

    @Volatile
    private var recording = false

    private var micFile: File? = null
    private var playbackFile: File? = null
    private var micReducer = NoiseReducer(true)
    private var playbackReducer = NoiseReducer(true)
    private var startTimeMillis = 0L

    var onError: ((String) -> Unit)? = null

    fun isRecording(): Boolean = recording

    fun start(projectionIntent: Intent?, noiseEnabled: Boolean, contactName: String): File? {
        if (recording) return micFile
        micReducer = NoiseReducer(noiseEnabled)
        playbackReducer = NoiseReducer(noiseEnabled)
        micReducer.reset()
        playbackReducer.reset()

        val stamp = System.currentTimeMillis()
        micFile = File(context.cacheDir, "mic_$stamp.wav")
        playbackFile = File(context.cacheDir, "playback_$stamp.wav")

        val micStarted = startMicrophone(micFile!!)
        if (!micStarted) {
            onError?.invoke("Microphone could not be started. Check the microphone permission.")
            return null
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && projectionIntent != null) {
            startPlaybackCapture(projectionIntent, playbackFile!!)
        }

        recording = true
        startTimeMillis = System.currentTimeMillis()
        return micFile
    }

    private fun startMicrophone(output: File): Boolean {
        return try {
            val minBuffer = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioEncoding)
            val bufferSize = if (minBuffer > 0) minBuffer * 2 else 8192
            val recorder = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setChannelMask(channelConfig)
                        .setEncoding(audioEncoding)
                        .build()
                )
                .setBufferSizeInBytes(bufferSize)
                .build()
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                return false
            }
            micRecord = recorder
            recorder.startRecording()
            micThread = Thread { captureLoop(recorder, output, micReducer) }
            micThread?.start()
            true
        } catch (e: Exception) {
            onError?.invoke("Microphone error: ${e.message}")
            false
        }
    }

    private fun startPlaybackCapture(projectionIntent: Intent, output: File) {
        try {
            val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val mediaProjection = manager.getMediaProjection(Activity.RESULT_OK, projectionIntent)
            projection = mediaProjection
            val config = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                .addMatchingUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            val minBuffer = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioEncoding)
            val bufferSize = if (minBuffer > 0) minBuffer * 2 else 8192
            val recorder = AudioRecord.Builder()
                .setAudioPlaybackCaptureConfig(config)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setChannelMask(channelConfig)
                        .setEncoding(audioEncoding)
                        .build()
                )
                .setBufferSizeInBytes(bufferSize)
                .build()
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                return
            }
            playbackRecord = recorder
            recorder.startRecording()
            playbackThread = Thread { captureLoop(recorder, output, playbackReducer) }
            playbackThread?.start()
        } catch (e: Exception) {
            onError?.invoke("Call audio capture unavailable, recording microphone only: ${e.message}")
        }
    }

    private fun captureLoop(recorder: AudioRecord, output: File, reducer: NoiseReducer) {
        val buffer = ShortArray(1024)
        val byteBuffer = ByteArray(buffer.size * 2)
        FileOutputStream(output).use { out ->
            writeWavHeader(out, 0)
            while (recording) {
                val read = try {
                    recorder.read(buffer, 0, buffer.size)
                } catch (e: Exception) {
                    -1
                }
                if (read <= 0) {
                    if (read < 0) break
                    continue
                }
                reducer.process(buffer, read)
                for (i in 0 until read) {
                    val sample = buffer[i].toInt()
                    byteBuffer[i * 2] = (sample and 0xFF).toByte()
                    byteBuffer[i * 2 + 1] = ((sample shr 8) and 0xFF).toByte()
                }
                out.write(byteBuffer, 0, read * 2)
            }
            out.flush()
        }
    }

    fun stop(): File? {
        recording = false
        try {
            micRecord?.stop()
        } catch (e: Exception) {
            // already stopped
        }
        try {
            playbackRecord?.stop()
        } catch (e: Exception) {
            // already stopped
        }
        try {
            micThread?.join(2000)
        } catch (e: Exception) {
            // interrupted
        }
        try {
            playbackThread?.join(2000)
        } catch (e: Exception) {
            // interrupted
        }
        try {
            micRecord?.release()
        } catch (e: Exception) {
            // already released
        }
        try {
            playbackRecord?.release()
        } catch (e: Exception) {
            // already released
        }
        try {
            projection?.stop()
        } catch (e: Exception) {
            // already stopped
        }
        micRecord = null
        playbackRecord = null
        projection = null

        val mic = micFile ?: return null
        finalizeWav(mic)
        val playback = playbackFile
        if (playback != null && playback.exists() && playback.length() > 44) {
            finalizeWav(playback)
            val merged = mergeWavFiles(mic, playback)
            if (merged != null) {
                mic.delete()
                playback.delete()
                return merged
            }
        }
        return mic
    }

    fun elapsedSeconds(): Long {
        if (startTimeMillis == 0L) return 0L
        return (System.currentTimeMillis() - startTimeMillis) / 1000L
    }

    private fun mergeWavFiles(first: File, second: File): File? {
        return try {
            val firstData = readPcmData(first)
            val secondData = readPcmData(second)
            val frames = minOf(firstData.size, secondData.size) / 2
            if (frames <= 0) return first
            val merged = File(context.cacheDir, "merged_${System.currentTimeMillis()}.wav")
            FileOutputStream(merged).use { out ->
                writeWavHeader(out, frames * 2)
                val bytes = ByteArray(frames * 2)
                for (i in 0 until frames) {
                    val a = decodeSample(firstData, i)
                    val b = decodeSample(secondData, i)
                    val mixed = ((a + b) / 2).coerceIn(-32768, 32767)
                    bytes[i * 2] = (mixed and 0xFF).toByte()
                    bytes[i * 2 + 1] = ((mixed shr 8) and 0xFF).toByte()
                }
                out.write(bytes)
            }
            merged
        } catch (e: Exception) {
            null
        }
    }

    private fun decodeSample(data: ByteArray, index: Int): Int {
        val low = data[index * 2].toInt() and 0xFF
        val high = data[index * 2 + 1].toInt()
        return (high shl 8) or low
    }

    private fun readPcmData(file: File): ByteArray {
        val all = file.readBytes()
        if (all.size <= 44) return ByteArray(0)
        return all.copyOfRange(44, all.size)
    }

    private fun finalizeWav(file: File) {
        try {
            val dataBytes = (file.length() - 44L).coerceAtLeast(0L)
            RandomAccessFile(file, "rw").use { raf ->
                raf.seek(0)
                val header = buildWavHeader(dataBytes.toInt())
                raf.write(header)
            }
        } catch (e: Exception) {
            // header finalization is best-effort
        }
    }

    private fun writeWavHeader(out: FileOutputStream, dataBytes: Int) {
        out.write(buildWavHeader(dataBytes))
    }

    private fun buildWavHeader(dataBytes: Int): ByteArray {
        val header = ByteArray(44)
        fun putAscii(offset: Int, text: String) {
            for (i in text.indices) {
                header[offset + i] = text[i].code.toByte()
            }
        }
        fun putInt(offset: Int, value: Int) {
            header[offset] = (value and 0xFF).toByte()
            header[offset + 1] = ((value shr 8) and 0xFF).toByte()
            header[offset + 2] = ((value shr 16) and 0xFF).toByte()
            header[offset + 3] = ((value shr 24) and 0xFF).toByte()
        }
        fun putShort(offset: Int, value: Int) {
            header[offset] = (value and 0xFF).toByte()
            header[offset + 1] = ((value shr 8) and 0xFF).toByte()
        }
        putAscii(0, "RIFF")
        putInt(4, 36 + dataBytes)
        putAscii(8, "WAVE")
        putAscii(12, "fmt ")
        putInt(16, 16)
        putShort(20, 1)
        putShort(22, 1)
        putInt(24, sampleRate)
        putInt(28, sampleRate * 2)
        putShort(32, 2)
        putShort(34, 16)
        putAscii(36, "data")
        putInt(40, dataBytes)
        return header
    }
}
