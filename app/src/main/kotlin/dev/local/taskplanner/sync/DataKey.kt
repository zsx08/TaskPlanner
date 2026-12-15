package dev.local.taskplanner.sync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

private const val format = "AES/GCM/NoPadding"
private const val alias = "planner-sync-key-v1"

internal fun encrypt(key: SecretKey, purpose: String, data: ByteArray): ByteArray {
    val cipher = Cipher.getInstance(format)
    cipher.init(Cipher.ENCRYPT_MODE, key)
    cipher.updateAAD(purpose.toByteArray())
    require(cipher.iv.size == 12)
    return cipher.iv + cipher.doFinal(data)
}

internal fun decrypt(key: SecretKey, purpose: String, data: ByteArray): ByteArray {
    require(data.size >= 28)
    val cipher = Cipher.getInstance(format)
    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12))
    cipher.updateAAD(purpose.toByteArray())
    return cipher.doFinal(data, 12, data.size - 12)
}

@OptIn(ExperimentalEncodingApi::class)
internal fun ByteArray.encoded(): String = Base64.UrlSafe.encode(this)
@OptIn(ExperimentalEncodingApi::class)
internal fun String.decoded(): ByteArray = Base64.UrlSafe.decode(trim().trimEnd('=').let { it.padEnd((it.length + 3) / 4 * 4, '=') })

internal class DataKey(private val key: SecretKey) {
    fun code() = key.encoded.encoded()
    fun lock(purpose: String, data: String) = encrypt(key, purpose, data.toByteArray()).encoded()
    fun unlock(purpose: String, data: String) = decrypt(key, purpose, data.decoded()).toString(Charsets.UTF_8)

    fun save(context: Context) {
        val wrapped = encrypt(deviceKey(), alias, key.encoded)
        check(context.getSharedPreferences("planner-sync", 0).edit().putString("wrapped", wrapped.encoded()).commit())
    }

    companion object {
        fun wrapLogin(value: String) = encrypt(deviceKey(), "nutstore-login-v1", value.toByteArray()).encoded()
        fun unwrapLogin(value: String) = decrypt(deviceKey(), "nutstore-login-v1", value.decoded()).toString(Charsets.UTF_8)

        fun generate() = DataKey(SecretKeySpec(ByteArray(32).also { SecureRandom().nextBytes(it) }, "AES"))
        fun fromCode(value: String): DataKey {
            val bytes = value.trim().decoded()
            require(bytes.size == 32)
            return DataKey(SecretKeySpec(bytes, "AES"))
        }
        fun load(context: Context): DataKey? {
            val wrapped = context.getSharedPreferences("planner-sync", 0).getString("wrapped", null) ?: return null
            return DataKey(SecretKeySpec(decrypt(deviceKey(), alias, wrapped.decoded()), "AES"))
        }
        @Synchronized
        private fun deviceKey(): SecretKey {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (store.getKey(alias, null) as? SecretKey)?.let { return it }
            val generator = KeyGenerator.getInstance("AES", "AndroidKeyStore")
            generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            return generator.generateKey()
        }
    }
}
