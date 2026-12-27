package io.github.kenb4u.lockwidget

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** 登録したロック。addressType は BLE の接続に要る */
class RegisteredLock(val name: String, val mac: String, val addressType: Int, val key: CommunicationKey)

/** 登録したロックを、端末の外に取り出せない鍵（Android Keystore）で暗号化して保存する */
class LockStore(context: Context) {
    private val preferences = context.getSharedPreferences("lock", Context.MODE_PRIVATE)

    fun load(): RegisteredLock? {
        val stored = preferences.getString(ENTRY, null) ?: return null
        val bytes = Base64.decode(stored, Base64.NO_WRAP)
        val plain = Cipher.getInstance(TRANSFORMATION).run {
            init(Cipher.DECRYPT_MODE, storeKey(), GCMParameterSpec(TAG_BITS, bytes, 0, IV_LENGTH))
            doFinal(bytes, IV_LENGTH, bytes.size - IV_LENGTH)
        }
        val json = JSONObject(plain.decodeToString())
        return RegisteredLock(
            name = json.getString("name"),
            mac = json.getString("mac"),
            addressType = json.getInt("addressType"),
            key = CommunicationKey(json.getInt("keyId").toByte(), json.getString("key").hexToByteArray()),
        )
    }

    fun save(lock: RegisteredLock) {
        val json = JSONObject()
            .put("name", lock.name)
            .put("mac", lock.mac)
            .put("addressType", lock.addressType)
            .put("keyId", lock.key.keyId.toInt())
            .put("key", lock.key.key.toHexString())
        val sealed = Cipher.getInstance(TRANSFORMATION).run {
            init(Cipher.ENCRYPT_MODE, storeKey())
            iv + doFinal(json.toString().toByteArray())
        }
        preferences.edit().putString(ENTRY, Base64.encodeToString(sealed, Base64.NO_WRAP)).apply()
    }

    fun clear() = preferences.edit().remove(ENTRY).apply()

    private fun storeKey(): SecretKey {
        val keyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (keyStore.getKey(ALIAS, null) as SecretKey?)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).run {
            init(spec)
            generateKey()
        }
    }

    private companion object {
        const val ENTRY = "registered"
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "lock"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_LENGTH = 12
        const val TAG_BITS = 128
    }
}
