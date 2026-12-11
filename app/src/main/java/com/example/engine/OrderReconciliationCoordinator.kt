package com.example.engine

import com.example.data.remote.BackendConnectorClient
import com.example.data.remote.IqOptionDirectClient
import com.example.data.remote.IqOptionProtocolCodec
import com.example.data.remote.IqOptionSettlement
import com.example.data.repository.LocalTradingRepository
import com.example.model.Candle
import com.example.model.ExecutionMode
import com.example.model.ExecutionSource
import com.example.model.IntegrationSettings
import com.example.model.LocalOrderLedgerEntry
import com.example.model.OrderLifecycleState
import com.example.model.PracticeConnectionMode
import com.example.model.ReconcileSummary
import com.example.model.Timeframe
import com.example.model.TradeDirection
import com.example.model.TradeStatus
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.util.UUID
import kotlin.math.abs

/**
 * Coordinates durable Room order ledger persistence, idempotency protection,
 * UNKNOWN fail-closed locks, and multi-adapter order reconciliation across app restarts.
 */
class OrderReconciliationCoordinator(
    private val repository: LocalTradingRepository
) {

    fun generateIdempotencyKey(
        userId: String,
        instrument: String,
        timeframe: String,
        direction: String,
        timeBucketMs: Long = System.currentTimeMillis() / 3_000L
    ): String {
        return "${userId}_${instrument}_${timeframe}_${direction}_$timeBucketMs"
    }

    suspend fun canSubmitOrder(
        userId: String,
        idempotencyKey: String,
        allowUnknownInPractice: Boolean = false
    ): Result<Unit> {
        val duplicate = repository.getOrderByIdempotencyKey(idempotencyKey)
        if (duplicate != null) {
            return Result.failure(
                IllegalStateException("พบ Idempotency Key ซ้ำ (${duplicate.orderId}) — ป้องกันส่งคำสั่งซ้ำ")
            )
        }
        if (!allowUnknownInPractice) {
            val unresolved = repository.getUnresolvedOrderLedgerOnce(userId)
            val unknownBlocking = unresolved.firstOrNull { it.lifecycleState == OrderLifecycleState.UNKNOWN }
            if (unknownBlocking != null) {
                return Result.failure(
                    IllegalStateException(
                        "คำสั่ง ${unknownBlocking.orderId.take(8)} อยู่สถานะ UNKNOWN — ต้อง Reconcile ก่อนส่งไม้ใหม่"
                    )
                )
            }
        }
        return Result.success(Unit)
    }

    suspend fun createInitialLedgerEntry(
        orderId: String,
        userId: String,
        idempotencyKey: String,
        correlationId: String = UUID.randomUUID().toString(),
        instrument: String,
        timeframe: String,
        direction: String,
        amount: Double,
        executionMode: ExecutionMode,
        executionSource: ExecutionSource,
        entryPrice: Double,
        expiresAtMillis: Long
    ): LocalOrderLedgerEntry {
        val now = System.currentTimeMillis()
        val entry = LocalOrderLedgerEntry(
            orderId = orderId,
            userId = userId,
            idempotencyKey = idempotencyKey,
            correlationId = correlationId,
            instrument = instrument,
            timeframe = timeframe,
            direction = direction,
            amount = amount,
            executionMode = executionMode,
            executionSource = executionSource,
            lifecycleState = OrderLifecycleState.CREATED,
            entryPrice = entryPrice,
            expiresAtMillis = expiresAtMillis,
            createdAtMillis = now,
            updatedAtMillis = now
        )
        repository.upsertOrderLedger(entry)
        return entry
    }

    suspend fun transitionOrderState(
        orderId: String,
        state: OrderLifecycleState,
        brokerOrderId: String? = null,
        exitPrice: Double? = null,
        pnl: Double? = null,
        retryCount: Int? = null,
        lastError: String? = null
    ) {
        repository.updateOrderLedgerStatus(
            orderId = orderId,
            lifecycleState = state,
            brokerOrderId = brokerOrderId,
            exitPrice = exitPrice ?: 0.0,
            pnl = pnl ?: 0.0,
            retryCount = retryCount ?: 0,
            lastError = lastError
        )
    }

    private fun resolveCandlesForInstrument(
        rawInstrument: String,
        candlesByInstrument: Map<String, List<Candle>>
    ): List<Candle> {
        candlesByInstrument[rawInstrument]?.takeIf { it.isNotEmpty() }?.let { return it }
        val base = rawInstrument.substringBefore(" (").trim()
        candlesByInstrument[base]?.takeIf { it.isNotEmpty() }?.let { return it }
        val baseNoOtc = base.removeSuffix("-OTC")
        candlesByInstrument.entries.firstOrNull { (k, v) ->
            v.isNotEmpty() && (k.substringBefore(" (").trim() == base || k.substringBefore(" (").removeSuffix("-OTC").trim() == baseNoOtc)
        }?.value?.let { return it }
        return emptyList()
    }

    suspend fun reconcileAllUnresolved(
        userId: String,
        connectionMode: PracticeConnectionMode,
        iqDirectClient: IqOptionDirectClient? = null,
        backendClient: BackendConnectorClient? = null,
        settings: IntegrationSettings = IntegrationSettings(),
        backendToken: String? = null,
        candlesByInstrument: Map<String, List<Candle>> = emptyMap(),
        defaultPayoutRate: Double = 0.85,
        nowMillis: Long = System.currentTimeMillis(),
        brokerGraceMillis: Long = 20_000L,
        onLocalBalanceSettled: suspend (stakeReturnedPlusPnl: Double) -> Unit = {},
        onOrderSettled: suspend (entry: LocalOrderLedgerEntry, exitPrice: Double, pnl: Double, won: Boolean) -> Unit = { _, _, _, _ -> }
    ): ReconcileSummary {
        val unresolved = repository.getUnresolvedOrderLedgerOnce(userId)
        if (unresolved.isEmpty()) {
            return ReconcileSummary(
                checkedCount = 0,
                settledCount = 0,
                pendingCount = 0,
                unknownCount = 0,
                failedCount = 0,
                message = "ไม่พบคำสั่ง PENDING หรือ UNKNOWN ที่ค้างตรวจสอบ"
            )
        }

        // Query IQ Option batch history first, then fill any remaining pending entries concurrently
        val iqQueryResults: Map<String, IqOptionSettlement?> = if (
            iqDirectClient != null && connectionMode != PracticeConnectionMode.HYBRID_BACKEND
        ) {
            val brokerEntries = unresolved.filter { !it.brokerOrderId.isNullOrBlank() }
            val batchTargets = brokerEntries.map { Triple(it.brokerOrderId!!, it.amount, it.entryPrice) }
            val batchMap = if (batchTargets.isNotEmpty() && iqDirectClient.isConnected) {
                runCatching { iqDirectClient.fetchRecentClosedSettlementBatch(batchTargets) }
                    .getOrDefault(emptyMap())
            } else {
                emptyMap()
            }
            coroutineScope {
                brokerEntries.map { entry ->
                    async {
                        val bId = entry.brokerOrderId!!
                        val fromBatch = batchMap[bId]
                        val resolved = fromBatch ?: iqDirectClient.queryPersistedOrderSettlement(
                            optionId = bId,
                            stake = entry.amount,
                            fallbackEntryPrice = entry.entryPrice
                        ).getOrNull()
                        entry.orderId to resolved
                    }
                }.awaitAll().toMap()
            }
        } else {
            emptyMap()
        }

        var settledCount = 0
        var pendingCount = 0
        var unknownCount = 0
        var failedCount = 0

        for (entry in unresolved) {
            val brokerId = entry.brokerOrderId
            when {
                connectionMode == PracticeConnectionMode.HYBRID_BACKEND &&
                    backendClient != null &&
                    settings.backendBaseUrl.isNotBlank() -> {
                    val res = backendClient.reconcileOrders(
                        baseUrl = settings.backendBaseUrl,
                        bearerToken = backendToken,
                        orderId = brokerId ?: entry.orderId
                    )
                    if (res.isSuccess) {
                        val summary = res.getOrThrow()
                        if (summary.settledCount > 0) {
                            repository.updateOrderLedgerStatus(
                                orderId = entry.orderId,
                                lifecycleState = OrderLifecycleState.SETTLED,
                                retryCount = entry.retryCount + 1,
                                lastError = null
                            )
                            settledCount++
                        } else if (summary.unknownCount > 0) {
                            repository.updateOrderLedgerStatus(
                                orderId = entry.orderId,
                                lifecycleState = OrderLifecycleState.UNKNOWN,
                                retryCount = entry.retryCount + 1,
                                lastError = "Backend ยังไม่ยืนยันผล (${summary.message})"
                            )
                            unknownCount++
                        } else {
                            pendingCount++
                        }
                    } else {
                        repository.updateOrderLedgerStatus(
                            orderId = entry.orderId,
                            lifecycleState = OrderLifecycleState.UNKNOWN,
                            retryCount = entry.retryCount + 1,
                            lastError = res.exceptionOrNull()?.message ?: "Backend reconcile failed"
                        )
                        unknownCount++
                    }
                }

                !brokerId.isNullOrBlank() && iqDirectClient != null -> {
                    val settledOpt = iqQueryResults[entry.orderId]
                    if (settledOpt != null) {
                        val safePnl = IqOptionProtocolCodec.normalizeSignedBrokerPnl(settledOpt.pnl, entry.amount)
                        val finalStatus = if (settledOpt.won || settledOpt.isDraw) TradeStatus.WON else TradeStatus.LOST
                        repository.settleTrade(
                            tradeId = entry.orderId,
                            exitPrice = settledOpt.exitPrice,
                            status = finalStatus,
                            pnl = safePnl
                        )
                        repository.updateOrderLedgerStatus(
                            orderId = entry.orderId,
                            lifecycleState = OrderLifecycleState.SETTLED,
                            exitPrice = settledOpt.exitPrice,
                            pnl = safePnl,
                            retryCount = entry.retryCount + 1,
                            lastError = null
                        )
                        onLocalBalanceSettled(entry.amount + safePnl)
                        onOrderSettled(entry, settledOpt.exitPrice, safePnl, settledOpt.won || settledOpt.isDraw)
                        settledCount++
                    } else if (
                        entry.executionMode == ExecutionMode.SIMULATION &&
                        nowMillis >= (if (entry.expiresAtMillis > 0L) entry.expiresAtMillis else entry.createdAtMillis + 60_000L) + brokerGraceMillis
                    ) {
                        val targetExpiryMillis = if (entry.expiresAtMillis > 0L) entry.expiresAtMillis else entry.createdAtMillis + 60_000L
                        var candles = resolveCandlesForInstrument(entry.instrument, candlesByInstrument)
                        val tfSec = Timeframe.fromCode(entry.timeframe).defaultExpirySec
                        val hasCoveringBar = candles.any { it.timestampMillis < targetExpiryMillis && it.timestampMillis >= targetExpiryMillis - tfSec * 2_000L }
                        if (!hasCoveringBar && iqDirectClient.isConnected) {
                            val activeIdFromLabel = extractActiveIdFromLabel(entry.instrument)
                            val fetched = if (activeIdFromLabel != null) {
                                iqDirectClient.fetchCandlesForActiveId(activeIdFromLabel, tfSec, 30).getOrNull()
                            } else {
                                iqDirectClient.fetchCandles(entry.instrument.substringBefore(" (").trim(), tfSec, 30).getOrNull()
                            }
                            if (!fetched.isNullOrEmpty()) {
                                candles = fetched
                            }
                        }
                        val exitCandle = findExpiryClosingCandle(candles, targetExpiryMillis)
                        if (exitCandle != null) {
                            val exitPrice = exitCandle.close
                            val dir = TradeDirection.safeValueOf(entry.direction)
                            val isDraw = abs(exitPrice - entry.entryPrice) < 1e-9
                            val won = when (dir) {
                                TradeDirection.CALL -> exitPrice > entry.entryPrice
                                TradeDirection.PUT -> exitPrice < entry.entryPrice
                                TradeDirection.NO_TRADE -> false
                            }
                            val pnl = when {
                                isDraw -> 0.0
                                won -> kotlin.math.round((entry.amount * defaultPayoutRate) * 100.0) / 100.0
                                else -> -entry.amount
                            }
                            val status = if (won || isDraw) TradeStatus.WON else TradeStatus.LOST
                            repository.settleTrade(
                                tradeId = entry.orderId,
                                exitPrice = exitPrice,
                                status = status,
                                pnl = pnl
                            )
                            repository.updateOrderLedgerStatus(
                                orderId = entry.orderId,
                                lifecycleState = OrderLifecycleState.SETTLED,
                                exitPrice = exitPrice,
                                pnl = pnl,
                                retryCount = entry.retryCount + 1,
                                lastError = "ปิดผลจากราคาแท่งเทียนหลังเกินกำหนดรอโบรคเกอร์"
                            )
                            onLocalBalanceSettled(entry.amount + pnl)
                            onOrderSettled(entry, exitPrice, pnl, won || isDraw)
                            settledCount++
                        } else if (brokerGraceMillis == 0L) {
                            repository.settleTrade(
                                tradeId = entry.orderId,
                                exitPrice = entry.entryPrice,
                                status = TradeStatus.CANCELLED,
                                pnl = 0.0
                            )
                            repository.updateOrderLedgerStatus(
                                orderId = entry.orderId,
                                lifecycleState = OrderLifecycleState.FAILED,
                                retryCount = entry.retryCount + 1,
                                lastError = "ปลดล็อกออเดอร์ค้าง (ไม่มีข้อมูลแท่งเทียนปิดราคา)"
                            )
                            failedCount++
                        } else {
                            pendingCount++
                        }
                    } else if (nowMillis > entry.expiresAtMillis + 90_000L && !iqDirectClient.isConnected) {
                        repository.updateOrderLedgerStatus(
                            orderId = entry.orderId,
                            lifecycleState = OrderLifecycleState.UNKNOWN,
                            retryCount = entry.retryCount + 1,
                            lastError = "เลยเวลาปิดบัญชีแล้วแต่ไม่ได้เชื่อมต่อ IQ Option WebSocket"
                        )
                        unknownCount++
                    } else {
                        pendingCount++
                    }
                }

                else -> {
                    // Local Simulation / Standalone recovery settlement
                    if (entry.lifecycleState == OrderLifecycleState.UNKNOWN &&
                        entry.brokerOrderId.isNullOrBlank() &&
                        entry.executionMode == ExecutionMode.LIVE
                    ) {
                        unknownCount++
                    } else if (nowMillis >= entry.expiresAtMillis && entry.expiresAtMillis > 0L) {
                        val candles = resolveCandlesForInstrument(entry.instrument, candlesByInstrument)
                        val exitCandle = findExpiryClosingCandle(candles, entry.expiresAtMillis)
                        val exitPrice = exitCandle?.close ?: entry.entryPrice
                        val dir = TradeDirection.safeValueOf(entry.direction)
                        val isDraw = abs(exitPrice - entry.entryPrice) < 1e-9
                        val won = when (dir) {
                            TradeDirection.CALL -> exitPrice > entry.entryPrice
                            TradeDirection.PUT -> exitPrice < entry.entryPrice
                            TradeDirection.NO_TRADE -> false
                        }
                        val pnl = when {
                            isDraw -> 0.0
                            won -> kotlin.math.round((entry.amount * defaultPayoutRate) * 100.0) / 100.0
                            else -> -entry.amount
                        }
                        val status = if (won || isDraw) TradeStatus.WON else TradeStatus.LOST
                        repository.settleTrade(
                            tradeId = entry.orderId,
                            exitPrice = exitPrice,
                            status = status,
                            pnl = pnl
                        )
                        repository.updateOrderLedgerStatus(
                            orderId = entry.orderId,
                            lifecycleState = OrderLifecycleState.SETTLED,
                            exitPrice = exitPrice,
                            pnl = pnl,
                            retryCount = entry.retryCount + 1,
                            lastError = null
                        )
                        onLocalBalanceSettled(entry.amount + pnl)
                        onOrderSettled(entry, exitPrice, pnl, won || isDraw)
                        settledCount++
                    } else if ((entry.expiresAtMillis == 0L && (brokerGraceMillis == 0L || nowMillis - entry.createdAtMillis > 180_000L))) {
                        repository.updateOrderLedgerStatus(
                            orderId = entry.orderId,
                            lifecycleState = OrderLifecycleState.FAILED,
                            retryCount = entry.retryCount + 1,
                            lastError = "คำสั่งหมดเวลาโดยไม่มีหลักฐานการเปิดสถานะ"
                        )
                        failedCount++
                    } else {
                        pendingCount++
                    }
                }
            }
        }

        val summaryText = buildString {
            append("ตรวจสอบ ${unresolved.size} คำสั่ง: ")
            append("ปิดบัญชี $settledCount")
            if (pendingCount > 0) append(" • รอผล $pendingCount")
            if (unknownCount > 0) append(" • UNKNOWN $unknownCount")
            if (failedCount > 0) append(" • ล้มเหลว $failedCount")
        }

        return ReconcileSummary(
            checkedCount = unresolved.size,
            settledCount = settledCount,
            pendingCount = pendingCount,
            unknownCount = unknownCount,
            failedCount = failedCount,
            message = summaryText
        )
    }

    companion object {
        /**
         * IQ Option candles are keyed by bar open timestamp (`from`).
         * A candle closing AT `expiresAtMillis` opened before `expiresAtMillis` (`timestampMillis < expiresAtMillis`).
         * Using `>= expiresAtMillis` mistakenly evaluates the next bar after expiry.
         */
        fun findExpiryClosingCandle(candles: List<Candle>, expiresAtMillis: Long): Candle? {
            if (candles.isEmpty()) return null
            val sorted = candles.sortedBy { it.timestampMillis }
            if (expiresAtMillis <= 0L) return sorted.lastOrNull()
            return sorted.lastOrNull { it.timestampMillis < expiresAtMillis }
                ?: sorted.firstOrNull()
        }

        fun extractActiveIdFromLabel(rawInstrument: String): Int? {
            val match = Regex("#(\\d+)").find(rawInstrument) ?: return null
            return match.groupValues[1].toIntOrNull()?.takeIf { it > 0 }
        }
    }
}
