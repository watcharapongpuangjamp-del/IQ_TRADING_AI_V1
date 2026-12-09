package com.example.engine

import com.example.model.BacktestReport
import com.example.model.BacktestTradeSample
import com.example.model.Candle
import com.example.model.CustomBacktestStrategySpec
import com.example.model.CustomIndicatorRule
import com.example.model.CustomRuleCombinator
import com.example.model.PerformanceBreakdownRow
import com.example.model.StrategyConfig
import com.example.model.TradeDirection
import com.example.model.WalkForwardFoldResult
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * Pure-Kotlin chronological zero-look-ahead multi-fold walk-forward backtester.
 * Supports built-in quantitative strategy modules AND user-defined Custom Technical Analysis
 * Strategies (`CustomBacktestStrategySpec`) evaluated on historical IQ Option / cached candles.
 */
object LocalBacktestEngine {

    const val CUSTOM_STRATEGY_ID = "custom_user_strategy"

    fun runCustomStrategyBacktest(
        candles: List<Candle>,
        instrument: String,
        timeframe: String,
        customSpec: CustomBacktestStrategySpec,
        stakeAmount: Double = customSpec.strategyConfig.tradeAmount,
        dataSourceLabel: String? = null,
        initialCapital: Double = 500.0
    ): Result<BacktestReport> = runBacktest(
        candles = candles,
        instrument = instrument,
        timeframe = timeframe,
        strategyId = CUSTOM_STRATEGY_ID,
        stakeAmount = stakeAmount,
        payoutRate = customSpec.payoutRate,
        expiryBars = customSpec.expiryBars,
        customSpec = customSpec,
        dataSourceLabel = dataSourceLabel,
        initialCapital = initialCapital
    )

    fun runBacktest(
        candles: List<Candle>,
        instrument: String,
        timeframe: String = "1m",
        strategyId: String = "regime_adaptive",
        stakeAmount: Double = 25.0,
        payoutRate: Double = 0.85,
        expiryBars: Int = 1,
        warmupBars: Int = 35,
        customSpec: CustomBacktestStrategySpec? = null,
        dataSourceLabel: String? = null,
        initialCapital: Double = 500.0
    ): Result<BacktestReport> {
        val ordered = candles.sortedBy { it.timestampMillis }
        val dq = MultiTimeframeLocalEngine.inspectDataQuality(ordered)
        if (!dq.valid) {
            return Result.failure(IllegalArgumentException("Backtest data quality failed: ${dq.reason}"))
        }

        val isCustom = strategyId == CUSTOM_STRATEGY_ID || customSpec != null
        val effectiveCustomSpec = if (isCustom) {
            customSpec ?: CustomBacktestStrategySpec()
        } else {
            null
        }
        val effectiveExpiry = (effectiveCustomSpec?.expiryBars ?: expiryBars).coerceIn(1, 10)
        val (resolvedName, cfg) = if (effectiveCustomSpec != null) {
            effectiveCustomSpec.strategyConfig.name.ifBlank { "Custom Strategy" } to effectiveCustomSpec.strategyConfig
        } else {
            LocalStrategySelectorEngine.findTemplateConfig(strategyId)
        }

        val indicatorWarmup = maxOf(
            warmupBars,
            cfg.emaSlow + 2,
            cfg.bbPeriod + 2,
            cfg.rsiPeriod + 2
        )
        val effectiveWarmup = if (ordered.size >= indicatorWarmup + effectiveExpiry + 5) {
            indicatorWarmup
        } else {
            warmupBars
        }
        val minRequired = effectiveWarmup + effectiveExpiry + 5
        if (ordered.size < minRequired) {
            return Result.failure(
                IllegalArgumentException("Need at least $minRequired candles for backtest (got ${ordered.size}).")
            )
        }

        val effectiveStake = stakeAmount.coerceIn(1.0, 100_000.0)
        val effectivePayout = (effectiveCustomSpec?.payoutRate ?: payoutRate).coerceIn(0.10, 1.50)
        val effectiveInitialCapital = max(initialCapital, effectiveStake * 5.0)

        var equity = 0.0
        var peak = 0.0
        var maxDd = 0.0
        var maxDdPct = 0.0
        var grossProfit = 0.0
        var grossLoss = 0.0
        var wins = 0
        var losses = 0
        var curWinStreak = 0
        var curLossStreak = 0
        var maxWinStreak = 0
        var maxLossStreak = 0
        val equityCurve = mutableListOf(0.0)
        val trades = mutableListOf<BacktestTradeSample>()
        val tradeIndices = mutableListOf<Int>()

        var idx = effectiveWarmup
        val limitIdx = ordered.size - effectiveExpiry - 1
        while (idx <= limitIdx) {
            val window = ordered.subList(max(0, idx - 100), idx + 1)
            val snap = TechnicalAnalysisEngine.analyze(window, cfg)
            var activeId = strategyId
            var activeName = resolvedName

            val dir = if (effectiveCustomSpec != null) {
                evaluateCustomStrategyDirection(window, snap, effectiveCustomSpec)
            } else {
                if (strategyId == "auto") {
                    val report = LocalStrategySelectorEngine.evaluate(
                        candles = window,
                        currentRegime = snap.regime,
                        autoSelect = true
                    )
                    activeId = report.selectedStrategyId
                    activeName = report.selectedStrategyName
                }
                LocalStrategySelectorEngine.evaluateBarDirection(activeId, window, cfg)
            }

            if (dir == TradeDirection.NO_TRADE) {
                idx += 1
                continue
            }

            val entryBar = ordered[idx + 1]
            val exitBar = ordered[idx + effectiveExpiry]
            val entryPrice = entryBar.open
            val exitPrice = exitBar.close
            val won = if (dir == TradeDirection.CALL) exitPrice > entryPrice else exitPrice < entryPrice
            val pnl = round2(if (won) effectiveStake * effectivePayout else -effectiveStake)

            if (won) {
                wins += 1
                grossProfit += pnl
                curWinStreak += 1
                curLossStreak = 0
                maxWinStreak = max(maxWinStreak, curWinStreak)
            } else {
                losses += 1
                grossLoss += -pnl
                curLossStreak += 1
                curWinStreak = 0
                maxLossStreak = max(maxLossStreak, curLossStreak)
            }

            equity = round2(equity + pnl)
            peak = max(peak, equity)
            val dd = round2(peak - equity)
            maxDd = max(maxDd, dd)
            val peakCapital = max(effectiveInitialCapital, effectiveInitialCapital + peak)
            if (peakCapital > 1e-9) {
                maxDdPct = max(maxDdPct, round2((dd / peakCapital) * 100.0))
            }
            equityCurve.add(equity)

            trades.add(
                BacktestTradeSample(
                    timestampMillis = entryBar.timestampMillis,
                    direction = dir.name,
                    entryPrice = entryPrice,
                    exitPrice = exitPrice,
                    pnl = pnl,
                    status = if (won) "WON" else "LOST",
                    marketRegime = snap.regime.name,
                    strategyName = activeName
                )
            )
            tradeIndices.add(idx)
            idx += max(1, effectiveExpiry)
        }

        val totalTrades = wins + losses
        val winRatePct = if (totalTrades > 0) round2((wins.toDouble() / totalTrades) * 100.0) else 0.0
        val profitFactor = when {
            grossLoss > 1e-9 -> round3(grossProfit / grossLoss)
            grossProfit > 0.0 -> round3(min(9.99, grossProfit))
            else -> 0.0
        }
        val expectancy = if (totalTrades > 0) round2(equity / totalTrades) else 0.0
        val avgWin = if (wins > 0) round2(grossProfit / wins) else 0.0
        val avgLoss = if (losses > 0) round2(grossLoss / losses) else 0.0
        val recoveryFactor = when {
            maxDd > 1e-9 -> round2(equity / maxDd)
            equity > 0.0 -> 9.99
            else -> 0.0
        }
        val returnOnCapitalPct = round2((equity / effectiveInitialCapital) * 100.0)

        val foldCount = when {
            ordered.size >= 90 -> 3
            ordered.size >= 60 -> 2
            else -> 1
        }
        val evalSpan = max(1, (limitIdx - effectiveWarmup + 1))
        val foldSpan = max(1, evalSpan / foldCount)
        val walkForwardFolds = (0 until foldCount).map { f ->
            val startBar = effectiveWarmup + (f * foldSpan)
            val endBar = if (f == foldCount - 1) limitIdx else min(limitIdx, startBar + foldSpan - 1)
            val foldTrades = trades.indices
                .filter { ti -> tradeIndices[ti] in startBar..endBar }
                .map { trades[it] }
            val fWins = foldTrades.count { it.status == "WON" }
            val fTotal = foldTrades.size
            val fNet = round2(foldTrades.sumOf { it.pnl })
            val fGp = foldTrades.filter { it.pnl > 0 }.sumOf { it.pnl }
            val fGl = foldTrades.filter { it.pnl < 0 }.sumOf { -it.pnl }
            val fPf = when {
                fGl > 1e-9 -> round3(fGp / fGl)
                fGp > 0.0 -> round3(min(9.99, fGp))
                else -> 0.0
            }
            var fEq = 0.0
            var fPeak = 0.0
            var fDd = 0.0
            foldTrades.forEach { t ->
                fEq += t.pnl
                fPeak = max(fPeak, fEq)
                fDd = max(fDd, round2(fPeak - fEq))
            }
            WalkForwardFoldResult(
                foldIndex = f + 1,
                trainBars = startBar,
                testBars = max(1, endBar - startBar + 1),
                trades = fTotal,
                wins = fWins,
                winRatePct = if (fTotal > 0) round2((fWins.toDouble() / fTotal) * 100.0) else 0.0,
                netPnl = fNet,
                profitFactor = fPf,
                maxDrawdown = fDd
            )
        }

        val regimeBreakdown = trades
            .groupBy { it.marketRegime }
            .map { (regime, rows) ->
                val rWins = rows.count { it.status == "WON" }
                val rTotal = rows.size
                val rLosses = rTotal - rWins
                val rGp = rows.filter { it.pnl > 0 }.sumOf { it.pnl }
                val rGl = rows.filter { it.pnl < 0 }.sumOf { -it.pnl }
                val rPf = when {
                    rGl > 1e-9 -> round3(rGp / rGl)
                    rGp > 0.0 -> round3(min(9.99, rGp))
                    else -> 0.0
                }
                PerformanceBreakdownRow(
                    label = regime,
                    totalTrades = rTotal,
                    wins = rWins,
                    losses = rLosses,
                    winRatePct = if (rTotal > 0) round2((rWins.toDouble() / rTotal) * 100.0) else 0.0,
                    netPnl = round2(rows.sumOf { it.pnl }),
                    profitFactor = rPf
                )
            }
            .sortedByDescending { it.netPnl }

        val positiveFolds = walkForwardFolds.count { it.trades == 0 || it.netPnl >= 0.0 }
        val outOfSamplePassed = totalTrades >= 3 &&
            (profitFactor >= 1.02 || equity >= 0.0) &&
            maxDd <= max(effectiveStake * 10.0, 300.0) &&
            positiveFolds >= max(1, foldCount / 2)

        val validationSummary = buildString {
            append("WF ${foldCount}-Fold: $positiveFolds/$foldCount folds >= 0")
            append(" • WinRate $winRatePct% • PF $profitFactor • MaxDD $${round2(maxDd)} (${round2(maxDdPct)}%)")
            append(if (outOfSamplePassed) " [PASSED]" else " [BLOCKED]")
        }

        val resolvedSource = dataSourceLabel?.takeIf { it.isNotBlank() } ?: "Local Walk-Forward SQLite"
        val paramsSummary = if (effectiveCustomSpec != null) {
            val rulesDesc = effectiveCustomSpec.enabledRules.joinToString("+") { it.label }
            "EMA ${cfg.emaFast}/${cfg.emaSlow} • RSI ${cfg.rsiPeriod}(${cfg.rsiOversold}/${cfg.rsiOverbought}) • " +
                "MACD ${cfg.macdFast}/${cfg.macdSlow}/${cfg.macdSignal} • BB ${cfg.bbPeriod}/${cfg.bbStdDev} • " +
                "Expiry ${effectiveExpiry} bar • ${effectiveCustomSpec.combinator.label} [$rulesDesc]"
        } else {
            "Module: $resolvedName • MinConf ${cfg.minConfidence}% • Expiry ${effectiveExpiry} bar"
        }

        return Result.success(
            BacktestReport(
                instrument = instrument,
                timeframe = timeframe,
                strategyId = if (effectiveCustomSpec != null) CUSTOM_STRATEGY_ID else strategyId,
                strategyName = resolvedName,
                barsEvaluated = ordered.size,
                totalTrades = totalTrades,
                wins = wins,
                losses = losses,
                winRatePct = winRatePct,
                netPnl = round2(equity),
                grossProfit = round2(grossProfit),
                grossLoss = round2(grossLoss),
                profitFactor = profitFactor,
                maxDrawdown = round2(maxDd),
                expectancy = expectancy,
                equityCurve = equityCurve.takeLast(80),
                simulatedTrades = trades.takeLast(40),
                sourceLabel = resolvedSource,
                walkForwardFolds = walkForwardFolds,
                outOfSamplePassed = outOfSamplePassed,
                regimeBreakdown = regimeBreakdown,
                validationSummary = validationSummary,
                maxDrawdownPct = round2(maxDdPct),
                avgWin = avgWin,
                avgLoss = avgLoss,
                maxConsecutiveWins = maxWinStreak,
                maxConsecutiveLosses = maxLossStreak,
                recoveryFactor = recoveryFactor,
                returnOnCapitalPct = returnOnCapitalPct,
                initialCapital = round2(effectiveInitialCapital),
                dataSourceSummary = "$resolvedSource (${ordered.size} bars • $instrument $timeframe)",
                testedParametersSummary = paramsSummary
            )
        )
    }

    /**
     * Evaluates a user-defined technical analysis strategy strictly on the closed-bar window `window`.
     */
    fun evaluateCustomStrategyDirection(
        window: List<Candle>,
        snapshot: com.example.model.TechnicalSnapshot,
        spec: CustomBacktestStrategySpec
    ): TradeDirection {
        val cfg: StrategyConfig = spec.strategyConfig
        if (spec.combinator == CustomRuleCombinator.SIGNAL_ENGINE_CONFIDENCE) {
            return SignalEngine.evaluate(window, snapshot, cfg).direction
        }

        val rules = spec.enabledRules.ifEmpty {
            setOf(
                CustomIndicatorRule.EMA_CROSS_TREND,
                CustomIndicatorRule.RSI_ZONE,
                CustomIndicatorRule.MACD_MOMENTUM
            )
        }
        val lastClose = window.last().close

        val votes = rules.map { rule ->
            when (rule) {
                CustomIndicatorRule.EMA_CROSS_TREND -> when {
                    snapshot.emaFast > snapshot.emaSlow -> TradeDirection.CALL
                    snapshot.emaFast < snapshot.emaSlow -> TradeDirection.PUT
                    else -> TradeDirection.NO_TRADE
                }
                CustomIndicatorRule.RSI_ZONE -> when {
                    snapshot.rsi <= cfg.rsiOversold -> TradeDirection.CALL
                    snapshot.rsi >= cfg.rsiOverbought -> TradeDirection.PUT
                    else -> TradeDirection.NO_TRADE
                }
                CustomIndicatorRule.MACD_MOMENTUM -> when {
                    snapshot.macdLine > snapshot.macdSignal && snapshot.macdHistogram > 0.0 -> TradeDirection.CALL
                    snapshot.macdLine < snapshot.macdSignal && snapshot.macdHistogram < 0.0 -> TradeDirection.PUT
                    else -> TradeDirection.NO_TRADE
                }
                CustomIndicatorRule.BOLLINGER_REVERSION -> when {
                    lastClose <= snapshot.bbLower -> TradeDirection.CALL
                    lastClose >= snapshot.bbUpper -> TradeDirection.PUT
                    else -> TradeDirection.NO_TRADE
                }
                CustomIndicatorRule.ADX_TREND_FILTER -> when {
                    snapshot.adx >= spec.adxMinThreshold && snapshot.plusDi > snapshot.minusDi -> TradeDirection.CALL
                    snapshot.adx >= spec.adxMinThreshold && snapshot.minusDi > snapshot.plusDi -> TradeDirection.PUT
                    else -> TradeDirection.NO_TRADE
                }
                CustomIndicatorRule.STOCHASTIC_CROSS -> when {
                    snapshot.stochasticK <= 25.0 && snapshot.stochasticK >= snapshot.stochasticD -> TradeDirection.CALL
                    snapshot.stochasticK >= 75.0 && snapshot.stochasticK <= snapshot.stochasticD -> TradeDirection.PUT
                    else -> TradeDirection.NO_TRADE
                }
            }
        }

        val callVotes = votes.count { it == TradeDirection.CALL }
        val putVotes = votes.count { it == TradeDirection.PUT }

        return when (spec.combinator) {
            CustomRuleCombinator.ALL_REQUIRED -> when {
                callVotes == rules.size -> TradeDirection.CALL
                putVotes == rules.size -> TradeDirection.PUT
                else -> TradeDirection.NO_TRADE
            }
            CustomRuleCombinator.MAJORITY_VOTE -> {
                val quorum = max(1, (rules.size + 1) / 2)
                when {
                    callVotes > putVotes && callVotes >= quorum -> TradeDirection.CALL
                    putVotes > callVotes && putVotes >= quorum -> TradeDirection.PUT
                    else -> TradeDirection.NO_TRADE
                }
            }
            CustomRuleCombinator.SIGNAL_ENGINE_CONFIDENCE -> TradeDirection.NO_TRADE
        }
    }

    private fun round2(v: Double): Double = round(v * 100.0) / 100.0
    private fun round3(v: Double): Double = round(v * 1000.0) / 1000.0
}
