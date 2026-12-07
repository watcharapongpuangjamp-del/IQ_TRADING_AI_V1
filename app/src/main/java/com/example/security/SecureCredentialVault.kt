package com.example.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.IntegrationSettings
import com.example.model.PracticeConnectionMode
import com.example.model.PracticeSessionState
import com.example.model.SavedCredentialSummary
import com.example.model.SecurityVaultPreferences
import com.example.model.UnlockedCredentialSecret
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.integrationDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "iq_trading_integration_prefs"
)

/**
 * Hardware-backed AES-256-GCM credential vault using AndroidKeyStore.
 * Encrypts Telegram Bot Token, FastAPI Bearer Token, IQ Option SSID, and Practice Account session credentials
 * locally on-device (excluded from Auto-Backup).
 */
class SecureCredentialVault(context: Context) {

    private val appContext = context.applicationContext
    private val encryptedPrefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val volatileFallbackSecrets = mutableMapOf<String, String>()

    private object Keys {
        val BACKEND_BASE_URL = stringPreferencesKey("backend_base_url")
        val BACKEND_WS_URL = stringPreferencesKey("backend_ws_url")
        val TELEGRAM_CHAT_ID = stringPreferencesKey("telegram_chat_id")
        val NOTIFY_SIGNAL = booleanPreferencesKey("notify_signal")
        val NOTIFY_TRADE = booleanPreferencesKey("notify_trade")
        val NOTIFY_RISK = booleanPreferencesKey("notify_risk")
        val NOTIFY_DAILY = booleanPreferencesKey("notify_daily")
        val NOTIFY_LOCAL = booleanPreferencesKey("notify_local")
        val HAS_BACKEND_TOKEN = booleanPreferencesKey("has_backend_token")
        val HAS_TELEGRAM_TOKEN = booleanPreferencesKey("has_telegram_token")

        val PRACTICE_AUTHENTICATED = booleanPreferencesKey("practice_authenticated")
        val PRACTICE_REMEMBER = booleanPreferencesKey("practice_remember")
        val PRACTICE_MODE = stringPreferencesKey("practice_mode")
        val PRACTICE_DISPLAY_NAME = stringPreferencesKey("practice_display_name")
        val PRACTICE_SESSION_ID = stringPreferencesKey("practice_session_id")
        val PRACTICE_CONNECTOR_NAME = stringPreferencesKey("practice_connector_name")
        val PRACTICE_BALANCE = doublePreferencesKey("practice_balance")
        val PRACTICE_BALANCE_ID = longPreferencesKey("practice_balance_id")
        val PRACTICE_CURRENCY = stringPreferencesKey("practice_currency")
        val PRACTICE_STATUS_DETAIL = stringPreferencesKey("practice_status_detail")
        val SELECTED_ML_MODEL_ID = stringPreferencesKey("selected_ml_model_id")
        val BIOMETRIC_APP_LOCK = booleanPreferencesKey("security_biometric_app_lock")
        val BIOMETRIC_AUTOFILL = booleanPreferencesKey("security_biometric_autofill")
        val BLOCK_LIVE_ON_ROOT = booleanPreferencesKey("security_block_live_on_root")
        val WARN_ON_DEV_MODE = booleanPreferencesKey("security_warn_on_dev_mode")
        val REQUIRE_HW_CRYPTO_BIO = booleanPreferencesKey("security_require_hw_crypto_bio")
        val PLAY_INTEGRITY_PROJECT_NUM = stringPreferencesKey("security_play_integrity_project")
        val CREDENTIALS_UPDATED_AT = longPreferencesKey("security_credentials_updated_at")
    }

    val settingsFlow: Flow<IntegrationSettings> = appContext.integrationDataStore.data.map { prefs ->
        IntegrationSettings(
            backendBaseUrl = prefs[Keys.BACKEND_BASE_URL].orEmpty(),
            backendWsUrl = prefs[Keys.BACKEND_WS_URL].orEmpty(),
            telegramChatId = prefs[Keys.TELEGRAM_CHAT_ID].orEmpty(),
            notifyOnSignal = prefs[Keys.NOTIFY_SIGNAL] ?: true,
            notifyOnTradeResult = prefs[Keys.NOTIFY_TRADE] ?: true,
            notifyOnRiskStop = prefs[Keys.NOTIFY_RISK] ?: true,
            notifyDailySummary = prefs[Keys.NOTIFY_DAILY] ?: true,
            enableLocalNotifications = prefs[Keys.NOTIFY_LOCAL] ?: true,
            hasBackendToken = prefs[Keys.HAS_BACKEND_TOKEN] ?: !getBackendToken().isNullOrBlank(),
            hasTelegramToken = prefs[Keys.HAS_TELEGRAM_TOKEN] ?: !getTelegramBotToken().isNullOrBlank()
        )
    }

    val practiceSessionFlow: Flow<PracticeSessionState> = appContext.integrationDataStore.data.map { prefs ->
        val savedEmail = getPracticeEmail().orEmpty()
        val hasPassword = !getPracticePassword().isNullOrBlank()
        val remember = prefs[Keys.PRACTICE_REMEMBER] ?: true
        val persistedAuth = prefs[Keys.PRACTICE_AUTHENTICATED] ?: false
        val mode = PracticeConnectionMode.safeValueOf(prefs[Keys.PRACTICE_MODE])
        val balId = prefs[Keys.PRACTICE_BALANCE_ID]?.takeIf { it > 0L }
        PracticeSessionState(
            isAuthenticated = persistedAuth && remember,
            email = savedEmail,
            emailMasked = maskEmail(savedEmail),
            displayName = prefs[Keys.PRACTICE_DISPLAY_NAME].orEmpty().ifBlank { "Practice Trader" },
            accountType = "PRACTICE",
            connectionMode = mode,
            connected = persistedAuth && remember && mode == PracticeConnectionMode.STANDALONE_ON_DEVICE,
            connectorName = prefs[Keys.PRACTICE_CONNECTOR_NAME].orEmpty().ifBlank {
                when (mode) {
                    PracticeConnectionMode.IQ_OPTION_DIRECT -> "IQ Option Practice (Real)"
                    PracticeConnectionMode.HYBRID_BACKEND -> "IQ Option Broker (PRACTICE)"
                    PracticeConnectionMode.STANDALONE_ON_DEVICE -> "Local On-Device Practice"
                }
            },
            practiceBalance = prefs[Keys.PRACTICE_BALANCE] ?: 10000.0,
            practiceBalanceId = balId,
            currency = prefs[Keys.PRACTICE_CURRENCY].orEmpty().ifBlank { "USD" },
            rememberSession = remember,
            statusDetail = prefs[Keys.PRACTICE_STATUS_DETAIL].orEmpty().ifBlank {
                if (persistedAuth && remember) "เชื่อมต่อบัญชี Practice พร้อมทดสอบ"
                else "กรุณาลงชื่อเข้าใช้บัญชี IQ Option Practice เพื่อเริ่มทดสอบการเทรด"
            },
            sessionId = prefs[Keys.PRACTICE_SESSION_ID].orEmpty(),
            hasSavedCredentials = savedEmail.isNotBlank() && hasPassword,
            isRealBrokerSession = persistedAuth && remember && mode != PracticeConnectionMode.STANDALONE_ON_DEVICE
        )
    }

    val selectedMlModelIdFlow: Flow<String> = appContext.integrationDataStore.data.map { prefs ->
        prefs[Keys.SELECTED_ML_MODEL_ID].orEmpty().ifBlank { DEFAULT_LOCAL_MODEL_ID }
    }

    val securityPrefsFlow: Flow<SecurityVaultPreferences> = appContext.integrationDataStore.data.map { prefs ->
        SecurityVaultPreferences(
            biometricAppLockEnabled = prefs[Keys.BIOMETRIC_APP_LOCK] ?: false,
            biometricAutofillEnabled = prefs[Keys.BIOMETRIC_AUTOFILL] ?: true,
            blockLiveOnRootedDevice = prefs[Keys.BLOCK_LIVE_ON_ROOT] ?: true,
            warnOnDeveloperMode = prefs[Keys.WARN_ON_DEV_MODE] ?: true,
            requireHardwareCryptoBiometric = prefs[Keys.REQUIRE_HW_CRYPTO_BIO] ?: false,
            playIntegrityCloudProjectNumber = prefs[Keys.PLAY_INTEGRITY_PROJECT_NUM].orEmpty()
        )
    }

    val savedCredentialsFlow: Flow<List<SavedCredentialSummary>> = appContext.integrationDataStore.data.map { prefs ->
        // Reference revision timestamp so Flow re-emits after vault writes
        prefs[Keys.CREDENTIALS_UPDATED_AT]
        loadSavedCredentialSummaries()
    }

    suspend fun saveSelectedMlModelId(modelId: String) {
        val clean = modelId.trim().ifBlank { DEFAULT_LOCAL_MODEL_ID }
        appContext.integrationDataStore.edit { prefs ->
            prefs[Keys.SELECTED_ML_MODEL_ID] = clean
        }
    }

    suspend fun saveSecurityVaultPreferences(preferences: SecurityVaultPreferences) {
        appContext.integrationDataStore.edit { prefs ->
            prefs[Keys.BIOMETRIC_APP_LOCK] = preferences.biometricAppLockEnabled
            prefs[Keys.BIOMETRIC_AUTOFILL] = preferences.biometricAutofillEnabled
            prefs[Keys.BLOCK_LIVE_ON_ROOT] = preferences.blockLiveOnRootedDevice
            prefs[Keys.WARN_ON_DEV_MODE] = preferences.warnOnDeveloperMode
            prefs[Keys.REQUIRE_HW_CRYPTO_BIO] = preferences.requireHardwareCryptoBiometric
            prefs[Keys.PLAY_INTEGRITY_PROJECT_NUM] = preferences.playIntegrityCloudProjectNumber.trim()
        }
    }

    suspend fun saveCredentialEntry(
        label: String,
        username: String,
        password: String,
        connectionMode: PracticeConnectionMode = PracticeConnectionMode.IQ_OPTION_DIRECT,
        existingId: String? = null
    ): SavedCredentialSummary {
        val cleanUsername = username.trim()
        val cleanLabel = label.trim().ifBlank { cleanUsername }
        require(cleanUsername.isNotEmpty() && password.isNotEmpty()) {
            "ชื่อผู้ใช้และรหัสผ่านต้องไม่ว่าง"
        }
        val entries = readEncryptedCredentialObjects().toMutableList()
        val now = System.currentTimeMillis()
        val matchIdx = entries.indexOfFirst { obj ->
            (existingId != null && obj.optString("id") == existingId) ||
                (obj.optString("username").equals(cleanUsername, ignoreCase = true) &&
                    obj.optString("mode") == connectionMode.name)
        }
        val entryId = if (matchIdx >= 0) {
            entries[matchIdx].optString("id").ifBlank { UUID.randomUUID().toString() }
        } else {
            existingId ?: UUID.randomUUID().toString()
        }
        val newJson = JSONObject().apply {
            put("id", entryId)
            put("label", cleanLabel)
            put("username", cleanUsername)
            put("password", password)
            put("mode", connectionMode.name)
            put("updatedAtMillis", now)
        }
        if (matchIdx >= 0) {
            entries[matchIdx] = newJson
        } else {
            entries.add(0, newJson)
        }
        persistEncryptedCredentialObjects(entries)
        appContext.integrationDataStore.edit { prefs ->
            prefs[Keys.CREDENTIALS_UPDATED_AT] = now
        }
        return SavedCredentialSummary(
            id = entryId,
            label = cleanLabel,
            username = cleanUsername,
            usernameMasked = maskUsername(cleanUsername),
            connectionMode = connectionMode,
            updatedAtMillis = now
        )
    }

    fun loadSavedCredentialSummaries(): List<SavedCredentialSummary> {
        return readEncryptedCredentialObjects().mapNotNull { obj ->
            val id = obj.optString("id")
            val username = obj.optString("username")
            if (id.isBlank() || username.isBlank()) return@mapNotNull null
            val mode = PracticeConnectionMode.safeValueOf(obj.optString("mode"))
            val label = obj.optString("label").ifBlank { username }
            val updated = obj.optLong("updatedAtMillis", 0L)
            SavedCredentialSummary(
                id = id,
                label = label,
                username = username,
                usernameMasked = maskUsername(username),
                connectionMode = mode,
                updatedAtMillis = updated
            )
        }.sortedByDescending { it.updatedAtMillis }
    }

    fun isHardwareCryptoBiometricBound(): Boolean {
        return try {
            val wrapped = encryptedPrefs.getString(KEY_HW_BIO_WRAPPED_DEK, null)
            if (wrapped.isNullOrBlank()) return false
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            keyStore.containsAlias(KEY_ALIAS_HW_BIO)
        } catch (_: Exception) {
            false
        }
    }

    fun prepareHardwareBioEnrollCipher(): Cipher? {
        return try {
            val key = getOrCreateHardwareBioKey() ?: return null
            Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.ENCRYPT_MODE, key)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun completeHardwareBioEnrollment(authenticatedEncryptCipher: Cipher): Boolean {
        return try {
            val dek = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
            val iv = authenticatedEncryptCipher.iv
            val wrappedDek = authenticatedEncryptCipher.doFinal(dek)
            val encoded = Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(wrappedDek, Base64.NO_WRAP)
            encryptedPrefs.edit().putString(KEY_HW_BIO_WRAPPED_DEK, encoded).apply()
            // Re-seal credential blob with hardware-bound DEK proof copy as well
            val rawCreds = readEncryptedSecret(KEY_SAVED_CREDENTIALS_JSON)
            if (!rawCreds.isNullOrBlank()) {
                val cipher = Cipher.getInstance(TRANSFORMATION)
                val dekSpec = javax.crypto.spec.SecretKeySpec(dek, "AES")
                cipher.init(Cipher.ENCRYPT_MODE, dekSpec)
                val credIv = cipher.iv
                val credCt = cipher.doFinal(rawCreds.toByteArray(Charsets.UTF_8))
                val credEncoded = Base64.encodeToString(credIv, Base64.NO_WRAP) + ":" +
                    Base64.encodeToString(credCt, Base64.NO_WRAP)
                encryptedPrefs.edit().putString(KEY_HW_BIO_CREDS_BLOB, credEncoded).apply()
            }
            dek.fill(0)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun prepareHardwareBioUnlockCipher(): Cipher? {
        return try {
            val raw = encryptedPrefs.getString(KEY_HW_BIO_WRAPPED_DEK, null) ?: return null
            val parts = raw.split(":")
            if (parts.size != 2) return null
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val key = keyStore.getKey(KEY_ALIAS_HW_BIO, null) as? SecretKey ?: return null
            Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            }
        } catch (_: Exception) {
            null
        }
    }

    fun unlockCredentialSecret(
        id: String,
        unlockedBioCipher: Cipher? = null,
        requireHardwareProof: Boolean = false
    ): UnlockedCredentialSecret? {
        if (unlockedBioCipher != null) {
            val dek = try {
                val raw = encryptedPrefs.getString(KEY_HW_BIO_WRAPPED_DEK, null) ?: return null
                val parts = raw.split(":")
                if (parts.size != 2) return null
                val wrappedDek = Base64.decode(parts[1], Base64.NO_WRAP)
                unlockedBioCipher.doFinal(wrappedDek)
            } catch (_: Exception) {
                return null
            }
            try {
                val credsFromBioBlob = readCredentialsFromDekBlob(dek)
                val targetList = if (credsFromBioBlob.isNotEmpty()) credsFromBioBlob else readEncryptedCredentialObjects()
                val obj = targetList.firstOrNull { it.optString("id") == id } ?: return null
                val username = obj.optString("username")
                val password = obj.optString("password")
                if (username.isBlank() || password.isBlank()) return null
                return UnlockedCredentialSecret(
                    id = id,
                    label = obj.optString("label").ifBlank { username },
                    username = username,
                    password = password,
                    connectionMode = PracticeConnectionMode.safeValueOf(obj.optString("mode"))
                )
            } finally {
                dek.fill(0)
            }
        }

        if (requireHardwareProof && isHardwareCryptoBiometricBound()) {
            // Strict CryptoObject enforcement: refuse unauthenticated fallback when hardware key is active
            return null
        }

        val obj = readEncryptedCredentialObjects().firstOrNull { it.optString("id") == id } ?: return null
        val username = obj.optString("username")
        val password = obj.optString("password")
        if (username.isBlank() || password.isBlank()) return null
        return UnlockedCredentialSecret(
            id = id,
            label = obj.optString("label").ifBlank { username },
            username = username,
            password = password,
            connectionMode = PracticeConnectionMode.safeValueOf(obj.optString("mode"))
        )
    }

    private fun readCredentialsFromDekBlob(dek: ByteArray): List<JSONObject> {
        val raw = encryptedPrefs.getString(KEY_HW_BIO_CREDS_BLOB, null) ?: return emptyList()
        val parts = raw.split(":")
        if (parts.size != 2) return emptyList()
        return runCatching {
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val ct = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, javax.crypto.spec.SecretKeySpec(dek, "AES"), GCMParameterSpec(128, iv))
            val json = String(cipher.doFinal(ct), Charsets.UTF_8)
            val arr = JSONArray(json)
            (0 until arr.length()).mapNotNull { idx -> arr.optJSONObject(idx) }
        }.getOrDefault(emptyList())
    }

    suspend fun deleteCredentialEntry(id: String) {
        val remaining = readEncryptedCredentialObjects().filterNot { it.optString("id") == id }
        persistEncryptedCredentialObjects(remaining)
        appContext.integrationDataStore.edit { prefs ->
            prefs[Keys.CREDENTIALS_UPDATED_AT] = System.currentTimeMillis()
        }
    }

    private fun readEncryptedCredentialObjects(): List<JSONObject> {
        val raw = readEncryptedSecret(KEY_SAVED_CREDENTIALS_JSON).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { idx -> arr.optJSONObject(idx) }
        }.getOrDefault(emptyList())
    }

    private fun persistEncryptedCredentialObjects(items: List<JSONObject>) {
        if (items.isEmpty()) {
            removeEncryptedSecret(KEY_SAVED_CREDENTIALS_JSON)
            return
        }
        val arr = JSONArray()
        items.forEach { arr.put(it) }
        storeEncryptedSecret(KEY_SAVED_CREDENTIALS_JSON, arr.toString())
    }

    suspend fun savePracticeSession(
        authenticated: Boolean,
        email: String?,
        password: String?,
        displayName: String,
        connectionMode: PracticeConnectionMode,
        rememberSession: Boolean,
        connectorName: String,
        sessionId: String,
        balance: Double,
        statusDetail: String,
        balanceId: Long? = null,
        currency: String = "USD",
        iqSsid: String? = null
    ) {
        if (email != null) {
            if (email.isBlank()) removeEncryptedSecret(KEY_PRACTICE_EMAIL)
            else storeEncryptedSecret(KEY_PRACTICE_EMAIL, email.trim())
        }
        if (password != null) {
            if (password.isBlank() || !rememberSession) removeEncryptedSecret(KEY_PRACTICE_PASSWORD)
            else storeEncryptedSecret(KEY_PRACTICE_PASSWORD, password)
        } else if (!rememberSession) {
            removeEncryptedSecret(KEY_PRACTICE_PASSWORD)
        }
        if (iqSsid != null) {
            if (iqSsid.isBlank() || !rememberSession) removeEncryptedSecret(KEY_IQ_SSID)
            else storeEncryptedSecret(KEY_IQ_SSID, iqSsid.trim())
        } else if (!rememberSession) {
            removeEncryptedSecret(KEY_IQ_SSID)
        }

        appContext.integrationDataStore.edit { prefs ->
            prefs[Keys.PRACTICE_AUTHENTICATED] = authenticated
            prefs[Keys.PRACTICE_REMEMBER] = rememberSession
            prefs[Keys.PRACTICE_MODE] = connectionMode.name
            prefs[Keys.PRACTICE_DISPLAY_NAME] = displayName.trim().ifBlank { "Practice Trader" }
            prefs[Keys.PRACTICE_CONNECTOR_NAME] = connectorName
            prefs[Keys.PRACTICE_SESSION_ID] = sessionId
            prefs[Keys.PRACTICE_BALANCE] = balance
            if (balanceId != null && balanceId > 0L) {
                prefs[Keys.PRACTICE_BALANCE_ID] = balanceId
            } else {
                prefs.remove(Keys.PRACTICE_BALANCE_ID)
            }
            prefs[Keys.PRACTICE_CURRENCY] = currency.ifBlank { "USD" }
            prefs[Keys.PRACTICE_STATUS_DETAIL] = statusDetail
        }
        if (rememberSession && !email.isNullOrBlank() && !password.isNullOrBlank()) {
            saveCredentialEntry(
                label = displayName.trim().ifBlank { "IQ Option (${connectionMode.label})" },
                username = email.trim(),
                password = password,
                connectionMode = connectionMode
            )
        }
    }

    suspend fun clearPracticeSession(clearSavedCredentials: Boolean) {
        removeEncryptedSecret(KEY_IQ_SSID)
        if (clearSavedCredentials) {
            removeEncryptedSecret(KEY_PRACTICE_EMAIL)
            removeEncryptedSecret(KEY_PRACTICE_PASSWORD)
        }
        appContext.integrationDataStore.edit { prefs ->
            prefs[Keys.PRACTICE_AUTHENTICATED] = false
            prefs[Keys.PRACTICE_SESSION_ID] = ""
            prefs.remove(Keys.PRACTICE_BALANCE_ID)
            prefs[Keys.PRACTICE_STATUS_DETAIL] = "ออกจากระบบบัญชี Practice แล้ว"
        }
    }

    fun getPracticeEmail(): String? = readEncryptedSecret(KEY_PRACTICE_EMAIL)

    fun getPracticePassword(): String? = readEncryptedSecret(KEY_PRACTICE_PASSWORD)

    fun getIqOptionSsid(): String? = readEncryptedSecret(KEY_IQ_SSID)

    suspend fun saveIntegrationSettings(
        backendBaseUrl: String,
        backendWsUrl: String,
        telegramChatId: String,
        notifyOnSignal: Boolean,
        notifyOnTradeResult: Boolean,
        notifyOnRiskStop: Boolean,
        notifyDailySummary: Boolean,
        newBackendToken: String?,
        newTelegramBotToken: String?,
        enableLocalNotifications: Boolean = true
    ) {
        if (newBackendToken != null) {
            if (newBackendToken.isBlank()) removeEncryptedSecret(KEY_BACKEND_TOKEN)
            else storeEncryptedSecret(KEY_BACKEND_TOKEN, newBackendToken.trim())
        }
        if (newTelegramBotToken != null) {
            if (newTelegramBotToken.isBlank()) removeEncryptedSecret(KEY_TELEGRAM_TOKEN)
            else storeEncryptedSecret(KEY_TELEGRAM_TOKEN, newTelegramBotToken.trim())
        }

        appContext.integrationDataStore.edit { prefs ->
            prefs[Keys.BACKEND_BASE_URL] = backendBaseUrl.trim()
            prefs[Keys.BACKEND_WS_URL] = backendWsUrl.trim()
            prefs[Keys.TELEGRAM_CHAT_ID] = telegramChatId.trim()
            prefs[Keys.NOTIFY_SIGNAL] = notifyOnSignal
            prefs[Keys.NOTIFY_TRADE] = notifyOnTradeResult
            prefs[Keys.NOTIFY_RISK] = notifyOnRiskStop
            prefs[Keys.NOTIFY_DAILY] = notifyDailySummary
            prefs[Keys.NOTIFY_LOCAL] = enableLocalNotifications
            prefs[Keys.HAS_BACKEND_TOKEN] = !getBackendToken().isNullOrBlank()
            prefs[Keys.HAS_TELEGRAM_TOKEN] = !getTelegramBotToken().isNullOrBlank()
        }
    }

    fun getBackendToken(): String? = readEncryptedSecret(KEY_BACKEND_TOKEN)

    fun getTelegramBotToken(): String? = readEncryptedSecret(KEY_TELEGRAM_TOKEN)

    fun verifyKeystoreReady(): Boolean = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateAesKey())
        cipher.iv.isNotEmpty()
    } catch (_: Exception) {
        false
    }

    private fun getOrCreateHardwareBioKey(): SecretKey? {
        return try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = keyStore.getKey(KEY_ALIAS_HW_BIO, null) as? SecretKey
            if (existing != null) return existing

            val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val builder = KeyGenParameterSpec.Builder(
                KEY_ALIAS_HW_BIO,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(true)

            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                builder.setInvalidatedByBiometricEnrollment(true)
            }
            keyGenerator.init(builder.build())
            keyGenerator.generateKey()
        } catch (_: Exception) {
            null
        }
    }

    private fun getOrCreateAesKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun storeEncryptedSecret(prefKey: String, plaintext: String) {
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateAesKey())
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            val encoded = Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(ciphertext, Base64.NO_WRAP)
            encryptedPrefs.edit().putString(prefKey, encoded).apply()
            volatileFallbackSecrets.remove(prefKey)
        } catch (_: Exception) {
            // In non-device JVM test environments (e.g., Robolectric without AndroidKeyStore),
            // keep secrets strictly in volatile memory rather than writing plaintext to disk.
            volatileFallbackSecrets[prefKey] = plaintext
        }
    }

    private fun readEncryptedSecret(prefKey: String): String? {
        volatileFallbackSecrets[prefKey]?.let { return it }
        val raw = encryptedPrefs.getString(prefKey, null) ?: return null
        val parts = raw.split(":")
        if (parts.size != 2) return null
        return try {
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val ciphertext = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateAesKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun removeEncryptedSecret(prefKey: String) {
        volatileFallbackSecrets.remove(prefKey)
        encryptedPrefs.edit().remove(prefKey).apply()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "iq_trading_vault_aes_key"
        private const val KEY_ALIAS_HW_BIO = "iq_trading_vault_bio_strong_aes_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val PREFS_NAME = "iq_trading_secure_vault"
        private const val KEY_BACKEND_TOKEN = "enc_backend_token"
        private const val KEY_TELEGRAM_TOKEN = "enc_telegram_bot_token"
        private const val KEY_PRACTICE_EMAIL = "enc_practice_email"
        private const val KEY_PRACTICE_PASSWORD = "enc_practice_password"
        private const val KEY_IQ_SSID = "enc_iq_option_ssid"
        private const val KEY_SAVED_CREDENTIALS_JSON = "enc_saved_credentials_v1"
        private const val KEY_HW_BIO_WRAPPED_DEK = "enc_hw_bio_wrapped_dek_v1"
        private const val KEY_HW_BIO_CREDS_BLOB = "enc_hw_bio_creds_blob_v1"
        const val DEFAULT_LOCAL_MODEL_ID = "local_xgb_ensemble"

        fun maskEmail(email: String?): String {
            val clean = email?.trim().orEmpty()
            if (clean.isEmpty() || !clean.contains("@")) return "practice@local"
            val parts = clean.split("@", limit = 2)
            val local = parts[0]
            val domain = parts.getOrElse(1) { "local" }
            return if (local.length <= 2) "${local.firstOrNull() ?: '*'}***@$domain"
            else "${local.take(2)}***@$domain"
        }

        fun maskUsername(raw: String?): String {
            val clean = raw?.trim().orEmpty()
            if (clean.isEmpty()) return "***"
            if (clean.contains("@")) return maskEmail(clean)
            return if (clean.length <= 2) "${clean.first()}***"
            else "${clean.take(2)}***${clean.takeLast(1)}"
        }
    }
}
