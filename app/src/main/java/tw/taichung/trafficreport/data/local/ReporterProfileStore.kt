package tw.taichung.trafficreport.data.local

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONObject
import tw.taichung.trafficreport.data.model.ReporterProfile
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.profileDataStore: DataStore<Preferences> by preferencesDataStore(name = "reporter_profile_secure")

/**
 * Stores sensitive reporter PII (real name, Taiwan National ID, phone, email, address)
 * encrypted on-device with an Android Keystore AES-256-GCM hardware-backed key.
 */
class ReporterProfileStore(private val context: Context) {

    private val encryptedBlobKey = stringPreferencesKey("encrypted_pii_blob")
    private val trimPaddingKey = intPreferencesKey("default_trim_padding_sec")
    private val targetVideoMbKey = intPreferencesKey("target_max_video_mb")

    val profileFlow: Flow<ReporterProfile> = context.profileDataStore.data.map { prefs ->
        val decrypted = prefs[encryptedBlobKey]?.let { decryptString(it) }
        val json = runCatching { if (decrypted != null) JSONObject(decrypted) else null }.getOrNull()
        ReporterProfile(
            fullName = json?.optString("fullName", "").orEmpty(),
            nationalId = json?.optString("nationalId", "").orEmpty(),
            phone = json?.optString("phone", "").orEmpty(),
            email = json?.optString("email", "").orEmpty(),
            address = json?.optString("address", "").orEmpty(),
            defaultTrimPaddingSeconds = prefs[trimPaddingKey] ?: 10,
            targetMaxVideoSizeMb = prefs[targetVideoMbKey] ?: 45
        )
    }

    suspend fun getProfileOnce(): ReporterProfile = profileFlow.first()

    suspend fun saveProfile(profile: ReporterProfile) {
        val json = JSONObject().apply {
            put("fullName", profile.fullName.trim())
            put("nationalId", profile.nationalId.trim().uppercase())
            put("phone", profile.phone.trim())
            put("email", profile.email.trim())
            put("address", profile.address.trim())
        }
        val encrypted = encryptString(json.toString())
        context.profileDataStore.edit { prefs ->
            prefs[encryptedBlobKey] = encrypted
            prefs[trimPaddingKey] = profile.defaultTrimPaddingSeconds.coerceIn(3, 60)
            prefs[targetVideoMbKey] = profile.targetMaxVideoSizeMb.coerceIn(15, 85)
        }
    }

    suspend fun clearPersonalInfo() {
        context.profileDataStore.edit { prefs ->
            prefs.remove(encryptedBlobKey)
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGen.init(spec)
        return keyGen.generateKey()
    }

    private fun encryptString(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(1 + iv.size + cipherBytes.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(cipherBytes, 0, combined, 1 + iv.size, cipherBytes.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decryptString(encoded: String): String? {
        return runCatching {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size < 14) return null
            val ivLen = combined[0].toInt() and 0xFF
            if (combined.size <= 1 + ivLen) return null
            val iv = combined.copyOfRange(1, 1 + ivLen)
            val cipherBytes = combined.copyOfRange(1 + ivLen, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
        }.getOrNull()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "taichung_traffic_report_pii_aes256"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
