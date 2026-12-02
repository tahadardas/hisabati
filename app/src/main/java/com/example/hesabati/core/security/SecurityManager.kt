package com.example.hesabati.core.security

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

private val Context.hesabatiDataStore: DataStore<Preferences> by preferencesDataStore(name = "hesabati_prefs")

data class AppPreferencesState(
    val onboardingCompleted: Boolean = false,
    val evaluationCurrency: String = "USD",
    val darkMode: Boolean = false,
    val useArabicDigits: Boolean = false,
    val hideBalances: Boolean = false,
    val blockScreenshots: Boolean = false,
    val pinEnabled: Boolean = false,
    val biometricEnabled: Boolean = false,
    val autoLockMinutes: Int = 5,
    val failedPinAttempts: Int = 0,
    val pinLockoutUntilEpochMs: Long = 0L,
    val lastCompanyId: String = "",
    val lastWalletId: String = "",
    val lastCurrencyCode: String = "USD",
    val lastCategoryId: String = "",
    val dailyReminderHour: Int = 20,
    val dailyBackupEnabled: Boolean = true,
    val hasAutoBackupPassphrase: Boolean = false,
    val backupSafUri: String = "",
    val backupSafLastError: String = "",
    val lockScreenHideNotificationDetails: Boolean = true,
    val userFullName: String = "",
    val userNationalId: String = "",
    val savedTransactionDraftRaw: String = ""
)

@Serializable
data class FinancialPreferencesSnapshot(
    val evaluationCurrency: String = "USD",
    val userFullName: String = "",
    val userNationalId: String = "",
    val useArabicDigits: Boolean = false,
    val darkMode: Boolean = false,
    val dailyBackupEnabled: Boolean = true,
    val dailyReminderHour: Int = 20,
    val lastCurrencyCode: String = "USD",
    val onboardingCompleted: Boolean = true
)

data class FinancialPreferencesState(
    val onboardingCompleted: Boolean = false,
    val evaluationCurrency: String = "USD",
    val userFullName: String = "",
    val userNationalId: String = ""
)

data class AppearancePreferencesState(
    val darkMode: Boolean = false,
    val useArabicDigits: Boolean = false,
    val hideBalances: Boolean = false
)

data class SecurityPreferencesState(
    val blockScreenshots: Boolean = false,
    val pinEnabled: Boolean = false,
    val biometricEnabled: Boolean = false,
    val autoLockMinutes: Int = 5,
    val failedPinAttempts: Int = 0,
    val pinLockoutUntilEpochMs: Long = 0L,
    val lockScreenHideNotificationDetails: Boolean = true
)

data class DraftPreferencesState(
    val savedTransactionDraftRaw: String = "",
    val lastCompanyId: String = "",
    val lastWalletId: String = "",
    val lastCurrencyCode: String = "USD",
    val lastCategoryId: String = ""
)

data class BackupPreferencesState(
    val dailyReminderHour: Int = 20,
    val dailyBackupEnabled: Boolean = true,
    val hasAutoBackupPassphrase: Boolean = false,
    val backupSafUri: String = "",
    val backupSafLastError: String = ""
)

/**
 * Security & Key Management Engine:
 * - Generates a 256-bit cryptographically random SQLCipher passphrase wrapped via Android Keystore AES-256-GCM.
 * - Encrypts sensitive DataStore fields (legal identity, saved drafts, auto-backup recovery material, SAF URIs)
 *   using Android Keystore AES-256-GCM (never stores plaintext secrets).
 * - Hashes user PIN using PBKDF2WithHmacSHA256 (100,000 iterations) with random 16-byte salt.
 * - Fail-closed PIN verification protected by a Mutex against concurrent brute-force races.
 * - Requires current PIN verification before disabling or changing an active PIN.
 * - Exposes isolated preference Flows (V3 FIX 37) so appearance/draft/security changes never trigger ledger recomputation.
 * - Never logs keys, PINs, or financial data.
 */
class SecurityManager(private val context: Context) {

    private val dataStore = context.hesabatiDataStore
    private val pinMutex = Mutex()
    private val keyMutex = Mutex()

    @Volatile
    private var robolectricFallbackKey: SecretKey? = null

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val MASTER_KEY_ALIAS = "hesabati_db_master_key_v1"
        private const val AES_GCM_MODE = "AES/GCM/NoPadding"
        private const val ENC_PREFIX = "ENC1:"
        private const val PIN_ITERATIONS = 100_000
        const val MAX_PIN_ATTEMPTS = 5
        const val LOCKOUT_DURATION_MS = 60_000L

        private val KEY_WRAPPED_DB_PASS = stringPreferencesKey("wrapped_db_pass_v1")
        private val KEY_WRAPPED_AUTO_BACKUP_PASS = stringPreferencesKey("wrapped_auto_backup_pass_v1")
        private val KEY_BACKUP_SAF_URI = stringPreferencesKey("backup_saf_uri_v1")
        private val KEY_BACKUP_SAF_LAST_ERROR = stringPreferencesKey("backup_saf_last_error_v1")
        private val KEY_PIN_HASH = stringPreferencesKey("pin_hash_v1")
        private val KEY_PIN_SALT = stringPreferencesKey("pin_salt_v1")
        private val KEY_ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
        private val KEY_EVAL_CURRENCY = stringPreferencesKey("eval_currency")
        private val KEY_DARK_MODE = booleanPreferencesKey("dark_mode")
        private val KEY_ARABIC_DIGITS = booleanPreferencesKey("arabic_digits")
        private val KEY_HIDE_BALANCES = booleanPreferencesKey("hide_balances")
        private val KEY_BLOCK_SCREENSHOTS = booleanPreferencesKey("block_screenshots")
        private val KEY_PIN_ENABLED = booleanPreferencesKey("pin_enabled")
        private val KEY_BIOMETRIC_ENABLED = booleanPreferencesKey("biometric_enabled")
        private val KEY_AUTO_LOCK_MIN = intPreferencesKey("auto_lock_minutes")
        private val KEY_FAILED_PIN_ATTEMPTS = intPreferencesKey("failed_pin_attempts")
        private val KEY_PIN_LOCKOUT_UNTIL = longPreferencesKey("pin_lockout_until")
        private val KEY_LAST_COMPANY = stringPreferencesKey("last_company_id")
        private val KEY_LAST_WALLET = stringPreferencesKey("last_wallet_id")
        private val KEY_LAST_CURRENCY = stringPreferencesKey("last_currency_code")
        private val KEY_LAST_CATEGORY = stringPreferencesKey("last_category_id")
        private val KEY_REMINDER_HOUR = intPreferencesKey("daily_reminder_hour")
        private val KEY_DAILY_BACKUP = booleanPreferencesKey("daily_backup_enabled")
        private val KEY_LOCK_NOTIF_PRIVACY = booleanPreferencesKey("lock_notif_privacy")
        private val KEY_USER_FULL_NAME = stringPreferencesKey("user_full_name")
        private val KEY_USER_NATIONAL_ID = stringPreferencesKey("user_national_id")
        private val KEY_TRANSACTION_DRAFT = stringPreferencesKey("saved_transaction_draft_v1")
    }

    val financialPreferencesFlow: Flow<FinancialPreferencesState> = dataStore.data.map { p ->
        FinancialPreferencesState(
            onboardingCompleted = p[KEY_ONBOARDING_DONE] ?: false,
            evaluationCurrency = p[KEY_EVAL_CURRENCY] ?: "USD",
            userFullName = decryptFieldSafe(p[KEY_USER_FULL_NAME]),
            userNationalId = decryptFieldSafe(p[KEY_USER_NATIONAL_ID])
        )
    }

    val appearancePreferencesFlow: Flow<AppearancePreferencesState> = dataStore.data.map { p ->
        AppearancePreferencesState(
            darkMode = p[KEY_DARK_MODE] ?: false,
            useArabicDigits = p[KEY_ARABIC_DIGITS] ?: false,
            hideBalances = p[KEY_HIDE_BALANCES] ?: false
        )
    }

    val securityPreferencesFlow: Flow<SecurityPreferencesState> = dataStore.data.map { p ->
        SecurityPreferencesState(
            blockScreenshots = p[KEY_BLOCK_SCREENSHOTS] ?: false,
            pinEnabled = p[KEY_PIN_ENABLED] ?: false,
            biometricEnabled = p[KEY_BIOMETRIC_ENABLED] ?: false,
            autoLockMinutes = p[KEY_AUTO_LOCK_MIN] ?: 5,
            failedPinAttempts = p[KEY_FAILED_PIN_ATTEMPTS] ?: 0,
            pinLockoutUntilEpochMs = p[KEY_PIN_LOCKOUT_UNTIL] ?: 0L,
            lockScreenHideNotificationDetails = p[KEY_LOCK_NOTIF_PRIVACY] ?: true
        )
    }

    val draftStateFlow: Flow<DraftPreferencesState> = dataStore.data.map { p ->
        DraftPreferencesState(
            savedTransactionDraftRaw = decryptFieldSafe(p[KEY_TRANSACTION_DRAFT]),
            lastCompanyId = p[KEY_LAST_COMPANY] ?: "",
            lastWalletId = p[KEY_LAST_WALLET] ?: "",
            lastCurrencyCode = p[KEY_LAST_CURRENCY] ?: "USD",
            lastCategoryId = p[KEY_LAST_CATEGORY] ?: ""
        )
    }

    val backupPreferencesFlow: Flow<BackupPreferencesState> = dataStore.data.map { p ->
        BackupPreferencesState(
            dailyReminderHour = p[KEY_REMINDER_HOUR] ?: 20,
            dailyBackupEnabled = p[KEY_DAILY_BACKUP] ?: true,
            hasAutoBackupPassphrase = !p[KEY_WRAPPED_AUTO_BACKUP_PASS].isNullOrBlank(),
            backupSafUri = decryptFieldSafe(p[KEY_BACKUP_SAF_URI]),
            backupSafLastError = p[KEY_BACKUP_SAF_LAST_ERROR] ?: ""
        )
    }

    val preferencesFlow: Flow<AppPreferencesState> = dataStore.data.map { p ->
        AppPreferencesState(
            onboardingCompleted = p[KEY_ONBOARDING_DONE] ?: false,
            evaluationCurrency = p[KEY_EVAL_CURRENCY] ?: "USD",
            darkMode = p[KEY_DARK_MODE] ?: false,
            useArabicDigits = p[KEY_ARABIC_DIGITS] ?: false,
            hideBalances = p[KEY_HIDE_BALANCES] ?: false,
            blockScreenshots = p[KEY_BLOCK_SCREENSHOTS] ?: false,
            pinEnabled = p[KEY_PIN_ENABLED] ?: false,
            biometricEnabled = p[KEY_BIOMETRIC_ENABLED] ?: false,
            autoLockMinutes = p[KEY_AUTO_LOCK_MIN] ?: 5,
            failedPinAttempts = p[KEY_FAILED_PIN_ATTEMPTS] ?: 0,
            pinLockoutUntilEpochMs = p[KEY_PIN_LOCKOUT_UNTIL] ?: 0L,
            lastCompanyId = p[KEY_LAST_COMPANY] ?: "",
            lastWalletId = p[KEY_LAST_WALLET] ?: "",
            lastCurrencyCode = p[KEY_LAST_CURRENCY] ?: "USD",
            lastCategoryId = p[KEY_LAST_CATEGORY] ?: "",
            dailyReminderHour = p[KEY_REMINDER_HOUR] ?: 20,
            dailyBackupEnabled = p[KEY_DAILY_BACKUP] ?: true,
            hasAutoBackupPassphrase = !p[KEY_WRAPPED_AUTO_BACKUP_PASS].isNullOrBlank(),
            backupSafUri = decryptFieldSafe(p[KEY_BACKUP_SAF_URI]),
            backupSafLastError = p[KEY_BACKUP_SAF_LAST_ERROR] ?: "",
            lockScreenHideNotificationDetails = p[KEY_LOCK_NOTIF_PRIVACY] ?: true,
            userFullName = decryptFieldSafe(p[KEY_USER_FULL_NAME]),
            userNationalId = decryptFieldSafe(p[KEY_USER_NATIONAL_ID]),
            savedTransactionDraftRaw = decryptFieldSafe(p[KEY_TRANSACTION_DRAFT])
        )
    }

    /**
     * Checks whether a SQLCipher passphrase is already persisted without auto-generating a new one.
     * Used during startup recovery (FIX 09) so an interrupted restore never gets overwritten with a fresh key.
     */
    suspend fun hasStoredDatabasePassphrase(): Boolean = keyMutex.withLock {
        !dataStore.data.first()[KEY_WRAPPED_DB_PASS].isNullOrBlank()
    }

    /**
     * Retrieves the existing 32-byte SQLCipher key if stored, or null if none exists. Never generates a new key.
     */
    suspend fun getExistingDatabasePassphraseOrNull(): ByteArray? = keyMutex.withLock {
        val existingWrapped = dataStore.data.first()[KEY_WRAPPED_DB_PASS]
        if (existingWrapped.isNullOrBlank()) return@withLock null
        unwrapWithKeystore(existingWrapped)
    }

    /**
     * Wraps sensitive raw key material with Android Keystore AES-256-GCM for crash-safe restore recovery journals.
     * Raw SQLCipher key bytes are NEVER written to JSON files.
     */
    fun wrapRecoveryKeyMaterial(rawKey: ByteArray): String {
        require(rawKey.isNotEmpty()) { "بيانات المفتاح فارغة" }
        return ENC_PREFIX + wrapWithKeystore(rawKey)
    }

    /**
     * Unwraps recovery key material previously protected by [wrapRecoveryKeyMaterial].
     */
    fun unwrapRecoveryKeyMaterial(wrapped: String): ByteArray {
        require(wrapped.startsWith(ENC_PREFIX)) { "تنسيق مفتاح التعافي غير صالح" }
        return unwrapWithKeystore(wrapped.removePrefix(ENC_PREFIX))
    }

    /**
     * Retrieves or generates the 32-byte random SQLCipher database key, protected by Android Keystore.
     */
    suspend fun getOrCreateDatabasePassphrase(): ByteArray = keyMutex.withLock {
        val existingWrapped = dataStore.data.first()[KEY_WRAPPED_DB_PASS]
        if (!existingWrapped.isNullOrBlank()) {
            return@withLock unwrapWithKeystore(existingWrapped)
        }
        val rawKey = ByteArray(32)
        SecureRandom().nextBytes(rawKey)
        val wrapped = wrapWithKeystore(rawKey)
        dataStore.edit { it[KEY_WRAPPED_DB_PASS] = wrapped }
        rawKey
    }

    /**
     * Replaces the locally wrapped SQLCipher database key atomically during a verified backup restore.
     */
    suspend fun replaceDatabasePassphrase(newRawKey: ByteArray) = keyMutex.withLock {
        require(newRawKey.size == 32) { "مفتاح قاعدة البيانات غير صالح (يجب أن يكون 32 بايت)" }
        val wrapped = wrapWithKeystore(newRawKey)
        dataStore.edit { it[KEY_WRAPPED_DB_PASS] = wrapped }
    }

    /**
     * Stores the automatic daily backup passphrase encrypted with Android Keystore AES-256-GCM.
     * Never persists plaintext passphrases anywhere.
     */
    suspend fun setAutoBackupPassphrase(passphrase: String) {
        require(passphrase.length >= 6) { "مفتاح النسخ الاحتياطي التلقائي يجب أن يتكون من 6 أحرف على الأقل" }
        val wrapped = wrapWithKeystore(passphrase.toByteArray(Charsets.UTF_8))
        dataStore.edit { it[KEY_WRAPPED_AUTO_BACKUP_PASS] = ENC_PREFIX + wrapped }
    }

    suspend fun getAutoBackupPassphraseOrNull(): String? {
        val raw = dataStore.data.first()[KEY_WRAPPED_AUTO_BACKUP_PASS] ?: return null
        val decrypted = decryptFieldSafe(raw)
        return decrypted.takeIf { it.length >= 6 }
    }

    suspend fun clearAutoBackupPassphrase() {
        dataStore.edit { it.remove(KEY_WRAPPED_AUTO_BACKUP_PASS) }
    }

    suspend fun setBackupSafUri(uriString: String?) {
        dataStore.edit { prefs ->
            if (uriString.isNullOrBlank()) {
                prefs.remove(KEY_BACKUP_SAF_URI)
            } else {
                prefs[KEY_BACKUP_SAF_URI] = encryptField(uriString.trim())
            }
            prefs.remove(KEY_BACKUP_SAF_LAST_ERROR)
        }
    }

    suspend fun getBackupSafUri(): String? {
        val raw = dataStore.data.first()[KEY_BACKUP_SAF_URI] ?: return null
        return decryptFieldSafe(raw).takeIf { it.isNotBlank() }
    }

    suspend fun setBackupSafLastError(error: String?) {
        dataStore.edit { prefs ->
            if (error.isNullOrBlank()) prefs.remove(KEY_BACKUP_SAF_LAST_ERROR)
            else prefs[KEY_BACKUP_SAF_LAST_ERROR] = error.take(500)
        }
    }

    /**
     * Exports non-device-bound financial preferences (evaluation currency, legal identity, display & backup prefs).
     * Strictly EXCLUDES device Keystore keys, PIN hashes/salts, and biometric auth flags (FIX 15).
     */
    suspend fun exportFinancialPreferences(): FinancialPreferencesSnapshot {
        val state = preferencesFlow.first()
        return FinancialPreferencesSnapshot(
            evaluationCurrency = state.evaluationCurrency,
            userFullName = state.userFullName,
            userNationalId = state.userNationalId,
            useArabicDigits = state.useArabicDigits,
            darkMode = state.darkMode,
            dailyBackupEnabled = state.dailyBackupEnabled,
            dailyReminderHour = state.dailyReminderHour,
            lastCurrencyCode = state.lastCurrencyCode,
            onboardingCompleted = state.onboardingCompleted
        )
    }

    /**
     * Imports financial preferences from a verified backup archive without altering local device security
     * (PIN/biometric/Keystore). When [fullRestore] is true (V3 FIX 07), blank identity values erase stale
     * previous identity values rather than mixing two users' financial preferences.
     */
    suspend fun importFinancialPreferences(
        snapshot: FinancialPreferencesSnapshot,
        fullRestore: Boolean = true
    ) {
        dataStore.edit { prefs ->
            prefs[KEY_EVAL_CURRENCY] = snapshot.evaluationCurrency.ifBlank { "USD" }
            prefs[KEY_ARABIC_DIGITS] = snapshot.useArabicDigits
            prefs[KEY_DARK_MODE] = snapshot.darkMode
            prefs[KEY_DAILY_BACKUP] = snapshot.dailyBackupEnabled
            prefs[KEY_REMINDER_HOUR] = snapshot.dailyReminderHour.coerceIn(0, 23)
            prefs[KEY_LAST_CURRENCY] = snapshot.lastCurrencyCode.ifBlank { "USD" }
            if (fullRestore) {
                prefs[KEY_ONBOARDING_DONE] = snapshot.onboardingCompleted
                prefs.remove(KEY_TRANSACTION_DRAFT)
                prefs.remove(KEY_LAST_COMPANY)
                prefs.remove(KEY_LAST_WALLET)
                prefs.remove(KEY_LAST_CATEGORY)
            } else if (snapshot.onboardingCompleted) {
                prefs[KEY_ONBOARDING_DONE] = true
            }
            if (snapshot.userFullName.isNotBlank()) {
                prefs[KEY_USER_FULL_NAME] = encryptField(snapshot.userFullName.trim())
            } else if (fullRestore) {
                prefs.remove(KEY_USER_FULL_NAME)
            }
            if (snapshot.userNationalId.isNotBlank()) {
                prefs[KEY_USER_NATIONAL_ID] = encryptField(snapshot.userNationalId.trim())
            } else if (fullRestore) {
                prefs.remove(KEY_USER_NATIONAL_ID)
            }
        }
    }

    private fun isRobolectricTestRuntime(): Boolean =
        com.example.BuildConfig.DEBUG && Build.FINGERPRINT.equals("robolectric", ignoreCase = true)

    private fun getOrCreateMasterKey(): SecretKey {
        if (isRobolectricTestRuntime()) {
            robolectricFallbackKey?.let { return it }
            val testKey = SecretKeySpec(ByteArray(32) { idx -> (idx * 7 + 13).toByte() }, "AES")
            robolectricFallbackKey = testKey
            return testKey
        }
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(MASTER_KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            MASTER_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun wrapWithKeystore(plainBytes: ByteArray): String {
        val cipher = Cipher.getInstance(AES_GCM_MODE)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateMasterKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plainBytes)
        val combined = ByteArray(1 + iv.size + ciphertext.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(ciphertext, 0, combined, 1 + iv.size, ciphertext.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun unwrapWithKeystore(encoded: String): ByteArray {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        require(combined.size > 13) { "بيانات مشفرة تالفة" }
        val ivLen = combined[0].toInt() and 0xFF
        require(ivLen in 12..16 && combined.size > 1 + ivLen + 16) { "ترويسة تشفير غير صالحة" }
        val iv = combined.copyOfRange(1, 1 + ivLen)
        val ciphertext = combined.copyOfRange(1 + ivLen, combined.size)
        val cipher = Cipher.getInstance(AES_GCM_MODE)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateMasterKey(), GCMParameterSpec(128, iv))
        return cipher.doFinal(ciphertext)
    }

    private fun encryptField(plain: String): String {
        if (plain.isEmpty()) return ""
        return ENC_PREFIX + wrapWithKeystore(plain.toByteArray(Charsets.UTF_8))
    }

    private fun decryptFieldSafe(stored: String?): String {
        if (stored.isNullOrEmpty()) return ""
        if (!stored.startsWith(ENC_PREFIX)) {
            // Backward compatibility for pre-existing plaintext preference values prior to Phase 09 upgrade
            return stored
        }
        return runCatching {
            val payload = stored.removePrefix(ENC_PREFIX)
            unwrapWithKeystore(payload).toString(Charsets.UTF_8)
        }.getOrDefault("")
    }

    sealed class PinVerifyResult {
        data object Success : PinVerifyResult()
        data class Failed(val remainingAttempts: Int) : PinVerifyResult()
        data class LockedOut(val secondsRemaining: Long) : PinVerifyResult()
        data class CorruptedConfig(val message: String) : PinVerifyResult()
    }

    suspend fun setPin(pin: String, currentPinIfEnabled: String? = null) = pinMutex.withLock {
        val prefs = dataStore.data.first()
        if (prefs[KEY_PIN_ENABLED] == true) {
            val current = currentPinIfEnabled
                ?: throw SecurityException("يجب إدخال الرمز السري الحالي قبل تعديله")
            val check = verifyPinLocked(current)
            if (check !is PinVerifyResult.Success) {
                throw SecurityException(describePinFailure(check))
            }
        }
        writeNewPinLocked(pin)
    }

    suspend fun changePin(currentPin: String, newPin: String): PinVerifyResult = pinMutex.withLock {
        val check = verifyPinLocked(currentPin)
        if (check !is PinVerifyResult.Success) return@withLock check
        writeNewPinLocked(newPin)
        PinVerifyResult.Success
    }

    /**
     * Disables PIN only after verifying the current PIN when PIN protection is active.
     */
    suspend fun disablePin(currentPin: String? = null): PinVerifyResult = pinMutex.withLock {
        val prefs = dataStore.data.first()
        if (prefs[KEY_PIN_ENABLED] == true) {
            if (currentPin.isNullOrBlank()) {
                return@withLock PinVerifyResult.Failed(MAX_PIN_ATTEMPTS - (prefs[KEY_FAILED_PIN_ATTEMPTS] ?: 0))
            }
            val check = verifyPinLocked(currentPin)
            if (check !is PinVerifyResult.Success) return@withLock check
        }
        dataStore.edit {
            it[KEY_PIN_ENABLED] = false
            it[KEY_BIOMETRIC_ENABLED] = false
            it.remove(KEY_PIN_HASH)
            it.remove(KEY_PIN_SALT)
            it[KEY_FAILED_PIN_ATTEMPTS] = 0
            it[KEY_PIN_LOCKOUT_UNTIL] = 0L
        }
        PinVerifyResult.Success
    }

    suspend fun verifyPin(pin: String): PinVerifyResult = pinMutex.withLock {
        verifyPinLocked(pin)
    }

    private suspend fun writeNewPinLocked(pin: String) {
        require(pin.length in 4..8 && pin.all { it.isDigit() }) { "الرمز السري يجب أن يتكون من 4 إلى 8 أرقام" }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val hash = hashPin(pin, salt)
        dataStore.edit {
            it[KEY_PIN_SALT] = Base64.encodeToString(salt, Base64.NO_WRAP)
            it[KEY_PIN_HASH] = Base64.encodeToString(hash, Base64.NO_WRAP)
            it[KEY_PIN_ENABLED] = true
            it[KEY_FAILED_PIN_ATTEMPTS] = 0
            it[KEY_PIN_LOCKOUT_UNTIL] = 0L
        }
    }

    private suspend fun verifyPinLocked(pin: String): PinVerifyResult {
        val prefs = dataStore.data.first()
        val pinEnabled = prefs[KEY_PIN_ENABLED] ?: false
        if (!pinEnabled) return PinVerifyResult.Success

        val now = System.currentTimeMillis()
        val lockoutUntil = prefs[KEY_PIN_LOCKOUT_UNTIL] ?: 0L
        if (now < lockoutUntil) {
            return PinVerifyResult.LockedOut(((lockoutUntil - now) / 1000L).coerceAtLeast(1L))
        }

        // FAIL-CLOSED: If PIN is enabled, missing or corrupted salt/hash MUST NEVER unlock!
        val saltB64 = prefs[KEY_PIN_SALT]
        val hashB64 = prefs[KEY_PIN_HASH]
        if (saltB64.isNullOrBlank() || hashB64.isNullOrBlank()) {
            return PinVerifyResult.CorruptedConfig("بيانات رمز الحماية مفقودة أو تالفة — تم إغلاق الدخول احترازياً")
        }
        val salt = runCatching { Base64.decode(saltB64, Base64.NO_WRAP) }.getOrNull()
        val expected = runCatching { Base64.decode(hashB64, Base64.NO_WRAP) }.getOrNull()
        if (salt == null || expected == null || salt.size < 16 || expected.size < 32) {
            return PinVerifyResult.CorruptedConfig("تنسيق رمز الحماية تالف — تعذر التحقق بأمان")
        }

        val candidate = hashPin(pin, salt)
        val matches = constantTimeEquals(expected, candidate)
        return if (matches) {
            dataStore.edit {
                it[KEY_FAILED_PIN_ATTEMPTS] = 0
                it[KEY_PIN_LOCKOUT_UNTIL] = 0L
            }
            PinVerifyResult.Success
        } else {
            val attempts = (prefs[KEY_FAILED_PIN_ATTEMPTS] ?: 0) + 1
            if (attempts >= MAX_PIN_ATTEMPTS) {
                dataStore.edit {
                    it[KEY_FAILED_PIN_ATTEMPTS] = 0
                    it[KEY_PIN_LOCKOUT_UNTIL] = now + LOCKOUT_DURATION_MS
                }
                PinVerifyResult.LockedOut(LOCKOUT_DURATION_MS / 1000L)
            } else {
                dataStore.edit { it[KEY_FAILED_PIN_ATTEMPTS] = attempts }
                PinVerifyResult.Failed(MAX_PIN_ATTEMPTS - attempts)
            }
        }
    }

    private fun describePinFailure(result: PinVerifyResult): String = when (result) {
        is PinVerifyResult.Success -> ""
        is PinVerifyResult.Failed -> "الرمز السري غير صحيح (المحاولات المتبقية: ${result.remainingAttempts})"
        is PinVerifyResult.LockedOut -> "تم قفل المحاولات مؤقتاً لمدة ${result.secondsRemaining} ثانية"
        is PinVerifyResult.CorruptedConfig -> result.message
    }

    private fun hashPin(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, PIN_ITERATIONS, 256)
        val skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return skf.generateSecret(spec).encoded
    }

    private fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
        return diff == 0
    }

    // ======================== PREFERENCES MUTATORS ========================

    suspend fun completeOnboarding() = dataStore.edit { it[KEY_ONBOARDING_DONE] = true }
    suspend fun setEvaluationCurrency(code: String) = dataStore.edit { it[KEY_EVAL_CURRENCY] = code }
    suspend fun setDarkMode(enabled: Boolean) = dataStore.edit { it[KEY_DARK_MODE] = enabled }
    suspend fun setArabicDigits(enabled: Boolean) = dataStore.edit { it[KEY_ARABIC_DIGITS] = enabled }
    suspend fun toggleHideBalances() = dataStore.edit { it[KEY_HIDE_BALANCES] = !(it[KEY_HIDE_BALANCES] ?: false) }
    suspend fun setBlockScreenshots(enabled: Boolean) = dataStore.edit { it[KEY_BLOCK_SCREENSHOTS] = enabled }
    suspend fun setBiometricEnabled(
        enabled: Boolean,
        authenticatedPin: String? = null,
        biometricVerified: Boolean = false
    ) {
        if (enabled) {
            val prefs = dataStore.data.first()
            if (prefs[KEY_PIN_ENABLED] == true && !biometricVerified) {
                val pin = authenticatedPin
                    ?: throw SecurityException("يتطلب تفعيل البصمة مصادقة صالحة أولاً")
                val res = verifyPin(pin)
                if (res !is PinVerifyResult.Success) {
                    throw SecurityException(describePinFailure(res))
                }
            }
        }
        dataStore.edit { it[KEY_BIOMETRIC_ENABLED] = enabled }
    }
    suspend fun setAutoLockMinutes(minutes: Int) = dataStore.edit { it[KEY_AUTO_LOCK_MIN] = minutes }
    suspend fun setDailyBackupEnabled(enabled: Boolean) = dataStore.edit { it[KEY_DAILY_BACKUP] = enabled }

    suspend fun setUserLegalIdentity(fullName: String, nationalId: String = "") {
        dataStore.edit { prefs ->
            prefs[KEY_USER_FULL_NAME] = encryptField(fullName.trim())
            prefs[KEY_USER_NATIONAL_ID] = encryptField(nationalId.trim())
        }
    }

    suspend fun rememberLastEntryDefaults(
        companyId: String? = null,
        walletId: String? = null,
        currencyCode: String? = null,
        categoryId: String? = null
    ) {
        dataStore.edit { prefs ->
            if (!companyId.isNullOrBlank()) prefs[KEY_LAST_COMPANY] = companyId
            if (!walletId.isNullOrBlank()) prefs[KEY_LAST_WALLET] = walletId
            if (!currencyCode.isNullOrBlank()) prefs[KEY_LAST_CURRENCY] = currencyCode
            if (!categoryId.isNullOrBlank()) prefs[KEY_LAST_CATEGORY] = categoryId
        }
    }

    suspend fun saveTransactionDraft(rawDraft: String) {
        dataStore.edit { prefs ->
            if (rawDraft.isBlank()) prefs.remove(KEY_TRANSACTION_DRAFT)
            else prefs[KEY_TRANSACTION_DRAFT] = encryptField(rawDraft)
        }
    }

    suspend fun clearTransactionDraft() {
        dataStore.edit { prefs -> prefs.remove(KEY_TRANSACTION_DRAFT) }
    }
}
