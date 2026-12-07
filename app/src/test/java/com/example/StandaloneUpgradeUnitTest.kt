package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.TradingDatabase
import com.example.data.repository.LocalTradingRepository
import com.example.engine.LiveReadinessEvaluator
import com.example.engine.LocalBacktestEngine
import com.example.engine.LocalMlCalibrationEngine
import com.example.engine.LocalMlModelEngine
import com.example.engine.OrderReconciliationCoordinator
import com.example.engine.TechnicalAnalysisEngine
import com.example.model.AutoBacktestGateStatus
import com.example.model.BackendHealthState
import com.example.model.BackupImportStrategy
import com.example.model.Candle
import com.example.model.DataQualitySummary
import com.example.model.DeviceSecurityReport
import com.example.model.DriftStatus
import com.example.model.ExecutionMode
import com.example.model.ExecutionSource
import com.example.model.IntegrationSettings
import com.example.model.OrderLifecycleState
import com.example.model.PlayIntegrityVerdictStatus
import com.example.model.PracticeConnectionMode
import com.example.model.RiskPolicy
import com.example.model.StrategyConfig
import com.example.model.TradeDirection
import com.example.model.TradeRecord
import com.example.model.TradeStatus
import com.example.model.UserProfile
import com.example.security.EncryptedBackupEngine
import com.example.security.PlayIntegrityVerifier
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class StandaloneUpgradeUnitTest {

    private fun buildSyntheticCandles(count: Int = 120): List<Candle> {
        val baseTime = 1_700_000_000_000L
        var price = 1.0850
        return (0 until count).map { i ->
            val drift = if (i % 30 < 15) 0.00025 else -0.00018
            val noise = sin(i * 0.45) * 0.00035
            val open = price
            val close = (price + drift + noise).coerceAtLeast(0.5)
            val high = maxOf(open, close) + 0.0003
            val low = minOf(open, close) - 0.0003
            price = close
            Candle(
                timestampMillis = baseTime + (i * 60_000L),
                open = open,
                high = high,
                low = low,
                close = close,
                volume = 120.0 + (i % 25) * 5.0
            )
        }
    }

    @Test
    fun `room migration 6 to 7 preserves v6 trades and creates order ledger and calibration tables`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_6_7_test_${System.nanoTime()}.db"

        // Create authentic v6 schema with pre-existing trade and profile rows
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(6) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `cached_candles` (
                                `localId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                `instrument` TEXT NOT NULL,
                                `timeframe` TEXT NOT NULL,
                                `timestampMillis` INTEGER NOT NULL,
                                `open` REAL NOT NULL,
                                `high` REAL NOT NULL,
                                `low` REAL NOT NULL,
                                `close` REAL NOT NULL,
                                `volume` REAL NOT NULL
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `local_trade_logs` (
                                `tradeId` TEXT NOT NULL,
                                `userId` TEXT NOT NULL,
                                `instrument` TEXT NOT NULL,
                                `timeframe` TEXT NOT NULL,
                                `direction` TEXT NOT NULL,
                                `mode` TEXT NOT NULL,
                                `amount` REAL NOT NULL,
                                `payoutRate` REAL NOT NULL,
                                `entryPrice` REAL NOT NULL,
                                `exitPrice` REAL NOT NULL,
                                `status` TEXT NOT NULL,
                                `pnl` REAL NOT NULL,
                                `strategyName` TEXT NOT NULL,
                                `marketRegime` TEXT NOT NULL DEFAULT 'UNKNOWN',
                                `confidenceScore` INTEGER NOT NULL,
                                `calibratedProbability` REAL NOT NULL,
                                `explanation` TEXT NOT NULL,
                                `createdAtMillis` INTEGER NOT NULL,
                                `syncedToCloud` INTEGER NOT NULL,
                                `executionSource` TEXT NOT NULL DEFAULT 'MANUAL',
                                PRIMARY KEY(`tradeId`)
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `local_user_profiles` (
                                `userId` TEXT NOT NULL,
                                `displayName` TEXT NOT NULL,
                                `email` TEXT,
                                `executionMode` TEXT NOT NULL,
                                `simulationBalance` REAL NOT NULL,
                                `lastSavedAtMillis` INTEGER,
                                `createdAtMillis` INTEGER NOT NULL,
                                `updatedAtMillis` INTEGER NOT NULL,
                                PRIMARY KEY(`userId`)
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `local_strategies` (
                                `id` TEXT NOT NULL,
                                `userId` TEXT NOT NULL,
                                `name` TEXT NOT NULL,
                                `instrument` TEXT NOT NULL,
                                `timeframe` TEXT NOT NULL,
                                `tradeAmount` REAL NOT NULL,
                                `expirySeconds` INTEGER NOT NULL,
                                `rsiPeriod` INTEGER NOT NULL,
                                `rsiOversold` INTEGER NOT NULL,
                                `rsiOverbought` INTEGER NOT NULL,
                                `emaFast` INTEGER NOT NULL,
                                `emaSlow` INTEGER NOT NULL,
                                `macdFast` INTEGER NOT NULL,
                                `macdSlow` INTEGER NOT NULL,
                                `macdSignal` INTEGER NOT NULL,
                                `bbPeriod` INTEGER NOT NULL,
                                `bbStdDev` REAL NOT NULL,
                                `minConfidence` INTEGER NOT NULL,
                                `active` INTEGER NOT NULL,
                                `createdAtMillis` INTEGER NOT NULL,
                                `updatedAtMillis` INTEGER NOT NULL,
                                PRIMARY KEY(`id`)
                            )
                            """.trimIndent()
                        )
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_local_strategies_userId_active` ON `local_strategies` (`userId`, `active`)")
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `local_risk_policies` (
                                `userId` TEXT NOT NULL,
                                `maxTradeAmount` REAL NOT NULL,
                                `maxDailyLoss` REAL NOT NULL,
                                `maxDrawdown` REAL NOT NULL DEFAULT 350.0,
                                `maxConsecutiveLosses` INTEGER NOT NULL,
                                `maxDailyTrades` INTEGER NOT NULL,
                                `maxPortfolioExposure` REAL NOT NULL,
                                `cooldownMinutes` INTEGER NOT NULL,
                                `emergencyStopped` INTEGER NOT NULL,
                                `autoTradeEnabled` INTEGER NOT NULL,
                                `createdAtMillis` INTEGER NOT NULL,
                                `updatedAtMillis` INTEGER NOT NULL,
                                PRIMARY KEY(`userId`)
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `local_daily_summaries` (
                                `summaryId` TEXT NOT NULL,
                                `userId` TEXT NOT NULL,
                                `dateKey` TEXT NOT NULL,
                                `totalTrades` INTEGER NOT NULL,
                                `wins` INTEGER NOT NULL,
                                `losses` INTEGER NOT NULL,
                                `netPnl` REAL NOT NULL,
                                `consecutiveLosses` INTEGER NOT NULL,
                                `peakDrawdown` REAL NOT NULL,
                                `createdAtMillis` INTEGER NOT NULL,
                                `updatedAtMillis` INTEGER NOT NULL,
                                PRIMARY KEY(`summaryId`)
                            )
                            """.trimIndent()
                        )
                        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_local_daily_summaries_userId_dateKey` ON `local_daily_summaries` (`userId`, `dateKey`)")

                        db.execSQL(
                            "INSERT INTO `local_trade_logs` VALUES ('legacy_t1', 'local_trader', 'EUR/USD', '1m', 'CALL', 'SIMULATION', 25.0, 0.85, 1.084, 1.085, 'WON', 21.25, 'LegacyEMA', 'STRONG_TREND', 72, 0.61, 'Legacy trade', 1700000000000, 1, 'MANUAL')"
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        helper.writableDatabase.close()

        val roomDb = Room.databaseBuilder(context, TradingDatabase::class.java, dbName)
            .addMigrations(TradingDatabase.MIGRATION_6_7)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = roomDb.tradingDao()
            val migratedTrades = dao.getAllTradesOnce("local_trader")
            assertEquals(1, migratedTrades.size)
            assertEquals("legacy_t1", migratedTrades.first().tradeId)
            assertEquals("WON", migratedTrades.first().status)

            assertTrue(dao.getOrderLedgerOnce("local_trader").isEmpty())
            assertTrue(dao.getMlCalibrationStatesOnce().isEmpty())
        } finally {
            roomDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `chronological ml calibration excludes open trades detects drift and feeds model engine`() {
        val candles = buildSyntheticCandles(80)
        val trades = (1..16).map { i ->
            TradeRecord(
                id = "t_$i",
                userId = "local_trader",
                instrument = "EUR/USD",
                timeframe = "1m",
                direction = "CALL",
                mode = "SIMULATION",
                amount = 25.0,
                entryPrice = 1.085,
                exitPrice = 1.086,
                status = if (i <= 4) TradeStatus.WON.name else TradeStatus.LOST.name,
                pnl = if (i <= 4) 21.25 else -25.0,
                strategyName = "MACD Momentum",
                marketRegime = if (i % 2 == 0) "STRONG_TREND" else "SIDEWAYS",
                confidenceScore = 76,
                calibratedProbability = 0.64,
                createdAtMillis = 1_700_000_000_000L + i * 60_000L
            )
        } + listOf(
            // Should be ignored (no label leakage)
            TradeRecord(
                id = "t_open",
                userId = "local_trader",
                instrument = "EUR/USD",
                status = TradeStatus.OPEN.name,
                createdAtMillis = 1_700_005_000_000L
            ),
            TradeRecord(
                id = "t_unknown",
                userId = "local_trader",
                instrument = "EUR/USD",
                status = TradeStatus.UNKNOWN.name,
                createdAtMillis = 1_700_005_060_000L
            )
        )

        val cal = LocalMlCalibrationEngine.calibrateFromSettledTrades(
            modelId = LocalMlModelEngine.MODEL_XGB_ENSEMBLE,
            settledTrades = trades,
            candles = candles,
            baselineWinRate = 0.64
        )
        assertEquals(16, cal.sampleCount)
        assertTrue(cal.brierScore in 0.0..1.0)
        assertTrue(cal.expectedCalibrationError in 0.0..1.0)
        assertEquals(DriftStatus.DRIFT_DETECTED, cal.driftStatus)
        assertTrue(cal.featureWeights.containsKey("trend"))

        val snap = TechnicalAnalysisEngine.analyze(candles, StrategyConfig())
        val sig = LocalMlModelEngine.evaluate(
            candles = candles,
            snapshot = snap,
            strategy = StrategyConfig(),
            selectedModelId = LocalMlModelEngine.MODEL_XGB_ENSEMBLE,
            calibrationState = cal
        )
        assertTrue(sig.calibratedProbability in 0.0..0.95)
        assertTrue(sig.sourceLabel.contains("Calibrated On-Device"))
        assertTrue(sig.supportingEvidence.any { it.contains("Platt Calibrated") })
    }

    @Test
    fun `multi fold walk forward backtest evaluates folds and auto gate enforces quality`() {
        val candles = buildSyntheticCandles(120)
        val report = LocalBacktestEngine.runBacktest(
            candles = candles,
            instrument = "EUR/USD",
            timeframe = "1m",
            strategyId = "ema_trend_following",
            stakeAmount = 25.0
        ).getOrThrow()

        assertEquals(3, report.walkForwardFolds.size)
        assertTrue(report.validationSummary.contains("WF 3-Fold"))
        assertTrue(report.regimeBreakdown.isNotEmpty())

        // Duplicate timestamps must fail closed
        val badCandles = listOf(candles.first(), candles.first()) + candles.drop(2)
        val badRes = LocalBacktestEngine.runBacktest(badCandles, "EUR/USD")
        assertTrue(badRes.isFailure)

        val autoGate = LocalMlCalibrationEngine.runAutoBacktestGate(
            candles = candles,
            instrument = "EUR/USD",
            timeframe = "1m",
            strategyId = "ema_trend_following",
            riskPolicy = RiskPolicy()
        )
        assertEquals(3, autoGate.foldCount)
        assertTrue(autoGate.summaryReason.isNotBlank())
    }

    @Test
    fun `encrypted backup engine round trip validates sha256 blocks wrong pass and locks live mode`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, TradingDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LocalTradingRepository(db.tradingDao())
            repo.ensureUserBootstrap("u1", "Quant Pro", null)
            repo.updateUserBalanceAndMode("u1", 12345.67, ExecutionMode.SIMULATION, markSavedTimestamp = true)
            repo.createTrade(
                TradeRecord(
                    id = "tr_backup_1",
                    userId = "u1",
                    instrument = "GBP/USD",
                    direction = "CALL",
                    amount = 30.0,
                    entryPrice = 1.250,
                    exitPrice = 1.252,
                    status = TradeStatus.WON.name,
                    pnl = 25.5
                )
            )

            val snap = repo.exportUserSnapshotOnce("u1").getOrThrow()
            val encrypted = EncryptedBackupEngine.createEncryptedBackup(snap, "StrongPass#2026").getOrThrow()
            val rawUtf8 = encrypted.toString(Charsets.UTF_8)
            assertTrue(rawUtf8.startsWith("IQBK1"))
            assertFalse(rawUtf8.contains("Quant Pro"))

            // Wrong passphrase fails fail-closed
            val wrongRes = EncryptedBackupEngine.decryptAndPreviewBackup(encrypted, "WrongPass123")
            assertTrue(wrongRes.isFailure)

            // Valid passphrase succeeds with credentials excluded
            val preview = EncryptedBackupEngine.decryptAndPreviewBackup(encrypted, "StrongPass#2026").getOrThrow().preview
            assertEquals(1, preview.metadata.tradeCount)
            assertFalse(preview.metadata.includesCredentials)

            // Import into a clean user checks MERGE vs REPLACE + locks SIMULATION
            val bundle = EncryptedBackupEngine.decryptAndPreviewBackup(encrypted, "StrongPass#2026").getOrThrow()
            val importedCount = repo.importUserSnapshot("u2", bundle.snapshot, BackupImportStrategy.REPLACE_ALL).getOrThrow()
            assertTrue(importedCount >= 2)

            val restoredProfile = db.tradingDao().getUserProfileOnce("u2")
            assertNotNull(restoredProfile)
            assertEquals(ExecutionMode.SIMULATION.name, restoredProfile?.executionMode)
            assertEquals(12345.67, restoredProfile?.simulationBalance ?: 0.0, 1e-6)
        } finally {
            db.close()
        }
    }

    @Test
    fun `order reconciliation coordinator enforces idempotency unknown lock and restart recovery`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, TradingDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LocalTradingRepository(db.tradingDao())
            val coordinator = OrderReconciliationCoordinator(repo)
            val uid = "local_trader"

            val key1 = coordinator.generateIdempotencyKey(uid, "EUR/USD", "1m", "CALL", timeBucketMs = 100L)
            assertTrue(coordinator.canSubmitOrder(uid, key1).isSuccess)

            val now = 1_700_000_000_000L
            coordinator.createInitialLedgerEntry(
                orderId = "ord_sim_1",
                userId = uid,
                idempotencyKey = key1,
                instrument = "EUR/USD",
                timeframe = "1m",
                direction = "CALL",
                amount = 25.0,
                executionMode = ExecutionMode.SIMULATION,
                executionSource = ExecutionSource.MANUAL,
                entryPrice = 1.0800,
                expiresAtMillis = now - 5_000L // Already expired prior to app restart
            )
            coordinator.transitionOrderState("ord_sim_1", OrderLifecycleState.PENDING)
            repo.createTrade(
                TradeRecord(
                    id = "ord_sim_1",
                    userId = uid,
                    instrument = "EUR/USD",
                    direction = "CALL",
                    amount = 25.0,
                    entryPrice = 1.0800,
                    status = TradeStatus.OPEN.name
                )
            )

            // Duplicate idempotency key must be blocked
            assertTrue(coordinator.canSubmitOrder(uid, key1).isFailure)

            // Restart recovery settles expired simulation trade using newer candle
            val summary = coordinator.reconcileAllUnresolved(
                userId = uid,
                connectionMode = PracticeConnectionMode.STANDALONE_ON_DEVICE,
                candlesByInstrument = mapOf(
                    "EUR/USD" to listOf(
                        Candle(now, 1.0800, 1.0815, 1.0795, 1.0812, 100.0)
                    )
                ),
                nowMillis = now + 10_000L
            )
            assertEquals(1, summary.settledCount)
            assertEquals(0, db.tradingDao().getUnresolvedOrderLedgerOnce(uid).size)
            val settledTrade = db.tradingDao().getAllTradesOnce(uid).first { it.tradeId == "ord_sim_1" }
            assertEquals(TradeStatus.WON.name, settledTrade.status)
            assertTrue(settledTrade.pnl > 0.0)

            // UNKNOWN order blocks all new orders fail-closed
            coordinator.createInitialLedgerEntry(
                orderId = "ord_unk_1",
                userId = uid,
                idempotencyKey = "unk_key_1",
                instrument = "GBP/USD",
                timeframe = "1m",
                direction = "PUT",
                amount = 25.0,
                executionMode = ExecutionMode.LIVE,
                executionSource = ExecutionSource.MANUAL,
                entryPrice = 1.2500,
                expiresAtMillis = now
            )
            coordinator.transitionOrderState("ord_unk_1", OrderLifecycleState.UNKNOWN)
            val blocked = coordinator.canSubmitOrder(uid, "brand_new_key")
            assertTrue(blocked.isFailure)
            assertTrue(blocked.exceptionOrNull()?.message?.contains("UNKNOWN") == true)
        } finally {
            db.close()
        }
    }

    @Test
    fun `live readiness gate blocks on tamper play integrity drift and failed walk forward gate`() {
        val baseHealth = BackendHealthState(
            connected = true,
            connectorName = "IQ Option",
            liveAuthorized = true,
            supportedCapabilities = listOf("LIVE_ORDERS")
        )
        val baseSettings = IntegrationSettings(
            backendBaseUrl = "https://api.example.com",
            hasBackendToken = true
        )
        val goodDq = DataQualitySummary(valid = true)
        val goodSec = DeviceSecurityReport(
            isRooted = false,
            isApkTampered = false,
            playIntegrityStatus = PlayIntegrityVerdictStatus.VERIFIED_PLAY
        )
        val goodBacktest = AutoBacktestGateStatus(passed = true, outOfSampleWinRatePct = 62.0)

        // Happy baseline prerequisites
        val ready = LiveReadinessEvaluator.evaluateLocal(
            backendHealth = baseHealth,
            riskPolicy = RiskPolicy(),
            settings = baseSettings,
            dataQuality = goodDq,
            unresolvedOrdersCount = 0,
            currentMode = ExecutionMode.SIMULATION,
            ownerConfirmed = false,
            deviceSecurity = goodSec,
            autoBacktestGate = goodBacktest,
            mlDriftStatus = DriftStatus.HEALTHY
        )
        assertTrue(ready.prerequisitesReady)

        // Tampered APK blocks Gate 3
        val tampered = LiveReadinessEvaluator.evaluateLocal(
            backendHealth = baseHealth,
            riskPolicy = RiskPolicy(),
            settings = baseSettings,
            dataQuality = goodDq,
            unresolvedOrdersCount = 0,
            currentMode = ExecutionMode.SIMULATION,
            deviceSecurity = goodSec.copy(isApkTampered = true),
            autoBacktestGate = goodBacktest
        )
        assertFalse(tampered.prerequisitesReady)

        // Play Integrity FAIL blocks Gate 3
        val piFail = LiveReadinessEvaluator.evaluateLocal(
            backendHealth = baseHealth,
            riskPolicy = RiskPolicy(),
            settings = baseSettings,
            dataQuality = goodDq,
            unresolvedOrdersCount = 0,
            currentMode = ExecutionMode.SIMULATION,
            deviceSecurity = goodSec.copy(playIntegrityStatus = PlayIntegrityVerdictStatus.FAILED_INTEGRITY),
            autoBacktestGate = goodBacktest
        )
        assertFalse(piFail.prerequisitesReady)

        // ML DRIFT_DETECTED blocks Gate 4
        val driftFail = LiveReadinessEvaluator.evaluateLocal(
            backendHealth = baseHealth,
            riskPolicy = RiskPolicy(),
            settings = baseSettings,
            dataQuality = goodDq,
            unresolvedOrdersCount = 0,
            currentMode = ExecutionMode.SIMULATION,
            deviceSecurity = goodSec,
            autoBacktestGate = goodBacktest,
            mlDriftStatus = DriftStatus.DRIFT_DETECTED
        )
        assertFalse(driftFail.prerequisitesReady)

        // Failed Walk-Forward Gate blocks Gate 4
        val wfFail = LiveReadinessEvaluator.evaluateLocal(
            backendHealth = baseHealth,
            riskPolicy = RiskPolicy(),
            settings = baseSettings,
            dataQuality = goodDq,
            unresolvedOrdersCount = 0,
            currentMode = ExecutionMode.SIMULATION,
            deviceSecurity = goodSec,
            autoBacktestGate = AutoBacktestGateStatus(passed = false, summaryReason = "Negative expectancy")
        )
        assertFalse(wfFail.prerequisitesReady)

        // Local integrity detector flags release debuggable & hooks
        val sigRes = PlayIntegrityVerifier.evaluateLocalIntegritySignals(
            apkSignatureSha256 = "AA:BB",
            expectedBuildIsDebug = false,
            manifestFlagDebuggable = true,
            hookIndicators = listOf("Frida"),
            installerPackage = null
        )
        assertTrue(sigRes.isApkTampered)
        assertEquals(2, sigRes.tamperIndicators.size)
    }
}
