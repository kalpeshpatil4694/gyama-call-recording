package com.gyama.generated.callrecording.engine

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.SystemClock
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Captures microphone (VOICE_COMMUNICATION) and, when a MediaProjection
 * consent Intent is supplied on API 29+, WhatsApp playback audio via
 * AudioPlaybackCapture. Streams are merged (clamped), optionally passed
 * through [NoiseReducer], and written as a 44.1kHz mono PCM16 WAV file
 * to a temporary cache file. The caller encrypts that file before it
 * ever reaches internal storage. Never throws.
 */
class AudioCaptureManager(private val context: Context) {

    var onError: ((String) -> Unit)? = null

    private var micRecord: AudioRecord? = null
    private var playbackRecord: AudioRecord? = null
    private var projection: MediaProjection? = null
    private var captureThread: Thread? = null
    private var playbackThread: Thread? = null
    private var outputFile: File? = null
    private var noiseReducer: NoiseReducer? = null

    @Volatile private var running: Boolean = false
    @Volatile private var startedAtMs: Long = 0L
    @Volatile private var framesWritten: Long = 0L

    private val playbackQueue = LinkedBlockingQueue<ShortArray>(64)

    fun isRecording(): Boolean = running

    fun elapsedSeconds(): Long {
        if (!running || startedAtMs == 0L) return 0L
        return (SystemClock.elapsedRealtime() - startedAtMs) / 1000L
    }

    fun start(projectionIntent: Intent?, noiseEnabled: Boolean, contactName: String): File? {
        if (running) return outputFile
        return try {
            val dir = File(context.cacheDir, "recordings_tmp")
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, "capture_" + UUID.randomUUID().toString() + ".wav")
            outputFile = file
            noiseReducer = NoiseReducer(noiseEnabled)
            noiseReducer?.reset()

            val sampleRate = SAMPLE_RATE
            val minBuffer = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(2048)

            val mic = createMicRecord(sampleRate, minBuffer)
            if (mic == null) {
                onError?.invoke("Microphone could not be initialised. Check the RECORD_AUDIO permission.")
                return null
            }
            micRecord = mic

            if (projectionIntent != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try {
                    val playback = createPlaybackRecord(projectionIntent, sampleRate, minBuffer)
                    playbackRecord = playback
                } catch (e: Exception) {
                    onError?.invoke("System audio capture unavailable, recording microphone only: " + e.message)
                    playbackRecord = null
                }
            }

            framesWritten = 0L
            startedAtMs = SystemClock.elapsedRealtime()
            running = true

            mic.startRecording()
            playbackRecord?.startRecording()

            if (playbackRecord != null) {
                playbackThread = Thread({ playbackLoop() }, "playback-capture").apply { start() }
            }
            captureThread = Thread({ captureLoop(file) }, "mic-capture").apply { start() }
            file
        } catch (e: Exception) {
            onError?.invoke("Could not start recording: " + (e.message ?: e.javaClass.simpleName))
            cleanupAfterFailure()
            null
        }
    }

    fun stop(): File? {
        if (!running && outputFile == null) return null
        running = false
        try {
            captureThread?.join(2000)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        try {
            playbackThread?.join(2000)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        captureThread = null
        playbackThread = null
        releaseAll()
        val file = outputFile
        outputFile = null
        if (file != null && file.exists()) {
            finalizeWav(file)
            return file
        }
        return null
    }

    private fun createMicRecord(sampleRate: Int, minBuffer: Int): AudioRecord? {
        val sources = intArrayOf(MediaRecorder.AudioSource.VOICE_COMMUNICATION, MediaRecorder.AudioSource.MIC)
        for (source in sources) {
            try {
                val record = AudioRecord(
                    source,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuffer
                )
                if (record.state == AudioRecord.STATE_INITIALIZED) return record
                record.release()
            } catch (e: Exception) {
                // try next source
            }
        }
        return null
    }

    private fun createPlaybackRecord(intent: Intent, sampleRate: Int, minBuffer: Int): AudioRecord? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
            ?: return null
        val proj = manager.getMediaProjection(Activity.RESULT_OK, intent) ?: return null
        projection = proj
        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                running = false
            }
        }, null)
        val config = AudioPlaybackCaptureConfiguration.Builder(proj)
            .addMatchingUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val record = AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(minBuffer)
            .setAudioPlaybackCaptureConfig(config)
            .build()
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return null
        }
        return record
    }

    private fun playbackLoop() {
        val record = playbackRecord ?: return
        val buffer = ShortArray(1024)
        while (running) {
            val read = try {
                record.read(buffer, 0, buffer.size)
            } catch (e: Exception) {
                -1
            }
            if (read > 0) {
                val copy = buffer.copyOf(read)
                if (!playbackQueue.offer(copy)) {
                    playbackQueue.poll()
                    playbackQueue.offer(copy)
                }
            }
        }
    }

    private fun captureLoop(file: File) {
        val mic = micRecord ?: return
        val reducer = noiseReducer
        var out: FileOutputStream? = null
        try {
            out = FileOutputStream(file)
            writeWavHeader(out, 0)
            val micBuffer = ShortArray(1024)
            val byteBuffer = ByteBuffer.allocate(2048).order(ByteOrder.LITTLE_ENDIAN)
            while (running) {
                val read = mic.read(micBuffer, 0, micBuffer.size)
                if (read <= 0) {
                    try {
                        Thread.sleep(10)
                    } catch (e: InterruptedException) {
                        break
                    }
                    continue
                }
                val playbackChunk = playbackQueue.poll(0, TimeUnit.MILLISECONDS)
                val merged = ShortArray(read)
                var i = 0
                while (i < read) {
                    val micSample = micBuffer[i].toInt()
                    val playSample = if (playbackChunk != null && i < playbackChunk.size) playbackChunk[i].toInt() else 0
                    var sum = micSample + playSample
                    if (sum > 32767) sum = 32767
                    if (sum < -32768) sum = -32768
                    merged[i] = sum.toShort()
                    i++
                }
                if (reducer != null) {
                    reducer.process(merged, read)
                }
                byteBuffer.clear()
                var j = 0
                while (j < read) {
                    byteBuffer.putShort(merged[j])
                    j++
                }
                out.write(byteBuffer.array(), 0, read * 2)
                framesWritten += read.toLong()
            }
            out.flush()
        } catch (e: Exception) {
            onError?.invoke("Recording interrupted: " + (e.message ?: e.javaClass.simpleName))
        } finally {
            try {
                out?.close()
            } catch (e: Exception) {
                // ignore
            }
        }
    }

    private fun writeWavHeader(out: FileOutputStream, dataSize: Int) {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + dataSize)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1)
        header.putShort(1)
        header.putInt(SAMPLE_RATE)
        header.putInt(SAMPLE_RATE * 2)
        header.putShort(2)
        header.putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataSize)
        out.write(header.array())
    }

    private fun finalizeWav(file: File) {
        try {
            val dataSize = (file.length() - 44L).coerceAtLeast(0L)
            RandomAccessFile(file, "rw").use { raf ->
                raf.seek(4)
                raf.write(intToLittleEndian((36L + dataSize).toInt()))
                raf.seek(40)
                raf.write(intToLittleEndian(dataSize.toInt()))
            }
        } catch (e: Exception) {
            // header patch is best-effort; players tolerate placeholder sizes poorly,
            // so surface nothing fatal here.
        }
    }

    private fun intToLittleEndian(value: Int): ByteArray {
        return byteArrayOf(
            (value and 0xFF).toByte(),
            ((value shr 8) and 0xFF).toByte(),
            ((value shr 16) and 0xFF).toByte(),
            ((value shr 24) and 0xFF).toByte()
        )
    }

    private fun releaseAll() {
        try {
            micRecord?.stop()
        } catch (e: Exception) {
            // ignore
        }
        try {
            micRecord?.release()
        } catch (e: Exception) {
            // ignore
        }
        micRecord = null
        try {
            playbackRecord?.stop()
        } catch (e: Exception) {
            // ignore
        }
        try {
            playbackRecord?.release()
        } catch (e: Exception) {
            // ignore
        }
        playbackRecord = null
        try {
            projection?.stop()
        } catch (e: Exception) {
            // ignore
        }
        projection = null
        noiseReducer = null
        playbackQueue.clear()
    }

    private fun cleanupAfterFailure() {
        running = false
        releaseAll()
        try {
            outputFile?.delete()
        } catch (e: Exception) {
            // ignore
        }
        outputFile = null
    }

    companion object {
        const val SAMPLE_RATE = 44100
    }
}
