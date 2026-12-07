package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CellTower
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.GppBad
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.VpnLock
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.BiometricCapabilityStatus
import com.example.model.DeviceSecurityReport
import com.example.model.InternetConnectionStatus
import com.example.model.NetworkTransportType
import com.example.model.PlayIntegrityVerdictStatus
import com.example.model.PracticeConnectionMode
import com.example.model.SavedCredentialSummary
import com.example.model.SecurityRiskLevel
import com.example.model.SecurityVaultPreferences
import com.example.model.UnlockedCredentialSecret
import com.example.security.BiometricAuthHelper
import com.example.security.rememberBiometricAuthenticator
import com.example.ui.theme.LocalTradingColors
import javax.crypto.Cipher

@Composable
fun CompactStatusStrip(
    internetStatus: InternetConnectionStatus,
    deviceSecurity: DeviceSecurityReport,
    onRefreshStatus: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tradingColors = LocalTradingColors.current
    var showDetailDialog by remember { mutableStateOf(false) }

    val netColor = when {
        !internetStatus.isConnected -> tradingColors.bearish
        !internetStatus.isValidated -> tradingColors.warning
        else -> tradingColors.bullish
    }
    val netBg = when {
        !internetStatus.isConnected -> tradingColors.bearishContainer
        !internetStatus.isValidated -> tradingColors.warningContainer
        else -> tradingColors.bullishContainer
    }
    val netIcon = transportIcon(internetStatus)
    val netLabel = when {
        !internetStatus.isConnected -> "ออฟไลน์ (Offline)"
        !internetStatus.isValidated -> "${internetStatus.transportType.labelTh} • รอยืนยันเน็ต"
        else -> "ออนไลน์ • ${internetStatus.transportType.labelTh}"
    }

    val secColor = when (deviceSecurity.securityRiskLevel) {
        SecurityRiskLevel.HIGH_RISK -> tradingColors.bearish
        SecurityRiskLevel.ADVISORY -> tradingColors.warning
        SecurityRiskLevel.SECURE -> tradingColors.cyan
    }
    val secBg = when (deviceSecurity.securityRiskLevel) {
        SecurityRiskLevel.HIGH_RISK -> tradingColors.bearishContainer
        SecurityRiskLevel.ADVISORY -> tradingColors.warningContainer
        SecurityRiskLevel.SECURE -> tradingColors.cyanContainer
    }
    val secIcon = when (deviceSecurity.securityRiskLevel) {
        SecurityRiskLevel.HIGH_RISK -> Icons.Rounded.GppBad
        SecurityRiskLevel.ADVISORY -> Icons.Rounded.Code
        SecurityRiskLevel.SECURE -> Icons.Rounded.VerifiedUser
    }

    if (showDetailDialog) {
        DeviceAndNetworkDetailDialog(
            internetStatus = internetStatus,
            deviceSecurity = deviceSecurity,
            onRefresh = onRefreshStatus,
            onDismiss = { showDetailDialog = false }
        )
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            color = netBg,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, netColor.copy(alpha = 0.55f)),
            modifier = Modifier
                .weight(1f)
                .clickable { showDetailDialog = true }
                .testTag("internet_status_pill")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(netIcon, contentDescription = netLabel, tint = netColor, modifier = Modifier.size(16.dp))
                Text(
                    text = netLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = netColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Surface(
            color = secBg,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, secColor.copy(alpha = 0.55f)),
            modifier = Modifier
                .weight(1f)
                .clickable { showDetailDialog = true }
                .testTag("device_integrity_pill")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(secIcon, contentDescription = deviceSecurity.securityRiskLevel.labelTh, tint = secColor, modifier = Modifier.size(16.dp))
                Text(
                    text = deviceSecurity.securityRiskLevel.labelTh,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = secColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun DeviceAndNetworkDetailDialog(
    internetStatus: InternetConnectionStatus,
    deviceSecurity: DeviceSecurityReport,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val tradingColors = LocalTradingColors.current

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "สถานะอินเทอร์เน็ต & ความปลอดภัยอุปกรณ์",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "เครือข่ายอินเทอร์เน็ต: ${internetStatus.labelTh} (${internetStatus.transportType.labelTh})",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (internetStatus.isConnected) tradingColors.bullish else tradingColors.bearish
                )
                Text(
                    text = internetStatus.detailTh,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                HorizontalDivider(color = tradingColors.cardBorder)

                Text(
                    text = "การตรวจจับสิทธิ์ Root: ${if (deviceSecurity.isRooted) "พบความเสี่ยง" else "ปลอดภัย (ไม่พบ Root)"}",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (deviceSecurity.isRooted) tradingColors.bearish else tradingColors.bullish
                )
                if (deviceSecurity.rootIndicators.isNotEmpty()) {
                    deviceSecurity.rootIndicators.forEach { reason ->
                        Text(
                            text = "• $reason",
                            style = MaterialTheme.typography.labelSmall,
                            color = tradingColors.bearish
                        )
                    }
                }

                val devActive = deviceSecurity.isDeveloperModeEnabled ||
                    deviceSecurity.isAdbEnabled ||
                    deviceSecurity.isWirelessAdbEnabled ||
                    deviceSecurity.isDebuggerAttached
                Text(
                    text = "โหมดนักพัฒนา / USB Debug: ${if (devActive) "เปิดใช้งานอยู่" else "ปิดอยู่"}",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (devActive) tradingColors.warning else tradingColors.bullish
                )
                if (deviceSecurity.developerIndicators.isNotEmpty()) {
                    deviceSecurity.developerIndicators.forEach { reason ->
                        Text(
                            text = "• $reason",
                            style = MaterialTheme.typography.labelSmall,
                            color = tradingColors.warning
                        )
                    }
                }

                HorizontalDivider(color = tradingColors.cardBorder)

                Text(
                    text = "การยืนยันตัวตน & เข้ารหัสอุปกรณ์:",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "• ${deviceSecurity.biometricSummaryTh}\n• Hardware Keystore AES-256: ${if (deviceSecurity.keystoreHardwareReady) "พร้อมใช้งาน" else "โหมดหน่วยความจำสำรอง"}\n• Biometric CryptoObject: ${if (deviceSecurity.cryptoObjectBound) "ผูกกุญแจฮาร์ดแวร์แล้ว" else "โหมด PIN/รหัสผ่าน"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                HorizontalDivider(color = tradingColors.cardBorder)

                val piColor = when (deviceSecurity.playIntegrityStatus) {
                    PlayIntegrityVerdictStatus.VERIFIED_PLAY -> tradingColors.bullish
                    PlayIntegrityVerdictStatus.FAILED_INTEGRITY -> tradingColors.bearish
                    else -> tradingColors.warning
                }
                Text(
                    text = "Play Integrity & APK Anti-Tamper:",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "• ${deviceSecurity.playIntegrityStatus.labelTh}\n• ${deviceSecurity.playIntegrityDetail}",
                    style = MaterialTheme.typography.labelSmall,
                    color = piColor
                )
                val sigPreview = if (deviceSecurity.apkSignatureSha256.length > 26) {
                    deviceSecurity.apkSignatureSha256.take(26) + "..."
                } else {
                    deviceSecurity.apkSignatureSha256.ifBlank { "ไม่พบลายเซ็น" }
                }
                Text(
                    text = "• ลายเซ็น APK (SHA-256): $sigPreview\n• Anti-Tamper: ${if (deviceSecurity.isApkTampered) "ตรวจพบการแก้ไข/Hook" else "ไม่พบการดัดแปลง APK"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (deviceSecurity.isApkTampered) tradingColors.bearish else MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (deviceSecurity.tamperIndicators.isNotEmpty()) {
                    deviceSecurity.tamperIndicators.forEach { hit ->
                        Text(
                            text = "• $hit",
                            style = MaterialTheme.typography.labelSmall,
                            color = tradingColors.bearish
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onRefresh() },
                modifier = Modifier.testTag("security_dialog_refresh_button")
            ) {
                Text("รีเฟรชผลตรวจ", color = tradingColors.cyan, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (deviceSecurity.biometricCapability == BiometricCapabilityStatus.NOT_ENROLLED) {
                    TextButton(onClick = { BiometricAuthHelper.openSecuritySettings(context) }) {
                        Text("ตั้งค่า PIN/ลายนิ้วมือ", color = tradingColors.warning)
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("ปิด")
                }
            }
        },
        containerColor = tradingColors.surfaceElevated,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurface
    )
}

@Composable
fun SecurityAndCredentialVaultSection(
    internetStatus: InternetConnectionStatus,
    deviceSecurity: DeviceSecurityReport,
    vaultPrefs: SecurityVaultPreferences,
    savedCredentials: List<SavedCredentialSummary>,
    onRefreshStatus: () -> Unit,
    onUpdateSecurityPrefs: (SecurityVaultPreferences) -> Unit,
    onSaveCredential: (label: String, username: String, password: String, mode: PracticeConnectionMode) -> Unit,
    onUnlockCredential: (id: String) -> UnlockedCredentialSecret?,
    onDeleteCredential: (id: String) -> Unit,
    onFeedbackMessage: (String) -> Unit,
    isHardwareBioBound: Boolean = deviceSecurity.cryptoObjectBound,
    onPrepareHardwareEnrollCipher: () -> Cipher? = { null },
    onCompleteHardwareEnroll: (Cipher) -> Boolean = { false },
    onPrepareHardwareUnlockCipher: () -> Cipher? = { null },
    onUnlockCredentialWithCipher: (id: String, unlockedCipher: Cipher?) -> UnlockedCredentialSecret? = { id, _ ->
        onUnlockCredential(id)
    },
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val tradingColors = LocalTradingColors.current
    val biometricAuth = rememberBiometricAuthenticator()

    var showAddDialog by remember { mutableStateOf(false) }
    var revealedSecret by remember { mutableStateOf<UnlockedCredentialSecret?>(null) }
    var cloudProjectInput by remember(vaultPrefs.playIntegrityCloudProjectNumber) {
        mutableStateOf(vaultPrefs.playIntegrityCloudProjectNumber)
    }

    if (showAddDialog) {
        AddCredentialDialog(
            onDismiss = { showAddDialog = false },
            onSave = { label, user, pass, mode ->
                showAddDialog = false
                onSaveCredential(label, user, pass, mode)
            }
        )
    }

    revealedSecret?.let { secret ->
        var showPlainPassword by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { revealedSecret = null },
            title = { Text("ข้อมูลที่ถอดรหัสแล้ว • ${secret.label}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "โหมด: ${secret.connectionMode.label}",
                        style = MaterialTheme.typography.labelSmall,
                        color = tradingColors.cyan
                    )
                    Text(
                        text = "ชื่อผู้ใช้ / อีเมล:",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = secret.username,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.testTag("revealed_vault_username")
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "รหัสผ่าน:",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = if (showPlainPassword) secret.password else "••••••••••••",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold,
                                color = tradingColors.bullish,
                                modifier = Modifier.testTag("revealed_vault_password")
                            )
                        }
                        IconButton(
                            onClick = { showPlainPassword = !showPlainPassword },
                            modifier = Modifier.testTag("revealed_toggle_password")
                        ) {
                            Icon(
                                imageVector = if (showPlainPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = if (showPlainPassword) "ซ่อนรหัสผ่าน" else "แสดงรหัสผ่าน"
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { revealedSecret = null }) {
                    Text("ปิดและล็อกกลับ", color = tradingColors.cyan, fontWeight = FontWeight.Bold)
                }
            },
            containerColor = tradingColors.surfaceElevated,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            textContentColor = MaterialTheme.colorScheme.onSurface
        )
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Card A: Internet Connection & Device Integrity Monitor
        Surface(
            color = tradingColors.surfaceElevated,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(
                1.dp,
                when (deviceSecurity.securityRiskLevel) {
                    SecurityRiskLevel.HIGH_RISK -> tradingColors.bearish.copy(alpha = 0.65f)
                    SecurityRiskLevel.ADVISORY -> tradingColors.warning.copy(alpha = 0.55f)
                    SecurityRiskLevel.SECURE -> tradingColors.cardBorder
                }
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("device_security_monitor_card")
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Security, contentDescription = null, tint = tradingColors.cyan)
                        Text(
                            text = "ตรวจสอบเครือข่าย & ความปลอดภัยเครื่อง",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    IconButton(
                        onClick = onRefreshStatus,
                        modifier = Modifier.testTag("refresh_network_security_button")
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "รีเฟรชการตรวจสอบ", tint = tradingColors.cyan)
                    }
                }

                CompactStatusStrip(
                    internetStatus = internetStatus,
                    deviceSecurity = deviceSecurity,
                    onRefreshStatus = onRefreshStatus
                )

                Text(
                    text = "เครือข่าย: ${internetStatus.detailTh}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Text(
                    text = deviceSecurity.summaryMessage,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = when (deviceSecurity.securityRiskLevel) {
                        SecurityRiskLevel.HIGH_RISK -> tradingColors.bearish
                        SecurityRiskLevel.ADVISORY -> tradingColors.warning
                        SecurityRiskLevel.SECURE -> tradingColors.bullish
                    }
                )

                Text(
                    text = "การยืนยันตัวตนอุปกรณ์: ${deviceSecurity.biometricSummaryTh}",
                    style = MaterialTheme.typography.labelSmall,
                    color = tradingColors.cyan
                )

                if (deviceSecurity.biometricCapability == BiometricCapabilityStatus.NOT_ENROLLED) {
                    OutlinedButton(
                        onClick = { BiometricAuthHelper.openSecuritySettings(context) },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("open_biometric_enroll_button")
                    ) {
                        Icon(Icons.Rounded.Fingerprint, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("ตั้งค่าลายนิ้วมือ / Face ID / PIN ในเครื่อง")
                    }
                }

                HorizontalDivider(color = tradingColors.cardBorder)

                SecurityToggleRow(
                    title = "ล็อกแอปด้วยลายนิ้วมือ / Face ID / PIN เมื่อเปิดแอป",
                    subtitle = "บังคับยืนยันตัวตนก่อนเข้าดูพอร์ตและส่งคำสั่ง",
                    checked = vaultPrefs.biometricAppLockEnabled,
                    testTag = "toggle_biometric_app_lock",
                    onCheckedChange = { wantEnable ->
                        if (wantEnable) {
                            if (!deviceSecurity.biometricCapability.canAuthenticate) {
                                onFeedbackMessage("กรุณาตั้งค่าลายนิ้วมือ, Face ID หรือ PIN ล็อกหน้าจอในเครื่องก่อนเปิดใช้งาน")
                            } else {
                                biometricAuth.authenticate(
                                    title = "ยืนยันเพื่อเปิดใช้ล็อกแอปอัตโนมัติ",
                                    subtitle = "สแกนลายนิ้วมือ Face ID หรือใส่ PIN เครื่อง"
                                ) { granted, err ->
                                    if (granted) {
                                        onUpdateSecurityPrefs(vaultPrefs.copy(biometricAppLockEnabled = true))
                                    } else if (!err.isNullOrBlank()) {
                                        onFeedbackMessage(err)
                                    }
                                }
                            }
                        } else {
                            if (deviceSecurity.biometricCapability.canAuthenticate) {
                                biometricAuth.authenticate(
                                    title = "ยืนยันเพื่อปิดการล็อกแอป",
                                    subtitle = "สแกนลายนิ้วมือ Face ID หรือใส่ PIN เครื่อง"
                                ) { granted, err ->
                                    if (granted) {
                                        onUpdateSecurityPrefs(vaultPrefs.copy(biometricAppLockEnabled = false))
                                    } else if (!err.isNullOrBlank()) {
                                        onFeedbackMessage(err)
                                    }
                                }
                            } else {
                                onUpdateSecurityPrefs(vaultPrefs.copy(biometricAppLockEnabled = false))
                            }
                        }
                    }
                )

                SecurityToggleRow(
                    title = "บังคับสแกนนิ้ว / Face ID / PIN ก่อนเปิดดูหรือกรอกรหัสผ่าน",
                    subtitle = "ป้องกันผู้อื่นเปิดดูบัญชีที่บันทึกใน Keystore Vault",
                    checked = vaultPrefs.biometricAutofillEnabled,
                    testTag = "toggle_biometric_autofill",
                    onCheckedChange = { enabled ->
                        onUpdateSecurityPrefs(vaultPrefs.copy(biometricAutofillEnabled = enabled))
                    }
                )

                SecurityToggleRow(
                    title = "บล็อกโหมด LIVE อัตโนมัติหากตรวจพบเครื่อง Root",
                    subtitle = "Fail-Closed Guard ป้องกันความเสี่ยงจากอุปกรณ์ที่ไม่ปลอดภัย",
                    checked = vaultPrefs.blockLiveOnRootedDevice,
                    testTag = "toggle_block_live_root",
                    onCheckedChange = { enabled ->
                        onUpdateSecurityPrefs(vaultPrefs.copy(blockLiveOnRootedDevice = enabled))
                    }
                )

                SecurityToggleRow(
                    title = "ถอดรหัส Vault ด้วย Hardware Biometric CryptoObject",
                    subtitle = if (isHardwareBioBound) {
                        "ผูกกุญแจ BiometricKey แล้ว — ต้องสแกนชีวมิติระดับ Hardware Strong เพื่อปลดล็อก DEK"
                    } else {
                        "กดปุ่มด้านล่างเพื่อผูกกุญแจฮาร์ดแวร์ Biometric กับ Android Keystore"
                    },
                    checked = vaultPrefs.requireHardwareCryptoBiometric,
                    testTag = "toggle_hardware_crypto_bio",
                    onCheckedChange = { enabled ->
                        if (enabled && !isHardwareBioBound) {
                            onFeedbackMessage("กรุณากด 'ผูกกุญแจ Biometric CryptoObject' ด้านล่างก่อนเปิดใช้งานโหมด Strict")
                        } else {
                            onUpdateSecurityPrefs(vaultPrefs.copy(requireHardwareCryptoBiometric = enabled))
                        }
                    }
                )

                if (deviceSecurity.biometricCapability.canAuthenticate) {
                    OutlinedButton(
                        onClick = {
                            val cipher = onPrepareHardwareEnrollCipher()
                            if (cipher == null) {
                                onFeedbackMessage("อุปกรณ์นี้ยังไม่รองรับการสร้าง Hardware Biometric Cipher")
                            } else {
                                biometricAuth.authenticateWithCryptoObject(
                                    title = "ผูกกุญแจ Hardware Biometric",
                                    subtitle = "สแกนลายนิ้วมือหรือใบหน้าเพื่อสร้างกุญแจ CryptoObject AES-256",
                                    cipher = cipher
                                ) { granted, unlockedCipher, err ->
                                    if (granted && unlockedCipher != null) {
                                        val bound = onCompleteHardwareEnroll(unlockedCipher)
                                        if (bound) {
                                            onUpdateSecurityPrefs(
                                                vaultPrefs.copy(requireHardwareCryptoBiometric = true)
                                            )
                                        }
                                    } else if (!err.isNullOrBlank()) {
                                        onFeedbackMessage(err)
                                    }
                                }
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("bind_hardware_bio_button")
                    ) {
                        Icon(Icons.Rounded.Fingerprint, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (isHardwareBioBound) "รีเซ็ต/ผูกกุญแจ Biometric CryptoObject ใหม่"
                            else "ผูกกุญแจ Hardware Biometric CryptoObject"
                        )
                    }
                }

                HorizontalDivider(color = tradingColors.cardBorder)

                val piColor = when (deviceSecurity.playIntegrityStatus) {
                    PlayIntegrityVerdictStatus.VERIFIED_PLAY -> tradingColors.bullish
                    PlayIntegrityVerdictStatus.FAILED_INTEGRITY -> tradingColors.bearish
                    else -> tradingColors.cyan
                }
                Text(
                    text = "Play Integrity: ${deviceSecurity.playIntegrityStatus.labelTh}",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = piColor,
                    modifier = Modifier.testTag("play_integrity_status_text")
                )
                Text(
                    text = deviceSecurity.playIntegrityDetail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = cloudProjectInput,
                        onValueChange = { cloudProjectInput = it.filter { ch -> ch.isDigit() } },
                        label = { Text("GCP Project # (ไม่บังคับ)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("play_integrity_project_input")
                    )
                    OutlinedButton(
                        onClick = {
                            onUpdateSecurityPrefs(
                                vaultPrefs.copy(playIntegrityCloudProjectNumber = cloudProjectInput.trim())
                            )
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("save_play_integrity_project_button")
                    ) {
                        Text("ตรวจ Integrity")
                    }
                }
            }
        }

        // Card B: Encrypted Username & Password Vault
        Surface(
            color = tradingColors.surfaceElevated,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, tradingColors.cyan.copy(alpha = 0.45f)),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("credential_vault_card")
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Key, contentDescription = null, tint = tradingColors.bullish)
                        Column {
                            Text(
                                text = "คลังรหัสผ่านเข้ารหัส (Keystore AES-256)",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "ปลดล็อกด้วยลายนิ้วมือ, Face ID, PIN หรือรหัสล็อกเครื่อง",
                                style = MaterialTheme.typography.labelSmall,
                                color = tradingColors.cyan
                            )
                        }
                    }
                }

                Button(
                    onClick = { showAddDialog = true },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = tradingColors.cyan,
                        contentColor = tradingColors.surfaceCanvas
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("vault_add_credential_button")
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("บันทึกชื่อผู้ใช้ & รหัสผ่านใหม่", fontWeight = FontWeight.Bold)
                }

                if (savedCredentials.isEmpty()) {
                    Text(
                        text = "ยังไม่มีบัญชีที่บันทึกไว้ • เมื่อลงชื่อเข้าใช้แบบจดจำเซสชัน หรือกดปุ่มด้านบน ข้อมูลจะถูกเข้ารหัสเก็บในอุปกรณ์ทันที",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    savedCredentials.forEach { item ->
                        Surface(
                            color = MaterialTheme.colorScheme.surface,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, tradingColors.cardBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = item.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${item.usernameMasked} • ${item.connectionMode.label}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            val strictHardware = vaultPrefs.requireHardwareCryptoBiometric &&
                                                isHardwareBioBound &&
                                                deviceSecurity.biometricCapability.canAuthenticate
                                            if (strictHardware) {
                                                val unlockCipher = onPrepareHardwareUnlockCipher()
                                                if (unlockCipher == null) {
                                                    onFeedbackMessage("กุญแจ Hardware Biometric ถูกรีเซ็ต กรุณาผูกกุญแจใหม่")
                                                } else {
                                                    biometricAuth.authenticateWithCryptoObject(
                                                        title = "ถอดรหัส '${item.label}' (Hardware CryptoObject)",
                                                        subtitle = "สแกนลายนิ้วมือหรือใบหน้าเพื่อปลดล็อกกุญแจ AES-256",
                                                        cipher = unlockCipher
                                                    ) { granted, readyCipher, err ->
                                                        if (granted && readyCipher != null) {
                                                            val unlocked = onUnlockCredentialWithCipher(item.id, readyCipher)
                                                            if (unlocked != null) revealedSecret = unlocked
                                                            else onFeedbackMessage("ไม่พบหรือถอดรหัสข้อมูลบัญชีนี้ไม่ได้")
                                                        } else if (!err.isNullOrBlank()) {
                                                            onFeedbackMessage(err)
                                                        }
                                                    }
                                                }
                                            } else {
                                                val requireBio = vaultPrefs.biometricAutofillEnabled &&
                                                    deviceSecurity.biometricCapability.canAuthenticate
                                                if (requireBio) {
                                                    biometricAuth.authenticate(
                                                        title = "ปลดล็อกข้อมูล '${item.label}'",
                                                        subtitle = "ยืนยันด้วยลายนิ้วมือ, Face ID หรือ PIN อุปกรณ์"
                                                    ) { granted, err ->
                                                        if (granted) {
                                                            val unlocked = onUnlockCredentialWithCipher(item.id, null)
                                                            if (unlocked != null) revealedSecret = unlocked
                                                            else onFeedbackMessage("ไม่พบข้อมูลที่เข้ารหัสสำหรับบัญชีนี้")
                                                        } else if (!err.isNullOrBlank()) {
                                                            onFeedbackMessage(err)
                                                        }
                                                    }
                                                } else {
                                                    val unlocked = onUnlockCredentialWithCipher(item.id, null)
                                                    if (unlocked != null) revealedSecret = unlocked
                                                    else onFeedbackMessage("ไม่พบข้อมูลที่เข้ารหัสสำหรับบัญชีนี้")
                                                }
                                            }
                                        },
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier
                                            .height(48.dp)
                                            .testTag("vault_reveal_${item.id}")
                                    ) {
                                        Icon(Icons.Rounded.Fingerprint, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("เปิดดู", style = MaterialTheme.typography.labelSmall)
                                    }

                                    IconButton(
                                        onClick = { onDeleteCredential(item.id) },
                                        modifier = Modifier.testTag("vault_delete_${item.id}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Delete,
                                            contentDescription = "ลบบัญชี ${item.label}",
                                            tint = tradingColors.bearish
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SecurityToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}

@Composable
private fun AddCredentialDialog(
    onDismiss: () -> Unit,
    onSave: (label: String, username: String, password: String, mode: PracticeConnectionMode) -> Unit
) {
    val tradingColors = LocalTradingColors.current
    var label by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf(PracticeConnectionMode.IQ_OPTION_DIRECT) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("บันทึกชื่อผู้ใช้ & รหัสผ่าน (AES-256)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("ชื่อเรียกบัญชี (เช่น บัญชีหลัก Practice)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("vault_add_label_input")
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("ชื่อผู้ใช้ / อีเมล") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth().testTag("vault_add_username_input")
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("รหัสผ่าน") },
                    singleLine = true,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                imageVector = if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = if (showPassword) "ซ่อนรหัสผ่าน" else "แสดงรหัสผ่าน"
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth().testTag("vault_add_password_input")
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PracticeConnectionMode.entries.forEach { m ->
                        FilterChip(
                            selected = mode == m,
                            onClick = { mode = m },
                            label = {
                                Text(
                                    text = when (m) {
                                        PracticeConnectionMode.IQ_OPTION_DIRECT -> "IQ Option"
                                        PracticeConnectionMode.STANDALONE_ON_DEVICE -> "Sim"
                                        PracticeConnectionMode.HYBRID_BACKEND -> "FastAPI"
                                    },
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (username.isNotBlank() && password.isNotBlank()) {
                        onSave(label.ifBlank { username.trim() }, username.trim(), password, mode)
                    }
                },
                enabled = username.isNotBlank() && password.isNotBlank(),
                modifier = Modifier.testTag("vault_add_save_button")
            ) {
                Text("เข้ารหัสและบันทึก", color = tradingColors.bullish, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("ยกเลิก")
            }
        },
        containerColor = tradingColors.surfaceElevated,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurface
    )
}

@Composable
fun AppBiometricLockScreen(
    deviceSecurity: DeviceSecurityReport,
    onUnlockSuccess: () -> Unit,
    onBypassWhenUnavailable: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tradingColors = LocalTradingColors.current
    val biometricAuth = rememberBiometricAuthenticator()
    var lastError by remember { mutableStateOf<String?>(null) }

    val triggerPrompt: () -> Unit = {
        lastError = null
        biometricAuth.authenticate(
            title = "ปลดล็อก IQ Trading AI",
            subtitle = "ยืนยันด้วยลายนิ้วมือ, Face ID หรือ PIN/รหัสผ่านอุปกรณ์"
        ) { granted, err ->
            if (granted) onUnlockSuccess()
            else lastError = err ?: "การยืนยันตัวตนไม่สำเร็จ"
        }
    }

    LaunchedEffect(Unit) {
        if (deviceSecurity.biometricCapability.canAuthenticate) {
            triggerPrompt()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(tradingColors.surfaceCanvas, tradingColors.surfaceElevated, tradingColors.surfaceCanvas)
                )
            )
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            color = tradingColors.surfaceElevated,
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, tradingColors.cyan.copy(alpha = 0.55f)),
            modifier = Modifier
                .widthIn(max = 420.dp)
                .padding(24.dp)
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Surface(
                    color = tradingColors.cyanContainer,
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Fingerprint,
                        contentDescription = "Biometric Lock",
                        tint = tradingColors.cyan,
                        modifier = Modifier
                            .padding(18.dp)
                            .size(44.dp)
                    )
                }
                Text(
                    text = "ปลดล็อกคลังความปลอดภัย",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "ยืนยันตัวตนด้วยลายนิ้วมือ, Face ID, สแกนม่านตา หรือ PIN/รหัสผ่านของอุปกรณ์เพื่อเข้าสู่ระบบเทรด",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (!lastError.isNullOrBlank()) {
                    Text(
                        text = lastError.orEmpty(),
                        style = MaterialTheme.typography.labelSmall,
                        color = tradingColors.bearish
                    )
                }

                Button(
                    onClick = triggerPrompt,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = tradingColors.cyan,
                        contentColor = tradingColors.surfaceCanvas
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("biometric_unlock_app_button")
                ) {
                    Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("ยืนยันตัวตนเพื่อเข้าใช้งาน", fontWeight = FontWeight.Bold)
                }

                if (!deviceSecurity.biometricCapability.canAuthenticate) {
                    TextButton(onClick = onBypassWhenUnavailable) {
                        Text("อุปกรณ์นี้ยังไม่ตั้งค่าล็อกหน้าจอ — เข้าสู่หน้าตั้งค่า", color = tradingColors.warning)
                    }
                }
            }
        }
    }
}

private fun transportIcon(status: InternetConnectionStatus): ImageVector {
    if (!status.isConnected) return Icons.Rounded.WifiOff
    return when (status.transportType) {
        NetworkTransportType.WIFI -> Icons.Rounded.Wifi
        NetworkTransportType.CELLULAR -> Icons.Rounded.CellTower
        NetworkTransportType.ETHERNET -> Icons.Rounded.Lan
        NetworkTransportType.VPN -> Icons.Rounded.VpnLock
        else -> Icons.Rounded.Warning
    }
}
