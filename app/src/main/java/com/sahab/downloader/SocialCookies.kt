package com.sahab.downloader

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class SocialSessionUnavailable(message: String) : IOException(message)

internal class SocialCookies(context: Context) {
    private val app = context.applicationContext
    private val privateDirectory = File(app.noBackupFilesDir, "social-sessions")
    private val transientDirectory = File(app.cacheDir, "social-session-files")

    init {
        synchronized(lock) {
            if (!cleanedOnStart) {
                transientDirectory.listFiles { file -> file.name.startsWith("session-") && file.name.endsWith(".txt") }
                    ?.forEach(File::delete)
                cleanedOnStart = true
            }
        }
    }

    fun sessionId(platform: SocialCookiePlatform): String? = synchronized(lock) {
        runCatching {
            file(platform).openRead().use { readHeader(DataInputStream(it)) }
        }.getOrNull()
    }

    fun importSession(platform: SocialCookiePlatform, uri: Uri): Int {
        require(uri.scheme == "content") { "Choose the cookie file with Android's file picker." }
        val input = try {
            app.contentResolver.openInputStream(uri)
        } catch (_: Exception) {
            null
        } ?: throw SocialSessionUnavailable("Could not open the selected cookie file.")
        val parsed = try {
            input.use { SocialCookieFile.read(it, platform) }
        } catch (error: SocialCookieFile.Invalid) {
            throw SocialSessionUnavailable(error.message.orEmpty())
        } catch (_: Exception) {
            throw SocialSessionUnavailable("Could not read the selected cookie file.")
        }
        val plaintext = parsed.text.toByteArray(Charsets.UTF_8)
        try {
            synchronized(lock) { write(platform, UUID.randomUUID().toString(), plaintext) }
        } catch (_: Exception) {
            throw SocialSessionUnavailable("Could not save the browser session securely.")
        } finally {
            plaintext.fill(0)
        }
        return parsed.count
    }

    fun removeSession(platform: SocialCookiePlatform) = synchronized(lock) {
        val target = file(platform)
        try {
            target.delete()
            val base = target.baseFile
            check(listOf(base, File(base.path + ".new"), File(base.path + ".bak")).none(File::exists))
        } catch (_: Exception) {
            throw SocialSessionUnavailable("Could not remove the saved browser session.")
        }
    }

    fun <T> withSessionFile(platform: SocialCookiePlatform, sessionId: String, action: (File) -> T): T {
        val cookieFile = synchronized(lock) { createTransientFile(platform, sessionId) }
        return try {
            action(cookieFile)
        } finally {
            cookieFile.delete()
        }
    }

    private fun createTransientFile(platform: SocialCookiePlatform, sessionId: String): File {
        val plaintext = try {
            read(platform, sessionId)
        } catch (_: Exception) {
            throw SocialSessionUnavailable("The selected ${platform.label} session is no longer available. Choose it again in Social.")
        }
        val parsed = try {
            SocialCookieFile.read(ByteArrayInputStream(plaintext), platform)
        } catch (_: Exception) {
            throw SocialSessionUnavailable("The selected ${platform.label} session has expired. Import a new cookie file.")
        } finally {
            plaintext.fill(0)
        }
        var temporary: File? = null
        try {
            check(transientDirectory.isDirectory || transientDirectory.mkdirs())
            temporary = File.createTempFile("session-", ".txt", transientDirectory)
            temporary.writeText(parsed.text, Charsets.UTF_8)
            return temporary
        } catch (_: Exception) {
            temporary?.delete()
            throw SocialSessionUnavailable("Could not prepare the selected browser session.")
        }
    }

    private fun write(platform: SocialCookiePlatform, id: String, plaintext: ByteArray) {
        check(privateDirectory.isDirectory || privateDirectory.mkdirs())
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, key(create = true))
            updateAAD(aad(platform, id))
        }
        val encrypted = cipher.doFinal(plaintext)
        val target = file(platform)
        val stream = target.startWrite()
        try {
            val data = DataOutputStream(stream)
            data.writeInt(FORMAT)
            data.write(id.toByteArray(Charsets.US_ASCII))
            val iv = cipher.iv
            check(iv.size == IV_BYTES)
            data.write(iv)
            data.writeInt(encrypted.size)
            data.write(encrypted)
            data.flush()
            target.finishWrite(stream)
        } catch (error: Exception) {
            target.failWrite(stream)
            throw error
        }
    }

    private fun read(platform: SocialCookiePlatform, expectedId: String): ByteArray = file(platform).openRead().use { stream ->
        val input = DataInputStream(stream)
        val id = readHeader(input)
        require(id == expectedId)
        val iv = ByteArray(IV_BYTES).also(input::readFully)
        val length = input.readInt()
        require(length in 16..SocialCookieFile.MAX_FILE_BYTES + 1024)
        val encrypted = ByteArray(length).also(input::readFully)
        require(input.read() == -1)
        Cipher.getInstance(TRANSFORMATION).run {
            init(Cipher.DECRYPT_MODE, key(create = false), GCMParameterSpec(128, iv))
            updateAAD(aad(platform, id))
            doFinal(encrypted)
        }
    }

    private fun readHeader(input: DataInputStream): String {
        require(input.readInt() == FORMAT)
        return ByteArray(ID_BYTES).also(input::readFully).toString(Charsets.US_ASCII).also { require(isSessionId(it)) }
    }

    private fun file(platform: SocialCookiePlatform) = AtomicFile(File(privateDirectory, "${platform.name.lowercase(Locale.ROOT)}.bin"))

    private fun key(create: Boolean): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        check(create)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            generateKey()
        }
    }

    private fun aad(platform: SocialCookiePlatform, id: String) = "Tellawy:$FORMAT:${platform.name}:$id".toByteArray(Charsets.US_ASCII)

    companion object {
        private const val KEY_ALIAS = "tellawy.social.cookies.v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val FORMAT = 1
        private const val IV_BYTES = 12
        private const val ID_BYTES = 36
        private val idPattern = Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")
        private val lock = Any()
        private var cleanedOnStart = false

        fun isSessionId(value: String): Boolean = idPattern.matches(value)
    }
}
