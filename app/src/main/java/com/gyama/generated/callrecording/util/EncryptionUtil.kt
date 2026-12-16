package com.gyama.generated.callrecording.util

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class EncryptionUtil {
    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore")
        ks.load(null)
        val existing = ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(false)
            .build()
        gen.init(spec)
        return gen.generateKey()
    }

    fun encryptStream(input: InputStream, output: OutputStream, aad: ByteArray) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        cipher.updateAAD(aad)
        output.write(cipher.iv)
        val buf = ByteArray(8192)
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            val out = cipher.update(buf, 0, n)
            if (out != null && out.isNotEmpty()) output.write(out)
        }
        val fin = cipher.doFinal()
        if (fin.isNotEmpty()) output.write(fin)
        output.flush()
    }

    fun decryptStream(input: InputStream, output: OutputStream, aad: ByteArray) {
        val iv = ByteArray(12)
        var read = 0
        while (read < 12) {
            val n = input.read(iv, read, 12 - read)
            if (n < 0) break
            read += n
        }
        require(read == 12) { "Invalid encrypted file" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        cipher.updateAAD(aad)
        val buf = ByteArray(8192)
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            val out = cipher.update(buf, 0, n)
            if (out != null && out.isNotEmpty()) output.write(out)
        }
        val fin = cipher.doFinal()
        if (fin.isNotEmpty()) output.write(fin)
        output.flush()
    }

    fun encrypt(data: ByteArray, aad: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        cipher.updateAAD(aad)
        return cipher.iv + cipher.doFinal(data)
    }

    fun decrypt(data: ByteArray, aad: ByteArray): ByteArray {
        require(data.size > 12) { "Ciphertext too short" }
        val iv = data.copyOfRange(0, 12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        cipher.updateAAD(aad)
        return cipher.doFinal(data, 12, data.size - 12)
    }

    companion object {
        const val KEY_ALIAS = "gyama_recording_key_v1"
    }
}
