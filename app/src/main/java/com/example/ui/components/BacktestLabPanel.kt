package com.example.ui.components

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.engine.BacktestCsvExporter
import com.example.engine.LocalBacktestEngine
import com.example.engine.LocalStrategySelectorEngine
import com.example.model.AutoBacktestGateStatus
import com.example.model.BacktestDataSourceMode
import com.example.model.BacktestReport
import com.example.model.CustomBacktestStrategySpec
import com.example.model.CustomIndicatorRule
import com.example.model.CustomRuleCombinator
import com.example.model.InstrumentSpec
import com.example.model.SUPPORTED_INSTRUMENTS
import com.example.model.StrategyConfig
import com.example.model.Timeframe
import com.example.ui.theme.LocalTradingColors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BacktestLabPanel(
    defaultInstrument: String,
    defaultStake: Double,
    report: BacktestReport?,
    isBusy: Boolean,
    onRunBacktest: (instrument: String, timeframe: Timeframe, strategyId: String, stakeAmount: Double) -> Unit,
    autoBacktestGate: AutoBacktestGateStatus? = null,
    activeStrategy: StrategyConfig = StrategyConfig(),
    iqOptionConnected: Boolean = false,
    defaultTimeframe: Timeframe = Timeframe.fromCode(activeStrategy.timeframe),
    availableInstruments: List<InstrumentSpec> = SUPPORTED_INSTRUMENTS.toList(),
    onRunCustomBacktest: (
        instrument: String,
        timeframe: Timeframe,
        customSpec: CustomBacktestStrategySpec,
        stakeAmount: Double,
        lookbackBars: Int,
        dataSourceMode: BacktestDataSourceMode,
        payoutRateOverride: Double,
        initialCapital: Double
    ) -> Unit = { inst, tf, _, stake, _, _, _, _ ->
        onRunBacktest(inst, tf, LocalBacktestEngine.CUSTOM_STRATEGY_ID, stake)
    },
    onRunBuiltInBacktest: (
        instrument: String,
        timeframe: Timeframe,
        strategyId: String,
        stakeAmount: Double,
        lookbackBars: Int,
        dataSourceMode: BacktestDataSourceMode,
        payoutRateOverride: Double,
        initialCapital: Double
    ) -> Unit = { inst, tf, id, stake, _, _, _, _ ->
        onRunBacktest(inst, tf, id, stake)
    },
    onSaveCustomStrategy: (StrategyConfig) -> Unit = {},
    onExportFeedback: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val tradingColors = LocalTradingColors.current
    val catalog = remember {
        listOf(LocalBacktestEngine.CUSTOM_STRATEGY_ID to "Custom Strategy") +
            LocalStrategySelectorEngine.listCatalogIdsAndNames()
    }
    val resolvedInstruments = remember(availableInstruments, defaultInstrument) {
        availableInstruments.ifEmpty { SUPPORTED_INSTRUMENTS.toList() }
    }

    var selectedInstrument by remember(defaultInstrument) { mutableStateOf(defaultInstrument) }
    var selectedTimeframe by remember(defaultTimeframe) { mutableStateOf(defaultTimeframe) }
    var selectedStrategyId by remember { mutableStateOf(LocalBacktestEngine.CUSTOM_STRATEGY_ID) }
    var dataSourceMode by remember { mutableStateOf(BacktestDataSourceMode.AUTO_IQ_THEN_CACHE) }
    var lookbackBars by remember { mutableIntStateOf(360) }
    var stakeAmount by remember(defaultStake) { mutableDoubleStateOf(defaultStake.coerceIn(5.0, 250.0)) }
    val initialInstSpec = resolvedInstruments.firstOrNull { it.symbol.equals(selectedInstrument, ignoreCase = true) }
    var payoutRate by remember(selectedInstrument) {
        mutableDoubleStateOf((initialInstSpec?.payoutRate ?: 0.85).coerceIn(0.65, 0.95))
    }
    var initialCapital by remember { mutableDoubleStateOf(500.0) }

    // Editable custom strategy parameters initialized from activeStrategy
    var customName by remember(activeStrategy.id, activeStrategy.updatedAtMillis) {
        mutableStateOf(activeStrategy.name.ifBlank { "My Custom Strategy" })
    }
    var emaFast by remember(activeStrategy.id, activeStrategy.updatedAtMillis) { mutableIntStateOf(activeStrategy.emaFast) }
    var emaSlow by remember(activeStrategy.id, activeStrategy.updatedAtMillis) { mutableIntStateOf(activeStrategy.emaSlow) }
    var rsiPeriod by remember(activeStrategy.id, activeStrategy.updatedAtMillis) { mutableIntStateOf(activeStrategy.rsiPeriod) }
    var rsiOversold by remember(activeStrategy.id, activeStrategy.updatedAtMillis) { mutableIntStateOf(activeStrategy.rsiOversold) }
    var rsiOverbought by remember(activeStrategy.id, activeStrategy.updatedAtMillis) { mutableIntStateOf(activeStrategy.rsiOverbought) }
    var bbPeriod by remember(activeStrategy.id, activeStrategy.updatedAtMillis) { mutableIntStateOf(activeStrategy.bbPeriod) }
    var bbStdDev by remember(activeStrategy.id, activeStrategy.updatedAtMillis) { mutableDoubleStateOf(activeStrategy.bbStdDev) }
    var minConfidence by remember(activeStrategy.id, activeStrategy.updatedAtMillis) { mutableIntStateOf(activeStrategy.minConfidence) }
    var expiryBars by remember { mutableIntStateOf(1) }
    var adxMinThreshold by remember { mutableDoubleStateOf(18.0) }
    var selectedCombinator by remember { mutableStateOf(CustomRuleCombinator.MAJORITY_VOTE) }
    var enabledRules by remember {
        mutableStateOf(
            setOf(
                CustomIndicatorRule.EMA_CROSS_TREND,
                CustomIndicatorRule.RSI_ZONE,
                CustomIndicatorRule.MACD_MOMENTUM
            )
        )
    }

    fun buildCustomSpec(): CustomBacktestStrategySpec {
        val cleanCfg = activeStrategy.copy(
            name = customName.trim().ifBlank { "Custom Strategy" },
            instrument = selectedInstrument,
            timeframe = selectedTimeframe.code,
            tradeAmount = stakeAmount,
            expirySeconds = selectedTimeframe.defaultExpirySec * expiryBars,
            rsiPeriod = rsiPeriod.coerceIn(5, 35),
            rsiOversold = rsiOversold.coerceIn(10, 45),
            rsiOverbought = rsiOverbought.coerceIn(55, 90),
            emaFast = emaFast.coerceIn(3, 30),
            emaSlow = emaSlow.coerceAtLeast(emaFast + 2).coerceAtMost(120),
            bbPeriod = bbPeriod.coerceIn(10, 50),
            bbStdDev = bbStdDev.coerceIn(1.0, 3.5),
            minConfidence = minConfidence.coerceIn(50, 95)
        )
        return CustomBacktestStrategySpec(
            strategyConfig = cleanCfg,
            enabledRules = enabledRules.ifEmpty { setOf(CustomIndicatorRule.EMA_CROSS_TREND) },
            combinator = selectedCombinator,
            adxMinThreshold = adxMinThreshold,
            expiryBars = expiryBars,
            payoutRate = payoutRate
        )
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Surface(
            color = tradingColors.surfaceElevated,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, tradingColors.cyan.copy(alpha = 0.45f)),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("backtest_config_card")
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
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Science,
                            contentDescription = "Walk-Forward Backtest Lab",
                            tint = tradingColors.cyan
                        )
                        Column {
                            Text(
                                text = "Historical IQ Option Backtest Lab",
                                style = MaterialTheme.typography.titleMedium,
                                color = tradingColors.cyan,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "ทดสอบกลยุทธ์เทคนิคแบบ Zero Look-Ahead กับข้อมูลย้อนหลัง IQ Option และ Room SQLite",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    val iqColor = if (iqOptionConnected) tradingColors.bullish else tradingColors.warning
                    Surface(
                        color = iqColor.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, iqColor.copy(alpha = 0.45f))
                    ) {
                        Text(
                            text = if (iqOptionConnected) "IQ WS LIVE" else "OFFLINE CACHE",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = iqColor,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                Text(
                    text = "แหล่งข้อมูลย้อนหลัง (Historical Source)",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    BacktestDataSourceMode.entries.forEach { mode ->
                        FilterChip(
                            selected = dataSourceMode == mode,
                            onClick = { dataSourceMode = mode },
                            label = { Text(mode.labelTh, style = MaterialTheme.typography.labelSmall) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = tradingColors.cyanContainer,
                                selectedLabelColor = tradingColors.cyan
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("backtest_source_${mode.id}")
                        )
                    }
                }

                Text(
                    text = "สินทรัพย์ทดสอบ (${resolvedInstruments.size} คู่)",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    resolvedInstruments.forEach { spec ->
                        FilterChip(
                            selected = selectedInstrument == spec.symbol,
                            onClick = { selectedInstrument = spec.symbol },
                            label = {
                                Text(
                                    "${spec.symbol} (${(spec.payoutRate * 100).roundToInt()}%)",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = tradingColors.cyanContainer,
                                selectedLabelColor = tradingColors.cyan
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("backtest_instrument_${spec.symbol.replace("/", "_").replace(".", "_")}")
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Timeframe & Lookback Bars",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "${selectedTimeframe.code} • $lookbackBars แท่ง",
                        style = MaterialTheme.typography.labelMedium,
                        color = tradingColors.cyan
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Timeframe.entries.forEach { tf ->
                        FilterChip(
                            selected = selectedTimeframe == tf,
                            onClick = { selectedTimeframe = tf },
                            label = { Text(tf.code, style = MaterialTheme.typography.labelSmall) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = tradingColors.cyanContainer,
                                selectedLabelColor = tradingColors.cyan
                            ),
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                    listOf(120, 240, 360, 500).forEach { bars ->
                        FilterChip(
                            selected = lookbackBars == bars,
                            onClick = { lookbackBars = bars },
                            label = { Text("${bars}b", style = MaterialTheme.typography.labelSmall) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = tradingColors.warningContainer,
                                selectedLabelColor = tradingColors.warning
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("backtest_bars_$bars")
                        )
                    }
                }

                Text(
                    text = "เลือกกลยุทธ์ทดสอบ",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    catalog.forEach { (id, name) ->
                        val chipLabel = if (id == LocalBacktestEngine.CUSTOM_STRATEGY_ID) {
                            "Custom: ${customName.take(18)}"
                        } else {
                            name
                        }
                        FilterChip(
                            selected = selectedStrategyId == id,
                            onClick = { selectedStrategyId = id },
                            label = { Text(chipLabel, style = MaterialTheme.typography.labelSmall) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = tradingColors.bullishContainer,
                                selectedLabelColor = tradingColors.bullish
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("backtest_strategy_$id")
                        )
                    }
                }

                AnimatedVisibility(visible = selectedStrategyId == LocalBacktestEngine.CUSTOM_STRATEGY_ID) {
                    Surface(
                        color = tradingColors.surfaceCanvas,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, tradingColors.bullish.copy(alpha = 0.4f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("custom_strategy_builder_card")
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Tune,
                                    contentDescription = "Custom Technical Indicators",
                                    tint = tradingColors.bullish
                                )
                                Text(
                                    text = "Custom Technical Strategy Builder",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = tradingColors.bullish
                                )
                            }

                            OutlinedTextField(
                                value = customName,
                                onValueChange = { if (it.length <= 60) customName = it },
                                label = { Text("ชื่อกลยุทธ์ของคุณ") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("backtest_custom_name_input")
                            )

                            Text(
                                text = "กฎสัญญาณเทคนิคที่เปิดใช้งาน (คลิกเพื่อเปิด/ปิด)",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                CustomIndicatorRule.entries.forEach { rule ->
                                    val active = rule in enabledRules
                                    FilterChip(
                                        selected = active,
                                        onClick = {
                                            enabledRules = if (active && enabledRules.size > 1) {
                                                enabledRules - rule
                                            } else {
                                                enabledRules + rule
                                            }
                                        },
                                        label = { Text(rule.label, style = MaterialTheme.typography.labelSmall) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = tradingColors.bullishContainer,
                                            selectedLabelColor = tradingColors.bullish
                                        ),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("custom_rule_${rule.id}")
                                    )
                                }
                            }

                            Text(
                                text = "ตรรกะการรวมสัญญาณ (Rule Combinator) & Expiry",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                CustomRuleCombinator.entries.forEach { comb ->
                                    FilterChip(
                                        selected = selectedCombinator == comb,
                                        onClick = { selectedCombinator = comb },
                                        label = { Text(comb.label, style = MaterialTheme.typography.labelSmall) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = tradingColors.cyanContainer,
                                            selectedLabelColor = tradingColors.cyan
                                        ),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("custom_combinator_${comb.id}")
                                    )
                                }
                                listOf(1, 2, 3, 5).forEach { bars ->
                                    FilterChip(
                                        selected = expiryBars == bars,
                                        onClick = { expiryBars = bars },
                                        label = { Text("Exp ${bars}b", style = MaterialTheme.typography.labelSmall) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = tradingColors.warningContainer,
                                            selectedLabelColor = tradingColors.warning
                                        ),
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    )
                                }
                            }

                            BacktestSliderRow(
                                label = "EMA Fast / Slow",
                                valueText = "$emaFast / $emaSlow",
                                value = emaFast.toFloat(),
                                range = 3f..25f,
                                onValueChange = {
                                    emaFast = it.roundToInt()
                                    if (emaSlow <= emaFast + 1) emaSlow = emaFast + 8
                                }
                            )
                            BacktestSliderRow(
                                label = "EMA Slow",
                                valueText = "$emaSlow",
                                value = emaSlow.toFloat(),
                                range = (emaFast + 4).toFloat().coerceAtMost(80f)..100f,
                                onValueChange = { emaSlow = it.roundToInt() }
                            )
                            BacktestSliderRow(
                                label = "RSI Period ($rsiPeriod) • OS $rsiOversold / OB $rsiOverbought",
                                valueText = "$rsiOversold / $rsiOverbought",
                                value = rsiOversold.toFloat(),
                                range = 15f..42f,
                                onValueChange = {
                                    rsiOversold = it.roundToInt()
                                    rsiOverbought = (100 - rsiOversold).coerceIn(58, 85)
                                }
                            )
                            BacktestSliderRow(
                                label = "Bollinger Bands (${bbPeriod} / ${String.format("%.1f", bbStdDev)})",
                                valueText = String.format("%.1f", bbStdDev),
                                value = bbStdDev.toFloat(),
                                range = 1.2f..3.2f,
                                onValueChange = { bbStdDev = ((it * 10).roundToInt() / 10.0) }
                            )
                            BacktestSliderRow(
                                label = "ADX Min Filter / Min Confidence",
                                valueText = "ADX ${adxMinThreshold.roundToInt()} • Conf $minConfidence%",
                                value = minConfidence.toFloat(),
                                range = 50f..90f,
                                onValueChange = { minConfidence = it.roundToInt() }
                            )

                            OutlinedButton(
                                onClick = {
                                    onSaveCustomStrategy(buildCustomSpec().strategyConfig)
                                },
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, tradingColors.bullish.copy(alpha = 0.6f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("save_custom_backtest_strategy_button")
                            ) {
                                Text(
                                    text = "บันทึกค่า Custom นี้เป็นกลยุทธ์หลัก (SQLite)",
                                    color = tradingColors.bullish,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("อัตราจ่าย IQ Option (Payout) & ทุนเริ่มต้น", style = MaterialTheme.typography.labelLarge)
                        Text(
                            "${(payoutRate * 100).roundToInt()}% • ทุน $${initialCapital.roundToInt()}",
                            style = MaterialTheme.typography.labelMedium,
                            color = tradingColors.bullish,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(0.75, 0.80, 0.85, 0.87, 0.90).forEach { pr ->
                            val pct = (pr * 100).roundToInt()
                            FilterChip(
                                selected = abs(payoutRate - pr) < 0.005,
                                onClick = { payoutRate = pr },
                                label = { Text("${pct}%", style = MaterialTheme.typography.labelSmall) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = tradingColors.bullishContainer,
                                    selectedLabelColor = tradingColors.bullish
                                ),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("backtest_payout_$pct")
                            )
                        }
                        listOf(100.0, 500.0, 1000.0, 5000.0).forEach { cap ->
                            FilterChip(
                                selected = abs(initialCapital - cap) < 1.0,
                                onClick = { initialCapital = cap },
                                label = { Text("$${cap.roundToInt()}", style = MaterialTheme.typography.labelSmall) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = tradingColors.cyanContainer,
                                    selectedLabelColor = tradingColors.cyan
                                ),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("backtest_capital_${cap.roundToInt()}")
                            )
                        }
                    }
                }

                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("เงินเดิมพันจำลองต่อไม้", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "$${stakeAmount.roundToInt()}",
                            style = MaterialTheme.typography.labelLarge,
                            color = tradingColors.cyan,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Slider(
                        value = stakeAmount.toFloat(),
                        onValueChange = { stakeAmount = it.roundToInt().toDouble() },
                        valueRange = 5f..250f,
                        colors = SliderDefaults.colors(
                            thumbColor = tradingColors.cyan,
                            activeTrackColor = tradingColors.cyan,
                            inactiveTrackColor = tradingColors.cardBorder
                        )
                    )
                }

                Button(
                    onClick = {
                        if (selectedStrategyId == LocalBacktestEngine.CUSTOM_STRATEGY_ID) {
                            onRunCustomBacktest(
                                selectedInstrument,
                                selectedTimeframe,
                                buildCustomSpec(),
                                stakeAmount,
                                lookbackBars,
                                dataSourceMode,
                                payoutRate,
                                initialCapital
                            )
                        } else {
                            onRunBuiltInBacktest(
                                selectedInstrument,
                                selectedTimeframe,
                                selectedStrategyId,
                                stakeAmount,
                                lookbackBars,
                                dataSourceMode,
                                payoutRate,
                                initialCapital
                            )
                        }
                    },
                    enabled = !isBusy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = tradingColors.cyan,
                        contentColor = tradingColors.surfaceCanvas
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("run_backtest_button")
                ) {
                    Text(
                        text = when {
                            isBusy -> "กำลังดึงข้อมูล & ประมวลผล Backtest..."
                            selectedStrategyId == LocalBacktestEngine.CUSTOM_STRATEGY_ID -> "รัน Backtest กลยุทธ์ปรับแต่ง"
                            else -> "รัน Walk-Forward Backtest"
                        },
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        if (autoBacktestGate != null) {
            val gateColor = if (autoBacktestGate.passed) tradingColors.bullish else tradingColors.warning
            Surface(
                color = tradingColors.surfaceElevated,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, gateColor.copy(alpha = 0.55f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("auto_backtest_gate_card")
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Auto Walk-Forward Live Gate (${autoBacktestGate.instrument})",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Surface(
                            color = gateColor.copy(alpha = 0.16f),
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = if (autoBacktestGate.passed) "PASSED" else "BLOCKED",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = gateColor,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = autoBacktestGate.summaryReason,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (report != null) {
            BacktestResultsCard(
                report = report,
                onExportFeedback = onExportFeedback
            )
        }
    }
}

@Composable
private fun BacktestSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    val tradingColors = LocalTradingColors.current
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
            Text(valueText, style = MaterialTheme.typography.labelSmall, color = tradingColors.cyan, fontWeight = FontWeight.Bold)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = tradingColors.bullish,
                activeTrackColor = tradingColors.bullish,
                inactiveTrackColor = tradingColors.cardBorder
            )
        )
    }
}

@Composable
private fun BacktestResultsCard(
    report: BacktestReport,
    onExportFeedback: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val tradingColors = LocalTradingColors.current
    val netPositive = report.netPnl >= 0.0
    val netColor = if (netPositive) tradingColors.bullish else tradingColors.bearish
    val endingBalance = (report.initialCapital + report.netPnl).coerceAtLeast(0.0)
    var tradeOutcomeFilter by remember(report) { mutableStateOf("ALL") }

    fun writeCsvUri(uri: Uri) {
        runCatching {
            val csv = BacktestCsvExporter.toCsv(report)
            val stream = context.contentResolver.openOutputStream(uri)
                ?: error("ไม่สามารถเปิดไฟล์ปลายทางได้")
            stream.use { it.write(csv.toByteArray(Charsets.UTF_8)) }
        }.onSuccess {
            onExportFeedback("ส่งออกผล Backtest CSV (${report.totalTrades} ไม้) สำเร็จ")
        }.onFailure { err ->
            onExportFeedback("ส่งออก Backtest CSV ไม่สำเร็จ: ${err.localizedMessage}")
        }
    }

    val csvExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri != null) {
            writeCsvUri(uri)
        }
    }

    Surface(
        color = tradingColors.surfaceElevated,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, netColor.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("backtest_results_card")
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
                        text = "${report.strategyName} (${report.instrument} • ${report.timeframe})",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = report.dataSourceSummary.ifBlank {
                            "${report.sourceLabel} • ตรวจ ${report.barsEvaluated} แท่ง • ${report.totalTrades} ไม้"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (report.testedParametersSummary.isNotBlank()) {
                        Text(
                            text = report.testedParametersSummary,
                            style = MaterialTheme.typography.labelSmall,
                            color = tradingColors.cyan
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "${if (netPositive) "+" else "-"}$${String.format("%.2f", abs(report.netPnl))}",
                        style = MaterialTheme.typography.titleLarge,
                        color = netColor,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "ROI ${String.format("%+.1f%%", report.returnOnCapitalPct)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = netColor
                    )
                }
            }

            OutlinedButton(
                onClick = {
                    csvExportLauncher.launch(BacktestCsvExporter.buildSuggestedFileName(report))
                },
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, tradingColors.cyan.copy(alpha = 0.65f)),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("export_backtest_csv_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Download,
                    contentDescription = "ส่งออกผล Backtest เป็น CSV",
                    tint = tradingColors.cyan
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "ส่งออกผล Backtest & Trade Logs (CSV)",
                    style = MaterialTheme.typography.labelLarge,
                    color = tradingColors.cyan,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }

            // Primary Performance Metrics Row 1: Win Rate, Profit Factor, Max Drawdown
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                BacktestStatCell(
                    label = "Win Rate",
                    value = "${String.format("%.1f%%", report.winRatePct)} (${report.wins}W/${report.losses}L)",
                    color = tradingColors.cyan,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("backtest_metric_win_rate")
                )
                BacktestStatCell(
                    label = "Profit Factor",
                    value = String.format("%.2f", report.profitFactor),
                    color = when {
                        report.profitFactor >= 1.2 -> tradingColors.bullish
                        report.profitFactor >= 1.0 -> tradingColors.warning
                        else -> tradingColors.bearish
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("backtest_metric_profit_factor")
                )
                BacktestStatCell(
                    label = "Max Drawdown",
                    value = "$${String.format("%.2f", report.maxDrawdown)} (${String.format("%.1f%%", report.maxDrawdownPct)})",
                    color = tradingColors.bearish,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("backtest_metric_max_drawdown")
                )
            }

            // Simulated Capital & Gross P&L Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                BacktestStatCell(
                    label = "ยอดทุนจำลอง (Start → End)",
                    value = "$${String.format("%.0f", report.initialCapital)} → $${String.format("%.2f", endingBalance)}",
                    color = netColor,
                    modifier = Modifier.weight(1f)
                )
                BacktestStatCell(
                    label = "กำไรรวม / ขาดทุนรวม",
                    value = "+$${String.format("%.2f", report.grossProfit)} / -$${String.format("%.2f", report.grossLoss)}",
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
            }

            // Secondary Performance Metrics Row 2
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                BacktestStatCell(
                    label = "Expectancy / RF",
                    value = "${String.format("%+.2f", report.expectancy)} • ${String.format("%.2fx", report.recoveryFactor)}",
                    color = if (report.expectancy >= 0) tradingColors.bullish else tradingColors.warning,
                    modifier = Modifier.weight(1f)
                )
                BacktestStatCell(
                    label = "Avg Win / Loss",
                    value = "+$${String.format("%.1f", report.avgWin)} / -$${String.format("%.1f", report.avgLoss)}",
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                BacktestStatCell(
                    label = "Max Streaks",
                    value = "${report.maxConsecutiveWins}W / ${report.maxConsecutiveLosses}L",
                    color = tradingColors.warning,
                    modifier = Modifier.weight(1f)
                )
            }

            // Equity Curve Canvas
            if (report.equityCurve.size >= 2) {
                Text(
                    text = "Equity Curve จำลอง",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp)
                        .background(tradingColors.surfaceCanvas, RoundedCornerShape(12.dp))
                        .padding(12.dp)
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val pts = report.equityCurve
                        val minVal = pts.minOrNull() ?: 0.0
                        val maxVal = pts.maxOrNull() ?: 0.0
                        val range = max(10.0, maxVal - minVal)
                        val w = size.width
                        val h = size.height

                        val zeroY = ((maxVal - 0.0) / range).toFloat().coerceIn(0f, 1f) * h
                        drawLine(
                            color = tradingColors.cardBorder,
                            start = Offset(0f, zeroY),
                            end = Offset(w, zeroY),
                            strokeWidth = 1.5f
                        )

                        val path = Path()
                        val stepX = w / max(1, pts.size - 1)
                        pts.forEachIndexed { idx, v ->
                            val x = idx * stepX
                            val y = ((maxVal - v) / range).toFloat().coerceIn(0f, 1f) * h
                            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        }
                        drawPath(
                            path = path,
                            color = netColor,
                            style = Stroke(width = 4f, cap = StrokeCap.Round)
                        )
                    }
                }
            }

            if (report.validationSummary.isNotBlank()) {
                val gateColor = if (report.outOfSamplePassed) tradingColors.bullish else tradingColors.warning
                Surface(
                    color = gateColor.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, gateColor.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = report.validationSummary,
                        style = MaterialTheme.typography.labelMedium,
                        color = gateColor,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            if (report.walkForwardFolds.isNotEmpty()) {
                Text(
                    text = "Walk-Forward Out-of-Sample Folds (${report.walkForwardFolds.size})",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    report.walkForwardFolds.forEach { fold ->
                        val foldCol = if (fold.netPnl >= 0) tradingColors.bullish else tradingColors.bearish
                        Surface(
                            color = tradingColors.surfaceCanvas,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, tradingColors.cardBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Fold #${fold.foldIndex} • Train ${fold.trainBars} / Test ${fold.testBars} bars",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = "${fold.trades} ไม้ • Win ${String.format("%.1f%%", fold.winRatePct)} • PF ${String.format("%.2f", fold.profitFactor)} • DD $${String.format("%.0f", fold.maxDrawdown)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    text = "${if (fold.netPnl >= 0) "+" else "-"}$${String.format("%.2f", abs(fold.netPnl))}",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = foldCol,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }

            if (report.regimeBreakdown.isNotEmpty()) {
                Text(
                    text = "ประสิทธิภาพแยกตาม Market Regime",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    report.regimeBreakdown.take(6).forEach { row ->
                        val rCol = if (row.netPnl >= 0) tradingColors.bullish else tradingColors.bearish
                        Surface(
                            color = tradingColors.surfaceCanvas,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, tradingColors.cardBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${row.label} (${row.totalTrades} ไม้ • Win ${String.format("%.0f%%", row.winRatePct)})",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "${if (row.netPnl >= 0) "+" else "-"}$${String.format("%.2f", abs(row.netPnl))}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = rCol,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }

            if (report.simulatedTrades.isNotEmpty()) {
                val filteredTrades = remember(report.simulatedTrades, tradeOutcomeFilter) {
                    val base = when (tradeOutcomeFilter) {
                        "WON" -> report.simulatedTrades.filter { it.status == "WON" }
                        "LOST" -> report.simulatedTrades.filter { it.status == "LOST" }
                        else -> report.simulatedTrades
                    }
                    base.takeLast(12).reversed()
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "ประวัติออเดอร์จำลอง (${report.simulatedTrades.size} ไม้ล่าสุด)",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf("ALL" to "ทั้งหมด", "WON" to "ชนะ", "LOST" to "แพ้").forEach { (key, title) ->
                            FilterChip(
                                selected = tradeOutcomeFilter == key,
                                onClick = { tradeOutcomeFilter = key },
                                label = { Text(title, style = MaterialTheme.typography.labelSmall) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = tradingColors.cyanContainer,
                                    selectedLabelColor = tradingColors.cyan
                                ),
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    filteredTrades.forEach { sample ->
                        val won = sample.status == "WON"
                        val col = if (won) tradingColors.bullish else tradingColors.bearish
                        Surface(
                            color = tradingColors.surfaceCanvas,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, tradingColors.cardBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${sample.direction} • ${sample.strategyName} (${sample.status})",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = "Regime: ${sample.marketRegime} • ${String.format("%.5f", sample.entryPrice)} -> ${String.format("%.5f", sample.exitPrice)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    text = "${if (sample.pnl >= 0) "+" else "-"}$${String.format("%.2f", abs(sample.pnl))}",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = col,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BacktestStatCell(
    label: String,
    value: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    val tradingColors = LocalTradingColors.current
    Surface(
        color = tradingColors.surfaceCanvas,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, tradingColors.cardBorder),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            Text(value, style = MaterialTheme.typography.labelMedium, color = color, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}
