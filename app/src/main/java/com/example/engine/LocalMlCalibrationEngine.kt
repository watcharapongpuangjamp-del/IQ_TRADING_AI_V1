package com.example.engine

import com.example.model.AutoBacktestGateStatus
import com.example.model.Candle
import com.example.model.DriftStatus
import com.example.model.LocalMlCalibrationState
import com.example.model.MarketRegime
import com.example.model.RiskPolicy
import com.example.model.StrategyConfig
import com.example.model.TradeRecord
import com.example.model.TradeStatus
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.tanh

/**
 * Chronological, zero-look-ahead on-device ML trainer, calibrator, and automated Walk-Forward gate.
 * Learns standardized feature weights + Platt scaling strictly from chronological 70/30 splits of
 * cached historical candles and settled (WON/LOST) trades, with OOS validation & auto-rollback.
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
                featureWeights = defaultFeatureWeights(),
                lastCalibratedAtMillis = nowMillis,
                modelVersion = 1,
                datasetVersion = "ds_t${settled.size}_c${candles.size}",
                checkpointStatus = "INITIAL"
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
            lastCalibratedAtMillis = nowMillis,
            modelVersion = 1,
            datasetVersion = "ds_t${settled.size}_c${candles.size}",
            checkpointStatus = "VALIDATED"
        )
    }

    /**
     * Full chronological on-device feature-weight trainer + OOS validation gate + auto-rollback.
     * Combines chronological causal bar features (predicting bar t+1 from closed bars <= t)
     * with non-leaking settled trades (WON/LOST only). Rejects & rolls back any candidate update
     * that worsens OOS Brier or OOS Accuracy relative to the prior validated checkpoint.
     */
    fun trainAndValidateOnDevice(
        modelId: String,
        candles: List<Candle>,
        settledTrades: List<TradeRecord>,
        previousState: LocalMlCalibrationState? = null,
        baselineWinRate: Double = 0.56,
        strategyConfig: StrategyConfig = StrategyConfig(),
        nowMillis: Long = System.currentTimeMillis()
    ): LocalMlCalibrationState {
        val baseFromTrades = calibrateFromSettledTrades(
            modelId = modelId,
            settledTrades = settledTrades,
            candles = candles,
            baselineWinRate = baselineWinRate,
            nowMillis = nowMillis
        )

        val ordered = candles.sortedBy { it.timestampMillis }
        if (ordered.size < 45) {
            return if (previousState != null && previousState.checkpointStatus != "INITIAL") {
                baseFromTrades.copy(
                    modelVersion = previousState.modelVersion,
                    datasetVersion = "ds_t${baseFromTrades.sampleCount}_c${ordered.size}",
                    checkpointStatus = previousState.checkpointStatus,
                    rollbackAvailable = previousState.rollbackAvailable,
                    previousCheckpointJson = previousState.previousCheckpointJson
                )
            } else {
                baseFromTrades
            }
        }

        // Extract causal feature vectors strictly from bars <= idx to predict bar idx+1 direction
        data class FeatureRow(
            val ema: Double,
            val macd: Double,
            val rsi: Double,
            val bb: Double,
            val adxDi: Double,
            val vwap: Double,
            val candle: Double,
            val yUp: Double
        )

        val rows = mutableListOf<FeatureRow>()
        val stride = max(1, (ordered.size - 32) / 60)
        var idx = 28
        while (idx < ordered.size - 1) {
            val window = ordered.subList(max(0, idx - 60), idx + 1)
            val snap = TechnicalAnalysisEngine.analyze(window, strategyConfig)
            val price = ordered[idx].close.coerceAtLeast(1e-6)
            val prevPrice = ordered[idx - 1].close.coerceAtLeast(1e-6)
            val atr = snap.atr.coerceAtLeast(1e-6)
            val bbWidth = (snap.bbUpper - snap.bbLower).coerceAtLeast(1e-6)

            val emaF = tanh(((snap.emaFast - snap.emaSlow) / price) * 650.0)
            val macdF = tanh((snap.macdHistogram / atr) * 1.8)
            val rsiF = ((50.0 - snap.rsi) / 25.0).coerceIn(-1.4, 1.4)
            val bbF = (-((price - snap.bbMiddle) / (bbWidth * 0.5))).coerceIn(-1.8, 1.8)
            val adxBoost = (snap.adx / 35.0).coerceIn(0.3, 1.5)
            val adxDiF = (((snap.plusDi - snap.minusDi) / 40.0) * adxBoost).coerceIn(-1.5, 1.5)
            val vwapF = if (snap.vwapReliable && snap.vwap > 0.0) {
                tanh(((price - snap.vwap) / atr) * 0.8)
            } else 0.0
            val candleF = tanh(((price - prevPrice) / atr) * 0.9)
            val yUp = if (ordered[idx + 1].close > ordered[idx].close) 1.0 else 0.0

            rows.add(FeatureRow(emaF, macdF, rsiF, bbF, adxDiF, vwapF, candleF, yUp))
            idx += stride
        }

        if (rows.size < 16) {
            return baseFromTrades
        }

        val split = max(10, min(rows.size - 5, (rows.size * 0.70).toInt()))
        val trainRows = rows.subList(0, split)
        val oosRows = rows.subList(split, rows.size)

        // Regularized logistic regression optimizing directional feature weights around 1.0 prior
        var wEma = 1.0
        var wMacd = 1.0
        var wRsi = 0.85
        var wBb = 0.85
        var wAdx = 1.0
        var wVwap = 0.85
        var wCandle = 0.75

        val lr = 0.06
        val l2 = 0.14
        val nTrain = trainRows.size.toDouble()
        repeat(45) {
            var gEma = 0.0
            var gMacd = 0.0
            var gRsi = 0.0
            var gBb = 0.0
            var gAdx = 0.0
            var gVwap = 0.0
            var gCandle = 0.0
            for (r in trainRows) {
                val z = (
                    (wEma * r.ema) + (wMacd * r.macd) + (wRsi * r.rsi * 0.5) +
                        (wBb * r.bb * 0.5) + (wAdx * r.adxDi) + (wVwap * r.vwap * 0.6) + (wCandle * r.candle * 0.5)
                    ).coerceIn(-4.5, 4.5)
                val p = 1.0 / (1.0 + exp(-z))
                val err = p - r.yUp
                gEma += err * r.ema
                gMacd += err * r.macd
                gRsi += err * (r.rsi * 0.5)
                gBb += err * (r.bb * 0.5)
                gAdx += err * r.adxDi
                gVwap += err * (r.vwap * 0.6)
                gCandle += err * (r.candle * 0.5)
            }
            wEma = (wEma - lr * ((gEma / nTrain) + l2 * (wEma - 1.0))).coerceIn(0.45, 1.55)
            wMacd = (wMacd - lr * ((gMacd / nTrain) + l2 * (wMacd - 1.0))).coerceIn(0.45, 1.55)
            wRsi = (wRsi - lr * ((gRsi / nTrain) + l2 * (wRsi - 0.85))).coerceIn(0.40, 1.45)
            wBb = (wBb - lr * ((gBb / nTrain) + l2 * (wBb - 0.85))).coerceIn(0.40, 1.45)
            wAdx = (wAdx - lr * ((gAdx / nTrain) + l2 * (wAdx - 1.0))).coerceIn(0.45, 1.55)
            wVwap = (wVwap - lr * ((gVwap / nTrain) + l2 * (wVwap - 0.85))).coerceIn(0.40, 1.40)
            wCandle = (wCandle - lr * ((gCandle / nTrain) + l2 * (wCandle - 0.75))).coerceIn(0.40, 1.35)
        }

        // Strict Out-of-Sample evaluation on unseen candle fold
        var oosCorrect = 0
        var oosBrierSum = 0.0
        val binCounts = IntArray(4)
        val binPred = DoubleArray(4)
        val binTrue = DoubleArray(4)
        for (r in oosRows) {
            val zRaw = (
                (wEma * r.ema) + (wMacd * r.macd) + (wRsi * r.rsi * 0.5) +
                    (wBb * r.bb * 0.5) + (wAdx * r.adxDi) + (wVwap * r.vwap * 0.6) + (wCandle * r.candle * 0.5)
                )
            val zCal = (baseFromTrades.plattSlope * zRaw + baseFromTrades.plattIntercept).coerceIn(-3.5, 3.5)
            val pUp = (1.0 / (1.0 + exp(-zCal))).coerceIn(0.08, 0.92)
            val predUp = pUp >= 0.5
            if ((predUp && r.yUp == 1.0) || (!predUp && r.yUp == 0.0)) {
                oosCorrect += 1
            }
            val diff = pUp - r.yUp
            oosBrierSum += diff * diff
            val bIdx = when {
                pUp < 0.45 -> 0
                pUp < 0.55 -> 1
                pUp < 0.65 -> 2
                else -> 3
            }
            binCounts[bIdx] += 1
            binPred[bIdx] += pUp
            binTrue[bIdx] += r.yUp
        }

        val candleOosAcc = oosCorrect.toDouble() / oosRows.size.coerceAtLeast(1)
        val candleOosBrier = oosBrierSum / oosRows.size.coerceAtLeast(1)
        var candleEce = 0.0
        for (b in 0 until 4) {
            if (binCounts[b] > 0) {
                val avgP = binPred[b] / binCounts[b]
                val avgY = binTrue[b] / binCounts[b]
                candleEce += (binCounts[b].toDouble() / oosRows.size.coerceAtLeast(1)) * abs(avgY - avgP)
            }
        }

        // Blend candle OOS metrics with real settled-trade OOS metrics when >= 8 settled trades exist
        val hasTrades = baseFromTrades.sampleCount >= MIN_SETTLED_FOR_CALIBRATION
        val finalOosAcc = if (hasTrades) (baseFromTrades.outOfSampleAccuracy * 0.55 + candleOosAcc * 0.45) else candleOosAcc
        val finalBrier = if (hasTrades) (baseFromTrades.brierScore * 0.55 + candleOosBrier * 0.45) else candleOosBrier
        val finalEce = if (hasTrades) (baseFromTrades.expectedCalibrationError * 0.55 + candleEce * 0.45) else candleEce

        val mergedWeights = baseFromTrades.featureWeights.toMutableMap().apply {
            put("ema_weight", round3(wEma))
            put("macd_weight", round3(wMacd))
            put("rsi_weight", round3(wRsi))
            put("bb_weight", round3(wBb))
            put("adx_weight", round3(wAdx))
            put("vwap_weight", round3(wVwap))
            put("candle_weight", round3(wCandle))
        }

        val datasetVer = "ds_c${rows.size}_t${baseFromTrades.sampleCount}"
        val hasValidatedPrev = previousState != null &&
            previousState.checkpointStatus in setOf("VALIDATED", "AUTO_ROLLED_BACK", "MANUAL_ROLLED_BACK") &&
            previousState.featureWeights.isNotEmpty()

        // Auto-rollback gate: protect live inference weights from degraded training runs
        if (hasValidatedPrev && previousState != null) {
            val degradedBrier = finalBrier > previousState.brierScore + 0.008
            val degradedAcc = finalOosAcc < previousState.outOfSampleAccuracy - 0.03
            if (degradedBrier || degradedAcc) {
                return previousState.copy(
                    checkpointStatus = "AUTO_ROLLED_BACK",
                    lastCalibratedAtMillis = nowMillis,
                    driftNotes = "Auto-Rollback: ชุดเทรนใหม่ (Acc ${(finalOosAcc * 100).toInt()}%, Brier ${round4(finalBrier)}) แย่กว่า Checkpoint v${previousState.modelVersion} — คงค่าน้ำหนักที่ผ่าน OOS เดิม"
                )
            }
        }

        val prevSnapshotJson = if (hasValidatedPrev && previousState != null) {
            serializeCheckpointSnapshot(previousState)
        } else {
            ""
        }
        val nextVersion = if (hasValidatedPrev && previousState != null) previousState.modelVersion + 1 else 1
        val summaryNote = if (hasTrades) {
            "เทรน & OOS Validated v$nextVersion (${rows.size} แท่ง + ${baseFromTrades.sampleCount} ไม้จริง | Acc ${(finalOosAcc * 100).toInt()}% | Brier ${round4(finalBrier)})"
        } else {
            "เทรน On-Device v$nextVersion (${rows.size} แท่งเทียน | OOS Acc ${(finalOosAcc * 100).toInt()}% | Brier ${round4(finalBrier)})"
        }

        return baseFromTrades.copy(
            outOfSampleAccuracy = round4(finalOosAcc),
            brierScore = round4(finalBrier),
            expectedCalibrationError = round4(finalEce),
            featureWeights = mergedWeights,
            lastCalibratedAtMillis = nowMillis,
            modelVersion = nextVersion,
            datasetVersion = datasetVer,
            checkpointStatus = "VALIDATED",
            rollbackAvailable = prevSnapshotJson.isNotBlank(),
            previousCheckpointJson = prevSnapshotJson,
            driftNotes = if (baseFromTrades.driftStatus == DriftStatus.DRIFT_DETECTED) {
                "${baseFromTrades.driftNotes} • $summaryNote"
            } else {
                summaryNote
            }
        )
    }

    fun rollbackToPreviousCheckpoint(
        current: LocalMlCalibrationState,
        nowMillis: Long = System.currentTimeMillis()
    ): LocalMlCalibrationState? {
        if (current.previousCheckpointJson.isBlank()) return null
        return runCatching {
            val obj = JSONObject(current.previousCheckpointJson)
            val weightsObj = obj.optJSONObject("featureWeights")
            val restoredWeights = mutableMapOf<String, Double>()
            if (weightsObj != null) {
                val keys = weightsObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = weightsObj.optDouble(k, Double.NaN)
                    if (!v.isNaN() && !v.isInfinite()) restoredWeights[k] = v
                }
            }
            val restoredVersion = obj.optInt("modelVersion", max(1, current.modelVersion - 1))
            val restoredAcc = obj.optDouble("outOfSampleAccuracy", current.outOfSampleAccuracy)
            val restoredBrier = obj.optDouble("brierScore", current.brierScore)
            current.copy(
                sampleCount = obj.optInt("sampleCount", current.sampleCount),
                plattSlope = obj.optDouble("plattSlope", current.plattSlope),
                plattIntercept = obj.optDouble("plattIntercept", current.plattIntercept),
                outOfSampleAccuracy = restoredAcc,
                brierScore = restoredBrier,
                expectedCalibrationError = obj.optDouble("expectedCalibrationError", current.expectedCalibrationError),
                baselineWinRate = obj.optDouble("baselineWinRate", current.baselineWinRate),
                liveWinRate = obj.optDouble("liveWinRate", current.liveWinRate),
                driftStatus = DriftStatus.safeValueOf(obj.optString("driftStatus", current.driftStatus.name)),
                driftScore = obj.optDouble("driftScore", current.driftScore),
                featureWeights = restoredWeights.ifEmpty { current.featureWeights },
                lastCalibratedAtMillis = nowMillis,
                modelVersion = restoredVersion,
                datasetVersion = obj.optString("datasetVersion", current.datasetVersion),
                checkpointStatus = "MANUAL_ROLLED_BACK",
                rollbackAvailable = false,
                previousCheckpointJson = "",
                driftNotes = "ย้อนกลับสู่ Checkpoint v$restoredVersion แล้ว (OOS Acc ${(restoredAcc * 100).toInt()}% • Brier ${round4(restoredBrier)})"
            )
        }.getOrNull()
    }

    private fun serializeCheckpointSnapshot(state: LocalMlCalibrationState): String {
        val weightsObj = JSONObject()
        state.featureWeights.forEach { (k, v) ->
            if (!v.isNaN() && !v.isInfinite()) weightsObj.put(k, v)
        }
        return JSONObject().apply {
            put("modelVersion", state.modelVersion)
            put("datasetVersion", state.datasetVersion)
            put("sampleCount", state.sampleCount)
            put("plattSlope", state.plattSlope)
            put("plattIntercept", state.plattIntercept)
            put("outOfSampleAccuracy", state.outOfSampleAccuracy)
            put("brierScore", state.brierScore)
            put("expectedCalibrationError", state.expectedCalibrationError)
            put("baselineWinRate", state.baselineWinRate)
            put("liveWinRate", state.liveWinRate)
            put("driftStatus", state.driftStatus.name)
            put("driftScore", state.driftScore)
            put("featureWeights", weightsObj)
        }.toString()
    }

    private fun defaultFeatureWeights(): Map<String, Double> = mapOf(
        "trend" to 1.0,
        "momentum" to 1.0,
        "mean_reversion" to 1.0,
        "volatility_damp" to 1.0,
        "ema_weight" to 1.0,
        "macd_weight" to 1.0,
        "rsi_weight" to 0.85,
        "bb_weight" to 0.85,
        "adx_weight" to 1.0,
        "vwap_weight" to 0.85,
        "candle_weight" to 0.75
    )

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
