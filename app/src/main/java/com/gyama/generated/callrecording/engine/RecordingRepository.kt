package com.gyama.generated.callrecording.engine

import android.content.Context
import com.gyama.generated.callrecording.model.CallDirection
import com.gyama.generated.callrecording.model.Recording
import com.gyama.generated.callrecording.model.RecordingEvent
import com.gyama.generated.callrecording.model.RecordingSettings
import com.gyama.generated.callrecording.model.RecordingState
import com.gyama.generated.callrecording.model.RecordingStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID

/**
 * Unified repository satisfying both the new contract
 * (listAll/observeAll/save/getById/markState/delete/exportDecrypted)
 * and the existing UI/Service API (events/settings flows, encryptedStorage,
 * addCompletedRecording, addErrorRecording, deleteRecording, clearAll).
 *
 * Storage: filesDir/recordings/<uuid>.enc (AES-256-GCM via EncryptedStorage,
 * Android Keystore) + index.json (Recording metadata, atomic write) +
 * events.json (legacy RecordingEvent list for the UI) + SharedPreferences
 * for settings. Recording.filePath is RELATIVE "recordings/<uuid>.enc" only.
 */
class RecordingRepository private constructor(context: Context) {

    private val appContext: Context = context.applicationContext
    private val storage: EncryptedStorage = EncryptedStorage(appContext)
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val recordingsDir: File = File(appContext.filesDir, "recordings")
    private val indexFile: File = File(recordingsDir, "index.json")
    private val eventsFile: File = File(recordingsDir, "events.json")

    private val _recordings = MutableStateFlow<List<Recording>>(emptyList())
    val recordingsFlow: StateFlow<List<Recording>> = _recordings.asStateFlow()

    private val _events = MutableStateFlow<List<RecordingEvent>>(emptyList())
    val eventsFlow: StateFlow<List<RecordingEvent>> = _events.asStateFlow()

    private val _settings = MutableStateFlow<RecordingSettings>(loadSettings())
    val settingsFlow: StateFlow<RecordingSettings> = _settings.asStateFlow()

    init {
        if (!recordingsDir.exists()) recordingsDir.mkdirs()
        loadAll()
    }

    // ---------- New contract: instance API ----------

    suspend fun listAll(): List<Recording> = _recordings.value

    fun observeAll(): Flow<List<Recording>> = _recordings.asStateFlow()

    suspend fun save(r: Recording): Recording {
        val existing = _recordings.value
        val updated = existing.filter { it.id != r.id } + r
        val sorted = updated.sortedByDescending { it.timestamp }
        _recordings.value = sorted
        persistIndex(sorted)
        syncEventFromRecording(r)
        return r
    }

    suspend fun getById(id: String): Recording? = _recordings.value.firstOrNull { it.id == id }

    suspend fun markState(
        id: String,
        state: RecordingState,
        durationMs: Long? = null,
        checksumSha256: String? = null,
        sizeBytes: Long? = null
    ) {
        val current = _recordings.value.firstOrNull { it.id == id } ?: return
        val updated = current.copy(
            state = state,
            durationMs = durationMs ?: current.durationMs,
            durationSec = if (durationMs != null) durationMs / 1000L else current.durationSec,
            checksumSha256 = checksumSha256 ?: current.checksumSha256,
            sizeBytes = sizeBytes ?: current.sizeBytes
        )
        save(updated)
    }

    suspend fun delete(id: String): Boolean {
        val rec = _recordings.value.firstOrNull { it.id == id }
        val file = rec?.let { resolveRecordingFile(it) }
        var fileDeleted = true
        if (file != null && file.exists()) {
            fileDeleted = file.delete()
        }
        _recordings.value = _recordings.value.filter { it.id != id }
        persistIndex(_recordings.value)
        _events.value = _events.value.filter { it.uuid != id }
        persistEvents(_events.value)
        return fileDeleted || rec == null
    }

    suspend fun exportDecrypted(id: String, out: OutputStream): Boolean {
        val rec = _recordings.value.firstOrNull { it.id == id } ?: return false
        val temp = decryptToTemp(id) ?: return false
        return try {
            if (rec.checksumSha256.isNotBlank()) {
                val actual = sha256Hex(temp)
                if (!actual.equals(rec.checksumSha256, ignoreCase = true)) {
                    temp.delete()
                    return false
                }
            }
            FileInputStream(temp).use { input -> input.copyTo(out) }
            out.flush()
            true
        } catch (e: Exception) {
            false
        } finally {
            try { temp.delete() } catch (e: Exception) { }
        }
    }

    fun decryptToTemp(id: String): File? {
        val rec = _recordings.value.firstOrNull { it.id == id } ?: return null
        val enc = resolveRecordingFile(rec) ?: return null
        if (!enc.exists()) return null
        return try {
            storage.decryptToTemp(enc)
        } catch (e: Exception) {
            null
        }
    }

    fun resolveRecordingFile(rec: Recording): File? {
        val fromRelative = File(appContext.filesDir, rec.filePath)
        if (fromRelative.exists()) return fromRelative
        val byName = File(recordingsDir, File(rec.filePath).name)
        if (byName.exists()) return byName
        return fromRelative
    }

    /**
     * Encrypts a plaintext WAV temp file into recordings/<uuid>.enc,
     * computes SHA-256 over plaintext, persists metadata + event.
     */
    fun savePlainWav(
        plain: File,
        contactName: String?,
        direction: CallDirection,
        durationSec: Long,
        noiseEnabled: Boolean
    ): Recording? {
        return try {
            val checksum = sha256Hex(plain)
            val id = UUID.randomUUID().toString()
            val encrypted = File(recordingsDir, id + ".enc")
            storage.encryptFile(plain, encrypted)
            val rec = Recording(
                id = id,
                filePath = "recordings/" + id + ".enc",
                timestamp = System.currentTimeMillis(),
                direction = direction,
                contactName = contactName,
                durationMs = durationSec * 1000L,
                durationSec = durationSec,
                sizeBytes = encrypted.length(),
                checksumSha256 = checksum,
                state = RecordingState.COMPLETED,
                noiseReductionApplied = noiseEnabled,
                noiseReduced = noiseEnabled
            )
            val sorted = (_recordings.value.filter { it.id != id } + rec).sortedByDescending { it.timestamp }
            _recordings.value = sorted
            persistIndex(sorted)
            val event = RecordingEvent(
                uuid = id,
                timestamp = rec.timestamp,
                direction = direction,
                contactName = contactName?.ifBlank { "WhatsApp contact" } ?: "WhatsApp contact",
                status = RecordingStatus.STOPPED,
                filePath = encrypted.absolutePath,
                durationSeconds = durationSec,
                errorMessage = null
            )
            _events.value = (listOf(event) + _events.value.filter { it.uuid != id })
            persistEvents(_events.value)
            rec
        } catch (e: Exception) {
            null
        }
    }

    // ---------- Legacy API used by RecordingService / UI ----------

    fun addCompletedInternal(contactName: String, direction: CallDirection, encrypted: File, durationSec: Long) {
        val id = encrypted.nameWithoutExtension
        val rec = Recording(
            id = id,
            filePath = "recordings/" + encrypted.name,
            timestamp = System.currentTimeMillis(),
            direction = direction,
            contactName = contactName,
            durationMs = durationSec * 1000L,
            durationSec = durationSec,
            sizeBytes = encrypted.length(),
            checksumSha256 = "",
            state = RecordingState.COMPLETED,
            noiseReductionApplied = _settings.value.noiseReductionEnabled,
            noiseReduced = _settings.value.noiseReductionEnabled
        )
        val sorted = (_recordings.value.filter { it.id != id } + rec).sortedByDescending { it.timestamp }
        _recordings.value = sorted
        persistIndex(sorted)
        val event = RecordingEvent(
            uuid = id,
            timestamp = rec.timestamp,
            direction = direction,
            contactName = contactName.ifBlank { "WhatsApp contact" },
            status = RecordingStatus.STOPPED,
            filePath = encrypted.absolutePath,
            durationSeconds = durationSec,
            errorMessage = null
        )
        _events.value = (listOf(event) + _events.value.filter { it.uuid != id })
        persistEvents(_events.value)
    }

    fun addErrorInternal(contactName: String, direction: CallDirection, message: String) {
        val event = RecordingEvent(
            uuid = UUID.randomUUID().toString(),
            timestamp = System.currentTimeMillis(),
            direction = direction,
            contactName = contactName.ifBlank { "WhatsApp contact" },
            status = RecordingStatus.ERROR,
            filePath = null,
            durationSeconds = 0L,
            errorMessage = message
        )
        _events.value = listOf(event) + _events.value
        persistEvents(_events.value)
    }

    fun resolveEventFile(event: RecordingEvent): File? {
        val path = event.filePath
        if (!path.isNullOrBlank()) {
            val f = File(path)
            if (f.exists()) return f
        }
        val rec = _recordings.value.firstOrNull { it.id == event.uuid }
        if (rec != null) {
            val resolved = resolveRecordingFile(rec)
            if (resolved != null && resolved.exists()) return resolved
        }
        val byName = File(recordingsDir, event.uuid + ".enc")
        if (byName.exists()) return byName
        return null
    }

    fun deleteEventInternal(event: RecordingEvent) {
        val file = resolveEventFile(event)
        if (file != null && file.exists()) {
            try { file.delete() } catch (e: Exception) { }
        }
        _events.value = _events.value.filter { it.uuid != event.uuid }
        persistEvents(_events.value)
        _recordings.value = _recordings.value.filter { it.id != event.uuid }
        persistIndex(_recordings.value)
    }

    fun clearAllInternal() {
        val files = recordingsDir.listFiles { f -> f.extension == "enc" } ?: emptyArray()
        for (f in files) {
            try { f.delete() } catch (e: Exception) { }
        }
        _recordings.value = emptyList()
        _events.value = emptyList()
        persistIndex(emptyList())
        persistEvents(emptyList())
    }

    fun updateSettings(transform: (RecordingSettings) -> RecordingSettings) {
        val updated = transform(_settings.value)
        _settings.value = updated
        saveSettings(updated)
    }

    fun encryptedStorageInstance(): EncryptedStorage = storage

    // ---------- Persistence ----------

    private fun loadSettings(): RecordingSettings {
        val p = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return RecordingSettings(
            autoRecordEnabled = p.getBoolean(KEY_AUTO, true),
            noiseReductionEnabled = p.getBoolean(KEY_NOISE, true),
            consentGiven = p.getBoolean(KEY_CONSENT, false),
            exportToUserLocation = p.getBoolean(KEY_EXPORT, false),
            qualityLabel = p.getString(KEY_QUALITY, "High (44.1 kHz)") ?: "High (44.1 kHz)"
        )
    }

    private fun saveSettings(s: RecordingSettings) {
        prefs.edit()
            .putBoolean(KEY_AUTO, s.autoRecordEnabled)
            .putBoolean(KEY_NOISE, s.noiseReductionEnabled)
            .putBoolean(KEY_CONSENT, s.consentGiven)
            .putBoolean(KEY_EXPORT, s.exportToUserLocation)
            .putString(KEY_QUALITY, s.qualityLabel)
            .apply()
    }

    private fun loadAll() {
        try {
            if (indexFile.exists()) {
                val text = indexFile.readText()
                if (text.isNotBlank()) {
                    val root = JSONObject(text)
                    val arr = root.optJSONArray("recordings") ?: JSONArray()
                    val list = mutableListOf<Recording>()
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val dirName = o.optString("direction", CallDirection.UNKNOWN.name)
                        val dir = try { CallDirection.valueOf(dirName) } catch (e: Exception) { CallDirection.UNKNOWN }
                        val stateName = o.optString("state", RecordingState.COMPLETED.name)
                        val st = try { RecordingState.valueOf(stateName) } catch (e: Exception) { RecordingState.COMPLETED }
                        list.add(
                            Recording(
                                id = o.optString("id"),
                                filePath = o.optString("filePath"),
                                timestamp = o.optLong("timestamp"),
                                direction = dir,
                                contactName = o.optString("contactName").ifBlank { null },
                                durationMs = o.optLong("durationMs"),
                                durationSec = o.optLong("durationSec"),
                                sizeBytes = o.optLong("sizeBytes"),
                                checksumSha256 = o.optString("checksumSha256"),
                                state = st,
                                noiseReductionApplied = o.optBoolean("noiseReductionApplied"),
                                noiseReduced = o.optBoolean("noiseReduced")
                            )
                        )
                    }
                    _recordings.value = list.sortedByDescending { it.timestamp }
                }
            }
        } catch (e: Exception) {
            _recordings.value = emptyList()
        }
        try {
            if (eventsFile.exists()) {
                val text = eventsFile.readText()
                if (text.isNotBlank()) {
                    val arr = JSONArray(text)
                    val list = mutableListOf<RecordingEvent>()
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val dirName = o.optString("direction", CallDirection.INCOMING.name)
                        val dir = try { CallDirection.valueOf(dirName) } catch (e: Exception) { CallDirection.INCOMING }
                        val statusName = o.optString("status", RecordingStatus.IDLE.name)
                        val status = try { RecordingStatus.valueOf(statusName) } catch (e: Exception) { RecordingStatus.IDLE }
                        val fp = o.optString("filePath")
                        list.add(
                            RecordingEvent(
                                uuid = o.optString("uuid"),
                                timestamp = o.optLong("timestamp"),
                                direction = dir,
                                contactName = o.optString("contactName", "Unknown"),
                                status = status,
                                filePath = fp.ifBlank { null },
                                durationSeconds = o.optLong("durationSeconds"),
                                errorMessage = o.optString("errorMessage").ifBlank { null }
                            )
                        )
                    }
                    _events.value = list
                }
            }
        } catch (e: Exception) {
            _events.value = emptyList()
        }
        // Derive events from recordings if events file is empty (migration).
        if (_events.value.isEmpty() && _recordings.value.isNotEmpty()) {
            val derived = _recordings.value.map { rec ->
                val f = resolveRecordingFile(rec)
                RecordingEvent(
                    uuid = rec.id,
                    timestamp = rec.timestamp,
                    direction = if (rec.direction == CallDirection.UNKNOWN) CallDirection.INCOMING else rec.direction,
                    contactName = rec.contactName ?: "WhatsApp contact",
                    status = RecordingStatus.STOPPED,
                    filePath = f?.absolutePath,
                    durationSeconds = rec.effectiveDurationMs / 1000L,
                    errorMessage = null
                )
            }
            _events.value = derived
            persistEvents(derived)
        }
    }

    private fun persistIndex(list: List<Recording>) {
        try {
            if (!recordingsDir.exists()) recordingsDir.mkdirs()
            val arr = JSONArray()
            for (rec in list) {
                val o = JSONObject()
                o.put("id", rec.id)
                o.put("filePath", rec.filePath)
                o.put("timestamp", rec.timestamp)
                o.put("direction", rec.direction.name)
                o.put("contactName", rec.contactName ?: "")
                o.put("durationMs", rec.durationMs)
                o.put("durationSec", rec.durationSec)
                o.put("sizeBytes", rec.sizeBytes)
                o.put("checksumSha256", rec.checksumSha256)
                o.put("state", rec.state.name)
                o.put("noiseReductionApplied", rec.noiseReductionApplied)
                o.put("noiseReduced", rec.noiseReduced)
                arr.put(o)
            }
            val root = JSONObject()
            root.put("schemaVersion", 1)
            root.put("recordings", arr)
            val tmp = File(recordingsDir, "index.json.tmp")
            FileOutputStream(tmp).use { out ->
                out.write(root.toString().toByteArray(Charsets.UTF_8))
                out.flush()
            }
            val bak = File(recordingsDir, "index.json.bak")
            if (indexFile.exists()) {
                try { indexFile.copyTo(bak, overwrite = true) } catch (e: Exception) { }
            }
            if (!tmp.renameTo(indexFile)) {
                tmp.copyTo(indexFile, overwrite = true)
                tmp.delete()
            }
        } catch (e: Exception) {
            // Persistence is best-effort; in-memory state remains authoritative.
        }
    }

    private fun persistEvents(list: List<RecordingEvent>) {
        try {
            if (!recordingsDir.exists()) recordingsDir.mkdirs()
            val arr = JSONArray()
            for (ev in list) {
                val o = JSONObject()
                o.put("uuid", ev.uuid)
                o.put("timestamp", ev.timestamp)
                o.put("direction", ev.direction.name)
                o.put("contactName", ev.contactName)
                o.put("status", ev.status.name)
                o.put("filePath", ev.filePath ?: "")
                o.put("durationSeconds", ev.durationSeconds)
                o.put("errorMessage", ev.errorMessage ?: "")
                arr.put(o)
            }
            val tmp = File(recordingsDir, "events.json.tmp")
            FileOutputStream(tmp).use { out ->
                out.write(arr.toString().toByteArray(Charsets.UTF_8))
                out.flush()
            }
            if (!tmp.renameTo(eventsFile)) {
                tmp.copyTo(eventsFile, overwrite = true)
                tmp.delete()
            }
        } catch (e: Exception) {
            // best-effort
        }
    }

    private fun syncEventFromRecording(rec: Recording) {
        val f = resolveRecordingFile(rec)
        val event = RecordingEvent(
            uuid = rec.id,
            timestamp = rec.timestamp,
            direction = if (rec.direction == CallDirection.UNKNOWN) CallDirection.INCOMING else rec.direction,
            contactName = rec.contactName ?: "WhatsApp contact",
            status = if (rec.state == RecordingState.COMPLETED) RecordingStatus.STOPPED else RecordingStatus.ERROR,
            filePath = f?.absolutePath,
            durationSeconds = rec.effectiveDurationMs / 1000L,
            errorMessage = null
        )
        _events.value = (listOf(event) + _events.value.filter { it.uuid != rec.id })
        persistEvents(_events.value)
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        val bytes = digest.digest()
        val sb = StringBuilder()
        for (b in bytes) {
            sb.append(String.format("%02x", b))
        }
        return sb.toString()
    }

    companion object {
        private const val PREFS_NAME = "call_recording_prefs"
        private const val KEY_AUTO = "autoRecordEnabled"
        private const val KEY_NOISE = "noiseReductionEnabled"
        private const val KEY_CONSENT = "consentGiven"
        private const val KEY_EXPORT = "exportToUserLocation"
        private const val KEY_QUALITY = "qualityLabel"

        @Volatile private var instance: RecordingRepository? = null

        fun init(context: Context) {
            if (instance != null) return
            synchronized(this) {
                if (instance == null) {
                    instance = RecordingRepository(context.applicationContext)
                }
            }
        }

        fun get(): RecordingRepository {
            val existing = instance
            if (existing != null) return existing
            throw IllegalStateException("RecordingRepository.init() not called")
        }

        fun isInitialized(): Boolean = instance != null

        val events: StateFlow<List<RecordingEvent>>
            get() = get().eventsFlow

        val settings: StateFlow<RecordingSettings>
            get() = get().settingsFlow

        fun setConsentGiven(value: Boolean) {
            get().updateSettings { it.copy(consentGiven = value) }
        }

        fun setAutoRecordEnabled(value: Boolean) {
            get().updateSettings { it.copy(autoRecordEnabled = value) }
        }

        fun setNoiseReductionEnabled(value: Boolean) {
            get().updateSettings { it.copy(noiseReductionEnabled = value) }
        }

        fun setExportToUserLocation(value: Boolean) {
            get().updateSettings { it.copy(exportToUserLocation = value) }
        }

        fun setQualityLabel(value: String) {
            get().updateSettings { it.copy(qualityLabel = value) }
        }

        fun encryptedStorage(): EncryptedStorage = get().encryptedStorageInstance()

        fun encryptedFileFor(event: RecordingEvent): File? = get().resolveEventFile(event)

        fun deleteRecording(event: RecordingEvent) {
            get().deleteEventInternal(event)
        }

        fun clearAllRecordings() {
            get().clearAllInternal()
        }

        fun addErrorRecording(contactName: String, direction: CallDirection, message: String) {
            get().addErrorInternal(contactName, direction, message)
        }

        fun addCompletedRecording(contactName: String, direction: CallDirection, encrypted: File, durationSec: Long) {
            get().addCompletedInternal(contactName, direction, encrypted, durationSec)
        }
    }
}
