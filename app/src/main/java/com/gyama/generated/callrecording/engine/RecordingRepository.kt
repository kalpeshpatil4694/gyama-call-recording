package com.gyama.generated.callrecording.engine

import android.content.Context
import com.gyama.generated.callrecording.model.CallDirection
import com.gyama.generated.callrecording.model.RecordingEvent
import com.gyama.generated.callrecording.model.RecordingSettings
import com.gyama.generated.callrecording.model.RecordingStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Single shared repository (singleton object) so the UI, the foreground
 * recording service and the detection services all observe the same
 * recording list and settings. Metadata is persisted in a small index
 * file in app-private storage; audio itself lives AES-256-GCM encrypted
 * via [EncryptedStorage].
 */
object RecordingRepository {

    private lateinit var appContext: Context
    private lateinit var storage: EncryptedStorage
    private var initialized = false

    private val _events = MutableStateFlow<List<RecordingEvent>>(emptyList())
    val events: StateFlow<List<RecordingEvent>> = _events.asStateFlow()

    private val _settings = MutableStateFlow(RecordingSettings())
    val settings: StateFlow<RecordingSettings> = _settings.asStateFlow()

    fun init(context: Context) {
        if (initialized) return
        appContext = context.applicationContext
        storage = EncryptedStorage(appContext)
        loadSettings()
        loadEvents()
        initialized = true
    }

    fun encryptedStorage(): EncryptedStorage {
        check(initialized) { "RecordingRepository not initialized" }
        return storage
    }

    // ---------- Settings ----------

    private fun prefs() = appContext.getSharedPreferences("recorder_prefs", Context.MODE_PRIVATE)

    private fun loadSettings() {
        val p = prefs()
        _settings.value = RecordingSettings(
            autoRecordEnabled = p.getBoolean("auto", true),
            noiseReductionEnabled = p.getBoolean("noise", true),
            consentGiven = p.getBoolean("consent", false),
            exportToUserLocation = p.getBoolean("export", false),
            qualityLabel = p.getString("quality", "High (44.1 kHz)") ?: "High (44.1 kHz)"
        )
    }

    private fun updateSettings(transform: (RecordingSettings) -> RecordingSettings) {
        val updated = transform(_settings.value)
        _settings.value = updated
        prefs().edit()
            .putBoolean("auto", updated.autoRecordEnabled)
            .putBoolean("noise", updated.noiseReductionEnabled)
            .putBoolean("consent", updated.consentGiven)
            .putBoolean("export", updated.exportToUserLocation)
            .putString("quality", updated.qualityLabel)
            .apply()
    }

    fun setAutoRecordEnabled(enabled: Boolean) {
        updateSettings { it.copy(autoRecordEnabled = enabled) }
    }

    fun setNoiseReductionEnabled(enabled: Boolean) {
        updateSettings { it.copy(noiseReductionEnabled = enabled) }
    }

    fun setConsentGiven(given: Boolean) {
        updateSettings { it.copy(consentGiven = given) }
    }

    fun setExportToUserLocation(enabled: Boolean) {
        updateSettings { it.copy(exportToUserLocation = enabled) }
    }

    fun setQualityLabel(label: String) {
        updateSettings { it.copy(qualityLabel = label) }
    }

    // ---------- Recording index ----------

    private fun indexFile(): File = File(appContext.filesDir, "recordings_index.txt")

    private fun loadEvents() {
        val loaded = mutableListOf<RecordingEvent>()
        val file = indexFile()
        if (file.exists()) {
            try {
                file.readLines().forEach { line ->
                    if (line.isBlank()) return@forEach
                    val parts = line.split("|")
                    if (parts.size >= 6) {
                        val direction = try {
                            CallDirection.valueOf(parts[2])
                        } catch (e: Exception) {
                            CallDirection.INCOMING
                        }
                        loaded.add(
                            RecordingEvent(
                                uuid = parts[0],
                                timestamp = parts[1].toLongOrNull() ?: 0L,
                                direction = direction,
                                contactName = parts[3],
                                status = RecordingStatus.STOPPED,
                                filePath = parts[4],
                                durationSeconds = parts[5].toLongOrNull() ?: 0L
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                // Corrupt index: fall through and rebuild from files below.
            }
        }
        // Rebuild entries for any encrypted files missing from the index.
        val known = loaded.map { it.filePath }.toSet()
        storage.listEncryptedFiles().forEach { enc ->
            if (enc.name !in known) {
                val base = enc.nameWithoutExtension
                val underscore = base.lastIndexOf('_')
                val contact = if (underscore > 0) base.substring(0, underscore).replace('_', ' ') else "WhatsApp contact"
                val stamp = if (underscore > 0) base.substring(underscore + 1).toLongOrNull() ?: enc.lastModified() else enc.lastModified()
                loaded.add(
                    RecordingEvent(
                        timestamp = stamp,
                        direction = CallDirection.INCOMING,
                        contactName = contact.ifBlank { "WhatsApp contact" },
                        status = RecordingStatus.STOPPED,
                        filePath = enc.name,
                        durationSeconds = 0L
                    )
                )
            }
        }
        _events.value = loaded.sortedByDescending { it.timestamp }
        saveIndex()
    }

    private fun saveIndex() {
        try {
            val text = _events.value.joinToString("\n") { e ->
                val safeContact = e.contactName.replace("|", " ").replace("\n", " ")
                listOf(
                    e.uuid,
                    e.timestamp.toString(),
                    e.direction.name,
                    safeContact,
                    e.filePath ?: "",
                    e.durationSeconds.toString()
                ).joinToString("|")
            }
            indexFile().writeText(text)
        } catch (ex: Exception) {
            // Index persistence is best-effort; files remain on disk.
        }
    }

    fun addCompletedRecording(
        contactName: String,
        direction: CallDirection,
        encryptedFile: File,
        durationSeconds: Long
    ) {
        val event = RecordingEvent(
            timestamp = System.currentTimeMillis(),
            direction = direction,
            contactName = contactName.ifBlank { "WhatsApp contact" },
            status = RecordingStatus.STOPPED,
            filePath = encryptedFile.name,
            durationSeconds = durationSeconds
        )
        _events.value = (listOf(event) + _events.value).sortedByDescending { it.timestamp }
        saveIndex()
    }

    fun addErrorRecording(contactName: String, direction: CallDirection, message: String) {
        val event = RecordingEvent(
            timestamp = System.currentTimeMillis(),
            direction = direction,
            contactName = contactName.ifBlank { "WhatsApp contact" },
            status = RecordingStatus.ERROR,
            filePath = null,
            durationSeconds = 0L,
            errorMessage = message
        )
        _events.value = (listOf(event) + _events.value).sortedByDescending { it.timestamp }
        saveIndex()
    }

    fun encryptedFileFor(event: RecordingEvent): File? {
        val name = event.filePath ?: return null
        val file = File(storage.recordingsDir(), name)
        return if (file.exists()) file else null
    }

    fun deleteRecording(event: RecordingEvent): Boolean {
        val file = encryptedFileFor(event)
        val deleted = file?.let { storage.delete(it) } ?: true
        _events.value = _events.value.filter { it.uuid != event.uuid }
        saveIndex()
        return deleted
    }

    fun clearAllRecordings() {
        storage.listEncryptedFiles().forEach { storage.delete(it) }
        _events.value = emptyList()
        saveIndex()
    }
}
