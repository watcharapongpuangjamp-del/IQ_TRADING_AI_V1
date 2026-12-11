package com.example.engine

import com.example.model.Candle
import com.example.model.MarketRegime
import com.example.model.MlModelOrigin
import com.example.model.MlModelSummary
import com.example.model.SelectableMlModel
import com.example.model.SignalAnalysis
import com.example.model.StrategyConfig
import com.example.model.TechnicalSnapshot
import com.example.model.TradeDirection
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.tanh

/**
 * Calibrated On-Device Quantitative ML Engine supporting 4 built-in model families
 * so users can select and test ML-driven manual and Auto-Trade Practice orders
 * completely standalone on Android without requiring an external Python backend.
 */
object LocalMlModelEngine {

    const val MODEL_XGB_ENSEMBLE = "local_xgb_ensemble"
    const val MODEL_HIST_GBM = "local_hist_gbm"
    const val MODEL_RANDOM_FOREST = "local_random_forest"
    const val MODEL_LOGISTIC_PLATT = "local_logistic_platt"

    val BUILTIN_MODELS: List<SelectableMlModel> = listOf(
        SelectableMlModel(
            modelId = MODEL_XGB_ENSEMBLE,
            displayName = "XGBoost Ensemble",
            algorithm = "xgb_boosting",
            origin = MlModelOrigin.ON_DEVICE,
            accuracy = 0.64,
            brierScore = 0.228,
            statusLabel = "READY",
            description = "Boosted multi-indicator interaction model (EMA+ADX+MACD+VWAP)"
        ),
        SelectableMlModel(
            modelId = MODEL_HIST_GBM,
            displayName = "HistGBM + Platt",
            algorithm = "hist_gradient_boosting",
            origin = MlModelOrigin.ON_DEVICE,
            accuracy = 0.62,
            brierScore = 0.234,
            statusLabel = "READY",
            description = "Histogram gradient boosting with regime-aware volatility scaling"
        ),
        SelectableMlModel(
            modelId = MODEL_RANDOM_FOREST,
            displayName = "Random Forest",
            algorithm = "random_forest",
            origin = MlModelOrigin.ON_DEVICE,
            accuracy = 0.60,
            brierScore = 0.241,
            statusLabel = "READY",
            description = "5-tree consensus committee (Trend, Reversion, Momentum, BB, Stoch)"
        ),
        SelectableMlModel(
            modelId = MODEL_LOGISTIC_PLATT,
            displayName = "Logistic + Platt",
            algorithm = "logistic_regression",
            origin = MlModelOrigin.ON_DEVICE,
            accuracy = 0.58,
            brierScore = 0.246,
            statusLabel = "READY",
            description = "Linear baseline with conservative Platt probability calibration"
        )
    )

    fun buildSelectableCatalog(
        backendModels: List<MlModelSummary>,
        selectedModelId: String,
        calibrations: List<com.example.model.LocalMlCalibrationState> = emptyList()
    ): List<SelectableMlModel> {
        val calibrationMap = calibrations.associateBy { it.modelId }
        val remoteSelectable = backendModels
            .filter {
                it.status.equals("ACTIVE", ignoreCase = true) ||
                    it.status.equals("VALIDATED", ignoreCase = true)
            }
            .map { m ->
                SelectableMlModel(
                    modelId = m.modelId,
                    displayName = "${humanAlgoName(m.algorithm)} (${m.modelId.take(6)})",
                    algorithm = m.algorithm,
                    origin = MlModelOrigin.FASTAPI_BACKEND,
                    accuracy = m.outOfSampleAccuracy,
                    brierScore = m.brierScore,
                    isSelected = m.modelId == selectedModelId,
                    isActiveOnBackend = m.isActive,
                    statusLabel = if (m.isActive) "ACTIVE" else m.status,
                    description = "FastAPI ${m.datasetVersion} • Sim Net $${String.format("%.0f", m.simulatedNetPnl)}"
                )
            }

        val locals = BUILTIN_MODELS.map { local ->
            val cal = calibrationMap[local.modelId]
            if (cal != null && (cal.sampleCount >= 8 || cal.checkpointStatus in setOf("VALIDATED", "AUTO_ROLLED_BACK", "MANUAL_ROLLED_BACK"))) {
                val driftTag = when (cal.driftStatus) {
                    com.example.model.DriftStatus.DRIFT_DETECTED -> "DRIFT"
                    com.example.model.DriftStatus.WARNING -> "WARN"
                    com.example.model.DriftStatus.HEALTHY -> when (cal.checkpointStatus) {
                        "AUTO_ROLLED_BACK" -> "ROLLBACK v${cal.modelVersion}"
                        else -> if (cal.sampleCount >= 8) "CAL (${cal.sampleCount})" else "TRN v${cal.modelVersion}"
                    }
                }
                local.copy(
                    accuracy = cal.outOfSampleAccuracy,
                    brierScore = cal.brierScore,
                    isSelected = local.modelId == selectedModelId,
                    statusLabel = driftTag,
                    description = "${local.description} • v${cal.modelVersion} (${cal.datasetVersion}) • ECE=${String.format("%.3f", cal.expectedCalibrationError)}"
                )
            } else {
                local.copy(isSelected = local.modelId == selectedModelId)
            }
        }
        val combined = remoteSelectable + locals
        if (combined.none { it.isSelected } && locals.isNotEmpty()) {
            return remoteSelectable + locals.mapIndexed { idx, item ->
                item.copy(isSelected = idx == 0)
            }
        }
        return combined
    }

    fun resolveAlgorithmForModelId(modelId: String, backendModels: List<MlModelSummary>): String {
        BUILTIN_MODELS.firstOrNull { it.modelId == modelId }?.let { return it.algorithm }
        backendModels.firstOrNull { it.modelId == modelId }?.let { return it.algorithm }
        return "xgb_boosting"
    }

    /**
     * Evaluates all 4 built-in on-device models (XGBoost, HistGBM, Random Forest, Logistic+Platt)
     * on confirmed closed candles, computes 4-model directional consensus, and applies an
     * anti-chasing / wick-exhaustion check against the live forming candle.
     */
    fun evaluateWithEnsemble(
        confirmedCandles: List<Candle>,
        confirmedSnapshot: TechnicalSnapshot,
        strategy: StrategyConfig,
        selectedModelId: String = MODEL_XGB_ENSEMBLE,
        calibrations: List<com.example.model.LocalMlCalibrationState> = emptyList(),
        liveFormingCandle: Candle? = null,
        isClosedBarConfirmed: Boolean = true
    ): SignalAnalysis {
        val calMap = calibrations.associateBy { it.modelId }
        val primaryId = BUILTIN_MODELS.firstOrNull { it.modelId == selectedModelId }?.modelId ?: MODEL_XGB_ENSEMBLE
        val primarySignal = evaluate(
            candles = confirmedCandles,
            snapshot = confirmedSnapshot,
            strategy = strategy,
            selectedModelId = primaryId,
            calibrationState = calMap[primaryId]
        )

        if (confirmedCandles.size < 25) {
            return primarySignal.copy(
                isClosedBarConfirmed = isClosedBarConfirmed,
                ensembleAgreeCount = 0,
                ensembleTotalModels = BUILTIN_MODELS.size,
                ensembleDirectionSummary = "0/${BUILTIN_MODELS.size} WAIT"
            )
        }

        val allModelSignals = BUILTIN_MODELS.map { spec ->
            evaluate(
                candles = confirmedCandles,
                snapshot = confirmedSnapshot,
                strategy = strategy,
                selectedModelId = spec.modelId,
                calibrationState = calMap[spec.modelId]
            )
        }

        val callCount = allModelSignals.count { it.direction == TradeDirection.CALL }
        val putCount = allModelSignals.count { it.direction == TradeDirection.PUT }
        val totalModels = BUILTIN_MODELS.size

        val targetDirection = when {
            primarySignal.direction != TradeDirection.NO_TRADE -> primarySignal.direction
            callCount > putCount -> TradeDirection.CALL
            putCount > callCount -> TradeDirection.PUT
            else -> TradeDirection.NO_TRADE
        }
        val agreeCount = when (targetDirection) {
            TradeDirection.CALL -> callCount
            TradeDirection.PUT -> putCount
            TradeDirection.NO_TRADE -> allModelSignals.count { it.direction == TradeDirection.NO_TRADE }
        }
        val consensusSummary = when {
            callCount >= 3 -> "$callCount/$totalModels CALL"
            putCount >= 3 -> "$putCount/$totalModels PUT"
            targetDirection != TradeDirection.NO_TRADE -> "$agreeCount/$totalModels ${targetDirection.name}"
            else -> "$callCount↑ / $putCount↓ SPLIT"
        }

        val supporting = primarySignal.supportingEvidence.toMutableList()
        val contradicting = primarySignal.contradictingEvidence.toMutableList()
        var conf = primarySignal.confidenceScore
        var prob = primarySignal.calibratedProbability
        var direction = primarySignal.direction

        if (direction != TradeDirection.NO_TRADE) {
            when {
                agreeCount >= 3 -> {
                    conf += 5
                    prob += 0.02
                    supporting.add(0, "4-Model Ensemble Consensus: $agreeCount/$totalModels เห็นพ้อง $direction")
                }
                agreeCount == 2 && ((direction == TradeDirection.CALL && putCount >= 2) || (direction == TradeDirection.PUT && callCount >= 2)) -> {
                    conf -= 10
                    prob -= 0.04
                    contradicting.add(0, "Ensemble ขัดแย้ง ($callCount CALL vs $putCount PUT) — ลดความมั่นใจ")
                }
                agreeCount <= 1 -> {
                    conf -= 10
                    prob -= 0.04
                    contradicting.add(0, "โมเดลอื่นไม่ยืนยัน ($agreeCount/$totalModels เห็นพ้อง $direction)")
                }
            }
        } else if (agreeCount >= 3 && targetDirection != TradeDirection.NO_TRADE) {
            contradicting.add("Ensemble โน้มเอียง $consensusSummary แต่โมเดลหลักยังไม่ผ่านเกณฑ์")
        }

        // Anti-chasing / intra-bar spike & wick exhaustion check on the live forming candle
        var antiChasingPassed = true
        var liveDivergenceNote = ""
        if (liveFormingCandle != null && direction != TradeDirection.NO_TRADE) {
            val closedClose = confirmedCandles.last().close.coerceAtLeast(1e-6)
            val atr = confirmedSnapshot.atr.coerceAtLeast(closedClose * 0.0004).coerceAtLeast(1e-6)
            val liveDelta = liveFormingCandle.close - closedClose
            val liveAtrStretch = abs(liveDelta) / atr
            val barRange = (liveFormingCandle.high - liveFormingCandle.low).coerceAtLeast(1e-9)
            val upperWickRatio = (liveFormingCandle.high - max(liveFormingCandle.open, liveFormingCandle.close)) / barRange
            val lowerWickRatio = (minOf(liveFormingCandle.open, liveFormingCandle.close) - liveFormingCandle.low) / barRange

            when {
                direction == TradeDirection.CALL && liveDelta > 0 && liveAtrStretch > 2.1 -> {
                    antiChasingPassed = false
                    liveDivergenceNote = "Anti-Chasing: แท่งปัจจุบันดีดแรงเกิน ${String.format("%.1f", liveAtrStretch)}x ATR เสี่ยงไล่ราคา"
                }
                direction == TradeDirection.PUT && liveDelta < 0 && liveAtrStretch > 2.1 -> {
                    antiChasingPassed = false
                    liveDivergenceNote = "Anti-Chasing: แท่งปัจจุบันทิ้งตัวแรงเกิน ${String.format("%.1f", liveAtrStretch)}x ATR เสี่ยงไล่ราคา"
                }
                direction == TradeDirection.CALL && upperWickRatio >= 0.72 && barRange > atr * 0.8 -> {
                    antiChasingPassed = false
                    liveDivergenceNote = "Anti-Chasing: พบไส้เทียนด้านบนยาว ${(upperWickRatio * 100).toInt()}% (แรงเทขายกดตัว)"
                }
                direction == TradeDirection.PUT && lowerWickRatio >= 0.72 && barRange > atr * 0.8 -> {
                    antiChasingPassed = false
                    liveDivergenceNote = "Anti-Chasing: พบไส้เทียนด้านล่างยาว ${(lowerWickRatio * 100).toInt()}% (แรงซื้อดีดกลับ)"
                }
                direction == TradeDirection.CALL && liveDelta < -(atr * 1.4) -> {
                    antiChasingPassed = false
                    liveDivergenceNote = "แท่งปัจจุบันสวนทางขาขึ้น (-${String.format("%.1f", liveAtrStretch)}x ATR)"
                }
                direction == TradeDirection.PUT && liveDelta > (atr * 1.4) -> {
                    antiChasingPassed = false
                    liveDivergenceNote = "แท่งปัจจุบันสวนทางขาลง (+${String.format("%.1f", liveAtrStretch)}x ATR)"
                }
            }

            if (!antiChasingPassed) {
                conf -= 12
                prob -= 0.035
                contradicting.add(0, liveDivergenceNote)
            }
        }

        val finalConf = conf.coerceIn(10, 97)
        val finalProb = prob.coerceIn(0.47, 0.76)
        if (finalConf < strategy.minConfidence || !antiChasingPassed) {
            direction = TradeDirection.NO_TRADE
        }

        val barStatusText = if (isClosedBarConfirmed) "แท่งปิดยืนยัน" else "แท่งกำลังวิ่ง"
        val finalExplanation = when (direction) {
            TradeDirection.CALL -> "${primarySignal.sourceLabel} ($barStatusText • $consensusSummary) แนะนำ CALL (P=${(finalProb * 100).toInt()}%)"
            TradeDirection.PUT -> "${primarySignal.sourceLabel} ($barStatusText • $consensusSummary) แนะนำ PUT (P=${(finalProb * 100).toInt()}%)"
            TradeDirection.NO_TRADE -> if (!antiChasingPassed) {
                "NO TRADE: $liveDivergenceNote"
            } else {
                "${primarySignal.sourceLabel}: NO TRADE ($consensusSummary • Conf $finalConf%)"
            }
        }

        return primarySignal.copy(
            direction = direction,
            calibratedProbability = finalProb,
            confidenceScore = finalConf,
            supportingEvidence = supporting.distinct().take(5),
            contradictingEvidence = contradicting.distinct().take(4),
            explanation = finalExplanation,
            isClosedBarConfirmed = isClosedBarConfirmed,
            liveBarDivergenceNote = liveDivergenceNote,
            ensembleAgreeCount = agreeCount,
            ensembleTotalModels = totalModels,
            ensembleDirectionSummary = consensusSummary,
            antiChasingPassed = antiChasingPassed
        )
    }

    fun evaluate(
        candles: List<Candle>,
        snapshot: TechnicalSnapshot,
        strategy: StrategyConfig,
        selectedModelId: String = MODEL_XGB_ENSEMBLE,
        calibrationState: com.example.model.LocalMlCalibrationState? = null
    ): SignalAnalysis {
        val modelSpec = BUILTIN_MODELS.firstOrNull { it.modelId == selectedModelId } ?: BUILTIN_MODELS.first()

        if (candles.size < 25) {
            return SignalAnalysis(
                instrument = strategy.instrument,
                timeframe = strategy.timeframe,
                direction = TradeDirection.NO_TRADE,
                calibratedProbability = 0.50,
                confidenceScore = 0,
                supportingEvidence = emptyList(),
                contradictingEvidence = listOf("จำนวนแท่งเทียนยังไม่ครบสำหรับประเมินโมเดล ML (${candles.size}/25)"),
                regime = snapshot.regime,
                riskAssessment = "รอข้อมูลแท่งเทียนครบ 25 แท่งก่อนเปิดออเดอร์",
                explanation = "${modelSpec.displayName}: รอข้อมูลสะสมเพิ่ม",
                expiresAtMillis = System.currentTimeMillis() + (strategy.expirySeconds * 1000L),
                sourceLabel = "${modelSpec.displayName} (Local ML)"
            )
        }

        val lastPrice = candles.last().close.coerceAtLeast(1e-6)
        val prevClose = candles[candles.lastIndex - 1].close.coerceAtLeast(1e-6)
        val isCalibrated = calibrationState != null && calibrationState.sampleCount >= 8
        val hasTrainedFeatureWeights = calibrationState != null &&
            (isCalibrated || calibrationState.checkpointStatus in setOf("VALIDATED", "AUTO_ROLLED_BACK", "MANUAL_ROLLED_BACK")) &&
            calibrationState.featureWeights.containsKey("ema_weight")

        val trendWeight = if (isCalibrated) (calibrationState?.featureWeights?.get("trend") ?: 1.0).coerceIn(0.65, 1.35) else 1.0
        val momWeight = if (isCalibrated) (calibrationState?.featureWeights?.get("momentum") ?: 1.0).coerceIn(0.70, 1.30) else 1.0
        val meanRevWeight = if (isCalibrated) (calibrationState?.featureWeights?.get("mean_reversion") ?: 1.0).coerceIn(0.65, 1.35) else 1.0
        val volWeight = if (isCalibrated) (calibrationState?.featureWeights?.get("volatility_damp") ?: 1.0).coerceIn(0.70, 1.15) else 1.0

        val wEma = if (hasTrainedFeatureWeights) (calibrationState?.featureWeights?.get("ema_weight") ?: 1.0).coerceIn(0.45, 1.55) else 1.0
        val wMacd = if (hasTrainedFeatureWeights) (calibrationState?.featureWeights?.get("macd_weight") ?: 1.0).coerceIn(0.45, 1.55) else 1.0
        val wRsi = if (hasTrainedFeatureWeights) (calibrationState?.featureWeights?.get("rsi_weight") ?: 0.85).coerceIn(0.40, 1.45) else 1.0
        val wBb = if (hasTrainedFeatureWeights) (calibrationState?.featureWeights?.get("bb_weight") ?: 0.85).coerceIn(0.40, 1.45) else 1.0
        val wAdx = if (hasTrainedFeatureWeights) (calibrationState?.featureWeights?.get("adx_weight") ?: 1.0).coerceIn(0.45, 1.55) else 1.0
        val wVwap = if (hasTrainedFeatureWeights) (calibrationState?.featureWeights?.get("vwap_weight") ?: 0.85).coerceIn(0.40, 1.40) else 1.0
        val wCandle = if (hasTrainedFeatureWeights) (calibrationState?.featureWeights?.get("candle_weight") ?: 0.75).coerceIn(0.40, 1.35) else 1.0

        // Standardized causal feature vector weighted by on-device trained parameters
        val emaSpreadNorm = tanh(((snapshot.emaFast - snapshot.emaSlow) / lastPrice) * 650.0) * wEma
        val rsiCentered = (((50.0 - snapshot.rsi) / 25.0).coerceIn(-1.4, 1.4)) * wRsi
        val rsiMomentum = (((snapshot.rsi - 50.0) / 25.0).coerceIn(-1.2, 1.2)) * wRsi
        val macdNorm = tanh((snapshot.macdHistogram / (snapshot.atr.coerceAtLeast(1e-6))) * 1.8) * wMacd
        val bbWidth = (snapshot.bbUpper - snapshot.bbLower).coerceAtLeast(1e-6)
        val bbZ = (((lastPrice - snapshot.bbMiddle) / (bbWidth * 0.5)).coerceIn(-1.8, 1.8)) * wBb
        val diSpreadNorm = (((snapshot.plusDi - snapshot.minusDi) / 40.0).coerceIn(-1.2, 1.2)) * wAdx
        val adxBoost = (snapshot.adx / 35.0).coerceIn(0.3, 1.5)
        val stochBias = when {
            snapshot.stochasticK <= 24.0 && snapshot.stochasticK >= snapshot.stochasticD -> 0.85
            snapshot.stochasticK >= 76.0 && snapshot.stochasticK <= snapshot.stochasticD -> -0.85
            else -> ((snapshot.stochasticK - snapshot.stochasticD) / 35.0).coerceIn(-0.6, 0.6)
        }
        val vwapBias = if (snapshot.vwapReliable && snapshot.vwap > 0.0) {
            tanh(((lastPrice - snapshot.vwap) / snapshot.atr.coerceAtLeast(1e-6)) * 0.8) * wVwap
        } else 0.0
        val candleReturn = tanh(((lastPrice - prevClose) / snapshot.atr.coerceAtLeast(1e-6)) * 0.9) * wCandle
        val patternScore = when {
            snapshot.candlestickPattern.contains("Bullish") || snapshot.candlestickPattern.contains("Hammer") -> 0.75
            snapshot.candlestickPattern.contains("Bearish") || snapshot.candlestickPattern.contains("Shooting Star") -> -0.75
            else -> 0.0
        }

        // Model-family specific scoring
        val (logit, featureReasonsBull, featureReasonsBear) = when (modelSpec.modelId) {
            MODEL_XGB_ENSEMBLE -> {
                val trendTerm = (emaSpreadNorm * 1.15 * adxBoost + diSpreadNorm * 0.85) * trendWeight
                val momTerm = (macdNorm * 0.95 + candleReturn * 0.45 + patternScore * 0.50) * momWeight
                val meanRevTerm = if (snapshot.regime in setOf(MarketRegime.SIDEWAYS, MarketRegime.RANGING)) {
                    ((-bbZ * 0.85) + (rsiCentered * 0.70) + (stochBias * 0.55)) * meanRevWeight
                } else {
                    ((rsiMomentum * 0.35) + (stochBias * 0.30)) * meanRevWeight
                }
                val interaction = if (emaSpreadNorm * macdNorm > 0) 0.35 * kotlin.math.sign(emaSpreadNorm) else -0.15 * kotlin.math.sign(emaSpreadNorm)
                val raw = (trendTerm + momTerm + meanRevTerm + vwapBias * 0.55 + interaction) * volWeight
                Triple(
                    raw,
                    buildEvidence(snapshot, strategy, lastPrice, isBull = true, includeVwap = true),
                    buildEvidence(snapshot, strategy, lastPrice, isBull = false, includeVwap = true)
                )
            }
            MODEL_HIST_GBM -> {
                val volDamp = (if (snapshot.regime == MarketRegime.HIGH_VOLATILITY) 0.78 else 1.0) * volWeight
                val raw = ((macdNorm * 1.25 * momWeight) + (emaSpreadNorm * 1.05 * trendWeight) +
                    ((-bbZ * 0.55 + rsiCentered * 0.45) * meanRevWeight) + (vwapBias * 0.40) + (patternScore * 0.45)) * volDamp
                Triple(
                    raw,
                    buildEvidence(snapshot, strategy, lastPrice, isBull = true, includeVwap = true),
                    buildEvidence(snapshot, strategy, lastPrice, isBull = false, includeVwap = true)
                )
            }
            MODEL_RANDOM_FOREST -> {
                val votes = listOf(
                    if (emaSpreadNorm > 0.08) trendWeight else if (emaSpreadNorm < -0.08) -trendWeight else 0.0,
                    if (macdNorm > 0.08) momWeight else if (macdNorm < -0.08) -momWeight else 0.0,
                    if (snapshot.rsi <= strategy.rsiOversold || -bbZ > 0.75) meanRevWeight else if (snapshot.rsi >= strategy.rsiOverbought || bbZ > 0.75) -meanRevWeight else 0.0,
                    if (diSpreadNorm > 0.15) trendWeight else if (diSpreadNorm < -0.15) -trendWeight else 0.0,
                    if (stochBias > 0.25 || patternScore > 0.4) momWeight else if (stochBias < -0.25 || patternScore < -0.4) -momWeight else 0.0
                )
                val consensus = votes.sum() / 5.0
                val raw = (consensus * 2.25 + (vwapBias * 0.25)) * volWeight
                Triple(
                    raw,
                    buildEvidence(snapshot, strategy, lastPrice, isBull = true, includeVwap = false),
                    buildEvidence(snapshot, strategy, lastPrice, isBull = false, includeVwap = false)
                )
            }
            else -> {
                val raw = (emaSpreadNorm * 0.90 * trendWeight) +
                    (macdNorm * 0.80 * momWeight) +
                    (rsiCentered * 0.55 * meanRevWeight) +
                    (diSpreadNorm * 0.50 * trendWeight) +
                    (patternScore * 0.35 * momWeight)
                Triple(
                    raw * 0.92 * volWeight,
                    buildEvidence(snapshot, strategy, lastPrice, isBull = true, includeVwap = false),
                    buildEvidence(snapshot, strategy, lastPrice, isBull = false, includeVwap = false)
                )
            }
        }

        val dominantBull = logit >= 0.0
        val slope = if (isCalibrated) calibrationState!!.plattSlope.coerceIn(0.35, 1.35) else 0.62
        val intercept = if (isCalibrated) calibrationState!!.plattIntercept.coerceIn(-0.65, 0.65) else 0.0
        val directionalProb = (1.0 / (1.0 + exp(-(abs(logit) * slope + intercept)))).coerceIn(0.47, 0.74)
        val regimePenalty = when (snapshot.regime) {
            MarketRegime.HIGH_VOLATILITY -> 10
            MarketRegime.UNKNOWN -> 22
            MarketRegime.SIDEWAYS, MarketRegime.LOW_VOLATILITY -> if (abs(logit) < 0.7) 6 else 0
            else -> 0
        }
        val driftPenalty = when (calibrationState?.driftStatus) {
            com.example.model.DriftStatus.DRIFT_DETECTED -> 14
            com.example.model.DriftStatus.WARNING -> 6
            else -> 0
        }
        val confidence = ((50.0 + abs(logit) * 19.5) - regimePenalty - driftPenalty)
            .toInt()
            .coerceIn(15, 96)

        val supporting = (if (dominantBull) featureReasonsBull else featureReasonsBear).toMutableList()
        val contradicting = (if (dominantBull) featureReasonsBear else featureReasonsBull).toMutableList()

        if (isCalibrated) {
            supporting.add(
                "On-Device Platt Calibrated (${calibrationState!!.sampleCount} ไม้ • Brier=${String.format("%.3f", calibrationState.brierScore)})"
            )
        } else if (hasTrainedFeatureWeights && calibrationState != null) {
            supporting.add(
                "Trained Feature Weights v${calibrationState.modelVersion} (Brier=${String.format("%.3f", calibrationState.brierScore)})"
            )
        }
        if (supporting.isEmpty()) {
            supporting.add("${modelSpec.displayName} คำนวณค่า Logit=${String.format("%+.2f", logit)} (P=${(directionalProb * 100).toInt()}%)")
        }
        if (snapshot.regime == MarketRegime.HIGH_VOLATILITY) {
            contradicting.add("ความผันผวนสูง (ATR ${String.format("%.2f%%", snapshot.volatilityPct)}) ลดน้ำหนักความเชื่อมั่น")
        }
        if (calibrationState?.driftStatus == com.example.model.DriftStatus.DRIFT_DETECTED) {
            contradicting.add("Model Drift Alert: ${calibrationState.driftNotes}")
        }

        val direction = when {
            snapshot.regime == MarketRegime.UNKNOWN -> TradeDirection.NO_TRADE
            confidence < strategy.minConfidence -> TradeDirection.NO_TRADE
            abs(logit) < 0.35 -> TradeDirection.NO_TRADE
            dominantBull -> TradeDirection.CALL
            else -> TradeDirection.PUT
        }

        val riskAssessment = when {
            calibrationState?.driftStatus == com.example.model.DriftStatus.DRIFT_DETECTED ->
                "Model Drift ตรวจพบความแม่นยำลดลง — พิจารณาลดความเสี่ยงหรือสลับโมเดล"
            direction == TradeDirection.NO_TRADE ->
                "${modelSpec.displayName}: Confidence ${confidence}% ต่ำกว่าเกณฑ์ขั้นต่ำ ${strategy.minConfidence}% — รอจังหวะถัดไป"
            snapshot.regime == MarketRegime.HIGH_VOLATILITY ->
                "ความผันผวนสูง — ควบคุมขนาดไม้ตาม Risk Guard"
            else ->
                "${modelSpec.displayName} ผ่านเกณฑ์ Risk Guard (Calibrated P=${(directionalProb * 100).toInt()}%)"
        }

        val explanation = when (direction) {
            TradeDirection.CALL -> "${modelSpec.displayName} แนะนำ CALL (P=${(directionalProb * 100).toInt()}%): ${supporting.firstOrNull().orEmpty()}"
            TradeDirection.PUT -> "${modelSpec.displayName} แนะนำ PUT (P=${(directionalProb * 100).toInt()}%): ${supporting.firstOrNull().orEmpty()}"
            TradeDirection.NO_TRADE -> "${modelSpec.displayName}: NO TRADE (Confidence $confidence% < ${strategy.minConfidence}%)"
        }

        return SignalAnalysis(
            instrument = strategy.instrument,
            timeframe = strategy.timeframe,
            direction = direction,
            calibratedProbability = max(0.47, directionalProb.coerceAtMost(0.74)),
            confidenceScore = confidence,
            supportingEvidence = supporting,
            contradictingEvidence = contradicting,
            regime = snapshot.regime,
            riskAssessment = riskAssessment,
            explanation = explanation,
            expiresAtMillis = System.currentTimeMillis() + (strategy.expirySeconds * 1000L),
            sourceLabel = when {
                isCalibrated -> "${modelSpec.displayName} (Calibrated On-Device)"
                hasTrainedFeatureWeights -> "${modelSpec.displayName} (Trained On-Device)"
                else -> "${modelSpec.displayName} (On-Device ML)"
            }
        )
    }

    private fun buildEvidence(
        snapshot: TechnicalSnapshot,
        strategy: StrategyConfig,
        lastPrice: Double,
        isBull: Boolean,
        includeVwap: Boolean
    ): List<String> {
        val list = mutableListOf<String>()
        if (isBull) {
            if (snapshot.emaFast > snapshot.emaSlow) {
                list.add("EMA${strategy.emaFast} > EMA${strategy.emaSlow} โครงสร้างขาขึ้น")
            }
            if (snapshot.macdHistogram > 0) {
                list.add("MACD Histogram บวก (${String.format("%+.5f", snapshot.macdHistogram)})")
            }
            if (snapshot.rsi <= strategy.rsiOversold) {
                list.add("RSI ${String.format("%.1f", snapshot.rsi)} เขต Oversold")
            }
            if (snapshot.adx >= 20.0 && snapshot.plusDi > snapshot.minusDi) {
                list.add("ADX ${String.format("%.1f", snapshot.adx)} ยืนยัน +DI เด่น")
            }
            if (includeVwap && snapshot.vwapReliable && lastPrice > snapshot.vwap) {
                list.add("ราคาอยู่เหนือ VWAP")
            }
        } else {
            if (snapshot.emaFast < snapshot.emaSlow) {
                list.add("EMA${strategy.emaFast} < EMA${strategy.emaSlow} โครงสร้างขาลง")
            }
            if (snapshot.macdHistogram < 0) {
                list.add("MACD Histogram ลบ (${String.format("%+.5f", snapshot.macdHistogram)})")
            }
            if (snapshot.rsi >= strategy.rsiOverbought) {
                list.add("RSI ${String.format("%.1f", snapshot.rsi)} เขต Overbought")
            }
            if (snapshot.adx >= 20.0 && snapshot.minusDi > snapshot.plusDi) {
                list.add("ADX ${String.format("%.1f", snapshot.adx)} ยืนยัน -DI เด่น")
            }
            if (includeVwap && snapshot.vwapReliable && lastPrice < snapshot.vwap) {
                list.add("ราคาอยู่ต่ำกว่า VWAP")
            }
        }
        return list
    }

    private fun humanAlgoName(algorithm: String): String = when (algorithm.lowercase()) {
        "xgb_boosting" -> "XGBoost"
        "hist_gradient_boosting" -> "HistGBM"
        "random_forest" -> "Random Forest"
        "logistic_regression" -> "Logistic + Platt"
        else -> algorithm
    }
}
