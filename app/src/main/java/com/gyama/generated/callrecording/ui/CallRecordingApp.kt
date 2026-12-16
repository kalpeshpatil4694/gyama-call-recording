package com.gyama.generated.callrecording.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.gyama.generated.callrecording.engine.RecordingRepository
import com.gyama.generated.callrecording.engine.RecordingService
import com.gyama.generated.callrecording.model.CallDirection
import com.gyama.generated.callrecording.model.RecordingEvent
import com.gyama.generated.callrecording.model.RecordingStatus
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class Tab { RECORDINGS, SETTINGS }

@Composable
fun CallRecordingApp() {
    val context = LocalContext.current
    val events by RecordingRepository.events.collectAsState()
    val settings by RecordingRepository.settings.collectAsState()

    var tab by remember { mutableStateOf(Tab.RECORDINGS) }
    var serviceRunning by remember { mutableStateOf(RecordingService.isRunning) }
    var playingUuid by remember { mutableStateOf<String?>(null) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var pendingDelete by remember { mutableStateOf<RecordingEvent?>(null) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var showPrivacy by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            try { player?.stop() } catch (e: Exception) { }
            try { player?.release() } catch (e: Exception) { }
        }
    }

    fun stopPlayback() {
        try { player?.stop() } catch (e: Exception) { }
        try { player?.release() } catch (e: Exception) { }
        player = null
        playingUuid = null
    }

    fun togglePlay(event: RecordingEvent) {
        if (playingUuid == event.uuid) {
            stopPlayback()
            return
        }
        val enc = RecordingRepository.encryptedFileFor(event)
        if (enc == null) {
            Toast.makeText(context, "Recording file is missing", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            stopPlayback()
            val plain = RecordingRepository.encryptedStorage().decryptToTemp(enc)
            val mp = MediaPlayer()
            mp.setDataSource(plain.absolutePath)
            mp.setAudioStreamType(AudioManager.STREAM_MUSIC)
            mp.prepare()
            mp.setOnCompletionListener { stopPlayback() }
            mp.start()
            player = mp
            playingUuid = event.uuid
        } catch (e: Exception) {
            Toast.makeText(context, "Could not play recording: ${e.message}", Toast.LENGTH_LONG).show()
            stopPlayback()
        }
    }

    fun shareRecording(event: RecordingEvent) {
        val enc = RecordingRepository.encryptedFileFor(event)
        if (enc == null) {
            Toast.makeText(context, "Recording file is missing", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val plain = RecordingRepository.encryptedStorage().decryptToTemp(enc)
            val uri = FileProvider.getUriForFile(
                context,
                context.packageName + ".fileprovider",
                plain
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "audio/wav"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "WhatsApp call recording — ${event.contactName}")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Share recording"))
        } catch (e: Exception) {
            Toast.makeText(context, "Could not share: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    val projectionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            RecordingService.pendingProjectionIntent = result.data
            RecordingService.pendingResultCode = result.resultCode
            RecordingService.start(context, "Manual recording", CallDirection.OUTGOING)
            serviceRunning = true
            Toast.makeText(context, "Recording started", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(
                context,
                "Screen-capture consent declined — microphone-only recording is not started. Try again and allow capture to record both sides.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val micGranted = grants[Manifest.permission.RECORD_AUDIO] == true
        if (micGranted) {
            launchProjection(context, projectionLauncher::launch)
        } else {
            Toast.makeText(context, "Microphone permission is required to record calls", Toast.LENGTH_LONG).show()
        }
    }

    fun startManualRecording() {
        val micGranted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!micGranted) {
            val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            permissionLauncher.launch(perms.toTypedArray())
        } else {
            launchProjection(context, projectionLauncher::launch)
        }
    }

    fun stopManualRecording() {
        RecordingService.stop(context)
        serviceRunning = false
        Toast.makeText(context, "Recording stopped and saved encrypted", Toast.LENGTH_SHORT).show()
    }

    if (!settings.consentGiven) {
        ConsentScreen(
            onAgree = {
                RecordingRepository.setConsentGiven(true)
                val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    perms.add(Manifest.permission.POST_NOTIFICATIONS)
                }
                permissionLauncher.launch(perms.toTypedArray())
            },
            onShowPrivacy = { showPrivacy = true }
        )
        if (showPrivacy) {
            PrivacyDialog { showPrivacy = false }
        }
        return
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == Tab.RECORDINGS,
                    onClick = { tab = Tab.RECORDINGS },
                    label = { Text("Recordings") },
                    icon = { Text("🎙", style = MaterialTheme.typography.titleMedium) }
                )
                NavigationBarItem(
                    selected = tab == Tab.SETTINGS,
                    onClick = { tab = Tab.SETTINGS },
                    label = { Text("Settings") },
                    icon = { Text("⚙", style = MaterialTheme.typography.titleMedium) }
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Text(
                "WhatsApp Call Recorder",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                "Automatic recording with noise reduction · encrypted on-device storage",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))

            when (tab) {
                Tab.RECORDINGS -> RecordingsTab(
                    events = events,
                    autoEnabled = settings.autoRecordEnabled,
                    serviceRunning = serviceRunning,
                    playingUuid = playingUuid,
                    onStart = { startManualRecording() },
                    onStop = { stopManualRecording() },
                    onPlay = { togglePlay(it) },
                    onShare = { shareRecording(it) },
                    onDeleteRequest = { pendingDelete = it },
                    onOpenSettings = { tab = Tab.SETTINGS }
                )
                Tab.SETTINGS -> SettingsTab(
                    autoEnabled = settings.autoRecordEnabled,
                    noiseEnabled = settings.noiseReductionEnabled,
                    exportEnabled = settings.exportToUserLocation,
                    qualityLabel = settings.qualityLabel,
                    recordingCount = events.count { it.filePath != null },
                    onAutoChange = { RecordingRepository.setAutoRecordEnabled(it) },
                    onNoiseChange = { RecordingRepository.setNoiseReductionEnabled(it) },
                    onExportChange = { RecordingRepository.setExportToUserLocation(it) },
                    onQualityChange = { RecordingRepository.setQualityLabel(it) },
                    onOpenAccessibility = {
                        try {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        } catch (e: Exception) {
                            Toast.makeText(context, "Could not open Accessibility settings", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onOpenNotificationAccess = {
                        try {
                            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        } catch (e: Exception) {
                            Toast.makeText(context, "Could not open Notification access settings", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onShowPrivacy = { showPrivacy = true },
                    onRevokeConsent = {
                        RecordingRepository.setConsentGiven(false)
                        RecordingRepository.setAutoRecordEnabled(false)
                    },
                    onClearAll = { showClearConfirm = true }
                )
            }
        }
    }

    pendingDelete?.let { event ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete recording?") },
            text = { Text("Delete the recording with ${event.contactName} from ${formatDate(event.timestamp)}? This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    if (playingUuid == event.uuid) stopPlayback()
                    RecordingRepository.deleteRecording(event)
                    pendingDelete = null
                    Toast.makeText(context, "Recording deleted", Toast.LENGTH_SHORT).show()
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Cancel") }
            }
        )
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("Delete all recordings?") },
            text = { Text("All encrypted recordings on this device will be permanently deleted.") },
            confirmButton = {
                TextButton(onClick = {
                    stopPlayback()
                    RecordingRepository.clearAllRecordings()
                    showClearConfirm = false
                    Toast.makeText(context, "All recordings deleted", Toast.LENGTH_SHORT).show()
                }) { Text("Delete all") }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) { Text("Cancel") }
            }
        )
    }

    if (showPrivacy) {
        PrivacyDialog { showPrivacy = false }
    }
}

private fun launchProjection(
    context: Context,
    launch: (Intent) -> Unit
) {
    try {
        val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        launch(manager.createScreenCaptureIntent())
    } catch (e: Exception) {
        Toast.makeText(context, "Screen capture is not available on this device", Toast.LENGTH_LONG).show()
    }
}

@Composable
private fun ConsentScreen(onAgree: () -> Unit, onShowPrivacy: () -> Unit) {
    Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(20.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("🎙", style = MaterialTheme.typography.displaySmall)
            Text(
                "Record WhatsApp calls automatically",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                "This app detects WhatsApp voice calls and records them in the background so you have a hands-free log for reference. " +
                    "Only continue if you have the consent of everyone on the call — recording laws vary by country and state.",
                style = MaterialTheme.typography.bodyLarge
            )
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Permissions you will be asked for", fontWeight = FontWeight.Bold)
                    Text("• Microphone — to capture your side of the call")
                    Text("• Screen capture (MediaProjection) — to capture the other party's audio; Android asks each time you start a manual recording")
                    Text("• Notifications — for the persistent “Recording” indicator")
                    Text("• Accessibility / Notification access (optional, in Settings) — to detect WhatsApp calls automatically")
                }
            }
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Privacy & storage", fontWeight = FontWeight.Bold)
                    Text("• Recordings are encrypted with AES-256 (Android Keystore) and stay on this device")
                    Text("• Nothing is uploaded anywhere")
                    Text("• You can disable automatic recording or delete everything at any time in Settings")
                }
            }
            Button(onClick = onAgree, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                Text("I understand — continue")
            }
            OutlinedButton(onClick = onShowPrivacy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("Read privacy policy")
            }
            Text(
                "By continuing you confirm you will only record calls where all participants have consented.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun PrivacyDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Privacy policy") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "WhatsApp Call Recorder stores recordings only on this device, encrypted with an AES-256 key held in the Android Keystore. " +
                        "Audio is never transmitted to any server. Automatic detection uses Android Accessibility and Notification Listener " +
                        "only to notice WhatsApp call screens; call content is not collected for any other purpose. " +
                        "You may export a decrypted copy only through the explicit Share action or the optional export setting. " +
                        "Deleting a recording permanently removes its encrypted file. Revoking consent in Settings stops automatic recording. " +
                        "You are responsible for complying with recording-consent laws in your jurisdiction."
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
private fun RecordingsTab(
    events: List<RecordingEvent>,
    autoEnabled: Boolean,
    serviceRunning: Boolean,
    playingUuid: String?,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onPlay: (RecordingEvent) -> Unit,
    onShare: (RecordingEvent) -> Unit,
    onDeleteRequest: (RecordingEvent) -> Unit,
    onOpenSettings: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (serviceRunning) "● Recording in progress" else "○ Recorder idle",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (serviceRunning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
                Text(
                    if (autoEnabled)
                        "Automatic WhatsApp call detection is ON. Enable Accessibility / Notification access in Settings so calls are detected hands-free."
                    else
                        "Automatic recording is OFF. You can still start a manual recording below, or turn it on in Settings.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = onStart,
                        enabled = !serviceRunning,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) { Text("● Start recording") }
                    OutlinedButton(
                        onClick = onStop,
                        enabled = serviceRunning,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) { Text("■ Stop & save") }
                }
                Text(
                    "Manual recording asks Android for screen-capture consent so both sides of the call can be captured. A persistent notification is shown while recording.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Your recordings", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            TextButton(onClick = onOpenSettings) { Text("Detection setup") }
        }

        if (events.isEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("🎙", style = MaterialTheme.typography.headlineLarge)
                    Text("No recordings yet", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        "When a WhatsApp call is recorded it will appear here with the contact name, direction and time. " +
                            "Recordings are encrypted on this device.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(events, key = { it.uuid }) { event ->
                    RecordingCard(
                        event = event,
                        isPlaying = playingUuid == event.uuid,
                        onPlay = { onPlay(event) },
                        onShare = { onShare(event) },
                        onDelete = { onDeleteRequest(event) }
                    )
                }
            }
        }
    }
}

@Composable
private fun RecordingCard(
    event: RecordingEvent,
    isPlaying: Boolean,
    onPlay: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (event.direction == CallDirection.INCOMING) "↙" else "↗",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.padding(horizontal = 4.dp))
                Column(Modifier.weight(1f)) {
                    Text(event.contactName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(
                        "${if (event.direction == CallDirection.INCOMING) "Incoming" else "Outgoing"} · ${formatDate(event.timestamp)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    statusLabel(event),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (event.status == RecordingStatus.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )
            }
            if (event.status == RecordingStatus.ERROR) {
                Text(
                    event.errorMessage ?: "This recording could not be saved.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            } else {
                Text(
                    "Duration ${formatDuration(event.durationSeconds)} · 🔒 Encrypted",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onPlay, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Text(if (isPlaying) "■ Stop" else "▶ Play")
                    }
                    OutlinedButton(onClick = onShare, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Text("Share")
                    }
                    OutlinedButton(onClick = onDelete, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Text("Delete")
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsTab(
    autoEnabled: Boolean,
    noiseEnabled: Boolean,
    exportEnabled: Boolean,
    qualityLabel: String,
    recordingCount: Int,
    onAutoChange: (Boolean) -> Unit,
    onNoiseChange: (Boolean) -> Unit,
    onExportChange: (Boolean) -> Unit,
    onQualityChange: (String) -> Unit,
    onOpenAccessibility: () -> Unit,
    onOpenNotificationAccess: () -> Unit,
    onShowPrivacy: () -> Unit,
    onRevokeConsent: () -> Unit,
    onClearAll: () -> Unit
) {
    Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("Recording", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

        SettingSwitchRow(
            title = "Automatic recording",
            subtitle = "Start recording when a WhatsApp call is detected",
            checked = autoEnabled,
            onCheckedChange = onAutoChange
        )
        SettingSwitchRow(
            title = "Noise reduction",
            subtitle = "Real-time noise gate & hum reduction on captured audio",
            checked = noiseEnabled,
            onCheckedChange = onNoiseChange
        )
        SettingSwitchRow(
            title = "Also export a copy",
            subtitle = "Save an unencrypted copy to the app's external Recordings folder (less private)",
            checked = exportEnabled,
            onCheckedChange = onExportChange
        )

        HorizontalDivider()

        Text("Audio quality", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("High (44.1 kHz)", "Standard (16 kHz)", "Compact (8 kHz)").forEach { label ->
                FilterChip(
                    selected = qualityLabel == label,
                    onClick = { onQualityChange(label) },
                    label = { Text(label) }
                )
            }
        }
        Text(
            "Capture runs at 44.1 kHz; the quality label records your preference for exported copies.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        HorizontalDivider()

        Text("Call detection setup", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(
            "Android requires you to grant these system services yourself. Enable WhatsApp Call Recorder in each list so incoming and outgoing WhatsApp calls are detected automatically.",
            style = MaterialTheme.typography.bodyMedium
        )
        OutlinedButton(onClick = onOpenAccessibility, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text("Open Accessibility settings")
        }
        OutlinedButton(onClick = onOpenNotificationAccess, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text("Open Notification access settings")
        }

        HorizontalDivider()

        Text("Privacy & data", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(
            "$recordingCount recording(s) stored encrypted on this device.",
            style = MaterialTheme.typography.bodyMedium
        )
        OutlinedButton(onClick = onShowPrivacy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text("View privacy policy")
        }
        OutlinedButton(onClick = onRevokeConsent, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text("Revoke consent & stop auto-recording")
        }
        Button(onClick = onClearAll, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text("Delete all recordings")
        }
        Text(
            "Only record calls where every participant has consented. You are responsible for complying with local recording laws.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun statusLabel(event: RecordingEvent): String {
    return when (event.status) {
        RecordingStatus.ERROR -> "Failed"
        RecordingStatus.RECORDING -> "Recording"
        RecordingStatus.DETECTED -> "Detected"
        RecordingStatus.STOPPED -> "Saved"
        RecordingStatus.IDLE -> "—"
    }
}

private fun formatDate(timestamp: Long): String {
    if (timestamp <= 0L) return "Unknown time"
    val fmt = SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault())
    return fmt.format(Date(timestamp))
}

private fun formatDuration(seconds: Long): String {
    if (seconds <= 0L) return "0:00"
    val m = seconds / 60
    val s = seconds % 60
    return "%d:%02d".format(m, s)
}
