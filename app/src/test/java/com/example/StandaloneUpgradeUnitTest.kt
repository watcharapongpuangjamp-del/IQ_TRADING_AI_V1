package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.LocalDailySummaryEntity
import com.example.data.local.LocalOrderLedgerEntity
import com.example.data.local.LocalTradeCacheEntity
import com.example.data.local.TradingDatabase
import com.example.data.repository.LocalTradingRepository
import com.example.data.remote.InitializationSnapshot
import com.example.data.remote.IqOptionAuthOutcome
import com.example.data.remote.IqOptionDirectClient
import com.example.data.remote.IqOptionProtocolCodec
import com.example.data.remote.TradableActiveCandidate
import com.example.engine.BacktestCsvExporter
import com.example.engine.LiveReadinessEvaluator
import com.example.engine.LocalBacktestEngine
import com.example.engine.LocalMlCalibrationEngine
import com.example.engine.LocalMlModelEngine
import com.example.engine.LocalStrategySelectorEngine
import com.example.engine.OrderReconciliationCoordinator
import com.example.engine.PracticeAutoTradeGuard
import com.example.engine.TechnicalAnalysisEngine
import com.example.model.AutoBacktestGateStatus
import com.example.model.AutoTradeGuardStatus
import com.example.model.BackendHealthState
import com.example.model.BacktestReport
import com.example.model.BacktestTradeSample
import com.example.model.BackupImportStrategy
import com.example.model.Candle
import com.example.model.CustomBacktestStrategySpec
import com.example.model.CustomIndicatorRule
import com.example.model.CustomRuleCombinator
import com.example.model.DataQualitySummary
import com.example.model.DeviceSecurityReport
import com.example.model.DriftStatus
import com.example.model.ExecutionMode
import com.example.model.ExecutionSource
import com.example.model.IntegrationSettings
import com.example.model.MarketRegime
import com.example.model.OrderLifecycleState
import com.example.model.PerformanceBreakdownRow
import com.example.model.PlayIntegrityVerdictStatus
import com.example.model.PracticeConnectionMode
import com.example.model.RiskPolicy
import com.example.model.RuntimeLogEntry
import com.example.model.RuntimeMonitorSnapshot
import com.example.model.SignalAnalysis
import com.example.model.StrategyConfig
import com.example.model.TradeDirection
import com.example.model.TradeRecord
import com.example.model.TradeStatus
import com.example.model.UserProfile
import com.example.model.WalkForwardFoldResult
import com.example.security.EncryptedBackupEngine
import com.example.security.PlayIntegrityVerifier
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    @Test
    fun `custom technical strategy backtesting evaluates custom rules and outputs win rate profit factor and max drawdown`() {
        val candles = buildSyntheticCandles(200)
        val customConfig = StrategyConfig(
            id = "custom_ema_rsi_1",
            name = "My Custom EMA+RSI+MACD",
            instrument = "EUR/USD-OTC",
            timeframe = "1m",
            tradeAmount = 25.0,
            emaFast = 7,
            emaSlow = 21,
            rsiPeriod = 14,
            rsiOversold = 32,
            rsiOverbought = 68,
            bbPeriod = 20,
            bbStdDev = 2.0,
            minConfidence = 62
        )
        val majoritySpec = CustomBacktestStrategySpec(
            strategyConfig = customConfig,
            enabledRules = setOf(
                CustomIndicatorRule.EMA_CROSS_TREND,
                CustomIndicatorRule.RSI_ZONE,
                CustomIndicatorRule.MACD_MOMENTUM,
                CustomIndicatorRule.STOCHASTIC_CROSS
            ),
            combinator = CustomRuleCombinator.MAJORITY_VOTE,
            expiryBars = 2,
            payoutRate = 0.85
        )

        val report = LocalBacktestEngine.runCustomStrategyBacktest(
            candles = candles,
            instrument = "EUR/USD-OTC",
            timeframe = "1m",
            customSpec = majoritySpec,
            stakeAmount = 25.0,
            dataSourceLabel = "IQ Option Historical WS"
        ).getOrThrow()

        assertEquals(LocalBacktestEngine.CUSTOM_STRATEGY_ID, report.strategyId)
        assertEquals("My Custom EMA+RSI+MACD", report.strategyName)
        assertEquals(200, report.barsEvaluated)
        assertTrue(report.totalTrades > 0)
        assertTrue(report.winRatePct in 0.0..100.0)
        assertTrue(report.profitFactor >= 0.0)
        assertTrue(report.maxDrawdown >= 0.0)
        assertTrue(report.maxDrawdownPct >= 0.0)
        assertTrue(report.dataSourceSummary.contains("IQ Option Historical WS"))
        assertTrue(report.testedParametersSummary.contains("EMA 7/21"))
        assertTrue(report.testedParametersSummary.contains("Expiry 2 bar"))

        // Signal confidence combinator should also run cleanly without look-ahead
        val signalConfReport = LocalBacktestEngine.runCustomStrategyBacktest(
            candles = candles,
            instrument = "EUR/USD-OTC",
            timeframe = "1m",
            customSpec = majoritySpec.copy(
                combinator = CustomRuleCombinator.SIGNAL_ENGINE_CONFIDENCE,
                expiryBars = 1
            ),
            stakeAmount = 25.0
        ).getOrThrow()
        assertEquals(200, signalConfReport.barsEvaluated)
        assertTrue(signalConfReport.testedParametersSummary.contains("Signal Engine Confidence"))

        // Verify exact P&L, payout math, and initial capital ROI computation
        val payoutReport = LocalBacktestEngine.runBacktest(
            candles = candles,
            instrument = "EUR/USD-OTC",
            timeframe = "1m",
            strategyId = "ema_trend_following",
            stakeAmount = 20.0,
            payoutRate = 0.87,
            expiryBars = 1,
            initialCapital = 1000.0,
            dataSourceLabel = "IQ Option Historical WS"
        ).getOrThrow()
        assertEquals(1000.0, payoutReport.initialCapital, 1e-6)
        assertEquals(payoutReport.wins + payoutReport.losses, payoutReport.totalTrades)
        assertEquals(payoutReport.wins * 17.4, payoutReport.grossProfit, 0.05)
        assertEquals(payoutReport.losses * 20.0, payoutReport.grossLoss, 0.05)
        assertEquals(payoutReport.grossProfit - payoutReport.grossLoss, payoutReport.netPnl, 0.05)
        if (payoutReport.totalTrades > 0) {
            assertEquals((payoutReport.wins.toDouble() / payoutReport.totalTrades) * 100.0, payoutReport.winRatePct, 0.05)
        }
        assertEquals((payoutReport.netPnl / 1000.0) * 100.0, payoutReport.returnOnCapitalPct, 0.05)
    }

    @Test
    fun `historical candle cache merges deduplicates by timestamp and iq client rejects offline fetch`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, TradingDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LocalTradingRepository(db.tradingDao())
            val batch1 = buildSyntheticCandles(60)
            val batch2 = buildSyntheticCandles(90).drop(40) // 20 overlapping timestamps + 30 newer bars

            repo.cacheCandles("EUR/USD", "1m", batch1)
            repo.cacheCandles("EUR/USD", "1m", batch2)
            repo.cacheCandles("GBP/USD", "5m", batch1.take(20))

            val eurCached = repo.getCachedCandlesOnce("EUR/USD", "1m", 500)
            assertEquals(90, eurCached.size)
            assertTrue(eurCached.zipWithNext().all { (a, b) -> a.timestampMillis < b.timestampMillis })

            val gbpCached = repo.getCachedCandlesOnce("GBP/USD", "5m", 500)
            assertEquals(20, gbpCached.size)

            // Disconnected IQ Option client must fail cleanly instead of returning fake broker history
            val iqClient = IqOptionDirectClient()
            val offlineResult = iqClient.fetchHistoricalCandles("EUR/USD", 60, 240)
            assertTrue(offlineResult.isFailure)
        } finally {
            db.close()
        }
    }

    @Test
    fun `iq option multi channel settlement codec parses turbo history get options and wrapped binary responses`() {
        val codec = IqOptionProtocolCodec

        // 1. Wrapped binary-options.get-option without repeating id inside result
        val wrappedNoId = JSONObject(
            """{"isSuccessful":true,"result":{"status":"closed","win":"win","amount":20.0,"win_amount":37.0,"value":1.0840,"close_value":1.0848}}"""
        )
        val parsedWrapped = codec.parseOptionSettlement(
            msg = wrappedNoId,
            fallbackStake = 20.0,
            fallbackEntryPrice = 1.0840,
            fallbackOptionId = "7712345"
        )
        assertNotNull(parsedWrapped)
        assertEquals("7712345", parsedWrapped?.optionId)
        assertTrue(parsedWrapped?.won == true)
        assertEquals(17.0, parsedWrapped?.pnl ?: 0.0, 1e-6)
        assertEquals(1.0848, parsedWrapped?.exitPrice ?: 0.0, 1e-6)

        // 2. portfolio.get-history-positions turbo-option with raw_event win/loss details
        val turboHistoryPos = JSONObject(
            """
            {
              "id": "pos_9001",
              "external_id": 888999111,
              "instrument_type": "turbo-option",
              "status": "closed",
              "invest": 25.0,
              "open_quote": 1.0910,
              "close_quote": 1.0902,
              "raw_event": {
                "option_id": 888999111,
                "win": "loose",
                "amount": 25.0,
                "win_amount": 0.0,
                "is_closed": true
              }
            }
            """.trimIndent()
        )
        assertTrue(codec.positionMatchesOptionId(turboHistoryPos, "888999111"))
        val turboLoss = codec.parsePositionSettlement("888999111", turboHistoryPos, 25.0, 1.0910)
        assertNotNull(turboLoss)
        assertFalse(turboLoss?.won == true)
        assertEquals(-25.0, turboLoss?.pnl ?: 0.0, 1e-6)
        assertEquals(1.0902, turboLoss?.exitPrice ?: 0.0, 1e-6)

        // 3. Incomplete position missing PnL / win fields must return null (never default to 0.0 WIN)
        val incompleteClosed = JSONObject("""{"id":"p_x","status":"closed","invest":25.0}""")
        assertNull(codec.parsePositionSettlement("p_x", incompleteClosed, 25.0, 1.0))

        // 4. get-options closed_options payload
        val getOptsMsg = JSONObject(
            """{"result":{"closed_options":[{"option_id":555001,"is_closed":true,"win":"win","amount":10.0,"win_amount":18.5,"value":1.2010,"close_value":1.2020}]}}"""
        )
        val fromGetOpts = codec.parseGetOptionsSettlement(getOptsMsg, "555001", 10.0, 1.2010)
        assertNotNull(fromGetOpts)
        assertTrue(fromGetOpts?.won == true)
        assertEquals(8.5, fromGetOpts?.pnl ?: 0.0, 1e-6)
    }

    @Test
    fun `iq option direct websocket falls back to portfolio history positions when get option rejects and settles auto trade guard`() = runBlocking {
        // Real local HTTP + RFC-6455 WebSocket server simulating IQ Option auth + WS fallback
        val httpServer = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        httpServer.createContext("/api/v2/login") { ex ->
            val resp = """{"code":"success","data":{"ssid":"ws_ssid_e2e_test"}}""".toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }
        httpServer.start()

        val wsServerSocket = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        val observedPositionSub = java.util.concurrent.atomic.AtomicBoolean(false)
        val wsThread = kotlin.concurrent.thread(isDaemon = true) {
            runCatching {
                wsServerSocket.accept().use { sock ->
                    val input = java.io.BufferedInputStream(sock.getInputStream())
                    val output = sock.getOutputStream()
                    // Read HTTP upgrade headers
                    val headerBuf = StringBuilder()
                    val readerBytes = java.io.ByteArrayOutputStream()
                    while (true) {
                        val b = input.read()
                        if (b == -1) return@use
                        readerBytes.write(b)
                        val str = readerBytes.toString("UTF-8")
                        if (str.endsWith("\r\n\r\n")) {
                            headerBuf.append(str)
                            break
                        }
                    }
                    val wsKey = headerBuf.toString().lines()
                        .firstOrNull { it.startsWith("Sec-WebSocket-Key:", ignoreCase = true) }
                        ?.substringAfter(":")?.trim().orEmpty()
                    val digest = java.security.MessageDigest.getInstance("SHA-1")
                        .digest((wsKey + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.UTF_8))
                    val accept = java.util.Base64.getEncoder().encodeToString(digest)
                    val upgradeResp = "HTTP/1.1 101 Switching Protocols\r\n" +
                        "Upgrade: websocket\r\nConnection: Upgrade\r\n" +
                        "Sec-WebSocket-Accept: $accept\r\n\r\n"
                    output.write(upgradeResp.toByteArray(Charsets.US_ASCII))
                    output.flush()

                    fun sendWsText(text: String) {
                        val bytes = text.toByteArray(Charsets.UTF_8)
                        val header = java.io.ByteArrayOutputStream()
                        header.write(0x81)
                        when {
                            bytes.size < 126 -> header.write(bytes.size)
                            else -> {
                                header.write(126)
                                header.write((bytes.size shr 8) and 0xFF)
                                header.write(bytes.size and 0xFF)
                            }
                        }
                        synchronized(output) {
                            output.write(header.toByteArray())
                            output.write(bytes)
                            output.flush()
                        }
                    }

                    fun readWsText(): String? {
                        val b1 = input.read()
                        if (b1 == -1) return null
                        val opcode = b1 and 0x0F
                        if (opcode == 0x8) return null
                        val b2 = input.read()
                        if (b2 == -1) return null
                        val masked = (b2 and 0x80) != 0
                        var len = b2 and 0x7F
                        if (len == 126) {
                            len = ((input.read() shl 8) or input.read())
                        } else if (len == 127) {
                            var l = 0L
                            repeat(8) { l = (l shl 8) or input.read().toLong() }
                            len = l.toInt()
                        }
                        val mask = if (masked) ByteArray(4).also {
                            var read = 0
                            while (read < 4) read += input.read(it, read, 4 - read)
                        } else null
                        val payload = ByteArray(len)
                        var read = 0
                        while (read < len) {
                            val r = input.read(payload, read, len - read)
                            if (r == -1) return null
                            read += r
                        }
                        if (mask != null) {
                            for (i in payload.indices) {
                                payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
                            }
                        }
                        return String(payload, Charsets.UTF_8)
                    }

                    while (true) {
                        val txt = readWsText() ?: break
                        val req = JSONObject(txt)
                        val name = req.optString("name", "")
                        val reqId = req.optString("request_id", "")
                        when (name) {
                            "ssid" -> sendWsText("""{"name":"ssid","request_id":"$reqId","msg":true}""")
                            "subscribeMessage" -> {
                                val subName = req.optJSONObject("msg")?.optString("name", "")
                                if (subName == "portfolio.position-changed") {
                                    observedPositionSub.set(true)
                                }
                            }
                            "sendMessage" -> {
                                val msgObj = req.optJSONObject("msg")
                                val innerName = msgObj?.optString("name", "")
                                when (innerName) {
                                    "internal-billing.get-balances" -> {
                                        sendWsText("""{"name":"balances","request_id":"$reqId","msg":[{"id":44444,"type":4,"amount":9500.0,"currency":"USD"}]}""")
                                    }
                                    "core.get-profile" -> {
                                        sendWsText("""{"name":"profile","request_id":"$reqId","msg":{"result":{"id":99001,"balances":[{"id":44444,"type":4,"amount":9500.0,"currency":"USD"}]}}}""")
                                    }
                                    "get-initialization-data" -> {
                                        sendWsText("""{"name":"initialization-data","request_id":"$reqId","msg":{"turbo":{"actives":{}},"binary":{"actives":{}}}}""")
                                    }
                                    "binary-options.get-option" -> {
                                        // Simulate modern IQ Option failure on legacy get-option RPC
                                        sendWsText("""{"name":"option","request_id":"$reqId","status":4001,"msg":false}""")
                                    }
                                    "portfolio.get-history-positions" -> {
                                        sendWsText(
                                            """
                                            {
                                              "name":"history-positions",
                                              "request_id":"$reqId",
                                              "status":2000,
                                              "msg":{
                                                "positions":[
                                                  {
                                                    "id":"pos_turbo_1",
                                                    "external_id":321654987,
                                                    "instrument_type":"turbo-option",
                                                    "status":"closed",
                                                    "invest":25.0,
                                                    "close_profit":46.25,
                                                    "open_quote":1.0840,
                                                    "close_quote":1.0849,
                                                    "raw_event":{"option_id":321654987,"win":"win","win_amount":46.25,"is_closed":true}
                                                  }
                                                ]
                                              }
                                            }
                                            """.trimIndent()
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        val httpBase = "http://127.0.0.1:${httpServer.address.port}"
        val client = IqOptionDirectClient(
            loginUrl = "$httpBase/api/v2/login",
            verify2faUrl = "$httpBase/api/v2/verify/2fa",
            wsUrl = "ws://127.0.0.1:${wsServerSocket.localPort}/echo/websocket"
        )
        try {
            val outcome = client.signInAndConnect("trader@iqoption.com", "pw123456")
            assertTrue(outcome is IqOptionAuthOutcome.Success)
            assertEquals(99001L, client.iqUserId)
            assertTrue("Expected portfolio.position-changed subscription on handshake", observedPositionSub.get())

            // Even when binary-options.get-option fails (status=4001), fallback to portfolio.get-history-positions resolves Turbo result!
            val settled = client.queryPersistedOrderSettlement("321654987", stake = 25.0, fallbackEntryPrice = 1.0840).getOrThrow()
            assertNotNull(settled)
            assertTrue(settled?.won == true)
            assertEquals(21.25, settled?.pnl ?: 0.0, 1e-6)
            assertEquals(1.0849, settled?.exitPrice ?: 0.0, 1e-6)
        } finally {
            client.disconnect()
            runCatching { wsServerSocket.close() }
            runCatching { wsThread.join(1000L) }
            httpServer.stop(0)
        }
    }

    @Test
    fun `stale ledger cleanup and settlement unblock practice auto trade guard cleanly`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, TradingDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LocalTradingRepository(db.tradingDao())
            val coordinator = OrderReconciliationCoordinator(repo)
            val uid = "local_trader"
            val oldTs = 1_700_000_000_000L

            coordinator.createInitialLedgerEntry(
                orderId = "iq_stale_999",
                userId = uid,
                idempotencyKey = "idem_stale_999",
                instrument = "EUR/USD",
                timeframe = "1m",
                direction = "CALL",
                amount = 25.0,
                executionMode = ExecutionMode.SIMULATION,
                executionSource = ExecutionSource.MANUAL,
                entryPrice = 1.0850,
                expiresAtMillis = oldTs + 60_000L
            )
            coordinator.transitionOrderState("iq_stale_999", OrderLifecycleState.UNKNOWN, brokerOrderId = "999")
            repo.createTrade(
                TradeRecord(
                    id = "iq_stale_999",
                    userId = uid,
                    instrument = "EUR/USD",
                    direction = "CALL",
                    amount = 25.0,
                    entryPrice = 1.0850,
                    status = TradeStatus.OPEN.name,
                    createdAtMillis = oldTs
                )
            )

            // Blocked while unresolved UNKNOWN entry exists
            assertTrue(coordinator.canSubmitOrder(uid, "fresh_key_1").isFailure)

            val cleared = repo.cancelStaleOpenTrades(
                userId = uid,
                activeTradeIds = emptySet(),
                staleBeforeMillis = oldTs + 3_600_000L
            ).getOrThrow()
            assertEquals(1, cleared)
            assertEquals(0, repo.getUnresolvedOrderLedgerOnce(uid).size)
            assertTrue(coordinator.canSubmitOrder(uid, "fresh_key_1").isSuccess)

            // PracticeAutoTradeGuard must unlock once unresolvedOrdersCount & activeOpenTradesCount reach 0,
            // scaling stake 0.5x defensively when short-window backtest gate has not passed yet.
            val signal = SignalAnalysis(
                instrument = "EUR/USD",
                timeframe = "1m",
                direction = TradeDirection.CALL,
                calibratedProbability = 0.65,
                confidenceScore = 78,
                supportingEvidence = listOf("EMA cross"),
                contradictingEvidence = emptyList(),
                regime = MarketRegime.STRONG_TREND,
                riskAssessment = "OK",
                explanation = "Ready",
                expiresAtMillis = System.currentTimeMillis() + 60_000L
            )
            val blockedByUnresolved = PracticeAutoTradeGuard.evaluate(
                isAuthenticated = true,
                executionMode = ExecutionMode.SIMULATION,
                riskPolicy = RiskPolicy(autoTradeEnabled = true, maxTradeAmount = 50.0),
                todaySummary = null,
                openExposure = 0.0,
                activeOpenTradesCount = 0,
                unresolvedOrdersCount = 1,
                replayActive = false,
                isOrderInFlight = false,
                dataQuality = DataQualitySummary(valid = true, candleCount = 120),
                strategy = StrategyConfig(tradeAmount = 20.0, minConfidence = 60),
                selectedModule = null,
                signal = signal,
                mtfReport = null,
                lastLossTimestampMillis = null,
                lastAutoOrderAtMillis = 0L
            )
            assertFalse(blockedByUnresolved.shouldExecute)
            assertEquals(AutoTradeGuardStatus.COOLDOWN, blockedByUnresolved.guardState.status)

            val unblockedDefensive = PracticeAutoTradeGuard.evaluate(
                isAuthenticated = true,
                executionMode = ExecutionMode.SIMULATION,
                riskPolicy = RiskPolicy(autoTradeEnabled = true, maxTradeAmount = 50.0),
                todaySummary = null,
                openExposure = 0.0,
                activeOpenTradesCount = 0,
                unresolvedOrdersCount = 0,
                replayActive = false,
                isOrderInFlight = false,
                dataQuality = DataQualitySummary(valid = true, candleCount = 120),
                strategy = StrategyConfig(tradeAmount = 20.0, minConfidence = 60),
                selectedModule = null,
                signal = signal,
                mtfReport = null,
                lastLossTimestampMillis = null,
                lastAutoOrderAtMillis = 0L,
                backtestGateStatus = AutoBacktestGateStatus(passed = false, summaryReason = "Short window PF < 1.02")
            )
            assertTrue(unblockedDefensive.shouldExecute)
            assertEquals(AutoTradeGuardStatus.ARMED, unblockedDefensive.guardState.status)
            assertEquals(10.0, unblockedDefensive.guardState.recommendedStake, 1e-6)
        } finally {
            db.close()
        }
    }

    @Test
    fun `practice mode allows submission despite UNKNOWN orders and settles overdue orders via candle fallback`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, TradingDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LocalTradingRepository(db.tradingDao())
            val coordinator = OrderReconciliationCoordinator(repo)
            val uid = "local_trader"
            val oldTs = 1_700_000_000_000L

            // Simulate legacy stuck UNKNOWN order with expiresAtMillis == 0L
            coordinator.createInitialLedgerEntry(
                orderId = "iq_14525",
                userId = uid,
                idempotencyKey = "idem_14525",
                instrument = "EUR/USD-OTC (Digital #1)",
                timeframe = "1m",
                direction = "CALL",
                amount = 25.0,
                executionMode = ExecutionMode.SIMULATION,
                executionSource = ExecutionSource.MANUAL,
                entryPrice = 1.0840,
                expiresAtMillis = 0L
            )
            coordinator.transitionOrderState("iq_14525", OrderLifecycleState.UNKNOWN, brokerOrderId = "14525")
            repo.createTrade(
                TradeRecord(
                    id = "iq_14525",
                    userId = uid,
                    instrument = "EUR/USD-OTC (Digital #1)",
                    direction = "CALL",
                    amount = 25.0,
                    entryPrice = 1.0840,
                    status = TradeStatus.OPEN.name,
                    createdAtMillis = oldTs
                )
            )

            // Practice mode unlocks submission despite UNKNOWN ledger entry; strict LIVE keeps blocking
            assertTrue(coordinator.canSubmitOrder(uid, "practice_next_1", allowUnknownInPractice = true).isSuccess)
            assertTrue(coordinator.canSubmitOrder(uid, "live_next_1", allowUnknownInPractice = false).isFailure)

            // PracticeAutoTradeGuard stays ARMED even with unresolvedOrdersCount > 0 & DRIFT_DETECTED when allowUnknownAndDriftInPractice = true
            val signal = SignalAnalysis(
                instrument = "EUR/USD-OTC",
                timeframe = "1m",
                direction = TradeDirection.CALL,
                calibratedProbability = 0.70,
                confidenceScore = 80,
                supportingEvidence = listOf("MACD positive"),
                contradictingEvidence = emptyList(),
                regime = MarketRegime.STRONG_TREND,
                riskAssessment = "OK",
                explanation = "Ready",
                expiresAtMillis = System.currentTimeMillis() + 60_000L
            )
            val unlockedGuard = PracticeAutoTradeGuard.evaluate(
                isAuthenticated = true,
                executionMode = ExecutionMode.SIMULATION,
                riskPolicy = RiskPolicy(autoTradeEnabled = true, maxTradeAmount = 50.0),
                todaySummary = null,
                openExposure = 0.0,
                activeOpenTradesCount = 0,
                unresolvedOrdersCount = 4,
                replayActive = false,
                isOrderInFlight = false,
                dataQuality = DataQualitySummary(valid = true, candleCount = 120),
                strategy = StrategyConfig(tradeAmount = 25.0, minConfidence = 60),
                selectedModule = null,
                signal = signal,
                mtfReport = null,
                lastLossTimestampMillis = null,
                lastAutoOrderAtMillis = 0L,
                mlDriftStatus = DriftStatus.DRIFT_DETECTED,
                allowUnknownAndDriftInPractice = true
            )
            assertTrue(unlockedGuard.shouldExecute)
            assertEquals(AutoTradeGuardStatus.ARMED, unlockedGuard.guardState.status)
            assertEquals(12.5, unlockedGuard.guardState.recommendedStake, 1e-6)

            // Reconcile overdue IQ Option order using verified candles even if broker RPC is unreachable
            val candlesMap = mapOf(
                "EUR/USD-OTC" to listOf(
                    Candle(timestampMillis = oldTs + 60_000L, open = 1.0840, high = 1.0852, low = 1.0838, close = 1.0849, volume = 100.0)
                )
            )
            var settledPnl = 0.0
            var settledCountCallback = 0
            val iqClient = IqOptionDirectClient()
            val summary = coordinator.reconcileAllUnresolved(
                userId = uid,
                connectionMode = PracticeConnectionMode.IQ_OPTION_DIRECT,
                iqDirectClient = iqClient,
                candlesByInstrument = candlesMap,
                nowMillis = System.currentTimeMillis() + 90_000L,
                brokerGraceMillis = 20_000L,
                onOrderSettled = { _, _, pnl, won ->
                    if (won) settledPnl += pnl
                    settledCountCallback++
                }
            )
            assertEquals(1, summary.settledCount)
            assertEquals(1, settledCountCallback)
            assertEquals(21.25, settledPnl, 1e-6)
            assertEquals(0, repo.getUnresolvedOrderLedgerOnce(uid).size)
        } finally {
            db.close()
        }
    }

    @Test
    fun `iq option direct client resolves closed turbo option via get-options-v2 fallback`() = runBlocking {
        val httpServer = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        httpServer.createContext("/api/v2/login") { exchange ->
            val body = """{"code":"success","ssid":"mock_ssid_v2"}""".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        httpServer.start()

        val wsServerSocket = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        val wsThread = kotlin.concurrent.thread(start = true) {
            wsServerSocket.accept().use { socket ->
                val input = socket.getInputStream()
                val output = socket.getOutputStream()
                val headerBuilder = StringBuilder()
                while (!headerBuilder.endsWith("\r\n\r\n")) {
                    val b = input.read()
                    if (b == -1) break
                    headerBuilder.append(b.toChar())
                }
                val secKeyLine = headerBuilder.toString().lines().firstOrNull {
                    it.startsWith("Sec-WebSocket-Key:", ignoreCase = true)
                } ?: ""
                val wsKey = secKeyLine.substringAfter(":").trim()
                val accept = java.util.Base64.getEncoder().encodeToString(
                    java.security.MessageDigest.getInstance("SHA-1")
                        .digest((wsKey + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.UTF_8))
                )
                val upgradeResp = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n"
                output.write(upgradeResp.toByteArray(Charsets.US_ASCII))
                output.flush()

                fun sendWsText(msg: String) {
                    val bytes = msg.toByteArray(Charsets.UTF_8)
                    val header = java.io.ByteArrayOutputStream().apply {
                        write(0x81)
                        if (bytes.size <= 125) write(bytes.size)
                        else {
                            write(126)
                            write((bytes.size shr 8) and 0xFF)
                            write(bytes.size and 0xFF)
                        }
                    }
                    synchronized(output) {
                        output.write(header.toByteArray())
                        output.write(bytes)
                        output.flush()
                    }
                }

                fun readWsText(): String? {
                    val b1 = input.read()
                    if (b1 == -1 || (b1 and 0x0F) == 0x8) return null
                    val b2 = input.read()
                    if (b2 == -1) return null
                    val masked = (b2 and 0x80) != 0
                    var len = b2 and 0x7F
                    if (len == 126) len = (input.read() shl 8) or input.read()
                    val mask = if (masked) ByteArray(4).also {
                        var r = 0
                        while (r < 4) r += input.read(it, r, 4 - r)
                    } else null
                    val payload = ByteArray(len)
                    var read = 0
                    while (read < len) {
                        val r = input.read(payload, read, len - read)
                        if (r == -1) return null
                        read += r
                    }
                    if (mask != null) {
                        for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
                    }
                    return String(payload, Charsets.UTF_8)
                }

                while (true) {
                    val txt = readWsText() ?: break
                    val req = JSONObject(txt)
                    val name = req.optString("name", "")
                    val reqId = req.optString("request_id", "")
                    when (name) {
                        "ssid" -> sendWsText("""{"name":"ssid","request_id":"$reqId","msg":true}""")
                        "sendMessage" -> {
                            val inner = req.optJSONObject("msg")?.optString("name", "")
                            when (inner) {
                                "internal-billing.get-balances" ->
                                    sendWsText("""{"name":"balances","request_id":"$reqId","msg":[{"id":44444,"type":4,"amount":9500.0,"currency":"USD"}]}""")
                                "core.get-profile" ->
                                    sendWsText("""{"name":"profile","request_id":"$reqId","msg":{"result":{"id":99001,"balances":[{"id":44444,"type":4,"amount":9500.0,"currency":"USD"}]}}}""")
                                "get-initialization-data" ->
                                    sendWsText("""{"name":"initialization-data","request_id":"$reqId","msg":{"turbo":{"actives":{}},"binary":{"actives":{}}}}""")
                                "binary-options.get-option", "get-option" ->
                                    sendWsText("""{"name":"option","request_id":"$reqId","status":4001,"msg":false}""")
                                "portfolio.get-history-positions" ->
                                    sendWsText("""{"name":"history-positions","request_id":"$reqId","status":2000,"msg":{"positions":[]}}""")
                                "portfolio.get-position" ->
                                    sendWsText("""{"name":"position","request_id":"$reqId","status":4004,"msg":{}}""")
                                "get-options-v2" ->
                                    sendWsText(
                                        """
                                        {
                                          "name":"options-v2",
                                          "request_id":"$reqId",
                                          "status":2000,
                                          "msg":{
                                            "turbo":{
                                              "closed_options":[
                                                {
                                                  "id":555777999,
                                                  "win":"loose",
                                                  "amount":25.0,
                                                  "win_amount":0.0,
                                                  "value":1.0840,
                                                  "exp_value":1.0835,
                                                  "is_closed":true
                                                }
                                              ]
                                            }
                                          }
                                        }
                                        """.trimIndent()
                                    )
                            }
                        }
                    }
                }
            }
        }

        val httpBase = "http://127.0.0.1:${httpServer.address.port}"
        val client = IqOptionDirectClient(
            loginUrl = "$httpBase/api/v2/login",
            verify2faUrl = "$httpBase/api/v2/verify/2fa",
            wsUrl = "ws://127.0.0.1:${wsServerSocket.localPort}/echo/websocket"
        )
        try {
            val outcome = client.signInAndConnect("trader@iqoption.com", "pw123456")
            assertTrue(outcome is IqOptionAuthOutcome.Success)
            val settled = client.queryPersistedOrderSettlement("555777999", stake = 25.0, fallbackEntryPrice = 1.0840).getOrThrow()
            assertNotNull(settled)
            assertFalse(settled!!.won)
            assertEquals(-25.0, settled.pnl, 1e-6)
            assertEquals(1.0835, settled.exitPrice, 1e-6)
        } finally {
            client.disconnect()
            runCatching { wsServerSocket.close() }
            runCatching { wsThread.join(1000L) }
            httpServer.stop(0)
        }
    }

    @Test
    fun `iq option codec normalizes micro unit amounts and bounds settlement pnl to stake`() {
        val codec = IqOptionProtocolCodec

        // Loss with 1e-6 micro-unit amount (25_000_000 for $25.00) must produce -25.0, not -25_000_000.0
        val microLossOption = JSONObject(
            """{"isSuccessful":true,"result":{"id":14528478695,"status":"closed","win":"loose","amount":25000000,"win_amount":0,"value":1.0850,"close_value":1.0845}}"""
        )
        val parsedLoss = codec.parseOptionSettlement(
            msg = microLossOption,
            fallbackStake = 25.0,
            fallbackEntryPrice = 1.0850
        )
        assertNotNull(parsedLoss)
        assertFalse(parsedLoss!!.won)
        assertEquals(-25.0, parsedLoss.pnl, 1e-6)

        // Win with 1e-6 micro-unit amount & win_amount (46_250_000 for $46.25) must produce +21.25
        val microWinOption = JSONObject(
            """{"isSuccessful":true,"result":{"id":14528478696,"status":"closed","win":"win","amount":25000000,"win_amount":46250000,"value":1.0850,"close_value":1.0858}}"""
        )
        val parsedWin = codec.parseOptionSettlement(
            msg = microWinOption,
            fallbackStake = 25.0,
            fallbackEntryPrice = 1.0850
        )
        assertNotNull(parsedWin)
        assertTrue(parsedWin!!.won)
        assertEquals(21.25, parsedWin.pnl, 1e-6)

        // Position settlement with micro-unit invest & pnl_realized must also normalize cleanly
        val microPosition = JSONObject(
            """
            {
              "id": "pos_micro_1",
              "external_id": 14528478697,
              "status": "closed",
              "invest": 25000000,
              "close_profit": 0,
              "pnl_realized": -25000000,
              "open_quote": 1.0850,
              "close_quote": 1.0840,
              "raw_event": {"win": "loose", "amount": 25000000, "is_closed": true}
            }
            """.trimIndent()
        )
        val posLoss = codec.parsePositionSettlement("14528478697", microPosition, 25.0, 1.0850)
        assertNotNull(posLoss)
        assertFalse(posLoss!!.won)
        assertEquals(-25.0, posLoss.pnl, 1e-6)
    }

    @Test
    fun `repository auto repairs corrupted sqlite pnl ledger and daily summary records on startup`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, TradingDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.tradingDao()
            val repo = LocalTradingRepository(dao)
            val uid = "local_trader"
            val now = System.currentTimeMillis()
            val dateKey = repo.todayDateKey()

            // Seed 2 valid wins (+20.75 each) + 1 corrupted loss (-100,000 from micro-unit overflow on $25 stake)
            dao.upsertTrade(
                LocalTradeCacheEntity(
                    tradeId = "t_win_1", userId = uid, instrument = "EUR/USD-OTC", timeframe = "1m",
                    direction = "CALL", mode = "SIMULATION", amount = 25.0, payoutRate = 0.83,
                    entryPrice = 1.084, exitPrice = 1.085, status = "WON", pnl = 20.75,
                    strategyName = "EMA Trend Following", marketRegime = "WEAK_TREND",
                    confidenceScore = 76, calibratedProbability = 0.64, explanation = "Win 1",
                    createdAtMillis = now - 180_000L, syncedToCloud = true
                )
            )
            dao.upsertTrade(
                LocalTradeCacheEntity(
                    tradeId = "t_win_2", userId = uid, instrument = "EUR/USD-OTC", timeframe = "1m",
                    direction = "PUT", mode = "SIMULATION", amount = 25.0, payoutRate = 0.83,
                    entryPrice = 1.086, exitPrice = 1.085, status = "WON", pnl = 20.75,
                    strategyName = "RSI Reversal", marketRegime = "SIDEWAYS",
                    confidenceScore = 74, calibratedProbability = 0.62, explanation = "Win 2",
                    createdAtMillis = now - 120_000L, syncedToCloud = true
                )
            )
            dao.upsertTrade(
                LocalTradeCacheEntity(
                    tradeId = "corrupt_loss_1", userId = uid, instrument = "EUR/USD-OTC", timeframe = "1m",
                    direction = "PUT", mode = "SIMULATION", amount = 25.0, payoutRate = 0.83,
                    entryPrice = 1.085, exitPrice = 1.086, status = "LOST", pnl = -100_000.0,
                    strategyName = "RSI Reversal", marketRegime = "SIDEWAYS",
                    confidenceScore = 72, calibratedProbability = 0.61, explanation = "Corrupted micro loss",
                    createdAtMillis = now - 60_000L, syncedToCloud = true
                )
            )
            dao.upsertOrderLedger(
                LocalOrderLedgerEntity(
                    orderId = "corrupt_loss_1", userId = uid, idempotencyKey = "idem_corrupt_1",
                    correlationId = "6057b824-b", brokerOrderId = "14528478695",
                    instrument = "EUR/USD-OTC", timeframe = "1m", direction = "PUT", amount = 25.0,
                    executionMode = "SIMULATION", executionSource = "MANUAL",
                    lifecycleState = "SETTLED", entryPrice = 1.085, exitPrice = 1.086,
                    pnl = -25_000_000.0, expiresAtMillis = now - 10_000L,
                    createdAtMillis = now - 60_000L, updatedAtMillis = now - 10_000L
                )
            )
            dao.upsertDailySummary(
                LocalDailySummaryEntity(
                    summaryId = "${uid}_$dateKey", userId = uid, dateKey = dateKey,
                    totalTrades = 3, wins = 2, losses = 1,
                    netPnl = -10_000_000.0, consecutiveLosses = 1, peakDrawdown = 10_000_000.0,
                    createdAtMillis = now - 180_000L, updatedAtMillis = now - 10_000L
                )
            )

            val repairedCount = repo.sanitizeCorruptedPnlRecords(uid).getOrThrow()
            assertTrue(repairedCount >= 3)

            val repairedTrade = dao.getTradeById("corrupt_loss_1")!!
            assertEquals(-25.0, repairedTrade.pnl, 1e-6)

            val repairedLedger = dao.getOrderById("corrupt_loss_1")!!
            assertEquals(-25.0, repairedLedger.pnl, 1e-6)

            val repairedSummary = dao.getDailySummaryOnce("${uid}_$dateKey")!!
            assertEquals(3, repairedSummary.totalTrades)
            assertEquals(2, repairedSummary.wins)
            assertEquals(1, repairedSummary.losses)
            assertEquals(16.50, repairedSummary.netPnl, 1e-6)
            assertEquals(25.0, repairedSummary.peakDrawdown, 1e-6)

            // Guard must no longer lock with LIMIT REACHED after repair
            val domainSummary = com.example.model.DailyPnLSummary(
                id = repairedSummary.dateKey,
                userId = uid,
                dateKey = repairedSummary.dateKey,
                totalTrades = repairedSummary.totalTrades,
                wins = repairedSummary.wins,
                losses = repairedSummary.losses,
                netPnl = repairedSummary.netPnl,
                consecutiveLosses = repairedSummary.consecutiveLosses,
                peakDrawdown = repairedSummary.peakDrawdown
            )
            val guardDecision = PracticeAutoTradeGuard.evaluate(
                isAuthenticated = true,
                executionMode = ExecutionMode.SIMULATION,
                riskPolicy = RiskPolicy(autoTradeEnabled = true, maxTradeAmount = 50.0),
                todaySummary = domainSummary,
                openExposure = 0.0,
                activeOpenTradesCount = 0,
                unresolvedOrdersCount = 0,
                replayActive = false,
                isOrderInFlight = false,
                dataQuality = DataQualitySummary(valid = true, candleCount = 120),
                strategy = StrategyConfig(tradeAmount = 25.0, minConfidence = 60),
                selectedModule = null,
                signal = SignalAnalysis(
                    instrument = "EUR/USD-OTC", timeframe = "1m", direction = TradeDirection.CALL,
                    calibratedProbability = 0.68, confidenceScore = 78,
                    supportingEvidence = listOf("EMA cross"), contradictingEvidence = emptyList(),
                    regime = MarketRegime.STRONG_TREND, riskAssessment = "OK", explanation = "Ready",
                    expiresAtMillis = now + 60_000L
                ),
                mtfReport = null,
                lastLossTimestampMillis = null,
                lastAutoOrderAtMillis = 0L,
                allowUnknownAndDriftInPractice = true
            )
            assertTrue(guardDecision.shouldExecute)
            assertEquals(AutoTradeGuardStatus.ARMED, guardDecision.guardState.status)
        } finally {
            db.close()
        }
    }

    @Test
    fun `on device chronological ml trainer persists v7 checkpoint metadata auto rolls back and supports manual rollback`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, TradingDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LocalTradingRepository(db.tradingDao())
            val candles = buildSyntheticCandles(150)
            val settled = (1..12).map { i ->
                TradeRecord(
                    id = "ml_tr_$i",
                    userId = "local_trader",
                    instrument = "EUR/USD",
                    timeframe = "1m",
                    direction = "CALL",
                    mode = "SIMULATION",
                    amount = 25.0,
                    entryPrice = 1.085,
                    exitPrice = 1.086,
                    status = if (i % 3 == 0) TradeStatus.LOST.name else TradeStatus.WON.name,
                    pnl = if (i % 3 == 0) -25.0 else 21.25,
                    strategyName = "EMA Trend Following",
                    marketRegime = "STRONG_TREND",
                    confidenceScore = 76,
                    calibratedProbability = 0.64,
                    createdAtMillis = 1_700_000_000_000L + i * 60_000L
                )
            }

            // 1. Initial chronological 70/30 training
            val v1 = LocalMlCalibrationEngine.trainAndValidateOnDevice(
                modelId = LocalMlModelEngine.MODEL_XGB_ENSEMBLE,
                candles = candles,
                settledTrades = settled
            )
            assertEquals(1, v1.modelVersion)
            assertEquals("VALIDATED", v1.checkpointStatus)
            assertTrue(v1.featureWeights.containsKey("ema_weight"))
            assertTrue(v1.featureWeights.containsKey("macd_weight"))
            assertTrue(v1.datasetVersion.startsWith("ds_c"))

            // 2. Promote v2 when prior checkpoint isn't unbeatable
            val v2 = LocalMlCalibrationEngine.trainAndValidateOnDevice(
                modelId = LocalMlModelEngine.MODEL_XGB_ENSEMBLE,
                candles = candles,
                settledTrades = settled,
                previousState = v1.copy(brierScore = 0.45, outOfSampleAccuracy = 0.40)
            )
            assertEquals(2, v2.modelVersion)
            assertEquals("VALIDATED", v2.checkpointStatus)
            assertTrue(v2.rollbackAvailable)
            assertTrue(v2.previousCheckpointJson.isNotBlank())

            // Persist & reload cleanly via Room v7 schema without losing checkpoint metadata or trades
            repo.createTrade(settled.first())
            repo.saveMlCalibrationState(v2)
            val reloaded = repo.getMlCalibrationStatesOnce().first { it.modelId == LocalMlModelEngine.MODEL_XGB_ENSEMBLE }
            assertEquals(2, reloaded.modelVersion)
            assertEquals("VALIDATED", reloaded.checkpointStatus)
            assertTrue(reloaded.rollbackAvailable)
            assertEquals(v2.featureWeights["ema_weight"] ?: 0.0, reloaded.featureWeights["ema_weight"] ?: -1.0, 1e-6)
            assertEquals(1, db.tradingDao().getAllTradesOnce("local_trader").size)

            // 3. Degraded update relative to a strong validated checkpoint triggers AUTO_ROLLED_BACK
            val strongCheckpoint = v2.copy(brierScore = 0.05, outOfSampleAccuracy = 0.95)
            val rolledBack = LocalMlCalibrationEngine.trainAndValidateOnDevice(
                modelId = LocalMlModelEngine.MODEL_XGB_ENSEMBLE,
                candles = candles,
                settledTrades = settled,
                previousState = strongCheckpoint
            )
            assertEquals("AUTO_ROLLED_BACK", rolledBack.checkpointStatus)
            assertEquals(0.05, rolledBack.brierScore, 1e-6)
            assertTrue(rolledBack.driftNotes.contains("Auto-Rollback"))

            // 4. Manual rollback restores v1 snapshot cleanly
            val manualRestored = LocalMlCalibrationEngine.rollbackToPreviousCheckpoint(reloaded)
            assertNotNull(manualRestored)
            assertEquals(1, manualRestored!!.modelVersion)
            assertEquals("MANUAL_ROLLED_BACK", manualRestored.checkpointStatus)
            assertFalse(manualRestored.rollbackAvailable)
        } finally {
            db.close()
        }
    }

    @Test
    fun `four model ensemble consensus and anti chasing filter block intra bar spike chases`() {
        val baseTime = 1_700_000_000_000L
        var runningPrice = 1.0800
        val bullishClosed = (0 until 55).map { i ->
            val step = if (i in 8..50 && i % 4 == 0) -0.00014 else 0.00017
            val open = runningPrice
            val close = open + step
            runningPrice = close
            Candle(
                timestampMillis = baseTime + (i * 60_000L),
                open = open,
                high = maxOf(open, close) + 0.00006,
                low = minOf(open, close) - 0.00005,
                close = close,
                volume = 150.0
            )
        }
        val strategy = StrategyConfig(instrument = "EUR/USD", minConfidence = 50)
        val closedSnap = TechnicalAnalysisEngine.analyze(bullishClosed, strategy)

        // Normal forming bar -> consensus passes & anti-chasing passes
        val normalLiveBar = Candle(
            timestampMillis = baseTime + (55 * 60_000L),
            open = bullishClosed.last().close,
            high = bullishClosed.last().close + 0.00012,
            low = bullishClosed.last().close - 0.00004,
            close = bullishClosed.last().close + 0.00008,
            volume = 120.0
        )
        val healthySignal = LocalMlModelEngine.evaluateWithEnsemble(
            confirmedCandles = bullishClosed,
            confirmedSnapshot = closedSnap,
            strategy = strategy,
            selectedModelId = LocalMlModelEngine.MODEL_XGB_ENSEMBLE,
            liveFormingCandle = normalLiveBar,
            isClosedBarConfirmed = true
        )
        assertEquals(TradeDirection.CALL, healthySignal.direction)
        assertEquals(4, healthySignal.ensembleTotalModels)
        assertTrue(healthySignal.ensembleDirectionSummary.isNotBlank())
        assertTrue(healthySignal.antiChasingPassed)
        assertTrue(healthySignal.isClosedBarConfirmed)

        // Extreme +5 ATR overextended forming bar -> anti-chasing blocks execution
        val spikeLiveBar = Candle(
            timestampMillis = baseTime + (55 * 60_000L),
            open = bullishClosed.last().close,
            high = bullishClosed.last().close + (closedSnap.atr.coerceAtLeast(0.0002) * 5.2),
            low = bullishClosed.last().close,
            close = bullishClosed.last().close + (closedSnap.atr.coerceAtLeast(0.0002) * 5.0),
            volume = 350.0
        )
        val spikeSignal = LocalMlModelEngine.evaluateWithEnsemble(
            confirmedCandles = bullishClosed,
            confirmedSnapshot = closedSnap,
            strategy = strategy,
            selectedModelId = LocalMlModelEngine.MODEL_XGB_ENSEMBLE,
            liveFormingCandle = spikeLiveBar,
            isClosedBarConfirmed = true
        )
        assertFalse(spikeSignal.antiChasingPassed)
        assertEquals(TradeDirection.NO_TRADE, spikeSignal.direction)
        assertTrue(spikeSignal.liveBarDivergenceNote.contains("Anti-Chasing"))

        // Even if caller supplies an antiChasingPassed=false directional signal, PracticeAutoTradeGuard rejects it
        val guardBlocked = PracticeAutoTradeGuard.evaluate(
            isAuthenticated = true,
            executionMode = ExecutionMode.SIMULATION,
            riskPolicy = RiskPolicy(autoTradeEnabled = true, maxTradeAmount = 50.0),
            todaySummary = null,
            openExposure = 0.0,
            activeOpenTradesCount = 0,
            unresolvedOrdersCount = 0,
            replayActive = false,
            isOrderInFlight = false,
            dataQuality = DataQualitySummary(valid = true, candleCount = 56),
            strategy = strategy,
            selectedModule = null,
            signal = healthySignal.copy(
                direction = TradeDirection.CALL,
                calibratedProbability = 0.69,
                confidenceScore = 82,
                antiChasingPassed = false,
                liveBarDivergenceNote = "Anti-Chasing test block"
            ),
            mtfReport = null,
            lastLossTimestampMillis = null,
            lastAutoOrderAtMillis = 0L,
            allowUnknownAndDriftInPractice = true
        )
        assertFalse(guardBlocked.shouldExecute)
        assertEquals(AutoTradeGuardStatus.WAIT_SIGNAL, guardBlocked.guardState.status)
    }

    @Test
    fun `asset and regime conditioned strategy selector isolates empirical win rate per instrument`() {
        val candles = buildSyntheticCandles(90)
        val trades = listOf(
            TradeRecord(
                id = "eur_1", userId = "local_trader", instrument = "EUR/USD-OTC (Digital #1)",
                status = TradeStatus.WON.name, amount = 25.0, pnl = 21.25,
                strategyName = "EMA Trend Following", marketRegime = "STRONG_TREND"
            ),
            TradeRecord(
                id = "eur_2", userId = "local_trader", instrument = "EUR/USD-OTC",
                status = TradeStatus.WON.name, amount = 25.0, pnl = 21.25,
                strategyName = "EMA Trend Following", marketRegime = "STRONG_TREND"
            ),
            TradeRecord(
                id = "eur_3", userId = "local_trader", instrument = "EUR/USD-OTC",
                status = TradeStatus.WON.name, amount = 25.0, pnl = 21.25,
                strategyName = "EMA Trend Following", marketRegime = "STRONG_TREND"
            ),
            TradeRecord(
                id = "gbp_1", userId = "local_trader", instrument = "GBP/USD",
                status = TradeStatus.LOST.name, amount = 25.0, pnl = -25.0,
                strategyName = "EMA Trend Following", marketRegime = "STRONG_TREND"
            ),
            TradeRecord(
                id = "gbp_2", userId = "local_trader", instrument = "GBP/USD",
                status = TradeStatus.LOST.name, amount = 25.0, pnl = -25.0,
                strategyName = "EMA Trend Following", marketRegime = "STRONG_TREND"
            ),
            TradeRecord(
                id = "gbp_3", userId = "local_trader", instrument = "GBP/USD",
                status = TradeStatus.LOST.name, amount = 25.0, pnl = -25.0,
                strategyName = "EMA Trend Following", marketRegime = "STRONG_TREND"
            )
        )

        val eurReport = LocalStrategySelectorEngine.evaluate(
            candles = candles,
            currentRegime = MarketRegime.STRONG_TREND,
            settledTrades = trades,
            instrument = "EUR/USD-OTC"
        )
        val gbpReport = LocalStrategySelectorEngine.evaluate(
            candles = candles,
            currentRegime = MarketRegime.STRONG_TREND,
            settledTrades = trades,
            instrument = "GBP/USD"
        )

        val emaOnEur = eurReport.strategies.first { it.strategyId == "ema_trend_following" }
        val emaOnGbp = gbpReport.strategies.first { it.strategyId == "ema_trend_following" }

        assertEquals(3, emaOnEur.assetEmpiricalTrades)
        assertEquals(100.0, emaOnEur.assetEmpiricalWinRate, 1e-6)
        assertEquals(3, emaOnGbp.assetEmpiricalTrades)
        assertEquals(0.0, emaOnGbp.assetEmpiricalWinRate, 1e-6)
        assertTrue(emaOnEur.selectionScore > emaOnGbp.selectionScore)
    }

    @Test
    fun `runtime monitor snapshot tracks real heartbeat and redacts sensitive secrets`() {
        val rawMsg = "Stream error token=super_secret_token_9911 ssid=abc12345"
        val redacted = com.example.security.SecretRedactor.redact(rawMsg, "super_secret_token_9911", "abc12345")
        val entry = RuntimeLogEntry(
            timestampMillis = 1_700_000_001_000L,
            source = "STREAM",
            message = redacted,
            isAlert = true
        )
        val snapshot = RuntimeMonitorSnapshot(
            lastHeartbeatMillis = 1_700_000_001_000L,
            streamTickCount = 42L,
            lastTickIntervalMs = 1200L,
            analysisDurationMs = 9L,
            candlesBufferedCount = 120,
            autoTradeCycleCount = 14,
            lastAutoDecisionReason = "WAIT_SIGNAL: รอจังหวะ",
            executionStageLabel = "0/11 IDLE",
            openPendingOrdersCount = 0,
            jvmHeapUsedMb = 48,
            jvmHeapMaxMb = 512,
            roomDatabaseHealthy = true,
            recentEvents = listOf(entry)
        )
        assertEquals(42L, snapshot.streamTickCount)
        assertTrue(snapshot.roomDatabaseHealthy)
        assertEquals(1, snapshot.recentEvents.size)
        assertFalse(snapshot.recentEvents.first().message.contains("super_secret_token_9911"))
        assertFalse(snapshot.recentEvents.first().message.contains("abc12345"))
    }

    @Test
    fun `iq option codec handles json null win, json array ids, micro quotes, and unpopulated zero pnl`() {
        val codec = IqOptionProtocolCodec

        // 1. JSON "win": null (which Android JSONObject.optString turns into "null") with win_enrolled_amount
        // must infer WIN from payout amount rather than falling into LOST!
        val nullWinPayload = JSONObject(
            """
            {
              "id": [14528478695],
              "is_closed": true,
              "status": "closed",
              "win": null,
              "amount": 12.50,
              "win_enrolled_amount": 22.88,
              "value": 1085230,
              "close_value": 1085410
            }
            """.trimIndent()
        )
        val parsedNullWin = codec.parseOptionSettlement(
            msg = nullWinPayload,
            fallbackStake = 12.50,
            fallbackEntryPrice = 1.08523,
            fallbackOptionId = "14528478695"
        )
        assertNotNull(parsedNullWin)
        assertTrue(parsedNullWin!!.won)
        assertEquals(10.38, parsedNullWin.pnl, 1e-6)
        assertEquals(1.08523, parsedNullWin.entryPrice, 1e-6)
        assertEquals(1.08541, parsedNullWin.exitPrice, 1e-6)

        // 2. Closed option with no win field and no payout/pnl must return null rather than fabricating LOST
        val ambiguousClosed = JSONObject(
            """{"id": 999888, "is_closed": true, "status": "closed", "win": null, "amount": 25.0}"""
        )
        assertNull(codec.parseOptionSettlement(ambiguousClosed, fallbackStake = 25.0, fallbackEntryPrice = 1.0850))

        // 3. Position with unpopulated "pnl": 0 alongside "close_profit": 45.75 must return +20.75 WON
        val zeroPnlWinPos = JSONObject(
            """
            {
              "id": "pos_76_win",
              "external_id": 14528478701,
              "status": "closed",
              "invest": 25.0,
              "pnl": 0.0,
              "close_profit": 45.75,
              "open_quote": 1.0850,
              "close_quote": 1.0857,
              "raw_event": {"win": null, "is_closed": true, "order_ids": [14528478701]}
            }
            """.trimIndent()
        )
        assertTrue(codec.positionMatchesOptionId(zeroPnlWinPos, "14528478701"))
        val posSettled = codec.parsePositionSettlement("14528478701", zeroPnlWinPos, 25.0, 1.0850)
        assertNotNull(posSettled)
        assertTrue(posSettled!!.won)
        assertEquals(20.75, posSettled.pnl, 1e-6)

        // 4. get-options-v2 with closed_options array ID [14528478699]
        val getOptionsMsg = JSONObject(
            """
            {
              "turbo": {
                "closed_options": [
                  {
                    "id": [14528478699],
                    "win": "win",
                    "amount": 25.0,
                    "win_amount": 45.75,
                    "value": 1.0850,
                    "exp_value": 1.0856,
                    "is_closed": true
                  }
                ]
              }
            }
            """.trimIndent()
        )
        val parsedArrayId = codec.parseGetOptionsSettlement(getOptionsMsg, "14528478699", 25.0, 1.0850)
        assertNotNull(parsedArrayId)
        assertTrue(parsedArrayId!!.won)
        assertEquals(20.75, parsedArrayId.pnl, 1e-6)

        // 5. Open option micro-pip quote normalization
        val openFrame = JSONObject(
            """{"name":"option","status":2000,"msg":{"id":14528478777,"value":1085230,"expired":1700000120}}"""
        )
        val ack = codec.parseOpenOptionResponse(openFrame, 1700000120L, 3, 76, 1.08520)
        assertTrue(ack.accepted)
        assertEquals(1.08523, ack.entryPrice, 1e-6)
    }

    @Test
    fun `expiry closing candle selects bar closing at expiry instead of post-expiry bar`() {
        val barBefore = Candle(timestampMillis = 1_700_000_040_000L, open = 1.0850, high = 1.0860, low = 1.0848, close = 1.0858, volume = 50.0)
        val barAtOrAfterExpiry = Candle(timestampMillis = 1_700_000_100_000L, open = 1.0858, high = 1.0859, low = 1.0840, close = 1.0842, volume = 50.0)
        val expiryMillis = 1_700_000_100_000L

        val picked = OrderReconciliationCoordinator.findExpiryClosingCandle(
            candles = listOf(barAtOrAfterExpiry, barBefore),
            expiresAtMillis = expiryMillis
        )
        assertNotNull(picked)
        assertEquals(1_700_000_040_000L, picked!!.timestampMillis)
        assertEquals(1.0858, picked.close, 1e-6)
        assertEquals(76, OrderReconciliationCoordinator.extractActiveIdFromLabel("EUR/USD (OTC #76)"))
    }

    @Test
    fun `retroactive broker settlement reconciliation updates room trade and daily summary`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, TradingDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LocalTradingRepository(db.tradingDao())
            val uid = "local_trader"
            val nowMs = System.currentTimeMillis()
            val todayKey = repo.dateKeyForTimestamp(nowMs)

            // Seed candle-fallback mis-settled trade (-$12.50 LOST)
            repo.createTrade(
                TradeRecord(
                    id = "iq_14528478695",
                    userId = uid,
                    instrument = "EUR/USD (OTC #76)",
                    timeframe = "1m",
                    direction = "CALL",
                    mode = "SIMULATION",
                    amount = 12.50,
                    payoutRate = 0.83,
                    entryPrice = 1.0850,
                    exitPrice = 1.0848,
                    status = TradeStatus.LOST.name,
                    pnl = -12.50,
                    createdAtMillis = nowMs - 60_000L
                )
            )
            repo.recomputeDailySummariesForDates(uid, setOf(todayKey)).getOrThrow()

            // Reconcile with real IQ Option settlement (+$10.38 WON)
            repo.settleTrade("iq_14528478695", 1.0854, TradeStatus.WON, 10.38).getOrThrow()
            repo.recomputeDailySummariesForDates(uid, setOf(todayKey)).getOrThrow()

            val updatedTrade = db.tradingDao().getTradeById("iq_14528478695")
            assertNotNull(updatedTrade)
            assertEquals("WON", updatedTrade!!.status)
            assertEquals(10.38, updatedTrade.pnl, 1e-6)

            val summary = db.tradingDao().getDailySummaryOnce("${uid}_$todayKey")
            assertNotNull(summary)
            assertEquals(1, summary!!.wins)
            assertEquals(0, summary.losses)
            assertEquals(10.38, summary.netPnl, 1e-6)
        } finally {
            db.close()
        }
    }

    @Test
    fun `iq option expiration timestamp respects 1m 5m 15m and caps turbo 5m within slot 5`() {
        val codec = IqOptionProtocolCodec

        // Case A: secondsLeft >= 35 (at :10 past the minute) vs < 35 (at :40 past the minute)
        val minuteStart = 1_700_000_040L // divisible by 60 -> 1700000040 / 60 = 28333334.0
        val at10Sec = minuteStart + 10L  // secondsLeft = 50 >= 35
        val at40Sec = minuteStart + 40L  // secondsLeft = 20 < 35

        val (exp1mEarly, type1mEarly) = codec.computeExpirationTimestamp(at10Sec, 60)
        assertEquals(3, type1mEarly)
        assertEquals(minuteStart + 60L, exp1mEarly)

        val (exp1mLate, type1mLate) = codec.computeExpirationTimestamp(at40Sec, 60)
        assertEquals(3, type1mLate)
        assertEquals(minuteStart + 120L, exp1mLate)

        // 5m (300s) MUST stay in Turbo (type 3) and NEVER exceed currentMinute + 300 (slot 5)
        val (exp5mEarly, type5mEarly) = codec.computeExpirationTimestamp(at10Sec, 300)
        assertEquals(3, type5mEarly)
        assertEquals(minuteStart + 300L, exp5mEarly)
        assertTrue((exp5mEarly - at10Sec) in 240L..300L)

        val (exp5mLate, type5mLate) = codec.computeExpirationTimestamp(at40Sec, 300)
        assertEquals(3, type5mLate)
        assertEquals(minuteStart + 300L, exp5mLate)
        assertTrue((exp5mLate - at40Sec) in 240L..300L)

        // 15m (900s) MUST route to Binary (type 1) aligned to 900s grid with >= 780s lead
        val (exp15m, type15m) = codec.computeExpirationTimestamp(at40Sec, 900)
        assertEquals(1, type15m)
        assertEquals(0L, exp15m % 900L)
        assertTrue((exp15m - at40Sec) >= 780L)
    }

    @Test
    fun `iq option digital bucket selector infers period when omitted and never downgrades 5m or 15m to 1m`() {
        val codec = IqOptionProtocolCodec
        val nowSec = 1_700_000_040L

        // Omitted "period" field: symbols use T1MCSPT / T5MCSPT / PT15MCALL
        val multiBuckets = JSONArray(
            """
            [
              {
                "expiration": ${nowSec + 60L},
                "deadtime": 25,
                "index": 1001,
                "data": [
                  {"symbol": "do76A20261211D000100T1MCSPT", "direction": "call", "instrument_index": 1001}
                ]
              },
              {
                "expiration": ${nowSec + 300L},
                "deadtime": 30,
                "index": 1005,
                "data": [
                  {"symbol": "do76A20261211D000500T5MCSPT", "direction": "call", "instrument_index": 1005}
                ]
              },
              {
                "expiration": ${nowSec + 900L},
                "deadtime": 30,
                "index": 1015,
                "data": [
                  {"symbol": "do76A20261211D001500PT15MCSPT", "direction": "call", "instrument_index": 1015}
                ]
              }
            ]
            """.trimIndent()
        )

        val picked1m = codec.selectDigitalInstrument(multiBuckets, 76, "EUR/USD", "CALL", 60, 1.0850, nowSec)
        assertNotNull(picked1m)
        assertEquals("do76A20261211D000100T1MCSPT", picked1m!!.instrumentId)
        assertEquals(nowSec + 60L, picked1m.expirationSec)

        val picked5m = codec.selectDigitalInstrument(multiBuckets, 76, "EUR/USD", "CALL", 300, 1.0850, nowSec)
        assertNotNull(picked5m)
        assertEquals("do76A20261211D000500T5MCSPT", picked5m!!.instrumentId)
        assertEquals(nowSec + 300L, picked5m.expirationSec)

        val picked15m = codec.selectDigitalInstrument(multiBuckets, 76, "EUR/USD", "CALL", 900, 1.0850, nowSec)
        assertNotNull(picked15m)
        assertEquals("do76A20261211D001500PT15MCSPT", picked15m!!.instrumentId)
        assertEquals(nowSec + 900L, picked15m.expirationSec)

        // Even with opaque symbols (no T5M/PT15M), remaining offset differentiates 5m vs 15m without defaulting to 1m
        val opaqueBuckets = JSONArray(
            """
            [
              {"expiration": ${nowSec + 60L}, "data": [{"symbol": "DIG_A_1", "direction": "put"}]},
              {"expiration": ${nowSec + 300L}, "data": [{"symbol": "DIG_A_5", "direction": "put"}]},
              {"expiration": ${nowSec + 900L}, "data": [{"symbol": "DIG_A_15", "direction": "put"}]}
            ]
            """.trimIndent()
        )
        assertEquals("DIG_A_5", codec.selectDigitalInstrument(opaqueBuckets, 1, "EUR/USD", "PUT", 300, 1.08, nowSec)?.instrumentId)
        assertEquals("DIG_A_15", codec.selectDigitalInstrument(opaqueBuckets, 1, "EUR/USD", "PUT", 900, 1.08, nowSec)?.instrumentId)

        // If ONLY a 1m bucket is available, 5m and 15m MUST return null rather than executing 1m!
        val only1mBucket = JSONArray(
            """[{"expiration": ${nowSec + 60L}, "data": [{"symbol": "DIG_ONLY_1M", "direction": "call"}]}]"""
        )
        assertNull(codec.selectDigitalInstrument(only1mBucket, 1, "EUR/USD", "CALL", 300, 1.08, nowSec))
        assertNull(codec.selectDigitalInstrument(only1mBucket, 1, "EUR/USD", "CALL", 900, 1.08, nowSec))
    }

    @Test
    fun `iq option resolveTradableTargets routes 5m to turbo and 15m strictly to binary`() {
        val codec = IqOptionProtocolCodec
        val snapshot = InitializationSnapshot(
            fetchedAtMs = System.currentTimeMillis(),
            candidates = listOf(
                TradableActiveCandidate(1, "EURUSD", "EURUSD", optionTypeId = 3, isOtc = false, enabled = true, isSuspended = false, scheduleOpen = true, profitPercent = 85),
                TradableActiveCandidate(1, "EURUSD", "EURUSD", optionTypeId = 1, isOtc = false, enabled = true, isSuspended = false, scheduleOpen = true, profitPercent = 82)
            )
        )

        val targets5m = codec.resolveTradableTargets("EUR/USD", 300, snapshot)
        assertTrue(targets5m.isNotEmpty())
        assertTrue(targets5m.all { it.optionTypeId == 3 })

        val targets15m = codec.resolveTradableTargets("EUR/USD", 900, snapshot)
        assertTrue(targets15m.isNotEmpty())
        assertTrue(targets15m.all { it.optionTypeId == 1 })
    }

    @Test
    fun `backtest csv exporter includes summary metrics folds regimes and full cumulative trade logs`() {
        val sampleTrades = (1..48).map { i ->
            val isWin = i % 3 != 0
            BacktestTradeSample(
                timestampMillis = 1_700_000_000_000L + i * 60_000L,
                direction = if (i % 2 == 0) "CALL" else "PUT",
                entryPrice = 1.085000 + i * 0.0001,
                exitPrice = 1.085200 + i * 0.0001,
                pnl = if (isWin) 8.50 else -10.00,
                status = if (isWin) "WON" else "LOST",
                marketRegime = if (i % 2 == 0) "TRENDING_UP" else "RANGING",
                strategyName = if (i == 1) "=Formula, \"Quoted\" Strategy" else "EMA-RSI Trend"
            )
        }
        val report = BacktestReport(
            instrument = "EUR/USD-OTC",
            timeframe = "5m",
            strategyId = "ema_trend_following",
            strategyName = "EMA+RSI, \"Walk-Forward\"",
            barsEvaluated = 240,
            totalTrades = 48,
            wins = 32,
            losses = 16,
            winRatePct = 66.67,
            netPnl = 112.00,
            grossProfit = 272.00,
            grossLoss = 160.00,
            profitFactor = 1.700,
            maxDrawdown = 20.00,
            expectancy = 2.33,
            equityCurve = listOf(500.0, 612.0),
            simulatedTrades = sampleTrades,
            sourceLabel = "IQ Option Historical WS",
            walkForwardFolds = listOf(
                WalkForwardFoldResult(
                    foldIndex = 1,
                    trainBars = 120,
                    testBars = 40,
                    trades = 16,
                    wins = 11,
                    winRatePct = 68.75,
                    netPnl = 43.50,
                    profitFactor = 1.870,
                    maxDrawdown = 10.00
                )
            ),
            outOfSamplePassed = true,
            regimeBreakdown = listOf(
                PerformanceBreakdownRow(
                    label = "TRENDING_UP",
                    totalTrades = 24,
                    wins = 18,
                    losses = 6,
                    winRatePct = 75.0,
                    netPnl = 93.0,
                    profitFactor = 2.55
                )
            ),
            validationSummary = "OOS passed",
            maxDrawdownPct = 4.00,
            avgWin = 8.50,
            avgLoss = 10.00,
            maxConsecutiveWins = 4,
            maxConsecutiveLosses = 2,
            recoveryFactor = 5.60,
            returnOnCapitalPct = 22.40,
            initialCapital = 500.0,
            dataSourceSummary = "IQ Option Historical WS (240 bars)",
            testedParametersSummary = "EMA 9/21 | Expiry 1 bar"
        )

        val fileName = BacktestCsvExporter.buildSuggestedFileName(report, nowMillis = 1_700_000_000_000L)
        assertTrue(fileName.startsWith("iq_backtest_EUR_USD-OTC_5m_"))
        assertTrue(fileName.endsWith(".csv"))

        val csv = BacktestCsvExporter.toCsv(report, exportedAtMillis = 1_700_000_000_000L)
        assertTrue(csv.contains("[BACKTEST_SUMMARY]"))
        assertTrue(csv.contains("strategy_name,\"EMA+RSI, \"\"Walk-Forward\"\"\""))
        assertTrue(csv.contains("ending_balance,612.00"))
        assertTrue(csv.contains("[WALK_FORWARD_FOLDS]"))
        assertTrue(csv.contains("1,120,40,16,11,68.75,43.50,1.870,10.00"))
        assertTrue(csv.contains("[REGIME_BREAKDOWN]"))
        assertTrue(csv.contains("TRENDING_UP,24,18,6,75.00,93.00,2.550"))
        assertTrue(csv.contains("[TRADE_LOGS]"))

        // Ensure formula-like string is neutralized and all 48 trade logs are exported without 40-row truncation
        assertTrue(csv.contains("\"'=Formula, \"\"Quoted\"\" Strategy\""))
        val tradeSection = csv.substringAfter("[TRADE_LOGS]\n")
        val lines = tradeSection.trim().lines()
        assertEquals(49, lines.size) // header + 48 trades
        assertTrue(lines[1].startsWith("1,"))
        assertTrue(lines[1].contains(",8.50,8.50,WON"))
        assertTrue(lines[3].contains(",-10.00,7.00,LOST"))
        assertTrue(lines[48].startsWith("48,"))
        assertTrue(lines[48].contains(",112.00,LOST"))
    }
}
