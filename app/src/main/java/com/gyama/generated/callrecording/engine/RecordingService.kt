package com.gyama.generated.callrecording.engine

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.gyama.generated.callrecording.MainActivity
import com.gyama.generated.callrecording.model.CallDirection
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Foreground service that owns the [AudioCaptureManager] lifecycle.
 * Shows a persistent notification while recording (Android requirement
 * for background microphone / media-projection capture) and encrypts
 * the finished WAV into local storage when the call ends.
 */
class RecordingService : Service() {

    private var capture: AudioCaptureManager? = null
    private var contactName: String = "WhatsApp contact"
    private var direction: CallDirection = CallDirection.INCOMING
    private var recording = false
    private val handler = Handler(Looper.getMainLooper())
    private var tickRunnable: Runnable? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        RecordingRepository.init(this)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                finishRecording()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                if (recording) return START_STICKY
                contactName = intent?.getStringExtra(EXTRA_CONTACT) ?: "WhatsApp contact"
                val dirName = intent?.getStringExtra(EXTRA_DIRECTION) ?: CallDirection.INCOMING.name
                direction = try {
                    CallDirection.valueOf(dirName)
                } catch (e: Exception) {
                    CallDirection.INCOMING
                }
                startForegroundCompat(buildNotification(0L))
                startCapture()
                return START_STICKY
            }
        }
    }

    private fun startCapture() {
        val manager = AudioCaptureManager(applicationContext)
        capture = manager
        val settings = RecordingRepository.settings.value
        var lastError: String? = null
        manager.onError = { msg ->
            lastError = msg
            handler.post {
                RecordingRepository.addErrorRecording(contactName, direction, msg)
            }
        }
        val projectionIntent = pendingProjectionIntent
        val plain = manager.start(projectionIntent, settings.noiseReductionEnabled, contactName)
        pendingProjectionIntent = null
        if (plain == null) {
            isRunning = false
            RecordingRepository.addErrorRecording(
                contactName,
                direction,
                lastError ?: "Recording could not be started."
            )
            stopSelf()
            return
        }
        recording = true
        isRunning = true
        startTicker()
    }

    private fun startTicker() {
        tickRunnable = object : Runnable {
            override fun run() {
                if (!recording) return
                val elapsed = capture?.elapsedSeconds() ?: 0L
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIFICATION_ID, buildNotification(elapsed))
                handler.postDelayed(this, 1000L)
            }
        }
        handler.post(tickRunnable!!)
    }

    private fun finishRecording() {
        if (!recording) {
            isRunning = false
            return
        }
        recording = false
        isRunning = false
        tickRunnable?.let { handler.removeCallbacks(it) }
        tickRunnable = null
        val manager = capture ?: return
        val duration = manager.elapsedSeconds()
        val plain = manager.stop()
        capture = null
        if (plain == null || !plain.exists() || plain.length() <= 44L) {
            RecordingRepository.addErrorRecording(contactName, direction, "Recording was too short to save.")
            plain?.delete()
            return
        }
        try {
            val storage = RecordingRepository.encryptedStorage()
            val encrypted = storage.newEncryptedFile(contactName)
            storage.encryptFile(plain, encrypted)
            if (RecordingRepository.settings.value.exportToUserLocation) {
                exportPlainCopy(plain)
            }
            plain.delete()
            RecordingRepository.addCompletedRecording(contactName, direction, encrypted, duration)
        } catch (e: Exception) {
            RecordingRepository.addErrorRecording(contactName, direction, "Could not save recording: ${e.message}")
        }
    }

    private fun exportPlainCopy(plain: File) {
        try {
            val dir = File(getExternalFilesDir(null), "Recordings")
            if (!dir.exists()) dir.mkdirs()
            val target = File(dir, plain.name)
            FileInputStream(plain).use { input ->
                FileOutputStream(target).use { out ->
                    input.copyTo(out)
                }
            }
        } catch (e: Exception) {
            // Export is optional; encrypted local copy remains authoritative.
        }
    }

    override fun onDestroy() {
        if (recording) {
            finishRecording()
        }
        isRunning = false
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Call recording",
                NotificationManager.IMPORTANCE_LOW
            )
            channel.description = "Shows while a WhatsApp call is being recorded"
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(elapsedSeconds: Long): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, RecordingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val mm = elapsedSeconds / 60
        val ss = elapsedSeconds % 60
        val timeText = "%d:%02d".format(mm, ss)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_call)
            .setContentTitle("Recording WhatsApp call")
            .setContentText("$contactName · $timeText")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopIntent)
            .build()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            startForeground(NOTIFICATION_ID, notification, type)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val ACTION_START = "com.gyama.generated.callrecording.START_RECORDING"
        const val ACTION_STOP = "com.gyama.generated.callrecording.STOP_RECORDING"
        const val EXTRA_CONTACT = "contact"
        const val EXTRA_DIRECTION = "direction"
        const val CHANNEL_ID = "call_recording_channel"
        const val NOTIFICATION_ID = 1001

        @Volatile
        var pendingProjectionIntent: Intent? = null

        @Volatile
        var pendingResultCode: Int = Activity.RESULT_CANCELED

        @Volatile
        var isRunning: Boolean = false

        fun start(context: Context, contact: String, direction: CallDirection) {
            val intent = Intent(context, RecordingService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_CONTACT, contact)
                .putExtra(EXTRA_DIRECTION, direction.name)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            isRunning = true
        }

        fun stop(context: Context) {
            val intent = Intent(context, RecordingService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
            isRunning = false
        }
    }
}
