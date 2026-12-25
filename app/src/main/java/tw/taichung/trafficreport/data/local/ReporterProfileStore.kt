package tw.taichung.trafficreport.data.local

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import tw.taichung.trafficreport.data.model.ReporterProfile
import java.io.IOException
import java.security.GeneralSecurityException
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

    private val cryptoMutex = Mutex()
    private val encryptedBlobKey = stringPreferencesKey("encrypted_pii_blob")
    private val trimPaddingKey = intPreferencesKey("default_trim_padding_sec")
    private val targetVideoMbKey = intPreferencesKey("target_max_video_mb")

    val profileFlow: Flow<ReporterProfile> = context.profileDataStore.data
        .catch { ex ->
            if (ex is IOException) emit(emptyPreferences()) else throw ex
        }
        .map { prefs ->
            val blob = prefs[encryptedBlobKey]
            val decrypted = if (!blob.isNullOrBlank()) {
                withContext(Dispatchers.IO) {
                    cryptoMutex.withLock { decryptString(blob) }
                }
            } else {
                null
            }
            val json = runCatching { if (decrypted != null) JSONObject(decrypted) else null }.getOrNull()
            ReporterProfile(
                fullName = json?.optString("fullName", "").orEmpty(),
                nationalId = json?.optString("nationalId", "").orEmpty(),
                phone = json?.optString("phone", "").orEmpty(),
                email = json?.optString("email", "").orEmpty(),
                address = json?.optString("address", "").orEmpty(),
                defaultTrimPaddingSeconds = (prefs[trimPaddingKey] ?: 10).coerceIn(5, 30),
                targetMaxVideoSizeMb = (prefs[targetVideoMbKey] ?: 45).coerceIn(20, 85)
            )
        }

    suspend fun getProfileOnce(): ReporterProfile = profileFlow.first()

    suspend fun saveProfile(profile: ReporterProfile, overwritePii: Boolean = true) =
        withContext(Dispatchers.IO) {
            val encrypted = if (overwritePii) {
                val json = JSONObject().apply {
                    put("fullName", profile.fullName.trim())
                    put("nationalId", profile.nationalId.trim().uppercase())
                    put("phone", profile.phone.trim())
                    put("email", profile.email.trim())
                    put("address", profile.address.trim())
                }
                cryptoMutex.withLock { encryptStringWithRecovery(json.toString()) }
            } else {
                null
            }

            context.profileDataStore.edit { prefs ->
                if (encrypted != null) {
                    prefs[encryptedBlobKey] = encrypted
                }
                prefs[trimPaddingKey] = profile.defaultTrimPaddingSeconds.coerceIn(5, 30)
                prefs[targetVideoMbKey] = profile.targetMaxVideoSizeMb.coerceIn(20, 85)
            }
        }

    suspend fun clearPersonalInfo() = withContext(Dispatchers.IO) {
        context.profileDataStore.edit { prefs ->
            prefs.remove(encryptedBlobKey)
        }
    }

    private fun getOrCreateKey(forceRegenerate: Boolean = false): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (forceRegenerate && keyStore.containsAlias(KEY_ALIAS)) {
            runCatching { keyStore.deleteEntry(KEY_ALIAS) }
        }
        if (!forceRegenerate) {
            val existing = runCatching { keyStore.getKey(KEY_ALIAS, null) as? SecretKey }.getOrNull()
            if (existing != null) return existing
        }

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

    private fun encryptStringWithRecovery(plainText: String): String {
        return try {
            encryptInternal(plainText, getOrCreateKey(forceRegenerate = false))
        } catch (_: KeyPermanentlyInvalidatedException) {
            encryptInternal(plainText, getOrCreateKey(forceRegenerate = true))
        } catch (_: GeneralSecurityException) {
            encryptInternal(plainText, getOrCreateKey(forceRegenerate = true))
        }
    }

    private fun encryptInternal(plainText: String, key: SecretKey): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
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
            if (combined.size < 1 + GCM_IV_LENGTH + GCM_TAG_BYTES) return null
            val ivLen = combined[0].toInt() and 0xFF
            if (ivLen != GCM_IV_LENGTH || combined.size < 1 + ivLen + GCM_TAG_BYTES) return null
            val iv = combined.copyOfRange(1, 1 + ivLen)
            val cipherBytes = combined.copyOfRange(1 + ivLen, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(forceRegenerate = false), GCMParameterSpec(128, iv))
            String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
        }.getOrNull()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "taichung_traffic_report_pii_aes256"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH = 12
        private const val GCM_TAG_BYTES = 16
    }
}
