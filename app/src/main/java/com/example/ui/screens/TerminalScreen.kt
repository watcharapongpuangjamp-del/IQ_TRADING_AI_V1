package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.engine.LocalMlModelEngine
import com.example.model.DeviceSecurityReport
import com.example.model.DriftStatus
import com.example.model.ExecutionMode
import com.example.model.InternetConnectionStatus
import com.example.model.PerformanceAnalyticsReport
import com.example.model.RiskPolicy
import com.example.model.SUPPORTED_INSTRUMENTS
import com.example.model.SelectableMlModel
import com.example.model.StrategyConfig
import com.example.model.Timeframe
import com.example.model.TradeDirection
import com.example.model.TradingInvestmentMode
import com.example.model.UserProfile
import com.example.ui.components.CandlestickChartPanel
import com.example.ui.components.CompactStatusStrip
import com.example.ui.components.LiveRuntimeMonitorCard
import com.example.ui.components.MultiTimeframeIntelligenceCard
import com.example.ui.components.SimulatorReplayBarCard
import com.example.ui.components.TerminalAiSignalDetailCard
import com.example.ui.components.TerminalAutoTradeEngineCard
import com.example.ui.components.TerminalAutoTradeTelemetryCard
import com.example.ui.components.TerminalCategoryTab
import com.example.ui.components.TerminalCommandConsoleCard
import com.example.ui.components.TerminalMarketSelectorCard
import com.example.ui.components.TerminalMlDriftBanner
import com.example.ui.components.TerminalMlModelSelectorCard
import com.example.ui.components.TerminalPinnedHeaderBar
import com.example.ui.components.TerminalQuickSignalCard
import com.example.ui.components.TerminalRiskSettingsCard
import com.example.ui.components.TerminalUnresolvedOrdersBanner
import com.example.ui.theme.LocalTradingColors
import com.example.viewmodel.TerminalUiState

@Composable
fun TerminalScreen(
    terminalState: TerminalUiState,
    userProfile: UserProfile?,
    activeStrategy: StrategyConfig,
    riskPolicy: RiskPolicy,
    backendConnected: Boolean,
    onSelectInstrument: (String) -> Unit,
    onAddCustomInstrument: (String) -> Unit = {},
    onSelectTimeframe: (Timeframe) -> Unit,
    onSelectTradingInvestmentMode: (TradingInvestmentMode) -> Unit = {},
    onToggleAutoTrade: (Boolean) -> Unit,
    onSaveRiskPolicy: (RiskPolicy) -> Unit = {},
    onManualTrade: (TradeDirection?) -> Unit,
    onEmergencyStop: () -> Unit,
    onResetEmergencyStop: () -> Unit,
    onStartReplay: () -> Unit,
    onStepReplay: (Int) -> Unit,
    onResetReplay: () -> Unit,
    onExitReplay: () -> Unit,
    onReconcileOrders: () -> Unit = {},
    onForceResolveOrders: () -> Unit = {},
    selectableMlModels: List<SelectableMlModel> = LocalMlModelEngine.BUILTIN_MODELS,
    selectedMlModelId: String = LocalMlModelEngine.MODEL_XGB_ENSEMBLE,
    onSelectMlModel: (String) -> Unit = {},
    onExecuteTerminalCommand: (String) -> Unit = {},
    onClearTerminalConsole: () -> Unit = {},
    performanceReport: PerformanceAnalyticsReport = PerformanceAnalyticsReport(),
    onOpenAutoTradeAnalytics: () -> Unit = {},
    internetStatus: InternetConnectionStatus = InternetConnectionStatus(),
    deviceSecurity: DeviceSecurityReport = DeviceSecurityReport(),
    onRefreshNetworkSecurity: () -> Unit = {},
    onRefreshRuntimeMonitor: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val tradingColors = LocalTradingColors.current
    val mode = ExecutionMode.safeValueOf(userProfile?.executionMode)
    val balance = userProfile?.simulationBalance ?: 10000.0
    val instrumentSpec = SUPPORTED_INSTRUMENTS.firstOrNull { it.symbol == terminalState.selectedInstrument }
        ?: SUPPORTED_INSTRUMENTS.first()
    val activeSelectedMlModel = selectableMlModels.firstOrNull { it.modelId == selectedMlModelId || it.isSelected }
        ?: LocalMlModelEngine.BUILTIN_MODELS.first()

    var selectedTab by rememberSaveable { mutableStateOf(TerminalCategoryTab.TRADE) }
    var showAutoTradeWarningDialog by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    LaunchedEffect(selectedTab) {
        listState.scrollToItem(0)
    }

    if (showAutoTradeWarningDialog) {
        AlertDialog(
            onDismissRequest = { showAutoTradeWarningDialog = false },
            title = { Text("ยืนยันเปิดใช้งาน Auto-Trading (Practice Only)") },
            text = {
                Text(
                    "ระบบจะล็อกการเทรดอัตโนมัติเฉพาะบัญชี Practice (SIMULATION) เท่านั้น พร้อมเงื่อนไขป้องกันความเสี่ยง:\n" +
                        "• Calibrated Probability ขั้นต่ำ ≥ 56%\n" +
                        "• เปิดค้างได้สูงสุด 1 ไม้ต่อรอบ และพักอย่างน้อย 45 วินาที\n" +
                        "• ลดขนาดไม้ลง 50% อัตโนมัติเมื่อตลาดผันผวนสูงหรือเพิ่งแพ้\n" +
                        "• ตรวจสอบผ่าน Risk Engine ทุกคำสั่ง ต้องการเปิดใช้งานหรือไม่?"
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showAutoTradeWarningDialog = false
                        onToggleAutoTrade(true)
                    },
                    modifier = Modifier.testTag("confirm_auto_trade_button")
                ) {
                    Text("ยืนยันเปิดใช้งาน", color = tradingColors.bullish, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showAutoTradeWarningDialog = false },
                    modifier = Modifier.testTag("dismiss_auto_trade_button")
                ) {
                    Text("ยกเลิก", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            containerColor = tradingColors.surfaceElevated,
            textContentColor = MaterialTheme.colorScheme.onSurface,
            titleContentColor = MaterialTheme.colorScheme.onSurface
        )
    }

    Column(modifier = modifier.fillMaxSize()) {
        CompactStatusStrip(
            internetStatus = internetStatus,
            deviceSecurity = deviceSecurity,
            onRefreshStatus = onRefreshNetworkSecurity,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        )

        TerminalPinnedHeaderBar(
            terminalState = terminalState,
            mode = mode,
            balance = balance,
            backendConnected = backendConnected,
            emergencyStopped = riskPolicy.emergencyStopped,
            selectedTab = selectedTab,
            onSelectTab = { selectedTab = it },
            onEmergencyStop = onEmergencyStop,
            onResetEmergencyStop = onResetEmergencyStop
        )

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .testTag("terminal_lazy_column"),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            when (selectedTab) {
                TerminalCategoryTab.TRADE -> {
                    if (terminalState.unresolvedOrdersCount > 0) {
                        item(key = "unresolved_orders_banner") {
                            TerminalUnresolvedOrdersBanner(
                                unresolvedCount = terminalState.unresolvedOrdersCount,
                                mode = mode,
                                isReconciling = terminalState.isReconciling,
                                onReconcileOrders = onReconcileOrders,
                                onForceResolveOrders = onForceResolveOrders
                            )
                        }
                    }

                    if (terminalState.activeModelDriftStatus != DriftStatus.HEALTHY) {
                        item(key = "ml_drift_banner") {
                            TerminalMlDriftBanner(terminalState = terminalState)
                        }
                    }

                    item(key = "market_selector") {
                        TerminalMarketSelectorCard(
                            terminalState = terminalState,
                            activeStrategy = activeStrategy,
                            activeModelName = activeSelectedMlModel.displayName,
                            onSelectTradingInvestmentMode = onSelectTradingInvestmentMode,
                            onSelectInstrument = onSelectInstrument,
                            onSelectTimeframe = onSelectTimeframe,
                            onOpenAiTab = { selectedTab = TerminalCategoryTab.AI_ANALYSIS },
                            onAddCustomInstrument = onAddCustomInstrument
                        )
                    }

                    item(key = "candlestick_chart_trade") {
                        CandlestickChartPanel(
                            candles = terminalState.candles,
                            snapshot = terminalState.technicalSnapshot,
                            decimals = instrumentSpec.decimals
                        )
                    }

                    item(key = "quick_signal_card") {
                        TerminalQuickSignalCard(
                            terminalState = terminalState,
                            onOpenAiDetails = { selectedTab = TerminalCategoryTab.AI_ANALYSIS }
                        )
                    }

                    item(key = "trade_execution_card") {
                        TerminalAutoTradeEngineCard(
                            terminalState = terminalState,
                            mode = mode,
                            activeStrategy = activeStrategy,
                            riskPolicy = riskPolicy,
                            activeSelectedMlModel = activeSelectedMlModel,
                            showManualOrderControls = true,
                            onRequestEnableAutoTrade = { showAutoTradeWarningDialog = true },
                            onDisableAutoTrade = { onToggleAutoTrade(false) },
                            onManualTrade = onManualTrade,
                            onForceResolveOrders = onForceResolveOrders
                        )
                    }
                }

                TerminalCategoryTab.AI_ANALYSIS -> {
                    item(key = "ai_signal_detail") {
                        TerminalAiSignalDetailCard(terminalState = terminalState)
                    }

                    item(key = "ml_model_selector") {
                        TerminalMlModelSelectorCard(
                            selectableMlModels = selectableMlModels,
                            selectedMlModelId = selectedMlModelId,
                            activeSelectedMlModel = activeSelectedMlModel,
                            onSelectMlModel = onSelectMlModel
                        )
                    }

                    if (terminalState.mtfReport != null) {
                        item(key = "mtf_intelligence_card") {
                            MultiTimeframeIntelligenceCard(
                                mtfReport = terminalState.mtfReport,
                                dataQuality = terminalState.dataQuality
                            )
                        }
                    }

                    if (terminalState.replayState?.active == true) {
                        item(key = "candlestick_chart_replay") {
                            CandlestickChartPanel(
                                candles = terminalState.candles,
                                snapshot = terminalState.technicalSnapshot,
                                decimals = instrumentSpec.decimals
                            )
                        }
                    }

                    item(key = "simulator_replay_card") {
                        SimulatorReplayBarCard(
                            replayState = terminalState.replayState,
                            isBusy = terminalState.isReplayBusy,
                            onStartReplay = onStartReplay,
                            onStepReplay = onStepReplay,
                            onResetReplay = onResetReplay,
                            onExitReplay = onExitReplay
                        )
                    }
                }

                TerminalCategoryTab.AUTO_RISK -> {
                    item(key = "auto_trade_guard_card") {
                        TerminalAutoTradeEngineCard(
                            terminalState = terminalState,
                            mode = mode,
                            activeStrategy = activeStrategy,
                            riskPolicy = riskPolicy,
                            activeSelectedMlModel = activeSelectedMlModel,
                            showManualOrderControls = false,
                            onRequestEnableAutoTrade = { showAutoTradeWarningDialog = true },
                            onDisableAutoTrade = { onToggleAutoTrade(false) },
                            onManualTrade = onManualTrade,
                            onForceResolveOrders = onForceResolveOrders
                        )
                    }

                    item(key = "terminal_risk_settings") {
                        TerminalRiskSettingsCard(
                            riskPolicy = riskPolicy,
                            autoTradeGuard = terminalState.autoTradeGuard,
                            onSaveRiskPolicy = onSaveRiskPolicy
                        )
                    }

                    item(key = "terminal_auto_telemetry") {
                        TerminalAutoTradeTelemetryCard(
                            report = performanceReport,
                            currentRegime = terminalState.signalAnalysis?.regime ?: terminalState.technicalSnapshot?.regime,
                            onOpenAutoTradeAnalytics = onOpenAutoTradeAnalytics
                        )
                    }
                }

                TerminalCategoryTab.SYSTEM_CLI -> {
                    item(key = "live_runtime_monitor") {
                        LiveRuntimeMonitorCard(
                            snapshot = terminalState.runtimeMonitor,
                            streamTransport = terminalState.streamTransport,
                            executionStage = terminalState.executionStage,
                            onRefreshMonitor = onRefreshRuntimeMonitor,
                            defaultExpanded = true
                        )
                    }

                    item(key = "terminal_command_console") {
                        TerminalCommandConsoleCard(
                            instrument = terminalState.selectedInstrument,
                            commandLogs = terminalState.commandLogs,
                            commandHistory = terminalState.commandHistory,
                            onExecuteCommand = onExecuteTerminalCommand,
                            onClearConsole = onClearTerminalConsole
                        )
                    }
                }
            }
        }
    }
}
