package com.gyama.generated.callrecording.engine

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-256-GCM encrypted local storage for recordings.
 * Key is generated in Android Keystore and never leaves secure hardware.
 * Files are stored as: [12-byte IV][ciphertext] in app-private storage.
 */
class EncryptedStorage(private val context: Context) {

    private val keyAlias = "call_recording_aes_key"
    private val transformation = "AES/GCM/NoPadding"
    private val ivLength = 12
    private val tagBits = 128

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore")
        keyStore.load(null)
        val existing = keyStore.getEntry(keyAlias, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    fun recordingsDir(): File {
        val dir = File(context.filesDir, "recordings")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun newEncryptedFile(contactName: String): File {
        val safe = contactName.replace(Regex("[^A-Za-z0-9_-]"), "_").take(24).ifBlank { "call" }
        val name = "${safe}_${System.currentTimeMillis()}.enc"
        return File(recordingsDir(), name)
    }

    fun encryptFile(plain: File, encrypted: File) {
        val cipher = Cipher.getInstance(transformation)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        FileOutputStream(encrypted).use { out ->
            out.write(iv)
            FileInputStream(plain).use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    val chunk = cipher.update(buffer, 0, read)
                    if (chunk != null && chunk.isNotEmpty()) out.write(chunk)
                }
                val finalBytes = cipher.doFinal()
                if (finalBytes.isNotEmpty()) out.write(finalBytes)
            }
        }
    }

    fun decryptToTemp(encrypted: File): File {
        val temp = File(context.cacheDir, "playback_${encrypted.nameWithoutExtension}.wav")
        val cipher = Cipher.getInstance(transformation)
        FileInputStream(encrypted).use { input ->
            val iv = ByteArray(ivLength)
            val readIv = input.read(iv)
            require(readIv == ivLength) { "Corrupt encrypted recording" }
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(tagBits, iv))
            FileOutputStream(temp).use { out ->
                val buffer = ByteArray(8192)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    val chunk = cipher.update(buffer, 0, read)
                    if (chunk != null && chunk.isNotEmpty()) out.write(chunk)
                }
                val finalBytes = cipher.doFinal()
                if (finalBytes.isNotEmpty()) out.write(finalBytes)
            }
        }
        return temp
    }

    fun listEncryptedFiles(): List<File> {
        return recordingsDir().listFiles { f -> f.extension == "enc" }?.sortedByDescending { it.lastModified() } ?: emptyList()
    }

    fun delete(file: File): Boolean = if (file.exists()) file.delete() else false
}
