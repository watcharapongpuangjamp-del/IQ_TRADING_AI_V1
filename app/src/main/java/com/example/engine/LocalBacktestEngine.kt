package com.example.engine

import com.example.model.BacktestReport
import com.example.model.BacktestTradeSample
import com.example.model.Candle
import com.example.model.PerformanceBreakdownRow
import com.example.model.TradeDirection
import com.example.model.WalkForwardFoldResult
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * Pure-Kotlin chronological zero-look-ahead multi-fold walk-forward backtester.
 * Evaluates strictly causal slices `ordered.subList(start, idx + 1)` and settles on `idx + expiryBars`.
 */
object LocalBacktestEngine {

    fun runBacktest(
        candles: List<Candle>,
        instrument: String,
        timeframe: String = "1m",
        strategyId: String = "regime_adaptive",
        stakeAmount: Double = 25.0,
        payoutRate: Double = 0.85,
        expiryBars: Int = 1,
        warmupBars: Int = 35
    ): Result<BacktestReport> {
        val ordered = candles.sortedBy { it.timestampMillis }
        val dq = MultiTimeframeLocalEngine.inspectDataQuality(ordered)
        if (!dq.valid) {
            return Result.failure(IllegalArgumentException("Backtest data quality failed: ${dq.reason}"))
        }
        val minRequired = warmupBars + expiryBars + 5
        if (ordered.size < minRequired) {
            return Result.failure(
                IllegalArgumentException("Need at least $minRequired candles for backtest (got ${ordered.size}).")
            )
        }

        val (resolvedName, cfg) = LocalStrategySelectorEngine.findTemplateConfig(strategyId)
        val effectiveStake = stakeAmount.coerceIn(1.0, 100_000.0)
        val effectivePayout = payoutRate.coerceIn(0.10, 1.50)

        var equity = 0.0
        var peak = 0.0
        var maxDd = 0.0
        var grossProfit = 0.0
        var grossLoss = 0.0
        var wins = 0
        var losses = 0
        val equityCurve = mutableListOf(0.0)
        val trades = mutableListOf<BacktestTradeSample>()
        val tradeIndices = mutableListOf<Int>()

        var idx = warmupBars
        val limitIdx = ordered.size - expiryBars - 1
        while (idx <= limitIdx) {
            val window = ordered.subList(max(0, idx - 80), idx + 1)
            val snap = TechnicalAnalysisEngine.analyze(window, cfg)
            var activeId = strategyId
            var activeName = resolvedName
            if (strategyId == "auto") {
                val report = LocalStrategySelectorEngine.evaluate(
                    candles = window,
                    currentRegime = snap.regime,
                    autoSelect = true
                )
                activeId = report.selectedStrategyId
                activeName = report.selectedStrategyName
            }

            val dir = LocalStrategySelectorEngine.evaluateBarDirection(activeId, window, cfg)
            if (dir == TradeDirection.NO_TRADE) {
                idx += 1
                continue
            }

            val entryBar = ordered[idx + 1]
            val exitBar = ordered[idx + expiryBars]
            val entryPrice = entryBar.open
            val exitPrice = exitBar.close
            val won = if (dir == TradeDirection.CALL) exitPrice > entryPrice else exitPrice < entryPrice
            val pnl = round2(if (won) effectiveStake * effectivePayout else -effectiveStake)

            if (won) {
                wins += 1
                grossProfit += pnl
            } else {
                losses += 1
                grossLoss += -pnl
            }

            equity = round2(equity + pnl)
            peak = max(peak, equity)
            maxDd = max(maxDd, round2(peak - equity))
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
            idx += max(1, expiryBars)
        }

        val totalTrades = wins + losses
        val winRatePct = if (totalTrades > 0) round2((wins.toDouble() / totalTrades) * 100.0) else 0.0
        val profitFactor = when {
            grossLoss > 1e-9 -> round3(grossProfit / grossLoss)
            grossProfit > 0.0 -> round3(min(9.99, grossProfit))
            else -> 0.0
        }
        val expectancy = if (totalTrades > 0) round2(equity / totalTrades) else 0.0

        val foldCount = when {
            ordered.size >= 90 -> 3
            ordered.size >= 60 -> 2
            else -> 1
        }
        val evalSpan = max(1, (limitIdx - warmupBars + 1))
        val foldSpan = max(1, evalSpan / foldCount)
        val walkForwardFolds = (0 until foldCount).map { f ->
            val startBar = warmupBars + (f * foldSpan)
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
            append(" • WinRate $winRatePct% • PF $profitFactor • MaxDD $${round2(maxDd)}")
            append(if (outOfSamplePassed) " [PASSED]" else " [BLOCKED]")
        }

        return Result.success(
            BacktestReport(
                instrument = instrument,
                timeframe = timeframe,
                strategyId = strategyId,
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
                sourceLabel = "Local Walk-Forward SQLite",
                walkForwardFolds = walkForwardFolds,
                outOfSamplePassed = outOfSamplePassed,
                regimeBreakdown = regimeBreakdown,
                validationSummary = validationSummary
            )
        )
    }

    private fun round2(v: Double): Double = round(v * 100.0) / 100.0
    private fun round3(v: Double): Double = round(v * 1000.0) / 1000.0
}
