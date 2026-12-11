package com.example.data.repository

import com.example.data.local.CachedCandleEntity
import com.example.data.local.LocalDailySummaryEntity
import com.example.data.local.LocalMlCalibrationEntity
import com.example.data.local.LocalOrderLedgerEntity
import com.example.data.local.LocalRiskPolicyEntity
import com.example.data.local.LocalStrategyConfigEntity
import com.example.data.local.LocalTradeCacheEntity
import com.example.data.local.LocalUserProfileEntity
import com.example.data.local.TradingDao
import com.example.data.local.TradingDatabase
import com.example.model.BackupImportStrategy
import com.example.model.Candle
import com.example.model.DailyPnLSummary
import com.example.model.DriftStatus
import com.example.model.ExecutionMode
import com.example.model.ExecutionSource
import com.example.model.LocalDatabaseStats
import com.example.model.LocalMlCalibrationState
import com.example.model.LocalOrderLedgerEntry
import com.example.model.OrderLifecycleState
import com.example.model.RiskPolicy
import com.example.model.StrategyConfig
import com.example.model.Timeframe
import com.example.model.TradeDirection
import com.example.model.TradeRecord
import com.example.model.TradeStatus
import com.example.model.UserProfile
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToLong

class LocalTradingRepository(
    private val tradingDao: TradingDao
) {
    fun todayDateKey(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    fun dateKeyForTimestamp(millis: Long): String = dateKeyForMillis(millis)

    private fun dateKeyForMillis(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(millis))

    suspend fun ensureUserBootstrap(
        userId: String,
        displayName: String = "Local Trader",
        email: String? = null
    ): Result<Unit> = runLocalWrite {
        val now = System.currentTimeMillis()
        if (tradingDao.getUserProfileOnce(userId) == null) {
            tradingDao.upsertUserProfile(
                LocalUserProfileEntity(
                    userId = userId,
                    displayName = displayName.trim().take(100).ifBlank { "Local Trader" },
                    email = email?.trim()?.take(150),
                    executionMode = ExecutionMode.SIMULATION.name,
                    simulationBalance = 10_000.0,
                    lastSavedAtMillis = now,
                    createdAtMillis = now,
                    updatedAtMillis = now
                )
            )
        }

        if (tradingDao.getRiskPolicyOnce(userId) == null) {
            val defaultPolicy = RiskPolicy(userId = userId, createdAtMillis = now, updatedAtMillis = now)
            tradingDao.upsertRiskPolicy(defaultPolicy.toEntity(userId, now))
        }

        if (tradingDao.getStrategiesOnce(userId).isEmpty()) {
            val starter = StrategyConfig(
                id = "default_ema_rsi_$userId",
                userId = userId,
                name = "EMA-RSI Momentum",
                instrument = "EUR/USD",
                timeframe = "1m",
                tradeAmount = 25.0,
                expirySeconds = 60,
                active = true,
                createdAtMillis = now,
                updatedAtMillis = now
            )
            tradingDao.upsertStrategy(starter.toEntity(userId, now))
        }
    }

    fun observeUserProfile(userId: String): Flow<UserProfile?> =
        tradingDao.observeUserProfile(userId).map { it?.toDomain() }

    fun observeStrategies(userId: String): Flow<List<StrategyConfig>> =
        tradingDao.observeStrategies(userId).map { list -> list.map { it.toDomain() } }

    fun observeRiskPolicy(userId: String): Flow<RiskPolicy?> =
        tradingDao.observeRiskPolicy(userId).map { it?.toDomain() }

    fun observeTrades(userId: String): Flow<List<TradeRecord>> =
        tradingDao.observeLocalTrades(userId).map { list -> list.map { it.toDomain() } }

    suspend fun getAllTradesOnce(userId: String): List<TradeRecord> =
        withContext(Dispatchers.IO) {
            tradingDao.getAllTradesOnce(userId).map { it.toDomain() }
        }

    fun observeTradesByRegime(userId: String, regime: String): Flow<List<TradeRecord>> =
        tradingDao.observeTradesByRegime(userId, regime).map { list -> list.map { it.toDomain() } }

    fun observeAutoTradesByRegime(userId: String, regime: String): Flow<List<TradeRecord>> =
        tradingDao.observeAutoTradesByRegime(userId, regime).map { list -> list.map { it.toDomain() } }

    fun observeDailySummaries(userId: String): Flow<List<DailyPnLSummary>> =
        tradingDao.observeDailySummaries(userId).map { list -> list.map { it.toDomain() } }

    fun observeDatabaseStats(userId: String): Flow<LocalDatabaseStats> = combine(
        tradingDao.observeTradeCount(userId),
        tradingDao.observeCandleCount(),
        tradingDao.observeStrategies(userId),
        tradingDao.observeDailySummaries(userId),
        tradingDao.observeUserProfile(userId)
    ) { tradeCount, candleCount, strategies, summaries, profile ->
        LocalDatabaseStats(
            databaseName = TradingDatabase.DATABASE_NAME,
            totalTrades = tradeCount,
            totalCachedCandles = candleCount,
            totalStrategies = strategies.size,
            totalDailySummaries = summaries.size,
            lastSavedAtMillis = profile?.lastSavedAtMillis ?: profile?.updatedAtMillis
        )
    }

    suspend fun updateUserBalanceAndMode(
        userId: String,
        newBalance: Double,
        mode: ExecutionMode,
        markSavedTimestamp: Boolean = false
    ): Result<Unit> = runLocalWrite {
        val now = System.currentTimeMillis()
        val existing = tradingDao.getUserProfileOnce(userId)
        val updated = LocalUserProfileEntity(
            userId = userId,
            displayName = existing?.displayName ?: "Local Trader",
            email = existing?.email,
            executionMode = mode.name,
            simulationBalance = newBalance.coerceIn(0.0, 10_000_000.0),
            lastSavedAtMillis = if (markSavedTimestamp) now else (existing?.lastSavedAtMillis ?: now),
            createdAtMillis = existing?.createdAtMillis ?: now,
            updatedAtMillis = now
        )
        tradingDao.upsertUserProfile(updated)
    }

    suspend fun updateDisplayName(userId: String, displayName: String): Result<Unit> = runLocalWrite {
        val now = System.currentTimeMillis()
        val cleanName = displayName.trim().take(100).ifBlank { "Local Trader" }
        val existing = tradingDao.getUserProfileOnce(userId)
        val updated = LocalUserProfileEntity(
            userId = userId,
            displayName = cleanName,
            email = existing?.email,
            executionMode = existing?.executionMode ?: ExecutionMode.SIMULATION.name,
            simulationBalance = existing?.simulationBalance ?: 10_000.0,
            lastSavedAtMillis = now,
            createdAtMillis = existing?.createdAtMillis ?: now,
            updatedAtMillis = now
        )
        tradingDao.upsertUserProfile(updated)
    }

    suspend fun saveStrategy(strategy: StrategyConfig): Result<Unit> = runLocalWrite {
        val now = System.currentTimeMillis()
        val uid = strategy.userId.ifBlank { "local_trader" }
        tradingDao.upsertStrategy(strategy.toEntity(uid, now))
    }

    suspend fun saveRiskPolicy(policy: RiskPolicy): Result<Unit> = runLocalWrite {
        val now = System.currentTimeMillis()
        val uid = policy.userId.ifBlank { "local_trader" }
        val existing = tradingDao.getRiskPolicyOnce(uid)
        tradingDao.upsertRiskPolicy(
            policy.toEntity(
                uid = uid,
                now = now,
                createdAt = existing?.createdAtMillis ?: now
            )
        )
    }

    suspend fun createTrade(trade: TradeRecord): Result<String> = runLocalWrite {
        val now = System.currentTimeMillis()
        val uid = trade.userId.ifBlank { "local_trader" }
        val tradeId = trade.id.ifBlank { "sql_${UUID.randomUUID().toString().take(12)}" }
        tradingDao.upsertTrade(
            LocalTradeCacheEntity(
                tradeId = tradeId,
                userId = uid,
                instrument = trade.instrument.trim().take(20).ifBlank { "EUR/USD" },
                timeframe = Timeframe.fromCode(trade.timeframe).code,
                direction = if (trade.direction == TradeDirection.PUT.name) "PUT" else "CALL",
                mode = ExecutionMode.safeValueOf(trade.mode).name,
                amount = trade.amount.coerceIn(1.0, 100_000.0),
                payoutRate = trade.payoutRate.coerceIn(0.1, 2.0),
                entryPrice = trade.entryPrice.coerceAtLeast(0.00001),
                exitPrice = trade.exitPrice.coerceAtLeast(0.0),
                status = TradeStatus.safeValueOf(trade.status).name,
                pnl = trade.pnl.coerceIn(-100_000.0, 200_000.0),
                strategyName = trade.strategyName.trim().take(80).ifBlank { "Strategy" },
                marketRegime = trade.marketRegime.trim().take(32).ifBlank { "UNKNOWN" },
                confidenceScore = trade.confidenceScore.coerceIn(0, 100),
                calibratedProbability = trade.calibratedProbability.coerceIn(0.0, 1.0),
                explanation = trade.explanation.take(500),
                createdAtMillis = if (trade.createdAtMillis > 0L) trade.createdAtMillis else now,
                syncedToCloud = true,
                executionSource = ExecutionSource.safeValueOf(trade.executionSource).name
            )
        )
        tradeId
    }

    suspend fun settleTrade(
        tradeId: String,
        exitPrice: Double,
        status: TradeStatus,
        pnl: Double
    ): Result<Unit> = runLocalWrite {
        val existingTrade = tradingDao.getTradeById(tradeId)
        val stake = existingTrade?.amount?.takeIf { it in 1.0..100_000.0 } ?: 0.0
        val safePnl = sanitizeSettledPnl(
            rawPnl = pnl,
            stake = stake,
            status = status,
            payoutRate = existingTrade?.payoutRate ?: 0.85
        )
        tradingDao.updateTradeSettlement(
            tradeId = tradeId,
            exitPrice = exitPrice.coerceAtLeast(0.0),
            status = status.name,
            pnl = safePnl
        )
    }

    suspend fun cancelStaleOpenTrades(
        userId: String,
        activeTradeIds: Set<String>,
        staleBeforeMillis: Long
    ): Result<Int> = runLocalWrite {
        val openTrades = tradingDao.getOpenTradesOnce(userId)
        var cleared = 0
        for (row in openTrades) {
            if (row.tradeId !in activeTradeIds && row.createdAtMillis < staleBeforeMillis) {
                tradingDao.updateTradeSettlement(
                    tradeId = row.tradeId,
                    exitPrice = row.entryPrice,
                    status = TradeStatus.CANCELLED.name,
                    pnl = 0.0
                )
                val ledgerEntry = tradingDao.getOrderById(row.tradeId)
                if (ledgerEntry != null &&
                    ledgerEntry.lifecycleState != OrderLifecycleState.SETTLED.name &&
                    ledgerEntry.lifecycleState != OrderLifecycleState.FAILED.name &&
                    ledgerEntry.lifecycleState != OrderLifecycleState.REJECTED.name
                ) {
                    tradingDao.updateOrderLedgerStatus(
                        orderId = row.tradeId,
                        lifecycleState = OrderLifecycleState.FAILED.name,
                        brokerOrderId = ledgerEntry.brokerOrderId,
                        exitPrice = row.entryPrice,
                        pnl = 0.0,
                        retryCount = ledgerEntry.retryCount + 1,
                        lastError = "เคลียร์ออเดอร์ค้างเก่าจากเซสชันก่อน",
                        updatedAtMillis = System.currentTimeMillis()
                    )
                }
                cleared++
            }
        }
        cleared
    }

    suspend fun upsertDailySummary(summary: DailyPnLSummary): Result<Unit> = runLocalWrite {
        val now = System.currentTimeMillis()
        val uid = summary.userId.ifBlank { "local_trader" }
        val dateKey = summary.dateKey.ifBlank { todayDateKey() }
        val summaryId = "${uid}_$dateKey"
        val existing = tradingDao.getDailySummaryOnce(summaryId)
        tradingDao.upsertDailySummary(
            LocalDailySummaryEntity(
                summaryId = summaryId,
                userId = uid,
                dateKey = dateKey,
                totalTrades = summary.totalTrades.coerceIn(0, 10_000),
                wins = summary.wins.coerceIn(0, 10_000),
                losses = summary.losses.coerceIn(0, 10_000),
                netPnl = summary.netPnl.coerceIn(-10_000_000.0, 10_000_000.0),
                consecutiveLosses = summary.consecutiveLosses.coerceIn(0, 100),
                peakDrawdown = summary.peakDrawdown.coerceIn(0.0, 10_000_000.0),
                createdAtMillis = existing?.createdAtMillis ?: now,
                updatedAtMillis = now
            )
        )
    }

    suspend fun cacheCandles(instrument: String, timeframe: String, candles: List<Candle>) {
        withContext(Dispatchers.IO) {
            val existing = tradingDao.getCandlesForInstrumentOnce(instrument, timeframe, 1000)
                .map {
                    Candle(
                        timestampMillis = it.timestampMillis,
                        open = it.open,
                        high = it.high,
                        low = it.low,
                        close = it.close,
                        volume = it.volume
                    )
                }
            val merged = (existing + candles)
                .associateBy { it.timestampMillis }
                .values
                .sortedBy { it.timestampMillis }
                .takeLast(1000)
            tradingDao.clearCandles(instrument, timeframe)
            tradingDao.insertCandles(
                merged.map {
                    CachedCandleEntity(
                        instrument = instrument,
                        timeframe = timeframe,
                        timestampMillis = it.timestampMillis,
                        open = it.open,
                        high = it.high,
                        low = it.low,
                        close = it.close,
                        volume = it.volume
                    )
                }
            )
        }
    }

    suspend fun getCachedCandlesOnce(
        instrument: String,
        timeframe: String,
        limit: Int = 1000
    ): List<Candle> = withContext(Dispatchers.IO) {
        tradingDao.getCandlesForInstrumentOnce(instrument, timeframe, limit.coerceIn(1, 2000))
            .map {
                Candle(
                    timestampMillis = it.timestampMillis,
                    open = it.open,
                    high = it.high,
                    low = it.low,
                    close = it.close,
                    volume = it.volume
                )
            }
            .sortedBy { it.timestampMillis }
            .takeLast(limit.coerceIn(1, 2000))
    }

    // --- Durable Order Ledger & Reconciliation ---

    fun observeOrderLedger(userId: String): Flow<List<LocalOrderLedgerEntry>> =
        tradingDao.observeOrderLedger(userId).map { list -> list.map { it.toDomain() } }

    suspend fun getUnresolvedOrderLedgerOnce(userId: String): List<LocalOrderLedgerEntry> =
        withContext(Dispatchers.IO) {
            tradingDao.getUnresolvedOrderLedgerOnce(userId).map { it.toDomain() }
        }

    suspend fun getOrderLedgerOnce(userId: String): List<LocalOrderLedgerEntry> =
        withContext(Dispatchers.IO) {
            tradingDao.getOrderLedgerOnce(userId).map { it.toDomain() }
        }

    suspend fun getOrderByIdempotencyKey(idempotencyKey: String): LocalOrderLedgerEntry? =
        withContext(Dispatchers.IO) {
            tradingDao.getOrderByIdempotencyKey(idempotencyKey)?.toDomain()
        }

    suspend fun upsertOrderLedger(entry: LocalOrderLedgerEntry): Result<Unit> = runLocalWrite {
        tradingDao.upsertOrderLedger(entry.toEntity())
    }

    suspend fun updateOrderLedgerStatus(
        orderId: String,
        lifecycleState: OrderLifecycleState,
        brokerOrderId: String? = null,
        exitPrice: Double = 0.0,
        pnl: Double = 0.0,
        retryCount: Int = 0,
        lastError: String? = null
    ): Result<Unit> = runLocalWrite {
        val existingOrder = tradingDao.getOrderById(orderId)
        val stake = existingOrder?.amount?.takeIf { it in 1.0..100_000.0 } ?: 0.0
        val safePnl = boundPnlToStake(pnl, stake)
        tradingDao.updateOrderLedgerStatus(
            orderId = orderId,
            lifecycleState = lifecycleState.name,
            brokerOrderId = brokerOrderId,
            exitPrice = exitPrice.coerceAtLeast(0.0),
            pnl = safePnl,
            retryCount = retryCount,
            lastError = lastError?.take(400),
            updatedAtMillis = System.currentTimeMillis()
        )
    }

    /**
     * Repairs any historical Room trade logs, order ledger rows, or daily P&L summaries corrupted by
     * unscaled broker micro-unit values (e.g. 1e-6 integers producing -$25,000,000 or -$100,000).
     */
    suspend fun sanitizeCorruptedPnlRecords(userId: String): Result<Int> = runLocalWrite {
        sanitizeCorruptedPnlRecordsInternal(userId)
    }

    private suspend fun sanitizeCorruptedPnlRecordsInternal(userId: String): Int {
        val now = System.currentTimeMillis()
        var repairedCount = 0
        val touchedDateKeys = mutableSetOf<String>()

        val allTrades = tradingDao.getAllTradesOnce(userId)
        for (trade in allTrades) {
            val stake = trade.amount.coerceIn(1.0, 100_000.0)
            val statusEnum = TradeStatus.safeValueOf(trade.status)
            val isNonSettledZeroStatus = statusEnum == TradeStatus.CANCELLED ||
                statusEnum == TradeStatus.OPEN ||
                statusEnum == TradeStatus.PENDING ||
                statusEnum == TradeStatus.REJECTED ||
                statusEnum == TradeStatus.FAILED
            val isCorrupted = trade.pnl.isNaN() ||
                trade.pnl.isInfinite() ||
                (trade.pnl < -stake - 0.05) ||
                (trade.pnl > stake * 5.0) ||
                (isNonSettledZeroStatus && abs(trade.pnl) > 0.05)
            if (isCorrupted) {
                val fixedPnl = sanitizeSettledPnl(
                    rawPnl = trade.pnl,
                    stake = stake,
                    status = statusEnum,
                    payoutRate = trade.payoutRate
                )
                tradingDao.upsertTrade(trade.copy(pnl = fixedPnl))
                touchedDateKeys.add(dateKeyForMillis(trade.createdAtMillis))
                repairedCount++
            }
        }

        val tradesById = tradingDao.getAllTradesOnce(userId).associateBy { it.tradeId }
        val ledgerRows = tradingDao.getOrderLedgerOnce(userId)
        for (order in ledgerRows) {
            val stake = order.amount.coerceIn(1.0, 100_000.0)
            val linkedTrade = tradesById[order.orderId]
            val mismatchWithTrade = linkedTrade != null &&
                order.lifecycleState == OrderLifecycleState.SETTLED.name &&
                abs(order.pnl - linkedTrade.pnl) > 0.05
            val isCorrupted = order.pnl.isNaN() ||
                order.pnl.isInfinite() ||
                order.pnl < -stake - 0.05 ||
                order.pnl > stake * 5.0 ||
                mismatchWithTrade
            if (isCorrupted) {
                val fixedPnl = linkedTrade?.pnl ?: boundPnlToStake(order.pnl, stake)
                tradingDao.updateOrderLedgerStatus(
                    orderId = order.orderId,
                    lifecycleState = order.lifecycleState,
                    brokerOrderId = order.brokerOrderId,
                    exitPrice = order.exitPrice,
                    pnl = fixedPnl,
                    retryCount = order.retryCount,
                    lastError = order.lastError,
                    updatedAtMillis = order.updatedAtMillis
                )
                touchedDateKeys.add(dateKeyForMillis(order.createdAtMillis))
                repairedCount++
            }
        }

        val existingSummaries = tradingDao.getDailySummariesOnce(userId)
        val corruptedSummaryKeys = existingSummaries
            .filter { abs(it.netPnl) > 50_000.0 || it.peakDrawdown > 50_000.0 }
            .map { it.dateKey }
        val keysToRecompute = (touchedDateKeys + corruptedSummaryKeys).toSet()
        repairedCount += recomputeDailySummariesInternal(userId, keysToRecompute, now, existingSummaries)
        return repairedCount
    }

    suspend fun recomputeDailySummariesForDates(
        userId: String,
        dateKeys: Set<String>
    ): Result<Int> = runLocalWrite {
        if (dateKeys.isEmpty()) return@runLocalWrite 0
        recomputeDailySummariesInternal(
            userId = userId,
            keysToRecompute = dateKeys,
            now = System.currentTimeMillis(),
            existingSummaries = tradingDao.getDailySummariesOnce(userId)
        )
    }

    private suspend fun recomputeDailySummariesInternal(
        userId: String,
        keysToRecompute: Set<String>,
        now: Long,
        existingSummaries: List<LocalDailySummaryEntity>
    ): Int {
        if (keysToRecompute.isEmpty()) return 0
        var updatedCount = 0
        val refreshedTradesByDate = tradingDao.getAllTradesOnce(userId)
            .groupBy { dateKeyForMillis(it.createdAtMillis) }
        val existingByDate = existingSummaries.associateBy { it.dateKey }
        for (dateKey in keysToRecompute) {
            val daySettled = refreshedTradesByDate[dateKey].orEmpty()
                .filter { it.status == TradeStatus.WON.name || it.status == TradeStatus.LOST.name }
                .sortedBy { it.createdAtMillis }
            val existing = existingByDate[dateKey]
            var net = 0.0
            var runningPeak = 0.0
            var maxDd = 0.0
            var wins = 0
            var losses = 0
            var streakLoss = 0
            for (t in daySettled) {
                net = ((net + t.pnl) * 100.0).roundToLong() / 100.0
                if (t.status == TradeStatus.WON.name) {
                    wins++
                    streakLoss = 0
                } else {
                    losses++
                    streakLoss++
                }
                if (net > runningPeak) runningPeak = net
                val ddFromZero = if (net < 0.0) -net else 0.0
                val ddFromPeak = (runningPeak - net).coerceAtLeast(0.0)
                maxDd = maxOf(maxDd, ddFromZero, ddFromPeak)
            }
            val roundedDd = (maxDd * 100.0).roundToLong() / 100.0
            tradingDao.upsertDailySummary(
                LocalDailySummaryEntity(
                    summaryId = "${userId}_$dateKey",
                    userId = userId,
                    dateKey = dateKey,
                    totalTrades = daySettled.size,
                    wins = wins,
                    losses = losses,
                    netPnl = net,
                    consecutiveLosses = streakLoss,
                    peakDrawdown = roundedDd,
                    createdAtMillis = existing?.createdAtMillis ?: now,
                    updatedAtMillis = now
                )
            )
            updatedCount++
        }
        return updatedCount
    }

    private fun boundPnlToStake(rawPnl: Double, stake: Double): Double {
        if (rawPnl.isNaN() || rawPnl.isInfinite()) return 0.0
        if (stake <= 0.0) return ((rawPnl.coerceIn(-100_000.0, 200_000.0)) * 100.0).roundToLong() / 100.0
        val absPnl = abs(rawPnl)
        val sign = if (rawPnl < 0.0) -1.0 else 1.0
        val rescaled = when {
            absPnl >= 50_000.0 && absPnl >= stake * 500.0 -> sign * (absPnl / 1_000_000.0)
            else -> rawPnl
        }
        val clamped = rescaled.coerceIn(-stake, stake * 5.0)
        return (clamped * 100.0).roundToLong() / 100.0
    }

    private fun sanitizeSettledPnl(
        rawPnl: Double,
        stake: Double,
        status: TradeStatus,
        payoutRate: Double
    ): Double {
        val safeStake = stake.takeIf { !it.isNaN() && !it.isInfinite() && it > 0.0 } ?: 0.0
        return when (status) {
            TradeStatus.LOST -> if (safeStake > 0.0) -((safeStake * 100.0).roundToLong() / 100.0) else boundPnlToStake(rawPnl, 0.0)
            TradeStatus.WON -> {
                val bounded = boundPnlToStake(rawPnl, safeStake)
                if (safeStake > 0.0 && (rawPnl.isNaN() || rawPnl.isInfinite() || rawPnl < -0.01 || rawPnl > safeStake * 5.0)) {
                    if (abs(rawPnl) >= 50_000.0) {
                        val micro = (abs(rawPnl) / 1_000_000.0).coerceIn(0.0, safeStake * 5.0)
                        if (micro > 0.01) ((micro * 100.0).roundToLong() / 100.0)
                        else ((safeStake * payoutRate.coerceIn(0.1, 2.0)) * 100.0).roundToLong() / 100.0
                    } else {
                        ((safeStake * payoutRate.coerceIn(0.1, 2.0)) * 100.0).roundToLong() / 100.0
                    }
                } else {
                    bounded
                }
            }
            TradeStatus.CANCELLED,
            TradeStatus.OPEN,
            TradeStatus.PENDING,
            TradeStatus.REJECTED,
            TradeStatus.FAILED,
            TradeStatus.UNKNOWN -> 0.0
        }
    }

    // --- On-Device ML Calibration State ---

    fun observeMlCalibrationStates(): Flow<List<LocalMlCalibrationState>> =
        tradingDao.observeMlCalibrationStates().map { list -> list.map { it.toDomain() } }

    suspend fun getMlCalibrationStatesOnce(): List<LocalMlCalibrationState> =
        withContext(Dispatchers.IO) {
            tradingDao.getMlCalibrationStatesOnce().map { it.toDomain() }
        }

    suspend fun saveMlCalibrationState(state: LocalMlCalibrationState): Result<Unit> = runLocalWrite {
        tradingDao.upsertMlCalibrationState(state.toEntity())
    }

    // --- Full Local Backup Export / Import Snapshot ---

    data class LocalBackupSnapshot(
        val userProfile: UserProfile?,
        val strategies: List<StrategyConfig>,
        val riskPolicy: RiskPolicy?,
        val trades: List<TradeRecord>,
        val dailySummaries: List<DailyPnLSummary>,
        val orderLedger: List<LocalOrderLedgerEntry>,
        val mlCalibrations: List<LocalMlCalibrationState>,
        val recentCandlesCount: Int
    )

    suspend fun exportUserSnapshotOnce(userId: String): Result<LocalBackupSnapshot> = runLocalWrite {
        LocalBackupSnapshot(
            userProfile = tradingDao.getUserProfileOnce(userId)?.toDomain(),
            strategies = tradingDao.getStrategiesOnce(userId).map { it.toDomain() },
            riskPolicy = tradingDao.getRiskPolicyOnce(userId)?.toDomain(),
            trades = tradingDao.getAllTradesOnce(userId).map { it.toDomain() },
            dailySummaries = tradingDao.getDailySummariesOnce(userId).map { it.toDomain() },
            orderLedger = tradingDao.getOrderLedgerOnce(userId).map { it.toDomain() },
            mlCalibrations = tradingDao.getMlCalibrationStatesOnce().map { it.toDomain() },
            recentCandlesCount = tradingDao.getRecentCandlesOnce().size
        )
    }

    suspend fun importUserSnapshot(
        targetUserId: String,
        snapshot: LocalBackupSnapshot,
        strategy: BackupImportStrategy
    ): Result<Int> = runLocalWrite {
        val now = System.currentTimeMillis()
        var importedRows = 0

        val existingProfile = tradingDao.getUserProfileOnce(targetUserId)
        snapshot.userProfile?.let { prof ->
            if (strategy == BackupImportStrategy.REPLACE_ALL || existingProfile == null) {
                tradingDao.upsertUserProfile(
                    LocalUserProfileEntity(
                        userId = targetUserId,
                        displayName = prof.displayName.trim().take(100).ifBlank { "Local Trader" },
                        email = prof.email,
                        executionMode = ExecutionMode.SIMULATION.name, // Never auto-enable LIVE from backup
                        simulationBalance = prof.simulationBalance.coerceIn(0.0, 10_000_000.0),
                        lastSavedAtMillis = now,
                        createdAtMillis = prof.createdAtMillis.takeIf { it > 0L } ?: now,
                        updatedAtMillis = now
                    )
                )
                importedRows++
            }
        }

        val existingRisk = tradingDao.getRiskPolicyOnce(targetUserId)
        snapshot.riskPolicy?.let { pol ->
            if (strategy == BackupImportStrategy.REPLACE_ALL || existingRisk == null) {
                tradingDao.upsertRiskPolicy(pol.copy(userId = targetUserId).toEntity(targetUserId, now))
                importedRows++
            }
        }

        val existingStratIds = tradingDao.getStrategiesOnce(targetUserId).map { it.id }.toSet()
        for (strat in snapshot.strategies) {
            if (strategy == BackupImportStrategy.REPLACE_ALL || strat.id !in existingStratIds) {
                tradingDao.upsertStrategy(strat.copy(userId = targetUserId).toEntity(targetUserId, now))
                importedRows++
            }
        }

        val existingTradeIds = tradingDao.getAllTradesOnce(targetUserId).map { it.tradeId }.toSet()
        for (trade in snapshot.trades) {
            if (strategy == BackupImportStrategy.REPLACE_ALL || trade.id !in existingTradeIds) {
                tradingDao.upsertTrade(
                    LocalTradeCacheEntity(
                        tradeId = trade.id.ifBlank { "imp_${UUID.randomUUID().toString().take(10)}" },
                        userId = targetUserId,
                        instrument = trade.instrument,
                        timeframe = trade.timeframe,
                        direction = trade.direction,
                        mode = trade.mode,
                        amount = trade.amount,
                        payoutRate = trade.payoutRate,
                        entryPrice = trade.entryPrice,
                        exitPrice = trade.exitPrice,
                        status = trade.status,
                        pnl = trade.pnl,
                        strategyName = trade.strategyName,
                        marketRegime = trade.marketRegime,
                        confidenceScore = trade.confidenceScore,
                        calibratedProbability = trade.calibratedProbability,
                        explanation = trade.explanation,
                        createdAtMillis = trade.createdAtMillis,
                        syncedToCloud = true,
                        executionSource = ExecutionSource.safeValueOf(trade.executionSource).name
                    )
                )
                importedRows++
            }
        }

        val existingSummaryKeys = tradingDao.getDailySummariesOnce(targetUserId).map { it.dateKey }.toSet()
        for (sum in snapshot.dailySummaries) {
            if (strategy == BackupImportStrategy.REPLACE_ALL || sum.dateKey !in existingSummaryKeys) {
                val sid = "${targetUserId}_${sum.dateKey}"
                tradingDao.upsertDailySummary(
                    LocalDailySummaryEntity(
                        summaryId = sid,
                        userId = targetUserId,
                        dateKey = sum.dateKey,
                        totalTrades = sum.totalTrades,
                        wins = sum.wins,
                        losses = sum.losses,
                        netPnl = sum.netPnl,
                        consecutiveLosses = sum.consecutiveLosses,
                        peakDrawdown = sum.peakDrawdown,
                        createdAtMillis = sum.createdAtMillis.takeIf { it > 0L } ?: now,
                        updatedAtMillis = now
                    )
                )
                importedRows++
            }
        }

        val existingOrderKeys = tradingDao.getOrderLedgerOnce(targetUserId).map { it.idempotencyKey }.toSet()
        for (order in snapshot.orderLedger) {
            if (strategy == BackupImportStrategy.REPLACE_ALL || order.idempotencyKey !in existingOrderKeys) {
                tradingDao.upsertOrderLedger(order.copy(userId = targetUserId).toEntity())
                importedRows++
            }
        }

        val existingCalIds = tradingDao.getMlCalibrationStatesOnce().map { it.modelId }.toSet()
        for (cal in snapshot.mlCalibrations) {
            if (strategy == BackupImportStrategy.REPLACE_ALL || cal.modelId !in existingCalIds) {
                tradingDao.upsertMlCalibrationState(cal.toEntity())
                importedRows++
            }
        }

        sanitizeCorruptedPnlRecordsInternal(targetUserId)

        importedRows
    }

    private suspend inline fun <T> runLocalWrite(crossinline block: suspend () -> T): Result<T> {
        return try {
            val value = withContext(Dispatchers.IO) { block() }
            Result.success(value)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    companion object {
        internal fun LocalUserProfileEntity.toDomain(): UserProfile = UserProfile(
            id = userId,
            userId = userId,
            displayName = displayName,
            email = email,
            executionMode = executionMode,
            simulationBalance = simulationBalance,
            lastSavedAtMillis = lastSavedAtMillis,
            createdAtMillis = createdAtMillis,
            updatedAtMillis = updatedAtMillis
        )

        internal fun LocalStrategyConfigEntity.toDomain(): StrategyConfig = StrategyConfig(
            id = id,
            userId = userId,
            name = name,
            instrument = instrument,
            timeframe = timeframe,
            tradeAmount = tradeAmount,
            expirySeconds = expirySeconds,
            rsiPeriod = rsiPeriod,
            rsiOversold = rsiOversold,
            rsiOverbought = rsiOverbought,
            emaFast = emaFast,
            emaSlow = emaSlow,
            macdFast = macdFast,
            macdSlow = macdSlow,
            macdSignal = macdSignal,
            bbPeriod = bbPeriod,
            bbStdDev = bbStdDev,
            minConfidence = minConfidence,
            active = active,
            createdAtMillis = createdAtMillis,
            updatedAtMillis = updatedAtMillis
        )

        internal fun StrategyConfig.toEntity(uid: String, now: Long): LocalStrategyConfigEntity =
            LocalStrategyConfigEntity(
                id = id.ifBlank { "default_ema_rsi_$uid" },
                userId = uid,
                name = name.trim().take(80).ifBlank { "Custom Strategy" },
                instrument = instrument.trim().take(20).ifBlank { "EUR/USD" },
                timeframe = Timeframe.fromCode(timeframe).code,
                tradeAmount = tradeAmount.coerceIn(1.0, 100_000.0),
                expirySeconds = expirySeconds.coerceIn(30, 3600),
                rsiPeriod = rsiPeriod.coerceIn(2, 50),
                rsiOversold = rsiOversold.coerceIn(5, 45),
                rsiOverbought = rsiOverbought.coerceIn(55, 95),
                emaFast = emaFast.coerceIn(2, 50),
                emaSlow = emaSlow.coerceIn(5, 200),
                macdFast = macdFast.coerceIn(2, 50),
                macdSlow = macdSlow.coerceIn(5, 100),
                macdSignal = macdSignal.coerceIn(2, 50),
                bbPeriod = bbPeriod.coerceIn(5, 50),
                bbStdDev = bbStdDev.coerceIn(0.5, 4.0),
                minConfidence = minConfidence.coerceIn(50, 99),
                active = active,
                createdAtMillis = if (createdAtMillis > 0L) createdAtMillis else now,
                updatedAtMillis = now
            )

        internal fun LocalRiskPolicyEntity.toDomain(): RiskPolicy = RiskPolicy(
            id = userId,
            userId = userId,
            maxTradeAmount = maxTradeAmount,
            maxDailyLoss = maxDailyLoss,
            maxDrawdown = maxDrawdown,
            maxConsecutiveLosses = maxConsecutiveLosses,
            maxDailyTrades = maxDailyTrades,
            maxPortfolioExposure = maxPortfolioExposure,
            cooldownMinutes = cooldownMinutes,
            emergencyStopped = emergencyStopped,
            autoTradeEnabled = autoTradeEnabled,
            createdAtMillis = createdAtMillis,
            updatedAtMillis = updatedAtMillis
        )

        internal fun RiskPolicy.toEntity(
            uid: String,
            now: Long,
            createdAt: Long = now
        ): LocalRiskPolicyEntity = LocalRiskPolicyEntity(
            userId = uid,
            maxTradeAmount = maxTradeAmount.coerceIn(1.0, 100_000.0),
            maxDailyLoss = maxDailyLoss.coerceIn(1.0, 1_000_000.0),
            maxDrawdown = maxDrawdown.coerceIn(1.0, 1_000_000.0),
            maxConsecutiveLosses = maxConsecutiveLosses.coerceIn(1, 20),
            maxDailyTrades = maxDailyTrades.coerceIn(1, 500),
            maxPortfolioExposure = maxPortfolioExposure.coerceIn(1.0, 1_000_000.0),
            cooldownMinutes = cooldownMinutes.coerceIn(0, 1440),
            emergencyStopped = emergencyStopped,
            autoTradeEnabled = autoTradeEnabled,
            createdAtMillis = if (createdAtMillis > 0L) createdAtMillis else createdAt,
            updatedAtMillis = now
        )

        internal fun LocalTradeCacheEntity.toDomain(): TradeRecord = TradeRecord(
            id = tradeId,
            userId = userId,
            instrument = instrument,
            timeframe = timeframe,
            direction = direction,
            mode = mode,
            amount = amount,
            payoutRate = payoutRate,
            entryPrice = entryPrice,
            exitPrice = exitPrice,
            status = status,
            pnl = pnl,
            strategyName = strategyName,
            marketRegime = marketRegime,
            confidenceScore = confidenceScore,
            calibratedProbability = calibratedProbability,
            explanation = explanation,
            createdAtMillis = createdAtMillis,
            updatedAtMillis = createdAtMillis,
            executionSource = ExecutionSource.safeValueOf(executionSource).name
        )

        internal fun LocalDailySummaryEntity.toDomain(): DailyPnLSummary = DailyPnLSummary(
            id = dateKey,
            userId = userId,
            dateKey = dateKey,
            totalTrades = totalTrades,
            wins = wins,
            losses = losses,
            netPnl = netPnl,
            consecutiveLosses = consecutiveLosses,
            peakDrawdown = peakDrawdown,
            createdAtMillis = createdAtMillis,
            updatedAtMillis = updatedAtMillis
        )

        internal fun LocalOrderLedgerEntity.toDomain(): LocalOrderLedgerEntry = LocalOrderLedgerEntry(
            orderId = orderId,
            userId = userId,
            idempotencyKey = idempotencyKey,
            correlationId = correlationId,
            brokerOrderId = brokerOrderId,
            instrument = instrument,
            timeframe = timeframe,
            direction = direction,
            amount = amount,
            executionMode = ExecutionMode.safeValueOf(executionMode),
            executionSource = ExecutionSource.safeValueOf(executionSource),
            lifecycleState = OrderLifecycleState.safeValueOf(lifecycleState),
            entryPrice = entryPrice,
            exitPrice = exitPrice,
            pnl = pnl,
            expiresAtMillis = expiresAtMillis,
            retryCount = retryCount,
            lastError = lastError,
            createdAtMillis = createdAtMillis,
            updatedAtMillis = updatedAtMillis
        )

        internal fun LocalOrderLedgerEntry.toEntity(): LocalOrderLedgerEntity = LocalOrderLedgerEntity(
            orderId = orderId,
            userId = userId,
            idempotencyKey = idempotencyKey,
            correlationId = correlationId,
            brokerOrderId = brokerOrderId,
            instrument = instrument,
            timeframe = timeframe,
            direction = direction,
            amount = amount,
            executionMode = executionMode.name,
            executionSource = executionSource.name,
            lifecycleState = lifecycleState.name,
            entryPrice = entryPrice,
            exitPrice = exitPrice,
            pnl = pnl,
            expiresAtMillis = expiresAtMillis,
            retryCount = retryCount,
            lastError = lastError?.take(400),
            createdAtMillis = createdAtMillis,
            updatedAtMillis = updatedAtMillis
        )

        internal fun LocalMlCalibrationEntity.toDomain(): LocalMlCalibrationState {
            val weights = mutableMapOf<String, Double>()
            var modelVersion = 1
            var datasetVersion = "v1_local"
            var checkpointStatus = "INITIAL"
            var rollbackAvailable = false
            var previousCheckpointJson = ""
            runCatching {
                val obj = JSONObject(featureWeightsJson.ifBlank { "{}" })
                val meta = obj.optJSONObject("_meta")
                if (meta != null) {
                    modelVersion = meta.optInt("modelVersion", 1).coerceAtLeast(1)
                    datasetVersion = meta.optString("datasetVersion", "v1_local").ifBlank { "v1_local" }
                    checkpointStatus = meta.optString("checkpointStatus", "INITIAL").ifBlank { "INITIAL" }
                    rollbackAvailable = meta.optBoolean("rollbackAvailable", false)
                    previousCheckpointJson = meta.optString("previousCheckpointJson", "")
                }
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k == "_meta") continue
                    val raw = obj.opt(k)
                    if (raw is Number) {
                        val v = raw.toDouble()
                        if (!v.isNaN() && !v.isInfinite()) weights[k] = v
                    }
                }
            }
            return LocalMlCalibrationState(
                modelId = modelId,
                sampleCount = sampleCount,
                plattSlope = plattSlope,
                plattIntercept = plattIntercept,
                outOfSampleAccuracy = outOfSampleAccuracy,
                brierScore = brierScore,
                expectedCalibrationError = expectedCalibrationError,
                baselineWinRate = baselineWinRate,
                liveWinRate = liveWinRate,
                driftStatus = DriftStatus.safeValueOf(driftStatus),
                driftScore = driftScore,
                driftNotes = driftNotes,
                featureWeights = weights,
                lastCalibratedAtMillis = lastCalibratedAtMillis,
                modelVersion = modelVersion,
                datasetVersion = datasetVersion,
                checkpointStatus = checkpointStatus,
                rollbackAvailable = rollbackAvailable,
                previousCheckpointJson = previousCheckpointJson
            )
        }

        internal fun LocalMlCalibrationState.toEntity(): LocalMlCalibrationEntity {
            val obj = JSONObject()
            featureWeights.forEach { (k, v) ->
                if (k != "_meta" && !v.isNaN() && !v.isInfinite()) {
                    obj.put(k, v)
                }
            }
            val meta = JSONObject().apply {
                put("modelVersion", modelVersion.coerceAtLeast(1))
                put("datasetVersion", datasetVersion.ifBlank { "v1_local" })
                put("checkpointStatus", checkpointStatus.ifBlank { "INITIAL" })
                put("rollbackAvailable", rollbackAvailable)
                if (previousCheckpointJson.isNotBlank()) {
                    put("previousCheckpointJson", previousCheckpointJson)
                }
            }
            obj.put("_meta", meta)
            return LocalMlCalibrationEntity(
                modelId = modelId,
                sampleCount = sampleCount,
                plattSlope = plattSlope,
                plattIntercept = plattIntercept,
                outOfSampleAccuracy = outOfSampleAccuracy,
                brierScore = brierScore,
                expectedCalibrationError = expectedCalibrationError,
                baselineWinRate = baselineWinRate,
                liveWinRate = liveWinRate,
                driftStatus = driftStatus.name,
                driftScore = driftScore,
                driftNotes = driftNotes.take(400),
                featureWeightsJson = obj.toString(),
                lastCalibratedAtMillis = lastCalibratedAtMillis
            )
        }
    }
}
