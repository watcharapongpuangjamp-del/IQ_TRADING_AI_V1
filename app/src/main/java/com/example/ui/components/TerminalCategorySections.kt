package com.example.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoGraph
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CandlestickChart
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.AutoTradeGuardStatus
import com.example.model.DriftStatus
import com.example.model.ExecutionMode
import com.example.model.ExecutionStage
import com.example.model.MlModelOrigin
import com.example.model.RiskPolicy
import com.example.model.SUPPORTED_INSTRUMENTS
import com.example.model.SelectableMlModel
import com.example.model.SettlementWatchPhase
import com.example.model.StrategyConfig
import com.example.model.StreamTransportMode
import com.example.model.Timeframe
import com.example.model.TradeDirection
import com.example.model.TradingInvestmentMode
import com.example.ui.theme.LocalTradingColors
import com.example.viewmodel.TerminalUiState

enum class TerminalCategoryTab(
    val titleTh: String,
    val icon: ImageVector,
    val testTag: String
) {
    TRADE("เทรด", Icons.Rounded.CandlestickChart, "terminal_tab_trade"),
    AI_ANALYSIS("วิเคราะห์ AI", Icons.Rounded.AutoGraph, "terminal_tab_ai"),
    AUTO_RISK("ออโต้ & เสี่ยง", Icons.Rounded.Shield, "terminal_tab_risk"),
    SYSTEM_CLI("ระบบ & CLI", Icons.Rounded.Code, "terminal_tab_tools")
}

@Composable
fun TerminalPinnedHeaderBar(
    terminalState: TerminalUiState,
    mode: ExecutionMode,
    balance: Double,
    backendConnected: Boolean,
    emergencyStopped: Boolean,
    selectedTab: TerminalCategoryTab,
    onSelectTab: (TerminalCategoryTab) -> Unit,
    onEmergencyStop: () -> Unit,
    onResetEmergencyStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tradingColors = LocalTradingColors.current
    val ws = terminalState.wsState
    val isLiveBrokerTransport = terminalState.streamTransport == StreamTransportMode.IQ_OPTION_WS && ws.marketConnected
    val activeWsChannels = listOf(ws.marketConnected, ws.signalConnected, ws.systemConnected).count { it }
    val wsStatusLabel = when {
        isLiveBrokerTransport -> "IQ Option Live WS"
        activeWsChannels > 0 -> "WS $activeWsChannels/3"
        ws.isFallbackPolling -> "Polling #${ws.reconnectAttempt}"
        backendConnected -> "REST Connected"
        else -> "Local Sim Stream"
    }
    val mon = terminalState.runtimeMonitor
    val monitorInline = if (mon.streamTickCount > 0L) {
        " • #${mon.streamTickCount} (${mon.analysisDurationMs}ms)"
    } else ""

    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        modifier = modifier.fillMaxWidth()
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        emergencyStopped -> tradingColors.bearish
                                        backendConnected || isLiveBrokerTransport -> tradingColors.bullish
                                        else -> tradingColors.cyan
                                    }
                                )
                        )
                        Text(
                            text = "${mode.label} • $wsStatusLabel$monitorInline",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (activeWsChannels > 0 || isLiveBrokerTransport) tradingColors.bullish else tradingColors.cyan,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("ws_channel_status_label")
                        )
                    }
                    Text(
                        text = "$${String.format("%,.2f", balance)}",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                if (emergencyStopped) {
                    Button(
                        onClick = onResetEmergencyStop,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = tradingColors.warning,
                            contentColor = tradingColors.surfaceCanvas
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("reset_emergency_stop_button")
                    ) {
                        Text("ปลดล็อก Stop", fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                    }
                } else {
                    Button(
                        onClick = onEmergencyStop,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = tradingColors.bearish,
                            contentColor = MaterialTheme.colorScheme.onError
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("emergency_stop_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Warning,
                            contentDescription = "Emergency Stop",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("KILL STOP", fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                    }
                }
            }

            TabRow(
                selectedTabIndex = selectedTab.ordinal,
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = tradingColors.cyan,
                indicator = { tabPositions ->
                    TabRowDefaults.SecondaryIndicator(
                        modifier = Modifier.tabIndicatorOffset(tabPositions[selectedTab.ordinal]),
                        color = tradingColors.cyan
                    )
                }
            ) {
                TerminalCategoryTab.entries.forEach { tab ->
                    val selected = tab == selectedTab
                    Tab(
                        selected = selected,
                        onClick = { onSelectTab(tab) },
                        selectedContentColor = tradingColors.cyan,
                        unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        text = {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = tab.icon,
                                    contentDescription = tab.titleTh,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = tab.titleTh,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        },
                        modifier = Modifier.testTag(tab.testTag)
                    )
                }
            }
        }
    }
}

@Composable
fun TerminalUnresolvedOrdersBanner(
    unresolvedCount: Int,
    mode: ExecutionMode,
    isReconciling: Boolean,
    onReconcileOrders: () -> Unit,
    onForceResolveOrders: () -> Unit
) {
    val tradingColors = LocalTradingColors.current
    val isPractice = mode == ExecutionMode.SIMULATION
    Surface(
        color = if (isPractice) tradingColors.cyanContainer else tradingColors.warningContainer,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(
            1.dp,
            (if (isPractice) tradingColors.cyan else tradingColors.warning).copy(alpha = 0.65f)
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = if (isPractice) {
                        "ติดตามผลออเดอร์ค้าง $unresolvedCount รายการ (Practice ปลดล็อกแล้ว)"
                    } else {
                        "พบออเดอร์ค้าง $unresolvedCount รายการ (PENDING / UNKNOWN)"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (isPractice) tradingColors.cyan else tradingColors.warning
                )
                Text(
                    text = if (isPractice) {
                        "สามารถเทรดต่อได้ทันที หรือกดปิดค้างเพื่อประมวลผลจากราคาแท่งเทียน"
                    } else {
                        "Risk Gate จะปิดออเดอร์ย้อนหลังผ่าน Reconciliation ก่อนเปิดไม้ใหม่"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(
                    onClick = onReconcileOrders,
                    enabled = !isReconciling,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isPractice) tradingColors.cyan else tradingColors.warning,
                        contentColor = tradingColors.surfaceCanvas
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("reconcile_orders_button")
                ) {
                    Text(
                        text = if (isReconciling) "กำลังตรวจ..." else "ตรวจผล",
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                if (isPractice) {
                    OutlinedButton(
                        onClick = onForceResolveOrders,
                        enabled = !isReconciling,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("force_resolve_banner_button")
                    ) {
                        Text(
                            text = "ปิดค้าง",
                            color = tradingColors.cyan,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun TerminalMlDriftBanner(
    terminalState: TerminalUiState
) {
    val tradingColors = LocalTradingColors.current
    val isCritical = terminalState.activeModelDriftStatus == DriftStatus.DRIFT_DETECTED
    val alertColor = if (isCritical) tradingColors.bearish else tradingColors.warning
    val alertBg = if (isCritical) tradingColors.bearishContainer else tradingColors.warningContainer
    Surface(
        color = alertBg,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, alertColor.copy(alpha = 0.7f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("ml_drift_alert_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Warning,
                contentDescription = "ML Model Drift Alert",
                tint = alertColor,
                modifier = Modifier.size(22.dp)
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "ML Drift Monitor: ${terminalState.activeModelDriftStatus.labelTh} (Score ${String.format("%.2f", terminalState.activeModelDriftScore)})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = alertColor
                )
                Text(
                    text = terminalState.activeModelDriftNotes.ifBlank {
                        "ตรวจพบความเบี่ยงเบนของฟีเจอร์หรือ Win Rate ลดลง — กรุณาตรวจสอบและกด Rollback เองในแท็บ Strategy -> ML"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
fun TerminalMarketSelectorCard(
    terminalState: TerminalUiState,
    activeStrategy: StrategyConfig,
    activeModelName: String,
    onSelectTradingInvestmentMode: (TradingInvestmentMode) -> Unit,
    onSelectInstrument: (String) -> Unit,
    onSelectTimeframe: (Timeframe) -> Unit,
    onOpenAiTab: () -> Unit,
    onAddCustomInstrument: (String) -> Unit
) {
    val tradingColors = LocalTradingColors.current
    Surface(
        color = tradingColors.surfaceElevated,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, tradingColors.cardBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val expiryBadgeText = when {
                    activeStrategy.expirySeconds < 60 -> "${activeStrategy.expirySeconds}s"
                    activeStrategy.expirySeconds % 60 == 0 -> "${activeStrategy.expirySeconds / 60}m"
                    else -> "${activeStrategy.expirySeconds}s"
                }
                Text(
                    text = "โหมด: ${terminalState.tradingInvestmentMode.labelTh} • อายุสัญญา $expiryBadgeText",
                    style = MaterialTheme.typography.labelMedium,
                    color = tradingColors.cyan,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 6.dp).testTag("active_expiry_label")
                )
                Surface(
                    color = tradingColors.surfaceCanvas,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, tradingColors.cyan.copy(alpha = 0.35f)),
                    modifier = Modifier.clickable(onClick = onOpenAiTab)
                ) {
                    Text(
                        text = "${activeStrategy.name} • $activeModelName",
                        style = MaterialTheme.typography.labelSmall,
                        color = tradingColors.cyan,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TradingInvestmentMode.entries.forEach { invMode ->
                    FilterChip(
                        selected = invMode == terminalState.tradingInvestmentMode,
                        onClick = { onSelectTradingInvestmentMode(invMode) },
                        label = { Text(invMode.labelTh, style = MaterialTheme.typography.labelSmall) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = tradingColors.warningContainer,
                            selectedLabelColor = tradingColors.warning
                        ),
                        modifier = Modifier.testTag("mode_${invMode.code}")
                    )
                }
            }

            var showAddCustomDialog by remember { mutableStateOf(false) }
            var customSymbolInput by remember { mutableStateOf("") }

            if (showAddCustomDialog) {
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { showAddCustomDialog = false },
                    title = { Text("เพิ่มคู่สินทรัพย์แบบแมนนวล") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("พิมพ์ชื่อคู่สินทรัพย์ที่ต้องการเพิ่ม (เช่น AAPL, TSLA, BTC/EUR):", style = MaterialTheme.typography.bodySmall)
                            androidx.compose.material3.OutlinedTextField(
                                value = customSymbolInput,
                                onValueChange = { customSymbolInput = it },
                                label = { Text("ชื่อคู่สินทรัพย์") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().testTag("custom_symbol_input")
                            )
                        }
                    },
                    confirmButton = {
                        androidx.compose.material3.TextButton(
                            onClick = {
                                if (customSymbolInput.isNotBlank()) {
                                    onAddCustomInstrument(customSymbolInput.trim().uppercase())
                                    customSymbolInput = ""
                                    showAddCustomDialog = false
                                }
                            },
                            modifier = Modifier.testTag("confirm_add_custom_instrument")
                        ) {
                            Text("เพิ่มและเลือก", color = tradingColors.bullish, fontWeight = FontWeight.Bold)
                        }
                    },
                    dismissButton = {
                        androidx.compose.material3.TextButton(
                            onClick = { showAddCustomDialog = false }
                        ) {
                            Text("ยกเลิก", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    },
                    containerColor = tradingColors.surfaceElevated,
                    textContentColor = MaterialTheme.colorScheme.onSurface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SUPPORTED_INSTRUMENTS.forEach { spec ->
                    FilterChip(
                        selected = spec.symbol == terminalState.selectedInstrument,
                        onClick = { onSelectInstrument(spec.symbol) },
                        label = {
                            Text(
                                text = "${spec.symbol} (${(spec.payoutRate * 100).toInt()}%)",
                                style = MaterialTheme.typography.labelMedium
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = tradingColors.cyanContainer,
                            selectedLabelColor = tradingColors.cyan
                        ),
                        modifier = Modifier.testTag("instrument_${spec.symbol.replace("/", "_").replace(".", "_")}")
                    )
                }

                FilterChip(
                    selected = false,
                    onClick = { showAddCustomDialog = true },
                    label = {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(14.dp))
                            Text("เพิ่มคู่...", style = MaterialTheme.typography.labelMedium)
                        }
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = tradingColors.surfaceCanvas,
                        labelColor = tradingColors.cyan
                    ),
                    modifier = Modifier.testTag("add_custom_instrument_chip")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Timeframe.entries.forEach { tf ->
                    FilterChip(
                        selected = tf == terminalState.selectedTimeframe,
                        onClick = { onSelectTimeframe(tf) },
                        label = { Text(tf.code, style = MaterialTheme.typography.labelMedium) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = tradingColors.bullishContainer,
                            selectedLabelColor = tradingColors.bullish
                        ),
                        modifier = Modifier.testTag("timeframe_${tf.code}")
                    )
                }
            }
        }
    }
}

@Composable
fun TerminalQuickSignalCard(
    terminalState: TerminalUiState,
    onOpenAiDetails: () -> Unit
) {
    val tradingColors = LocalTradingColors.current
    val signal = terminalState.signalAnalysis
    val snapshot = terminalState.technicalSnapshot
    val dir = signal?.direction ?: TradeDirection.NO_TRADE
    val (bg, fg, label) = when (dir) {
        TradeDirection.CALL -> Triple(tradingColors.bullishContainer, tradingColors.bullish, "CALL ▲")
        TradeDirection.PUT -> Triple(tradingColors.bearishContainer, tradingColors.bearish, "PUT ▼")
        TradeDirection.NO_TRADE -> Triple(tradingColors.warningContainer, tradingColors.warning, "NO TRADE")
    }

    Surface(
        color = tradingColors.surfaceElevated,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, tradingColors.cardBorder),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("terminal_quick_signal_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "AI SIGNAL • ${signal?.sourceLabel ?: "กำลังคำนวณ"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = tradingColors.cyan
                    )
                    Text(
                        text = snapshot?.regime?.labelTh ?: "กำลังประเมินสภาวะตลาด",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                AnimatedContent(targetState = dir, label = "quick_dir") { d ->
                    val (dBg, dFg, dLabel) = when (d) {
                        TradeDirection.CALL -> Triple(tradingColors.bullishContainer, tradingColors.bullish, "CALL ▲")
                        TradeDirection.PUT -> Triple(tradingColors.bearishContainer, tradingColors.bearish, "PUT ▼")
                        TradeDirection.NO_TRADE -> Triple(tradingColors.warningContainer, tradingColors.warning, "NO TRADE")
                    }
                    Surface(
                        color = dBg,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, dFg.copy(alpha = 0.6f))
                    ) {
                        Text(
                            text = dLabel,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = dFg,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            if (signal != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MetricProgressBox(
                        title = "Confidence",
                        valueLabel = "${signal.confidenceScore}%",
                        progress = signal.confidenceScore / 100f,
                        barColor = tradingColors.cyan,
                        modifier = Modifier.weight(1f)
                    )
                    MetricProgressBox(
                        title = "Win Prob.",
                        valueLabel = "${(signal.calibratedProbability * 100).toInt()}%",
                        progress = signal.calibratedProbability.toFloat(),
                        barColor = tradingColors.bullish,
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = when {
                        signal == null -> "กำลังวิเคราะห์ข้อมูลตลาด..."
                        signal.isClosedBarConfirmed -> "แท่งปิดยืนยัน (Closed Bar)"
                        else -> "แท่งกำลังวิ่ง (Live)"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (signal?.isClosedBarConfirmed == true) tradingColors.bullish else tradingColors.warning
                )
                Surface(
                    color = bg.copy(alpha = 0.45f),
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, fg.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .clickable(onClick = onOpenAiDetails)
                        .testTag("open_ai_details_chip")
                ) {
                    Text(
                        text = "ดูเหตุผล AI & MTF →",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = tradingColors.cyan,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun TerminalAiSignalDetailCard(terminalState: TerminalUiState) {
    val tradingColors = LocalTradingColors.current
    val signal = terminalState.signalAnalysis
    val snapshot = terminalState.technicalSnapshot

    Surface(
        color = tradingColors.surfaceElevated,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, tradingColors.cardBorder),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("terminal_ai_detail_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "AI SIGNAL INTELLIGENCE • ${signal?.sourceLabel ?: "Local Heuristic"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = tradingColors.cyan
                    )
                    Text(
                        text = snapshot?.regime?.labelTh ?: "กำลังประเมินตลาด",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                AnimatedContent(targetState = signal?.direction ?: TradeDirection.NO_TRADE, label = "dir") { dir ->
                    val (bg, fg, label) = when (dir) {
                        TradeDirection.CALL -> Triple(tradingColors.bullishContainer, tradingColors.bullish, "CALL ▲")
                        TradeDirection.PUT -> Triple(tradingColors.bearishContainer, tradingColors.bearish, "PUT ▼")
                        TradeDirection.NO_TRADE -> Triple(tradingColors.warningContainer, tradingColors.warning, "NO TRADE")
                    }
                    Surface(
                        color = bg,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, fg.copy(alpha = 0.6f))
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = fg,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            if (signal != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val barFg = if (signal.isClosedBarConfirmed) tradingColors.bullish else tradingColors.warning
                    val barBg = if (signal.isClosedBarConfirmed) tradingColors.bullishContainer else tradingColors.warningContainer
                    Surface(
                        color = barBg,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.testTag("closed_bar_status_badge")
                    ) {
                        Text(
                            text = if (signal.isClosedBarConfirmed) "แท่งปิดยืนยัน (Closed Bar)" else "แท่งกำลังวิ่ง (Live)",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = barFg,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }

                    if (signal.ensembleDirectionSummary.isNotBlank()) {
                        val ensFg = if (signal.ensembleAgreeCount >= 3) tradingColors.cyan else MaterialTheme.colorScheme.onSurfaceVariant
                        val ensBg = if (signal.ensembleAgreeCount >= 3) tradingColors.cyanContainer else tradingColors.surfaceCanvas
                        Surface(
                            color = ensBg,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, ensFg.copy(alpha = 0.45f)),
                            modifier = Modifier.testTag("ensemble_consensus_badge")
                        ) {
                            Text(
                                text = "Ensemble: ${signal.ensembleDirectionSummary}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = ensFg,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }

                    if (!signal.antiChasingPassed) {
                        Surface(
                            color = tradingColors.bearishContainer,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.testTag("anti_chasing_badge")
                        ) {
                            Text(
                                text = "Anti-Chasing Filter",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = tradingColors.bearish,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    MetricProgressBox(
                        title = "Model Confidence",
                        valueLabel = "${signal.confidenceScore}%",
                        progress = signal.confidenceScore / 100f,
                        barColor = tradingColors.cyan,
                        modifier = Modifier.weight(1f)
                    )
                    MetricProgressBox(
                        title = "Calibrated Win Prob.",
                        valueLabel = "${(signal.calibratedProbability * 100).toInt()}%",
                        progress = signal.calibratedProbability.toFloat(),
                        barColor = tradingColors.bullish,
                        modifier = Modifier.weight(1f)
                    )
                }

                if (snapshot != null) {
                    Text(
                        text = "Pattern: ${snapshot.candlestickPattern} • ATR Volatility: ${String.format("%.2f%%", snapshot.volatilityPct)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Surface(
                        color = tradingColors.surfaceCanvas,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, tradingColors.cardBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("indicator_telemetry_row")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "ADX ${String.format("%.1f", snapshot.adx)} (+DI ${String.format("%.0f", snapshot.plusDi)}/-DI ${String.format("%.0f", snapshot.minusDi)})",
                                style = MaterialTheme.typography.labelSmall,
                                color = tradingColors.cyan
                            )
                            Text(
                                text = "Stoch ${String.format("%.0f", snapshot.stochasticK)}/${String.format("%.0f", snapshot.stochasticD)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (snapshot.vwapReliable) {
                                    "VWAP ${if (snapshot.vwap >= 100.0) String.format("%.2f", snapshot.vwap) else String.format("%.5f", snapshot.vwap)}"
                                } else {
                                    "VWAP N/A"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (snapshot.vwapReliable) tradingColors.bullish else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                if (signal.supportingEvidence.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "หลักฐานสนับสนุน",
                            style = MaterialTheme.typography.labelMedium,
                            color = tradingColors.bullish
                        )
                        signal.supportingEvidence.take(4).forEach { ev ->
                            Text(
                                text = "• $ev",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }

                if (signal.contradictingEvidence.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "ข้อควรระวัง / สัญญาณคัดค้าน",
                            style = MaterialTheme.typography.labelMedium,
                            color = tradingColors.warning
                        )
                        signal.contradictingEvidence.take(3).forEach { ev ->
                            Text(
                                text = "• $ev",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Text(
                    text = signal.riskAssessment,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun TerminalMlModelSelectorCard(
    selectableMlModels: List<SelectableMlModel>,
    selectedMlModelId: String,
    activeSelectedMlModel: SelectableMlModel,
    onSelectMlModel: (String) -> Unit
) {
    val tradingColors = LocalTradingColors.current
    Surface(
        color = tradingColors.surfaceElevated,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, tradingColors.cyan.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("terminal_ml_model_selector")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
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
                    Icon(Icons.Rounded.AutoGraph, contentDescription = null, tint = tradingColors.cyan)
                    Column {
                        Text(
                            text = "ML Model Engine (Practice Manual & Auto)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "${activeSelectedMlModel.displayName} • ${activeSelectedMlModel.origin.label} • Acc ${(activeSelectedMlModel.accuracy * 100).toInt()}% • Brier ${String.format("%.3f", activeSelectedMlModel.brierScore)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = tradingColors.cyan
                        )
                    }
                }
                Surface(
                    color = if (activeSelectedMlModel.origin == MlModelOrigin.FASTAPI_BACKEND) {
                        tradingColors.bullishContainer
                    } else {
                        tradingColors.cyanContainer
                    },
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = activeSelectedMlModel.statusLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (activeSelectedMlModel.origin == MlModelOrigin.FASTAPI_BACKEND) {
                            tradingColors.bullish
                        } else {
                            tradingColors.cyan
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                selectableMlModels.forEach { model ->
                    val isSelected = model.modelId == selectedMlModelId || model.isSelected
                    FilterChip(
                        selected = isSelected,
                        onClick = { onSelectMlModel(model.modelId) },
                        label = {
                            Text(
                                text = "${model.displayName} (${(model.accuracy * 100).toInt()}%)",
                                style = MaterialTheme.typography.labelSmall
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = if (model.origin == MlModelOrigin.FASTAPI_BACKEND) {
                                tradingColors.bullishContainer
                            } else {
                                tradingColors.cyanContainer
                            },
                            selectedLabelColor = if (model.origin == MlModelOrigin.FASTAPI_BACKEND) {
                                tradingColors.bullish
                            } else {
                                tradingColors.cyan
                            }
                        ),
                        modifier = Modifier.testTag("ml_model_chip_${model.modelId}")
                    )
                }
            }

            if (activeSelectedMlModel.description.isNotBlank()) {
                Text(
                    text = activeSelectedMlModel.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun TerminalAutoTradeEngineCard(
    terminalState: TerminalUiState,
    mode: ExecutionMode,
    activeStrategy: StrategyConfig,
    riskPolicy: RiskPolicy,
    activeSelectedMlModel: SelectableMlModel,
    showManualOrderControls: Boolean,
    onRequestEnableAutoTrade: () -> Unit,
    onDisableAutoTrade: () -> Unit,
    onManualTrade: (TradeDirection?) -> Unit,
    onForceResolveOrders: () -> Unit
) {
    val tradingColors = LocalTradingColors.current
    val risk = terminalState.riskValidation
    Surface(
        color = tradingColors.surfaceElevated,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(
            1.dp,
            if (risk.allowed) tradingColors.cardBorder else tradingColors.bearish.copy(alpha = 0.55f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("terminal_execution_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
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
                    Icon(
                        imageVector = Icons.Rounded.Bolt,
                        contentDescription = "Auto Trade",
                        tint = if (riskPolicy.autoTradeEnabled) tradingColors.bullish else tradingColors.cyan
                    )
                    Column {
                        Text(
                            text = "Auto-Trading Engine (${mode.label})",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        val headerExpiry = when {
                            activeStrategy.expirySeconds < 60 -> "${activeStrategy.expirySeconds}s"
                            activeStrategy.expirySeconds % 60 == 0 -> "${activeStrategy.expirySeconds / 60}m"
                            else -> "${activeStrategy.expirySeconds}s"
                        }
                        Text(
                            text = "${terminalState.selectedInstrument} (${terminalState.selectedTimeframe.code} • Expiry $headerExpiry) • ${activeSelectedMlModel.displayName} • วงเงิน $${String.format("%.0f", activeStrategy.tradeAmount)} • เหลือ ${risk.remainingDailyTrades} ไม้",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Switch(
                    checked = riskPolicy.autoTradeEnabled,
                    onCheckedChange = { checked ->
                        if (checked) onRequestEnableAutoTrade() else onDisableAutoTrade()
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = tradingColors.surfaceCanvas,
                        checkedTrackColor = tradingColors.bullish
                    ),
                    modifier = Modifier.testTag("auto_trade_switch")
                )
            }

            val guard = terminalState.autoTradeGuard
            val (guardBg, guardTint) = when (guard.status) {
                AutoTradeGuardStatus.ARMED -> tradingColors.bullishContainer to tradingColors.bullish
                AutoTradeGuardStatus.WAIT_SIGNAL -> tradingColors.cyanContainer to tradingColors.cyan
                AutoTradeGuardStatus.COOLDOWN -> tradingColors.warningContainer to tradingColors.warning
                AutoTradeGuardStatus.RISK_BLOCKED -> tradingColors.bearishContainer to tradingColors.bearish
                AutoTradeGuardStatus.DISARMED -> tradingColors.surfaceCanvas to MaterialTheme.colorScheme.onSurfaceVariant
            }
            Surface(
                color = guardBg,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, guardTint.copy(alpha = 0.45f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("auto_trade_guard_banner")
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Practice Guard: ${guard.status.labelTh}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = guardTint,
                            modifier = Modifier.weight(1f)
                        )
                        Surface(
                            color = tradingColors.surfaceElevated,
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(1.dp, guardTint.copy(alpha = 0.35f))
                        ) {
                            Text(
                                text = if (guard.practiceLocked) "SIM/PRACTICE LOCK" else "MODE BLOCKED",
                                style = MaterialTheme.typography.labelSmall,
                                color = guardTint,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = "กลยุทธ์: ${guard.activeStrategyName} • ไม้แนะนำ $${String.format("%.2f", guard.recommendedStake)} • Prob ≥ ${(guard.minProbabilityFloor * 100).toInt()}% • วันนี้ ${guard.todayAutoTradesCount} ไม้",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (guard.cooldownRemainingSec > 0L) {
                            "${guard.reason} (เหลือ ${guard.cooldownRemainingSec}s)"
                        } else {
                            guard.reason
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            AnimatedVisibility(visible = !terminalState.lastStrategySwitchNotice.isNullOrBlank()) {
                Surface(
                    color = tradingColors.cyanContainer,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, tradingColors.cyan.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("strategy_switch_notice")
                ) {
                    Text(
                        text = terminalState.lastStrategySwitchNotice.orEmpty(),
                        style = MaterialTheme.typography.labelSmall,
                        color = tradingColors.cyan,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }

            // 11-stage Pipeline Status Indicator
            Surface(
                color = tradingColors.surfaceCanvas,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Execution Lifecycle (${terminalState.executionStage.stepNumber}/11)",
                            style = MaterialTheme.typography.labelSmall,
                            color = tradingColors.cyan
                        )
                        Text(
                            text = terminalState.executionStage.titleTh,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    LinearProgressIndicator(
                        progress = {
                            if (terminalState.executionStage == ExecutionStage.IDLE) 0f
                            else terminalState.executionStage.stepNumber / 11f
                        },
                        color = tradingColors.bullish,
                        trackColor = tradingColors.cardBorder,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(4.dp))
                    )
                    if (!terminalState.lastOrderCorrelationId.isNullOrBlank()) {
                        Text(
                            text = "Correlation: ${terminalState.lastOrderCorrelationId} • Lifecycle: ${terminalState.lastOrderLifecycleState?.name ?: "SETTLED"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            val watch = terminalState.activeSettlementWatch
            AnimatedVisibility(visible = watch != null) {
                if (watch != null) {
                    val watchAccent = when (watch.phase) {
                        SettlementWatchPhase.WAITING_EXPIRY -> tradingColors.cyan
                        SettlementWatchPhase.POLLING_BROKER -> tradingColors.warning
                        SettlementWatchPhase.CANDLE_FALLBACK -> tradingColors.bullish
                    }
                    Surface(
                        color = tradingColors.surfaceCanvas,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, watchAccent.copy(alpha = 0.65f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("active_settlement_watch_card")
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${watch.instrument} ${watch.direction} (${watch.timeframeCode}) • $${String.format("%.2f", watch.stake)}",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    val phaseText = if (watch.phase == SettlementWatchPhase.POLLING_BROKER && watch.attemptNumber > 0) {
                                        "${watch.phase.labelTh} (รอบ ${watch.attemptNumber}/10)"
                                    } else {
                                        watch.phase.labelTh
                                    }
                                    Text(
                                        text = phaseText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = watchAccent
                                    )
                                }
                                val formattedCountdown = if (watch.remainingSec >= 60L) {
                                    String.format("%d:%02d", watch.remainingSec / 60L, watch.remainingSec % 60L)
                                } else {
                                    "${watch.remainingSec}s"
                                }
                                Surface(
                                    color = watchAccent.copy(alpha = 0.16f),
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Text(
                                        text = formattedCountdown,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = watchAccent,
                                        modifier = Modifier
                                            .padding(horizontal = 10.dp, vertical = 4.dp)
                                            .testTag("settlement_countdown_text")
                                    )
                                }
                            }
                            val denomSec = watch.totalExpirySec.coerceAtLeast(30).toFloat()
                            val progressFraction = when (watch.phase) {
                                SettlementWatchPhase.WAITING_EXPIRY -> (1f - (watch.remainingSec.toFloat() / denomSec)).coerceIn(0.08f, 0.92f)
                                SettlementWatchPhase.POLLING_BROKER -> ((watch.attemptNumber.coerceIn(1, 10)) / 10f).coerceIn(0.15f, 0.95f)
                                SettlementWatchPhase.CANDLE_FALLBACK -> 1f
                            }
                            LinearProgressIndicator(
                                progress = { progressFraction },
                                color = watchAccent,
                                trackColor = tradingColors.cardBorder,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(4.dp))
                            )
                            if (!watch.brokerOrderId.isNullOrBlank()) {
                                Text(
                                    text = "Ticket #${watch.brokerOrderId} • Entry ${String.format("%.5f", watch.entryPrice)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            if (terminalState.unresolvedOrdersCount > 0 && mode == ExecutionMode.SIMULATION) {
                OutlinedButton(
                    onClick = onForceResolveOrders,
                    enabled = !terminalState.isReconciling,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, tradingColors.cyan.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("quick_force_resolve_button")
                ) {
                    Text(
                        text = "ตรวจผล / ปลดล็อกออเดอร์ค้าง (${terminalState.unresolvedOrdersCount})",
                        color = tradingColors.cyan,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = if (risk.allowed) Icons.Rounded.CheckCircle else Icons.Rounded.Shield,
                    contentDescription = "Risk Status",
                    tint = if (risk.allowed) tradingColors.bullish else tradingColors.bearish,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = risk.reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (risk.allowed) tradingColors.bullish else tradingColors.bearish
                )
            }

            if (showManualOrderControls) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = { onManualTrade(TradeDirection.CALL) },
                        enabled = !terminalState.isOrderInFlight && !riskPolicy.emergencyStopped,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = tradingColors.bullish,
                            contentColor = tradingColors.surfaceCanvas
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("manual_call_button")
                    ) {
                        Icon(Icons.Rounded.ArrowUpward, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (mode == ExecutionMode.LIVE) "LIVE CALL" else "PRACTICE CALL",
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }

                    Button(
                        onClick = { onManualTrade(TradeDirection.PUT) },
                        enabled = !terminalState.isOrderInFlight && !riskPolicy.emergencyStopped,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = tradingColors.bearish,
                            contentColor = MaterialTheme.colorScheme.onError
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("manual_put_button")
                    ) {
                        Icon(Icons.Rounded.ArrowDownward, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (mode == ExecutionMode.LIVE) "LIVE PUT" else "PRACTICE PUT",
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                OutlinedButton(
                    onClick = { onManualTrade(null) },
                    enabled = !terminalState.isOrderInFlight && !riskPolicy.emergencyStopped,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, tradingColors.cyan.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("run_ai_cycle_button")
                ) {
                    Icon(Icons.Rounded.PauseCircle, contentDescription = null, tint = tradingColors.cyan, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "รันโมเดล ${activeSelectedMlModel.displayName} + ส่งคำสั่ง Practice",
                        color = tradingColors.cyan,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                val feedbackText = terminalState.lastOrderFeedback
                if (!feedbackText.isNullOrBlank()) {
                    val isErrorFeedback = feedbackText.contains("ไม่สำเร็จ") ||
                        feedbackText.contains("ปฏิเสธ") ||
                        feedbackText.contains("ผิดพลาด") ||
                        feedbackText.contains("ระงับ") ||
                        feedbackText.contains("NO TRADE") ||
                        feedbackText.contains("ไม่พอ") ||
                        feedbackText.contains("ไม่พร้อม")
                    val feedbackBg = if (isErrorFeedback) tradingColors.warningContainer else tradingColors.bullishContainer
                    val feedbackTint = if (isErrorFeedback) tradingColors.warning else tradingColors.bullish
                    Surface(
                        color = feedbackBg,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, feedbackTint.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("order_feedback_banner")
                    ) {
                        Text(
                            text = feedbackText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricProgressBox(
    title: String,
    valueLabel: String,
    progress: Float,
    barColor: Color,
    modifier: Modifier = Modifier
) {
    val tradingColors = LocalTradingColors.current
    Surface(
        color = tradingColors.surfaceCanvas,
        shape = RoundedCornerShape(10.dp),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(valueLabel, style = MaterialTheme.typography.labelMedium, color = barColor)
            }
            LinearProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                color = barColor,
                trackColor = tradingColors.cardBorder,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(4.dp))
            )
        }
    }
}
