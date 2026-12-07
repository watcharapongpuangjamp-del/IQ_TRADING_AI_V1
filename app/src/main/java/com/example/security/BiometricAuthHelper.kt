package com.example.security

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * Coordinates Android BiometricPrompt (Fingerprint / Face ID / Iris) with automatic
 * fallback to device screen-lock credentials (PIN / Pattern / Password) across API 24..35+.
 */
object BiometricAuthHelper {

    fun Context.findFragmentActivity(): FragmentActivity? {
        var current: Context? = this
        while (current is ContextWrapper) {
            if (current is FragmentActivity) return current
            current = current.baseContext
        }
        return null
    }

    fun buildEnrollSettingsIntent(): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(Settings.ACTION_BIOMETRIC_ENROLL).apply {
                putExtra(
                    Settings.EXTRA_BIOMETRIC_AUTHENTICATORS_ALLOWED,
                    BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.BIOMETRIC_WEAK or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL
                )
            }
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS)
        }
    }

    fun openSecuritySettings(context: Context) {
        val intent = buildEnrollSettingsIntent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val fallback = Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
            .onFailure { runCatching { context.startActivity(fallback) } }
    }
}

class BiometricAuthenticatorController(
    private val launchAuth: (
        title: String,
        subtitle: String,
        onResult: (Boolean, String?) -> Unit
    ) -> Unit,
    private val launchCryptoAuth: (
        title: String,
        subtitle: String,
        cipher: javax.crypto.Cipher?,
        onResult: (Boolean, javax.crypto.Cipher?, String?) -> Unit
    ) -> Unit = { title, subtitle, _, cb ->
        launchAuth(title, subtitle) { granted, msg -> cb(granted, null, msg) }
    }
) {
    fun authenticate(
        title: String = "ยืนยันตัวตนเพื่อเข้าถึงข้อมูลเข้ารหัส",
        subtitle: String = "ใช้ลายนิ้วมือ Face ID หรือ PIN/รหัสผ่านของอุปกรณ์",
        onResult: (granted: Boolean, message: String?) -> Unit
    ) {
        launchAuth(title, subtitle, onResult)
    }

    fun authenticateWithCryptoObject(
        title: String = "ยืนยัน Hardware Biometric Key",
        subtitle: String = "สแกนลายนิ้วมือ/ใบหน้า (Class 3) เพื่อปลดล็อกกุญแจฮาร์ดแวร์ AES-256",
        cipher: javax.crypto.Cipher?,
        onResult: (granted: Boolean, unlockedCipher: javax.crypto.Cipher?, message: String?) -> Unit
    ) {
        launchCryptoAuth(title, subtitle, cipher, onResult)
    }
}

@Composable
fun rememberBiometricAuthenticator(): BiometricAuthenticatorController {
    val context = LocalContext.current
    val activity = remember(context) {
        with(BiometricAuthHelper) { context.findFragmentActivity() }
    }
    var pendingCallback by remember { mutableStateOf<((Boolean, String?) -> Unit)?>(null) }
    val currentPending by rememberUpdatedState(pendingCallback)

    @Suppress("DEPRECATION")
    val deviceCredentialLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val cb = currentPending
        pendingCallback = null
        if (result.resultCode == Activity.RESULT_OK) {
            cb?.invoke(true, null)
        } else {
            cb?.invoke(false, "ยกเลิกการยืนยัน PIN / รหัสผ่านอุปกรณ์")
        }
    }

    return remember(activity, context) {
        val standardAuth: (String, String, (Boolean, String?) -> Unit) -> Unit = { title, subtitle, onResult ->
            if (activity == null || activity.isFinishing || activity.isDestroyed) {
                onResult(false, "ไม่สามารถเปิดหน้าต่างยืนยันตัวตนได้ในบริบทปัจจุบัน")
            } else {
                val keyguard = activity.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                val hasDeviceLock = runCatching { keyguard?.isDeviceSecure == true }.getOrDefault(false)
                val biometricManager = BiometricManager.from(activity)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val allowed = BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.BIOMETRIC_WEAK or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL
                    val canAuth = biometricManager.canAuthenticate(allowed)
                    if (canAuth != BiometricManager.BIOMETRIC_SUCCESS && !hasDeviceLock) {
                        onResult(false, "อุปกรณ์ยังไม่ได้ตั้งค่าลายนิ้วมือ, Face ID หรือ PIN ล็อกหน้าจอ")
                    } else {
                        val executor = ContextCompat.getMainExecutor(activity)
                        val prompt = BiometricPrompt(
                            activity,
                            executor,
                            object : BiometricPrompt.AuthenticationCallback() {
                                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                                    onResult(true, null)
                                }

                                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                                    onResult(false, errString.toString())
                                }
                            }
                        )
                        val promptInfo = BiometricPrompt.PromptInfo.Builder()
                            .setTitle(title)
                            .setSubtitle(subtitle)
                            .setAllowedAuthenticators(allowed)
                            .build()
                        runCatching { prompt.authenticate(promptInfo) }.onFailure { err ->
                            onResult(false, err.message ?: "ไม่สามารถเปิด BiometricPrompt ได้")
                        }
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val canLegacyBio = biometricManager.canAuthenticate(
                        BiometricManager.Authenticators.BIOMETRIC_WEAK
                    ) == BiometricManager.BIOMETRIC_SUCCESS

                    val launchLegacyPin: () -> Unit = {
                        @Suppress("DEPRECATION")
                        val intent = keyguard?.createConfirmDeviceCredentialIntent(title, subtitle)
                        if (intent != null) {
                            pendingCallback = onResult
                            runCatching { deviceCredentialLauncher.launch(intent) }.onFailure { err ->
                                pendingCallback = null
                                onResult(false, err.message ?: "ไม่สามารถเปิดหน้าจอยืนยัน PIN ได้")
                            }
                        } else {
                            onResult(false, "อุปกรณ์ยังไม่ได้ตั้งค่า PIN / รหัสผ่านล็อกหน้าจอ")
                        }
                    }

                    if (canLegacyBio) {
                        val executor = ContextCompat.getMainExecutor(activity)
                        val prompt = BiometricPrompt(
                            activity,
                            executor,
                            object : BiometricPrompt.AuthenticationCallback() {
                                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                                    onResult(true, null)
                                }

                                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                                    if (errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON && hasDeviceLock) {
                                        launchLegacyPin()
                                    } else {
                                        onResult(false, errString.toString())
                                    }
                                }
                            }
                        )
                        @Suppress("DEPRECATION")
                        val promptInfo = BiometricPrompt.PromptInfo.Builder()
                            .setTitle(title)
                            .setSubtitle(subtitle)
                            .setNegativeButtonText(
                                if (hasDeviceLock) "ใช้ PIN / รหัสผ่านอุปกรณ์" else "ยกเลิก"
                            )
                            .build()
                        runCatching { prompt.authenticate(promptInfo) }.onFailure {
                            if (hasDeviceLock) launchLegacyPin()
                            else onResult(false, it.message ?: "ไม่สามารถยืนยันตัวตนได้")
                        }
                    } else if (hasDeviceLock) {
                        launchLegacyPin()
                    } else {
                        onResult(false, "อุปกรณ์ยังไม่ได้ตั้งค่าลายนิ้วมือ, Face ID หรือ PIN ล็อกหน้าจอ")
                    }
                }
            }
        }

        val cryptoAuth: (
            String,
            String,
            javax.crypto.Cipher?,
            (Boolean, javax.crypto.Cipher?, String?) -> Unit
        ) -> Unit = { title, subtitle, cipher, onResult ->
            if (cipher == null || activity == null || activity.isFinishing || activity.isDestroyed) {
                standardAuth(title, subtitle) { granted, msg -> onResult(granted, null, msg) }
            } else {
                val biometricManager = BiometricManager.from(activity)
                val strongCapable = biometricManager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
                    BiometricManager.BIOMETRIC_SUCCESS
                if (!strongCapable) {
                    standardAuth(title, subtitle) { granted, msg -> onResult(granted, null, msg) }
                } else {
                    val executor = ContextCompat.getMainExecutor(activity)
                    val prompt = BiometricPrompt(
                        activity,
                        executor,
                        object : BiometricPrompt.AuthenticationCallback() {
                            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                                onResult(true, result.cryptoObject?.cipher, null)
                            }

                            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                                if (errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON) {
                                    standardAuth(title, subtitle) { granted, msg -> onResult(granted, null, msg) }
                                } else {
                                    onResult(false, null, errString.toString())
                                }
                            }
                        }
                    )
                    val promptInfo = BiometricPrompt.PromptInfo.Builder()
                        .setTitle(title)
                        .setSubtitle(subtitle)
                        .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                        .setNegativeButtonText("ใช้ PIN / ยกเลิก")
                        .build()
                    runCatching {
                        prompt.authenticate(promptInfo, BiometricPrompt.CryptoObject(cipher))
                    }.onFailure {
                        standardAuth(title, subtitle) { granted, msg -> onResult(granted, null, msg) }
                    }
                }
            }
        }

        BiometricAuthenticatorController(
            launchAuth = standardAuth,
            launchCryptoAuth = cryptoAuth
        )
    }
}
