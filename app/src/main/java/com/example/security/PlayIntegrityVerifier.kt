package com.example.security

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.util.Base64
import com.example.BuildConfig
import com.example.model.PlayIntegrityVerdictStatus
import com.google.android.play.core.integrity.IntegrityManagerFactory
import com.google.android.play.core.integrity.StandardIntegrityManager.PrepareIntegrityTokenRequest
import com.google.android.play.core.integrity.StandardIntegrityManager.StandardIntegrityTokenRequest
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.security.MessageDigest
import kotlin.coroutines.resume

data class LocalPackageIntegrityResult(
    val apkSignatureSha256: String,
    val isApkTampered: Boolean,
    val tamperIndicators: List<String>,
    val installerPackage: String?
)

data class PlayIntegrityCheckOutcome(
    val status: PlayIntegrityVerdictStatus,
    val detail: String,
    val tokenPreview: String? = null
)

/**
 * Verifies APK signing certificate SHA-256, local runtime hook/tamper artifacts,
 * and invokes Google Play Standard Integrity API (`com.google.android.play:integrity`).
 */
object PlayIntegrityVerifier {

    private val HOOK_ARTIFACTS = listOf(
        "/data/local/tmp/frida-server",
        "/data/local/tmp/re.frida.server",
        "/system/framework/XposedBridge.jar"
    )

    private val HOOK_PACKAGES = listOf(
        "de.robv.android.xposed.installer",
        "org.meowcat.edxposed.manager",
        "org.lsposed.manager"
    )

    fun inspectLocalPackageIntegrity(context: Context): LocalPackageIntegrityResult {
        val pm = context.packageManager
        val pkgName = context.packageName
        val sigSha256 = extractApkSignatureSha256(pm, pkgName)
        val installer = extractInstallerPackage(pm, pkgName)
        val appDebuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val hookHits = detectHookIndicators(pm)
        return evaluateLocalIntegritySignals(
            apkSignatureSha256 = sigSha256,
            expectedBuildIsDebug = BuildConfig.DEBUG,
            manifestFlagDebuggable = appDebuggable,
            hookIndicators = hookHits,
            installerPackage = installer
        )
    }

    fun evaluateLocalIntegritySignals(
        apkSignatureSha256: String,
        expectedBuildIsDebug: Boolean,
        manifestFlagDebuggable: Boolean,
        hookIndicators: List<String>,
        installerPackage: String?
    ): LocalPackageIntegrityResult {
        val indicators = mutableListOf<String>()
        if (!expectedBuildIsDebug && manifestFlagDebuggable) {
            indicators += "APK Release ถูกแก้ไขเปิด FLAG_DEBUGGABLE"
        }
        if (hookIndicators.isNotEmpty()) {
            indicators += hookIndicators
        }
        val tampered = indicators.isNotEmpty()
        return LocalPackageIntegrityResult(
            apkSignatureSha256 = apkSignatureSha256,
            isApkTampered = tampered,
            tamperIndicators = indicators,
            installerPackage = installerPackage
        )
    }

    suspend fun checkStandardIntegrity(
        context: Context,
        cloudProjectNumberRaw: String,
        isOnline: Boolean,
        requestNonce: String = "iq_terminal_${System.currentTimeMillis()}"
    ): PlayIntegrityCheckOutcome {
        val projectNumber = cloudProjectNumberRaw.trim().toLongOrNull()
        if (projectNumber == null || projectNumber <= 0L) {
            return PlayIntegrityCheckOutcome(
                status = PlayIntegrityVerdictStatus.UNLINKED_OR_SIDELOAD,
                detail = "ยังไม่ได้ตั้งค่า Google Cloud Project Number (โหมด Sideload / Local Check)"
            )
        }
        if (!isOnline) {
            return PlayIntegrityCheckOutcome(
                status = PlayIntegrityVerdictStatus.UNAVAILABLE_OFFLINE,
                detail = "ออฟไลน์ — รอเชื่อมต่ออินเทอร์เน็ตเพื่อเช็ค Play Integrity API"
            )
        }

        return withTimeoutOrNull(6_000L) {
            try {
                val manager = IntegrityManagerFactory.createStandard(context.applicationContext)
                val tokenProvider = suspendCancellableCoroutine { cont ->
                    manager.prepareIntegrityToken(
                        PrepareIntegrityTokenRequest.builder()
                            .setCloudProjectNumber(projectNumber)
                            .build()
                    ).addOnSuccessListener { provider ->
                        if (cont.isActive) cont.resume(Result.success(provider))
                    }.addOnFailureListener { ex ->
                        if (cont.isActive) cont.resume(Result.failure(ex))
                    }
                }.getOrElse { ex ->
                    return@withTimeoutOrNull mapPlayIntegrityException(ex)
                }

                val requestHash = sha256Base64Url(requestNonce)
                val tokenResp = suspendCancellableCoroutine { cont ->
                    tokenProvider.request(
                        StandardIntegrityTokenRequest.builder()
                            .setRequestHash(requestHash)
                            .build()
                    ).addOnSuccessListener { resp ->
                        if (cont.isActive) cont.resume(Result.success(resp))
                    }.addOnFailureListener { ex ->
                        if (cont.isActive) cont.resume(Result.failure(ex))
                    }
                }.getOrElse { ex ->
                    return@withTimeoutOrNull mapPlayIntegrityException(ex)
                }

                val token = tokenResp.token().orEmpty()
                if (token.isNotBlank()) {
                    PlayIntegrityCheckOutcome(
                        status = PlayIntegrityVerdictStatus.VERIFIED_PLAY,
                        detail = "Play Integrity Standard Token ออกสำเร็จ (${token.length} chars)",
                        tokenPreview = token.take(18) + "..."
                    )
                } else {
                    PlayIntegrityCheckOutcome(
                        status = PlayIntegrityVerdictStatus.FAILED_INTEGRITY,
                        detail = "Play Integrity ตอบกลับ Token ว่าง"
                    )
                }
            } catch (ex: Throwable) {
                mapPlayIntegrityException(ex)
            }
        } ?: PlayIntegrityCheckOutcome(
            status = PlayIntegrityVerdictStatus.UNAVAILABLE_OFFLINE,
            detail = "Play Integrity API หมดเวลาเชื่อมต่อ (Timeout 6s)"
        )
    }

    private fun mapPlayIntegrityException(ex: Throwable): PlayIntegrityCheckOutcome {
        val msg = ex.message.orEmpty()
        return when {
            msg.contains("APP_NOT_INSTALLED", ignoreCase = true) ||
                msg.contains("NOT_FOUND", ignoreCase = true) ||
                msg.contains("PLAY_SERVICES", ignoreCase = true) ||
                msg.contains("PLAY_STORE", ignoreCase = true) ||
                msg.contains("CANNOT_BIND", ignoreCase = true) -> {
                PlayIntegrityCheckOutcome(
                    status = PlayIntegrityVerdictStatus.UNLINKED_OR_SIDELOAD,
                    detail = "APK นี้ติดตั้งแบบ Sideload หรือ Play Services ไม่พร้อม (${msg.take(64)})"
                )
            }
            msg.contains("NETWORK", ignoreCase = true) -> {
                PlayIntegrityCheckOutcome(
                    status = PlayIntegrityVerdictStatus.UNAVAILABLE_OFFLINE,
                    detail = "เครือข่ายไม่พร้อมสำหรับการตรวจสอบ Play Integrity"
                )
            }
            else -> {
                PlayIntegrityCheckOutcome(
                    status = PlayIntegrityVerdictStatus.FAILED_INTEGRITY,
                    detail = "Play Integrity ไม่ผ่าน/ปฏิเสธ: ${msg.ifBlank { ex::class.java.simpleName }.take(80)}"
                )
            }
        }
    }

    private fun extractApkSignatureSha256(pm: PackageManager, pkgName: String): String {
        return runCatching {
            val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(pkgName, PackageManager.GET_SIGNING_CERTIFICATES)
                val signingInfo = info.signingInfo
                if (signingInfo == null) emptyArray()
                else if (signingInfo.hasMultipleSigners()) signingInfo.apkContentsSigners
                else signingInfo.signingCertificateHistory
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(pkgName, PackageManager.GET_SIGNATURES).signatures ?: emptyArray()
            }
            val first = signatures.firstOrNull() ?: return@runCatching ""
            val digest = MessageDigest.getInstance("SHA-256").digest(first.toByteArray())
            digest.joinToString(":") { "%02X".format(it) }
        }.getOrDefault("")
    }

    private fun extractInstallerPackage(pm: PackageManager, pkgName: String): String? {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                pm.getInstallSourceInfo(pkgName).installingPackageName
            } else {
                @Suppress("DEPRECATION")
                pm.getInstallerPackageName(pkgName)
            }
        }.getOrNull()
    }

    private fun detectHookIndicators(pm: PackageManager): List<String> {
        val hits = mutableListOf<String>()
        HOOK_ARTIFACTS.forEach { path ->
            if (runCatching { File(path).exists() }.getOrDefault(false)) {
                hits += "พบไฟล์ Hook/Instrumentation: $path"
            }
        }
        HOOK_PACKAGES.forEach { pkg ->
            val installed = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(pkg, 0)
                }
                true
            }.getOrDefault(false)
            if (installed) {
                hits += "พบเฟรมเวิร์ก Hook: $pkg"
            }
        }
        return hits
    }

    private fun sha256Base64Url(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }
}
