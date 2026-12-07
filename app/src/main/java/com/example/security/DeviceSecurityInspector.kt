package com.example.security

import android.app.KeyguardManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import android.provider.Settings
import androidx.biometric.BiometricManager
import com.example.model.BiometricCapabilityStatus
import com.example.model.DeviceSecurityReport
import com.example.model.PlayIntegrityVerdictStatus
import com.example.model.SecurityRiskLevel
import java.io.File

/**
 * Inspects Android device integrity and authentication readiness:
 * 1. Root Detection (su binaries, Magisk/SuperSU packages, test-keys, writable /system).
 * 2. Developer Options, USB Debugging (ADB), Wireless Debugging, and Debugger Detection.
 * 3. Biometric (Fingerprint / Face ID / Iris) and Device Screen-Lock PIN/Pattern/Password readiness.
 * 4. APK signature SHA-256 anti-tamper check, Hardware CryptoObject binding & Play Integrity verdict.
 */
class DeviceSecurityInspector(
    context: Context,
    private val keystoreReadyCheck: () -> Boolean = { SecureCredentialVault(context).verifyKeystoreReady() },
    private val cryptoBoundCheck: () -> Boolean = { SecureCredentialVault(context).isHardwareCryptoBiometricBound() }
) {

    private val appContext = context.applicationContext

    fun inspect(
        playIntegrityStatus: PlayIntegrityVerdictStatus = PlayIntegrityVerdictStatus.NOT_CHECKED,
        playIntegrityDetail: String = "ยังไม่ได้เรียก Play Integrity API"
    ): DeviceSecurityReport {
        val rootSignals = collectRootSignals()
        val devSignals = collectDeveloperSignals()
        val isEmulator = detectEmulator()
        val hasDeviceLock = isDeviceLockScreenConfigured()
        val biometricCap = inspectBiometricCapability(hasDeviceLock)
        val keystoreOk = runCatching { keystoreReadyCheck() }.getOrDefault(false)
        val cryptoBound = runCatching { cryptoBoundCheck() }.getOrDefault(false)
        val pkgIntegrity = runCatching {
            PlayIntegrityVerifier.inspectLocalPackageIntegrity(appContext)
        }.getOrNull()

        return evaluateSignals(
            rootIndicators = rootSignals.indicators,
            isDeveloperModeEnabled = devSignals.developerOptionsEnabled,
            isAdbEnabled = devSignals.adbEnabled,
            isWirelessAdbEnabled = devSignals.wirelessAdbEnabled,
            isDebuggerAttached = devSignals.debuggerAttached,
            developerIndicators = devSignals.indicators,
            isEmulator = isEmulator,
            biometricCapability = biometricCap,
            hasDeviceScreenLock = hasDeviceLock,
            keystoreHardwareReady = keystoreOk,
            apkSignatureSha256 = pkgIntegrity?.apkSignatureSha256.orEmpty(),
            isApkTampered = pkgIntegrity?.isApkTampered == true,
            tamperIndicators = pkgIntegrity?.tamperIndicators.orEmpty(),
            playIntegrityStatus = playIntegrityStatus,
            playIntegrityDetail = playIntegrityDetail,
            cryptoObjectBound = cryptoBound
        )
    }

    private data class RootProbeResult(val indicators: List<String>)
    private data class DevProbeResult(
        val developerOptionsEnabled: Boolean,
        val adbEnabled: Boolean,
        val wirelessAdbEnabled: Boolean,
        val debuggerAttached: Boolean,
        val indicators: List<String>
    )

    private fun collectRootSignals(): RootProbeResult {
        val indicators = mutableListOf<String>()

        val tags = Build.TAGS.orEmpty()
        if (tags.contains("test-keys", ignoreCase = true)) {
            indicators += "Build tags: test-keys"
        }

        val suPathHits = ROOT_BINARY_PATHS.filter { path ->
            runCatching { File(path).exists() }.getOrDefault(false)
        }
        if (suPathHits.isNotEmpty()) {
            indicators += "พบไฟล์ root/su: ${suPathHits.take(2).joinToString(", ")}"
        }

        val pm = appContext.packageManager
        val rootApps = ROOT_PACKAGE_NAMES.filter { pkg -> isPackageInstalled(pm, pkg) }
        if (rootApps.isNotEmpty()) {
            indicators += "พบแอปจัดการ Root: ${rootApps.joinToString(", ")}"
        }

        val rwSystemPaths = listOf("/system", "/system/bin", "/vendor/bin").filter { dir ->
            runCatching {
                val f = File(dir)
                f.exists() && f.canWrite()
            }.getOrDefault(false)
        }
        if (rwSystemPaths.isNotEmpty()) {
            indicators += "พาร์ติชันระบบเขียนทับได้ (${rwSystemPaths.first()})"
        }

        return RootProbeResult(indicators = indicators)
    }

    private fun collectDeveloperSignals(): DevProbeResult {
        val cr = appContext.contentResolver
        val devEnabled = runCatching {
            Settings.Global.getInt(cr, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) != 0
        }.getOrDefault(false)
        val adbEnabled = runCatching {
            Settings.Global.getInt(cr, Settings.Global.ADB_ENABLED, 0) != 0
        }.getOrDefault(false)
        val wirelessAdbEnabled = runCatching {
            Settings.Global.getInt(cr, "adb_wifi_enabled", 0) != 0
        }.getOrDefault(false)
        val debuggerAttached = runCatching { Debug.isDebuggerConnected() || Debug.waitingForDebugger() }.getOrDefault(false)
        val appDebuggable = (appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

        val indicators = mutableListOf<String>()
        if (devEnabled) indicators += "เปิดโหมดนักพัฒนา (Developer Options)"
        if (adbEnabled) indicators += "เปิด USB Debugging (ADB)"
        if (wirelessAdbEnabled) indicators += "เปิด Wireless Debugging"
        if (debuggerAttached) indicators += "มี Debugger กำลังเชื่อมต่อ"
        if (appDebuggable && (devEnabled || adbEnabled || debuggerAttached)) {
            indicators += "รันในบิลด์ Debuggable"
        }

        return DevProbeResult(
            developerOptionsEnabled = devEnabled,
            adbEnabled = adbEnabled,
            wirelessAdbEnabled = wirelessAdbEnabled,
            debuggerAttached = debuggerAttached,
            indicators = indicators
        )
    }

    private fun isDeviceLockScreenConfigured(): Boolean {
        val km = appContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return false
        return runCatching { km.isDeviceSecure }.getOrDefault(false)
    }

    private fun inspectBiometricCapability(hasDeviceScreenLock: Boolean): BiometricCapabilityStatus {
        val bm = BiometricManager.from(appContext)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val strongOrCred = bm.canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
            val weakOrCred = bm.canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
            val biometricOnly = bm.canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.BIOMETRIC_WEAK
            )
            when {
                strongOrCred == BiometricManager.BIOMETRIC_SUCCESS ||
                    (weakOrCred == BiometricManager.BIOMETRIC_SUCCESS && biometricOnly == BiometricManager.BIOMETRIC_SUCCESS) ->
                    BiometricCapabilityStatus.AVAILABLE_STRONG_AND_CREDENTIAL
                biometricOnly == BiometricManager.BIOMETRIC_SUCCESS ->
                    BiometricCapabilityStatus.AVAILABLE_BIOMETRIC_ONLY
                hasDeviceScreenLock || weakOrCred == BiometricManager.BIOMETRIC_SUCCESS ->
                    BiometricCapabilityStatus.AVAILABLE_PIN_OR_PATTERN_ONLY
                weakOrCred == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ->
                    BiometricCapabilityStatus.NOT_ENROLLED
                else -> BiometricCapabilityStatus.UNAVAILABLE
            }
        } else {
            @Suppress("DEPRECATION")
            val legacyBio = bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)
            when {
                legacyBio == BiometricManager.BIOMETRIC_SUCCESS && hasDeviceScreenLock ->
                    BiometricCapabilityStatus.AVAILABLE_STRONG_AND_CREDENTIAL
                legacyBio == BiometricManager.BIOMETRIC_SUCCESS ->
                    BiometricCapabilityStatus.AVAILABLE_BIOMETRIC_ONLY
                hasDeviceScreenLock ->
                    BiometricCapabilityStatus.AVAILABLE_PIN_OR_PATTERN_ONLY
                legacyBio == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ->
                    BiometricCapabilityStatus.NOT_ENROLLED
                else -> BiometricCapabilityStatus.UNAVAILABLE
            }
        }
    }

    private fun isPackageInstalled(pm: PackageManager, pkg: String): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(pkg, 0)
            }
            true
        }.getOrDefault(false)
    }

    private fun detectEmulator(): Boolean {
        val fp = Build.FINGERPRINT.orEmpty().lowercase()
        val model = Build.MODEL.orEmpty().lowercase()
        val manuf = Build.MANUFACTURER.orEmpty().lowercase()
        val hw = Build.HARDWARE.orEmpty().lowercase()
        val product = Build.PRODUCT.orEmpty().lowercase()
        return fp.contains("generic") ||
            fp.contains("emulator") ||
            model.contains("sdk_gphone") ||
            model.contains("emulator") ||
            model.contains("android sdk built for") ||
            manuf.contains("genymotion") ||
            hw.contains("goldfish") ||
            hw.contains("ranchu") ||
            product.contains("sdk") ||
            product.contains("robolectric")
    }

    companion object {
        private val ROOT_BINARY_PATHS = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/su/bin/su",
            "/data/local/su",
            "/data/local/bin/su",
            "/data/local/xbin/su",
            "/system/sd/xbin/su",
            "/system/bin/.ext/.su",
            "/vendor/bin/su",
            "/system/app/Superuser.apk",
            "/sbin/.magisk",
            "/data/adb/magisk"
        )

        private val ROOT_PACKAGE_NAMES = listOf(
            "com.topjohnwu.magisk",
            "io.github.huskydg.magisk",
            "eu.chainfire.supersu",
            "com.koushikdutta.superuser",
            "com.noshufou.android.su",
            "me.phh.superuser",
            "com.kingroot.kinguser"
        )

        fun evaluateSignals(
            rootIndicators: List<String>,
            isDeveloperModeEnabled: Boolean,
            isAdbEnabled: Boolean,
            isWirelessAdbEnabled: Boolean,
            isDebuggerAttached: Boolean,
            developerIndicators: List<String>,
            isEmulator: Boolean,
            biometricCapability: BiometricCapabilityStatus,
            hasDeviceScreenLock: Boolean,
            keystoreHardwareReady: Boolean,
            apkSignatureSha256: String = "",
            isApkTampered: Boolean = false,
            tamperIndicators: List<String> = emptyList(),
            playIntegrityStatus: PlayIntegrityVerdictStatus = PlayIntegrityVerdictStatus.NOT_CHECKED,
            playIntegrityDetail: String = "ยังไม่ได้เรียก Play Integrity API",
            cryptoObjectBound: Boolean = false
        ): DeviceSecurityReport {
            val isRooted = rootIndicators.isNotEmpty()
            val integrityFailed = isApkTampered || playIntegrityStatus == PlayIntegrityVerdictStatus.FAILED_INTEGRITY
            val anyDevSignal = isDeveloperModeEnabled || isAdbEnabled || isWirelessAdbEnabled || isDebuggerAttached
            val riskLevel = when {
                isRooted || integrityFailed -> SecurityRiskLevel.HIGH_RISK
                anyDevSignal -> SecurityRiskLevel.ADVISORY
                else -> SecurityRiskLevel.SECURE
            }

            val summary = when (riskLevel) {
                SecurityRiskLevel.HIGH_RISK -> when {
                    isRooted ->
                        "ตรวจพบความเสี่ยงระดับสูง: อุปกรณ์มีสิทธิ์ Root (${rootIndicators.firstOrNull().orEmpty()}) — บล็อกโหมด LIVE อัตโนมัติ"
                    isApkTampered ->
                        "ตรวจพบการดัดแปลง APK/Hook (${tamperIndicators.firstOrNull().orEmpty()}) — บล็อกโหมด LIVE อัตโนมัติ"
                    else ->
                        "ไม่ผ่าน Play Integrity Check — บล็อกโหมด LIVE อัตโนมัติ"
                }
                SecurityRiskLevel.ADVISORY ->
                    "แจ้งเตือน: ${developerIndicators.joinToString(" • ").ifBlank { "เปิดโหมดนักพัฒนา / USB Debugging" }}"
                SecurityRiskLevel.SECURE ->
                    "อุปกรณ์ปลอดภัย ไม่พบการรูทหรือการดีบัก${if (isEmulator) " (Emulator)" else ""}"
            }

            return DeviceSecurityReport(
                isRooted = isRooted,
                rootIndicators = rootIndicators,
                isDeveloperModeEnabled = isDeveloperModeEnabled,
                isAdbEnabled = isAdbEnabled,
                isWirelessAdbEnabled = isWirelessAdbEnabled,
                isDebuggerAttached = isDebuggerAttached,
                isEmulator = isEmulator,
                developerIndicators = developerIndicators,
                biometricCapability = biometricCapability,
                biometricSummaryTh = biometricCapability.labelTh,
                hasDeviceScreenLock = hasDeviceScreenLock,
                keystoreHardwareReady = keystoreHardwareReady,
                securityRiskLevel = riskLevel,
                summaryMessage = summary,
                checkedAtMillis = System.currentTimeMillis(),
                apkSignatureSha256 = apkSignatureSha256,
                isApkTampered = isApkTampered,
                tamperIndicators = tamperIndicators,
                playIntegrityStatus = playIntegrityStatus,
                playIntegrityDetail = playIntegrityDetail,
                cryptoObjectBound = cryptoObjectBound
            )
        }
    }
}
