package com.deniscerri.ytdl.ui.home

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class StudioFavoriteStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "favorites.v1"))

    // Serialize read-modify-write across recreated windows. Never replace a file
    // that couldn't be decrypted, even if Android invalidated the old key.
    suspend fun access(change: ((List<StudioFavorite>) -> List<StudioFavorite>)? = null) =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val current = read()
                if (change == null) current else change(current).also(::write)
            }
        }

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        check(create)
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build())
        return generator.generateKey()
    }

    private fun read(): List<StudioFavorite> {
        val data = try {
            file.readFully()
        } catch (error: java.io.FileNotFoundException) {
            if (file.baseFile.exists()) throw error
            return emptyList()
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, data, 0, IV_SIZE))
        val rows = JSONArray(cipher.doFinal(data, IV_SIZE, data.size - IV_SIZE).decodeToString())
        return List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            StudioFavorite(row.getString("target"), row.getString("name"), row.getLong("added"))
        }
    }

    private fun write(items: List<StudioFavorite>) {
        val rows = JSONArray()
        items.forEach {
            rows.put(JSONObject().put("target", it.target).put("name", it.name).put("added", it.added))
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        check(cipher.iv.size == IV_SIZE)
        val encrypted = cipher.doFinal(rows.toString().encodeToByteArray())
        val stream = file.startWrite()
        try {
            stream.write(cipher.iv)
            stream.write(encrypted)
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    }

    companion object {
        private val lock = Mutex()
        private const val ALIAS = "studio.favorites.v1"
        private const val IV_SIZE = 12
    }
}
