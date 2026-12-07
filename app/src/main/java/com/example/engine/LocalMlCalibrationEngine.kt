package com.example.engine

import com.example.model.AutoBacktestGateStatus
import com.example.model.Candle
import com.example.model.DriftStatus
import com.example.model.LocalMlCalibrationState
import com.example.model.MarketRegime
import com.example.model.RiskPolicy
import com.example.model.TradeRecord
import com.example.model.TradeStatus
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * Chronological, zero-look-ahead on-device ML calibration and automated Walk-Forward gate.
 * Learns Platt scaling (slope + intercept) and bounded feature multipliers strictly from settled
 * historical trades split chronologically into train (70%) and out-of-sample test (30%) folds.
 */
object LocalMlCalibrationEngine {

    private const val MIN_SETTLED_FOR_CALIBRATION = 8

    fun calibrateFromSettledTrades(
        modelId: String,
        settledTrades: List<TradeRecord>,
        candles: List<Candle> = emptyList(),
        baselineWinRate: Double = 0.56,
        nowMillis: Long = System.currentTimeMillis()
    ): LocalMlCalibrationState {
        // Strictly exclude OPEN, PENDING, UNKNOWN, CANCELLED, REJECTED to avoid label leakage
        val settled = settledTrades
            .filter {
                val st = TradeStatus.safeValueOf(it.status)
                st == TradeStatus.WON || st == TradeStatus.LOST
            }
            .sortedBy { it.createdAtMillis }

        if (settled.size < MIN_SETTLED_FOR_CALIBRATION) {
            val recentWinRate = if (settled.isNotEmpty()) {
                settled.count { TradeStatus.safeValueOf(it.status) == TradeStatus.WON }.toDouble() / settled.size
            } else {
                baselineWinRate
            }
            return LocalMlCalibrationState(
                modelId = modelId,
                sampleCount = settled.size,
                plattSlope = 0.62,
                plattIntercept = 0.0,
                outOfSampleAccuracy = baselineWinRate,
                brierScore = 0.24,
                expectedCalibrationError = 0.05,
                baselineWinRate = round4(baselineWinRate),
                liveWinRate = round4(recentWinRate),
                driftStatus = DriftStatus.HEALTHY,
                driftScore = 0.0,
                driftNotes = "ใช้ค่าเริ่มต้น — รอผลเทรดปิดบัญชีอย่างน้อย $MIN_SETTLED_FOR_CALIBRATION ไม้ (ปัจจุบัน ${settled.size}/$MIN_SETTLED_FOR_CALIBRATION)",
                featureWeights = mapOf(
                    "trend" to 1.0,
                    "momentum" to 1.0,
                    "mean_reversion" to 1.0,
                    "volatility_damp" to 1.0
                ),
                lastCalibratedAtMillis = nowMillis
            )
        }

        // Split chronologically: first 70% for fitting Platt + weights, final 30% strictly out-of-sample
        val splitIndex = max(5, min(settled.size - 3, (settled.size * 0.70).toInt()))
        val trainTrades = settled.subList(0, splitIndex)
        val oosTrades = settled.subList(splitIndex, settled.size)

        data class Sample(
            val rawScore: Double,
            val trendTag: Double,
            val momentumTag: Double,
            val meanRevTag: Double,
            val y: Double
        )

        fun toSample(t: TradeRecord): Sample {
            val p = t.calibratedProbability.coerceIn(0.501, 0.85)
            // Inverse sigmoid of directional confidence magnitude as proxy logit
            val logitMag = ln(p / (1.0 - p)).coerceIn(0.05, 2.2)
            val confFactor = ((t.confidenceScore - 50.0) / 35.0).coerceIn(-0.4, 1.2)
            val regime = MarketRegime.safeValueOf(t.marketRegime)
            val trendTag = if (regime in setOf(
                    MarketRegime.STRONG_TREND,
                    MarketRegime.TRENDING_UP,
                    MarketRegime.TRENDING_DOWN,
                    MarketRegime.BREAKOUT
                )
            ) 1.0 else 0.0
            val meanRevTag = if (regime in setOf(
                    MarketRegime.SIDEWAYS,
                    MarketRegime.RANGING,
                    MarketRegime.REVERSAL,
                    MarketRegime.LOW_VOLATILITY
                )
            ) 1.0 else 0.0
            val momentumTag = if (t.strategyName.contains("MACD", ignoreCase = true) ||
                t.strategyName.contains("Momentum", ignoreCase = true)
            ) 1.0 else 0.35
            val outcome = if (TradeStatus.safeValueOf(t.status) == TradeStatus.WON) 1.0 else 0.0
            return Sample(
                rawScore = (logitMag + confFactor * 0.45).coerceIn(0.05, 2.6),
                trendTag = trendTag,
                momentumTag = momentumTag,
                meanRevTag = meanRevTag,
                y = outcome
            )
        }

        val trainSamples = trainTrades.map(::toSample)
        val oosSamples = oosTrades.map(::toSample)

        // Regularized gradient descent for Platt parameters on train fold
        var slope = 0.62
        var intercept = 0.0
        val lr = 0.08
        val l2 = 0.05
        repeat(60) {
            var gradSlope = 0.0
            var gradIntercept = 0.0
            for (s in trainSamples) {
                val z = (slope * s.rawScore + intercept).coerceIn(-4.0, 4.0)
                val pred = 1.0 / (1.0 + exp(-z))
                val err = pred - s.y
                gradSlope += err * s.rawScore
                gradIntercept += err
            }
            val n = trainSamples.size.toDouble()
            slope = (slope - lr * ((gradSlope / n) + l2 * (slope - 0.62))).coerceIn(0.35, 1.35)
            intercept = (intercept - lr * ((gradIntercept / n) + l2 * intercept)).coerceIn(-0.65, 0.65)
        }

        // Regime-conditioned bounded feature multipliers learned strictly from train fold
        val trendTrades = trainSamples.filter { it.trendTag > 0.5 }
        val meanRevTrades = trainSamples.filter { it.meanRevTag > 0.5 }
        val momTrades = trainSamples.filter { it.momentumTag > 0.5 }

        val trendWinRate = if (trendTrades.isNotEmpty()) trendTrades.map { it.y }.average() else baselineWinRate
        val meanRevWinRate = if (meanRevTrades.isNotEmpty()) meanRevTrades.map { it.y }.average() else baselineWinRate
        val momWinRate = if (momTrades.isNotEmpty()) momTrades.map { it.y }.average() else baselineWinRate

        val trendWeight = (1.0 + (trendWinRate - baselineWinRate) * 0.8).coerceIn(0.65, 1.35)
        val meanRevWeight = (1.0 + (meanRevWinRate - baselineWinRate) * 0.8).coerceIn(0.65, 1.35)
        val momentumWeight = (1.0 + (momWinRate - baselineWinRate) * 0.7).coerceIn(0.70, 1.30)

        val volMultiplier = if (candles.size >= 30) {
            val recentRanges = candles.takeLast(15).map { (it.high - it.low) / max(1e-6, it.close) }
            val avgVol = recentRanges.average()
            if (avgVol > 0.0025) 0.85 else 1.0
        } else {
            1.0
        }

        // Out-of-sample evaluation (never touches train fold)
        var correctOos = 0
        var brierSum = 0.0
        val binCounts = IntArray(4)
        val binPredSum = DoubleArray(4)
        val binOutcomeSum = DoubleArray(4)

        for (s in oosSamples) {
            val pCal = (1.0 / (1.0 + exp(-(slope * s.rawScore + intercept)))).coerceIn(0.05, 0.95)
            val predictedWin = pCal >= 0.50
            if ((predictedWin && s.y == 1.0) || (!predictedWin && s.y == 0.0)) {
                correctOos += 1
            }
            val diff = pCal - s.y
            brierSum += diff * diff

            val binIdx = when {
                pCal < 0.45 -> 0
                pCal < 0.55 -> 1
                pCal < 0.65 -> 2
                else -> 3
            }
            binCounts[binIdx] += 1
            binPredSum[binIdx] += pCal
            binOutcomeSum[binIdx] += s.y
        }

        val oosN = oosSamples.size.toDouble().coerceAtLeast(1.0)
        val oosAccuracy = correctOos.toDouble() / oosN
        val brierScore = brierSum / oosN
        var ece = 0.0
        for (i in 0 until 4) {
            if (binCounts[i] > 0) {
                val avgConf = binPredSum[i] / binCounts[i]
                val avgAcc = binOutcomeSum[i] / binCounts[i]
                ece += (binCounts[i] / oosN) * abs(avgAcc - avgConf)
            }
        }

        // Drift detection over recent window
        val recentWindow = settled.takeLast(min(12, settled.size))
        val liveWinRate = recentWindow.count { TradeStatus.safeValueOf(it.status) == TradeStatus.WON }.toDouble() /
            recentWindow.size.coerceAtLeast(1)
        val winDrop = (baselineWinRate - liveWinRate).coerceAtLeast(0.0)
        val brierExcess = (brierScore - 0.24).coerceAtLeast(0.0)
        val driftScore = ((winDrop * 2.5) + (brierExcess * 3.0)).coerceIn(0.0, 1.0)

        val driftStatus = when {
            settled.size >= 12 && (winDrop >= 0.14 || brierScore > 0.275) -> DriftStatus.DRIFT_DETECTED
            settled.size >= 8 && (winDrop >= 0.08 || brierScore > 0.255) -> DriftStatus.WARNING
            else -> DriftStatus.HEALTHY
        }

        val driftNote = when (driftStatus) {
            DriftStatus.DRIFT_DETECTED ->
                "พบ Model Drift: WinRate ล่าสุด ${(liveWinRate * 100).toInt()}% ต่ำกว่าฐาน ${(baselineWinRate * 100).toInt()}% (Brier=${round3(brierScore)})"
            DriftStatus.WARNING ->
                "เฝ้าระวัง Calibration Drift: OOS Acc=${(oosAccuracy * 100).toInt()}% | Brier=${round3(brierScore)}"
            DriftStatus.HEALTHY ->
                "Calibration ปกติ (${settled.size} ไม้ปิดบัญชี | OOS=${(oosAccuracy * 100).toInt()}% | Brier=${round3(brierScore)})"
        }

        return LocalMlCalibrationState(
            modelId = modelId,
            sampleCount = settled.size,
            plattSlope = round3(slope),
            plattIntercept = round3(intercept),
            outOfSampleAccuracy = round4(oosAccuracy),
            brierScore = round4(brierScore),
            expectedCalibrationError = round4(ece),
            baselineWinRate = round4(baselineWinRate),
            liveWinRate = round4(liveWinRate),
            driftStatus = driftStatus,
            driftScore = round3(driftScore),
            driftNotes = driftNote,
            featureWeights = mapOf(
                "trend" to round3(trendWeight),
                "momentum" to round3(momentumWeight),
                "mean_reversion" to round3(meanRevWeight),
                "volatility_damp" to round3(volMultiplier)
            ),
            lastCalibratedAtMillis = nowMillis
        )
    }

    fun runAutoBacktestGate(
        candles: List<Candle>,
        instrument: String,
        timeframe: String = "1m",
        strategyId: String = "auto",
        riskPolicy: RiskPolicy = RiskPolicy(),
        stakeAmount: Double = 25.0,
        payoutRate: Double = 0.85
    ): AutoBacktestGateStatus {
        val result = LocalBacktestEngine.runBacktest(
            candles = candles,
            instrument = instrument,
            timeframe = timeframe,
            strategyId = strategyId,
            stakeAmount = stakeAmount,
            payoutRate = payoutRate
        )
        val report = result.getOrElse { err ->
            return AutoBacktestGateStatus(
                passed = false,
                strategyId = strategyId,
                instrument = instrument,
                timeframe = timeframe,
                summaryReason = "Walk-Forward Validation ไม่ผ่าน: ${err.message ?: "ข้อมูลไม่เพียงพอ"}",
                evaluatedAtMillis = System.currentTimeMillis()
            )
        }

        val maxAllowedDd = max(riskPolicy.maxDrawdown, stakeAmount * 6.0)
        val foldCount = report.walkForwardFolds.size
        val passed = report.outOfSamplePassed &&
            report.totalTrades >= 3 &&
            report.maxDrawdown <= maxAllowedDd

        val reason = if (passed) {
            "ผ่าน Walk-Forward Gate ($foldCount folds • WinRate ${report.winRatePct}% • PF ${report.profitFactor} • DD $${report.maxDrawdown})"
        } else {
            "ไม่ผ่าน Walk-Forward Gate: ${report.validationSummary.ifBlank { "WinRate ${report.winRatePct}%, PF ${report.profitFactor}, DD $${report.maxDrawdown}" }}"
        }

        return AutoBacktestGateStatus(
            passed = passed,
            strategyId = report.strategyId,
            instrument = instrument,
            timeframe = timeframe,
            outOfSampleWinRatePct = report.winRatePct,
            profitFactor = report.profitFactor,
            maxDrawdown = report.maxDrawdown,
            foldCount = foldCount,
            summaryReason = reason,
            evaluatedAtMillis = System.currentTimeMillis()
        )
    }

    private fun round3(v: Double): Double = round(v * 1000.0) / 1000.0
    private fun round4(v: Double): Double = round(v * 10000.0) / 10000.0
}
