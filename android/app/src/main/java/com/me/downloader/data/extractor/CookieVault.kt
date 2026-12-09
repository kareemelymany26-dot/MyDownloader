package com.me.downloader.data.extractor

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Stores user-imported Netscape cookies encrypted with an Android Keystore AES-GCM key. */
object CookieVault {
    private const val KEY_ALIAS = "mydownloader.youtube.cookies.v1"
    private const val FILE_NAME = "youtube-cookies.enc"
    private const val TEMP_NAME = "youtube-cookies.txt"
    private const val MAX_BYTES = 2 * 1024 * 1024

    fun hasCookies(context: Context): Boolean = File(context.filesDir, FILE_NAME).exists()

    @Synchronized
    fun importCookies(context: Context, uri: Uri): Int {
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                require(total <= MAX_BYTES) { "Cookie file is larger than 2 MB" }
                out.write(buffer, 0, count)
            }
            out.toByteArray()
        } ?: error("Cannot read the selected file")
        return storeCookies(context, bytes)
    }

    /** Stores cookies already in Netscape text format (used by the in-app YouTube sign-in). */
    fun importCookieText(context: Context, text: String): Int =
        storeCookies(context, text.toByteArray(Charsets.UTF_8))

    @Synchronized
    private fun storeCookies(context: Context, bytes: ByteArray): Int {

        val content = bytes.toString(Charsets.UTF_8)
        require(content.startsWith("# Netscape HTTP Cookie File") || content.startsWith("# HTTP Cookie File")) {
            "Invalid cookies.txt format. Expected a Netscape cookie file."
        }
        require(content.lineSequence().any { line ->
            !line.startsWith('#') && line.split('\t').size >= 7 &&
                (line.contains("youtube.com", ignoreCase = true) || line.contains("google.com", ignoreCase = true))
        }) { "No YouTube or Google cookies were found in this file." }

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(bytes)
        val target = File(context.filesDir, FILE_NAME)
        target.outputStream().buffered().use { stream ->
            stream.write(cipher.iv.size)
            stream.write(cipher.iv)
            stream.write(encrypted)
        }
        return content.lineSequence().count { it.isNotBlank() && !it.startsWith('#') }
    }

    @Synchronized
    fun decryptedFile(context: Context): File? {
        val source = File(context.filesDir, FILE_NAME)
        if (!source.exists()) return null
        val packed = source.readBytes()
        require(packed.isNotEmpty()) { "Stored cookie file is empty" }
        val ivLength = packed[0].toInt() and 0xff
        require(ivLength in 12..16 && packed.size > 1 + ivLength) { "Stored cookie data is damaged" }
        val iv = packed.copyOfRange(1, 1 + ivLength)
        val encrypted = packed.copyOfRange(1 + ivLength, packed.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        val plain = cipher.doFinal(encrypted)
        return File(context.cacheDir, TEMP_NAME).also { file -> file.writeBytes(plain) }
    }

    fun clearPlaintextCache(context: Context) {
        File(context.cacheDir, TEMP_NAME).delete()
    }

    @Synchronized
    fun remove(context: Context) {
        File(context.filesDir, FILE_NAME).delete()
        File(context.cacheDir, TEMP_NAME).delete()
    }

    private fun getOrCreateKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }
}
