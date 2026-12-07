package com.example.security

import android.util.Base64
import com.example.data.repository.LocalTradingRepository.LocalBackupSnapshot
import com.example.model.BackupExportMetadata
import com.example.model.BackupRestorePreview
import com.example.model.DailyPnLSummary
import com.example.model.DriftStatus
import com.example.model.ExecutionMode
import com.example.model.ExecutionSource
import com.example.model.LocalMlCalibrationState
import com.example.model.LocalOrderLedgerEntry
import com.example.model.OrderLifecycleState
import com.example.model.RiskPolicy
import com.example.model.StrategyConfig
import com.example.model.TradeRecord
import com.example.model.UserProfile
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class DecryptedBackupBundle(
    val preview: BackupRestorePreview,
    val snapshot: LocalBackupSnapshot
)

/**
 * Zero-permission, passphrase-derived encrypted backup engine (.iqbackup).
 * Format: IQBK1 + JSON envelope containing PBKDF2-HMAC-SHA256 salt, AES-256-GCM IV,
 * SHA-256 plaintext integrity digest, and GZIP-compressed Room SQLite domain snapshot.
 * Credentials/Keystore secrets are NEVER exported.
 */
object EncryptedBackupEngine {

    private const val MAGIC_HEADER = "IQBK1"
    private const val PBKDF2_ITERATIONS = 120_000
    private const val KEY_LENGTH_BITS = 256
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val GCM_TAG_BITS = 128

    fun createEncryptedBackup(
        snapshot: LocalBackupSnapshot,
        passphrase: String,
        nowMillis: Long = System.currentTimeMillis()
    ): Result<ByteArray> = runCatching {
        val cleanPass = passphrase.trim()
        require(cleanPass.length >= 6) { "กรุณาตั้งรหัสผ่านไฟล์สำรองอย่างน้อย 6 ตัวอักษร" }

        val metadata = BackupExportMetadata(
            formatVersion = 1,
            dbVersion = 7,
            createdAtMillis = nowMillis,
            userId = snapshot.userProfile?.userId ?: "local_trader",
            profileName = snapshot.userProfile?.displayName ?: "Local Trader",
            tradeCount = snapshot.trades.size,
            strategyCount = snapshot.strategies.size,
            candleCount = snapshot.recentCandlesCount,
            dailySummaryCount = snapshot.dailySummaries.size,
            calibrationCount = snapshot.mlCalibrations.size,
            orderLedgerCount = snapshot.orderLedger.size,
            includesCredentials = false
        )

        val payloadJson = serializePayload(metadata, snapshot).toString()
        val plaintextBytes = payloadJson.toByteArray(Charsets.UTF_8)
        val digestHex = sha256Hex(plaintextBytes)
        val compressed = gzipCompress(plaintextBytes)

        val random = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }

        val aesKey = deriveAesKey(cleanPass, salt, PBKDF2_ITERATIONS)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, aesKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        val ciphertext = cipher.doFinal(compressed)

        val envelope = JSONObject().apply {
            put("v", 1)
            put("algo", "PBKDF2WithHmacSHA256-AES-256-GCM-GZIP")
            put("iterations", PBKDF2_ITERATIONS)
            put("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            put("iv", Base64.encodeToString(iv, Base64.NO_WRAP))
            put("sha256", digestHex)
            put("ciphertext", Base64.encodeToString(ciphertext, Base64.NO_WRAP))
        }
        (MAGIC_HEADER + envelope.toString()).toByteArray(Charsets.UTF_8)
    }

    fun decryptAndPreviewBackup(
        encryptedBytes: ByteArray,
        passphrase: String
    ): Result<DecryptedBackupBundle> = runCatching {
        val cleanPass = passphrase.trim()
        require(cleanPass.isNotEmpty()) { "กรุณากรอกรหัสผ่านสำหรับถอดรหัสไฟล์สำรอง" }
        val rawStr = encryptedBytes.toString(Charsets.UTF_8)
        require(rawStr.startsWith(MAGIC_HEADER)) { "รูปแบบไฟล์สำรองไม่ถูกต้อง (ไม่ใช่ไฟล์ .iqbackup)" }

        val envelope = JSONObject(rawStr.removePrefix(MAGIC_HEADER))
        val iterations = envelope.optInt("iterations", PBKDF2_ITERATIONS).coerceIn(10_000, 500_000)
        val salt = Base64.decode(envelope.getString("salt"), Base64.DEFAULT)
        val iv = Base64.decode(envelope.getString("iv"), Base64.DEFAULT)
        val expectedSha = envelope.getString("sha256")
        val ciphertext = Base64.decode(envelope.getString("ciphertext"), Base64.DEFAULT)

        val aesKey = deriveAesKey(cleanPass, salt, iterations)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, aesKey, GCMParameterSpec(GCM_TAG_BITS, iv))

        val compressed = try {
            cipher.doFinal(ciphertext)
        } catch (_: AEADBadTagException) {
            throw IllegalArgumentException("รหัสผ่านไม่ถูกต้องหรือไฟล์สำรองเสียหาย")
        }

        val plaintextBytes = gzipDecompress(compressed)
        val actualSha = sha256Hex(plaintextBytes)
        require(actualSha.equals(expectedSha, ignoreCase = true)) {
            "ตรวจสอบความสมบูรณ์ SHA-256 ไม่ผ่าน — ไฟล์สำรองอาจถูกแก้ไข"
        }

        val root = JSONObject(plaintextBytes.toString(Charsets.UTF_8))
        val (metadata, snapshot) = deserializePayload(root)
        val preview = BackupRestorePreview(
            metadata = metadata,
            encryptedValid = true,
            summaryMessage = "ยืนยันรหัสผ่านสำเร็จ • โปรไฟล์ '${metadata.profileName}' • " +
                "${metadata.tradeCount} เทรด • ${metadata.strategyCount} กลยุทธ์ • " +
                "${metadata.orderLedgerCount} ออเดอร์ • ${metadata.calibrationCount} ML Calibrations"
        )
        DecryptedBackupBundle(preview = preview, snapshot = snapshot)
    }

    private fun deriveAesKey(passphrase: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, iterations, KEY_LENGTH_BITS)
        val secretBytes = factory.generateSecret(spec).encoded
        return SecretKeySpec(secretBytes, "AES")
    }

    private fun gzipCompress(data: ByteArray): ByteArray {
        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).use { it.write(data) }
        return bos.toByteArray()
    }

    private fun gzipDecompress(compressed: ByteArray): ByteArray {
        val bis = ByteArrayInputStream(compressed)
        val bos = ByteArrayOutputStream()
        GZIPInputStream(bis).use { gzip ->
            val buf = ByteArray(4096)
            var read = gzip.read(buf)
            while (read >= 0) {
                bos.write(buf, 0, read)
                read = gzip.read(buf)
            }
        }
        return bos.toByteArray()
    }

    private fun sha256Hex(data: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(data)
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun serializePayload(metadata: BackupExportMetadata, snapshot: LocalBackupSnapshot): JSONObject {
        val metaObj = JSONObject().apply {
            put("formatVersion", metadata.formatVersion)
            put("dbVersion", metadata.dbVersion)
            put("createdAtMillis", metadata.createdAtMillis)
            put("userId", metadata.userId)
            put("profileName", metadata.profileName)
            put("tradeCount", metadata.tradeCount)
            put("strategyCount", metadata.strategyCount)
            put("candleCount", metadata.candleCount)
            put("dailySummaryCount", metadata.dailySummaryCount)
            put("calibrationCount", metadata.calibrationCount)
            put("orderLedgerCount", metadata.orderLedgerCount)
            put("includesCredentials", false)
        }

        val profileObj = snapshot.userProfile?.let { p ->
            JSONObject().apply {
                put("userId", p.userId)
                put("displayName", p.displayName)
                put("email", p.email ?: "")
                // Never preserve LIVE mode flag inside backup artifacts
                put("executionMode", ExecutionMode.SIMULATION.name)
                put("simulationBalance", p.simulationBalance)
                put("createdAtMillis", p.createdAtMillis)
                put("updatedAtMillis", p.updatedAtMillis)
            }
        }

        val riskObj = snapshot.riskPolicy?.let { r ->
            JSONObject().apply {
                put("userId", r.userId)
                put("maxTradeAmount", r.maxTradeAmount)
                put("maxDailyLoss", r.maxDailyLoss)
                put("maxDrawdown", r.maxDrawdown)
                put("maxConsecutiveLosses", r.maxConsecutiveLosses)
                put("maxDailyTrades", r.maxDailyTrades)
                put("maxPortfolioExposure", r.maxPortfolioExposure)
                put("cooldownMinutes", r.cooldownMinutes)
                put("emergencyStopped", r.emergencyStopped)
                put("autoTradeEnabled", false)
                put("createdAtMillis", r.createdAtMillis)
                put("updatedAtMillis", r.updatedAtMillis)
            }
        }

        val strategiesArr = JSONArray().apply {
            snapshot.strategies.forEach { s ->
                put(JSONObject().apply {
                    put("id", s.id)
                    put("userId", s.userId)
                    put("name", s.name)
                    put("instrument", s.instrument)
                    put("timeframe", s.timeframe)
                    put("tradeAmount", s.tradeAmount)
                    put("expirySeconds", s.expirySeconds)
                    put("rsiPeriod", s.rsiPeriod)
                    put("rsiOversold", s.rsiOversold)
                    put("rsiOverbought", s.rsiOverbought)
                    put("emaFast", s.emaFast)
                    put("emaSlow", s.emaSlow)
                    put("macdFast", s.macdFast)
                    put("macdSlow", s.macdSlow)
                    put("macdSignal", s.macdSignal)
                    put("bbPeriod", s.bbPeriod)
                    put("bbStdDev", s.bbStdDev)
                    put("minConfidence", s.minConfidence)
                    put("active", s.active)
                    put("createdAtMillis", s.createdAtMillis)
                    put("updatedAtMillis", s.updatedAtMillis)
                })
            }
        }

        val tradesArr = JSONArray().apply {
            snapshot.trades.forEach { t ->
                put(JSONObject().apply {
                    put("id", t.id)
                    put("userId", t.userId)
                    put("instrument", t.instrument)
                    put("timeframe", t.timeframe)
                    put("direction", t.direction)
                    put("mode", t.mode)
                    put("amount", t.amount)
                    put("payoutRate", t.payoutRate)
                    put("entryPrice", t.entryPrice)
                    put("exitPrice", t.exitPrice)
                    put("status", t.status)
                    put("pnl", t.pnl)
                    put("strategyName", t.strategyName)
                    put("marketRegime", t.marketRegime)
                    put("confidenceScore", t.confidenceScore)
                    put("calibratedProbability", t.calibratedProbability)
                    put("explanation", t.explanation)
                    put("createdAtMillis", t.createdAtMillis)
                    put("updatedAtMillis", t.updatedAtMillis)
                    put("executionSource", t.executionSource)
                })
            }
        }

        val summariesArr = JSONArray().apply {
            snapshot.dailySummaries.forEach { d ->
                put(JSONObject().apply {
                    put("id", d.id)
                    put("userId", d.userId)
                    put("dateKey", d.dateKey)
                    put("totalTrades", d.totalTrades)
                    put("wins", d.wins)
                    put("losses", d.losses)
                    put("netPnl", d.netPnl)
                    put("consecutiveLosses", d.consecutiveLosses)
                    put("peakDrawdown", d.peakDrawdown)
                    put("createdAtMillis", d.createdAtMillis)
                    put("updatedAtMillis", d.updatedAtMillis)
                })
            }
        }

        val ledgerArr = JSONArray().apply {
            snapshot.orderLedger.forEach { o ->
                put(JSONObject().apply {
                    put("orderId", o.orderId)
                    put("userId", o.userId)
                    put("idempotencyKey", o.idempotencyKey)
                    put("correlationId", o.correlationId)
                    put("brokerOrderId", o.brokerOrderId ?: "")
                    put("instrument", o.instrument)
                    put("timeframe", o.timeframe)
                    put("direction", o.direction)
                    put("amount", o.amount)
                    put("executionMode", o.executionMode.name)
                    put("executionSource", o.executionSource.name)
                    put("lifecycleState", o.lifecycleState.name)
                    put("entryPrice", o.entryPrice)
                    put("exitPrice", o.exitPrice)
                    put("pnl", o.pnl)
                    put("expiresAtMillis", o.expiresAtMillis)
                    put("retryCount", o.retryCount)
                    put("lastError", o.lastError ?: "")
                    put("createdAtMillis", o.createdAtMillis)
                    put("updatedAtMillis", o.updatedAtMillis)
                })
            }
        }

        val calArr = JSONArray().apply {
            snapshot.mlCalibrations.forEach { c ->
                put(JSONObject().apply {
                    put("modelId", c.modelId)
                    put("sampleCount", c.sampleCount)
                    put("plattSlope", c.plattSlope)
                    put("plattIntercept", c.plattIntercept)
                    put("outOfSampleAccuracy", c.outOfSampleAccuracy)
                    put("brierScore", c.brierScore)
                    put("expectedCalibrationError", c.expectedCalibrationError)
                    put("baselineWinRate", c.baselineWinRate)
                    put("liveWinRate", c.liveWinRate)
                    put("driftStatus", c.driftStatus.name)
                    put("driftScore", c.driftScore)
                    put("driftNotes", c.driftNotes)
                    put("featureWeights", JSONObject(c.featureWeights))
                    put("lastCalibratedAtMillis", c.lastCalibratedAtMillis)
                })
            }
        }

        return JSONObject().apply {
            put("metadata", metaObj)
            if (profileObj != null) put("userProfile", profileObj)
            if (riskObj != null) put("riskPolicy", riskObj)
            put("strategies", strategiesArr)
            put("trades", tradesArr)
            put("dailySummaries", summariesArr)
            put("orderLedger", ledgerArr)
            put("mlCalibrations", calArr)
        }
    }

    private fun deserializePayload(root: JSONObject): Pair<BackupExportMetadata, LocalBackupSnapshot> {
        val m = root.getJSONObject("metadata")
        val metadata = BackupExportMetadata(
            formatVersion = m.optInt("formatVersion", 1),
            dbVersion = m.optInt("dbVersion", 7),
            createdAtMillis = m.optLong("createdAtMillis", 0L),
            userId = m.optString("userId", "local_trader"),
            profileName = m.optString("profileName", "Local Trader"),
            tradeCount = m.optInt("tradeCount", 0),
            strategyCount = m.optInt("strategyCount", 0),
            candleCount = m.optInt("candleCount", 0),
            dailySummaryCount = m.optInt("dailySummaryCount", 0),
            calibrationCount = m.optInt("calibrationCount", 0),
            orderLedgerCount = m.optInt("orderLedgerCount", 0),
            includesCredentials = false
        )

        val profile = root.optJSONObject("userProfile")?.let { p ->
            UserProfile(
                id = p.optString("userId", "local_trader"),
                userId = p.optString("userId", "local_trader"),
                displayName = p.optString("displayName", "Local Trader"),
                email = p.optString("email", "").takeIf { it.isNotBlank() },
                executionMode = ExecutionMode.SIMULATION.name,
                simulationBalance = p.optDouble("simulationBalance", 10000.0),
                lastSavedAtMillis = System.currentTimeMillis(),
                createdAtMillis = p.optLong("createdAtMillis", 0L),
                updatedAtMillis = p.optLong("updatedAtMillis", 0L)
            )
        }

        val riskPolicy = root.optJSONObject("riskPolicy")?.let { r ->
            RiskPolicy(
                id = r.optString("userId", "local_trader"),
                userId = r.optString("userId", "local_trader"),
                maxTradeAmount = r.optDouble("maxTradeAmount", 25.0),
                maxDailyLoss = r.optDouble("maxDailyLoss", 250.0),
                maxDrawdown = r.optDouble("maxDrawdown", 500.0),
                maxConsecutiveLosses = r.optInt("maxConsecutiveLosses", 3),
                maxDailyTrades = r.optInt("maxDailyTrades", 30),
                maxPortfolioExposure = r.optDouble("maxPortfolioExposure", 150.0),
                cooldownMinutes = r.optInt("cooldownMinutes", 5),
                emergencyStopped = r.optBoolean("emergencyStopped", false),
                autoTradeEnabled = false,
                createdAtMillis = r.optLong("createdAtMillis", 0L),
                updatedAtMillis = r.optLong("updatedAtMillis", 0L)
            )
        }

        val strategiesArr = root.optJSONArray("strategies") ?: JSONArray()
        val strategies = (0 until strategiesArr.length()).map { idx ->
            val s = strategiesArr.getJSONObject(idx)
            StrategyConfig(
                id = s.optString("id"),
                userId = s.optString("userId", "local_trader"),
                name = s.optString("name", "Custom Strategy"),
                instrument = s.optString("instrument", "EUR/USD"),
                timeframe = s.optString("timeframe", "1m"),
                tradeAmount = s.optDouble("tradeAmount", 25.0),
                expirySeconds = s.optInt("expirySeconds", 60),
                rsiPeriod = s.optInt("rsiPeriod", 14),
                rsiOversold = s.optInt("rsiOversold", 30),
                rsiOverbought = s.optInt("rsiOverbought", 70),
                emaFast = s.optInt("emaFast", 9),
                emaSlow = s.optInt("emaSlow", 21),
                macdFast = s.optInt("macdFast", 12),
                macdSlow = s.optInt("macdSlow", 26),
                macdSignal = s.optInt("macdSignal", 9),
                bbPeriod = s.optInt("bbPeriod", 20),
                bbStdDev = s.optDouble("bbStdDev", 2.0),
                minConfidence = s.optInt("minConfidence", 70),
                active = s.optBoolean("active", true),
                createdAtMillis = s.optLong("createdAtMillis", 0L),
                updatedAtMillis = s.optLong("updatedAtMillis", 0L)
            )
        }

        val tradesArr = root.optJSONArray("trades") ?: JSONArray()
        val trades = (0 until tradesArr.length()).map { idx ->
            val t = tradesArr.getJSONObject(idx)
            TradeRecord(
                id = t.optString("id"),
                userId = t.optString("userId", "local_trader"),
                instrument = t.optString("instrument", "EUR/USD"),
                timeframe = t.optString("timeframe", "1m"),
                direction = t.optString("direction", "CALL"),
                mode = t.optString("mode", ExecutionMode.SIMULATION.name),
                amount = t.optDouble("amount", 25.0),
                payoutRate = t.optDouble("payoutRate", 0.85),
                entryPrice = t.optDouble("entryPrice", 0.0),
                exitPrice = t.optDouble("exitPrice", 0.0),
                status = t.optString("status", "LOST"),
                pnl = t.optDouble("pnl", 0.0),
                strategyName = t.optString("strategyName", "Strategy"),
                marketRegime = t.optString("marketRegime", "SIDEWAYS"),
                confidenceScore = t.optInt("confidenceScore", 70),
                calibratedProbability = t.optDouble("calibratedProbability", 0.55),
                explanation = t.optString("explanation", ""),
                createdAtMillis = t.optLong("createdAtMillis", 0L),
                updatedAtMillis = t.optLong("updatedAtMillis", 0L),
                executionSource = ExecutionSource.safeValueOf(t.optString("executionSource")).name
            )
        }

        val sumArr = root.optJSONArray("dailySummaries") ?: JSONArray()
        val summaries = (0 until sumArr.length()).map { idx ->
            val d = sumArr.getJSONObject(idx)
            DailyPnLSummary(
                id = d.optString("id"),
                userId = d.optString("userId", "local_trader"),
                dateKey = d.optString("dateKey"),
                totalTrades = d.optInt("totalTrades", 0),
                wins = d.optInt("wins", 0),
                losses = d.optInt("losses", 0),
                netPnl = d.optDouble("netPnl", 0.0),
                consecutiveLosses = d.optInt("consecutiveLosses", 0),
                peakDrawdown = d.optDouble("peakDrawdown", 0.0),
                createdAtMillis = d.optLong("createdAtMillis", 0L),
                updatedAtMillis = d.optLong("updatedAtMillis", 0L)
            )
        }

        val ledArr = root.optJSONArray("orderLedger") ?: JSONArray()
        val orderLedger = (0 until ledArr.length()).map { idx ->
            val o = ledArr.getJSONObject(idx)
            LocalOrderLedgerEntry(
                orderId = o.optString("orderId"),
                userId = o.optString("userId", "local_trader"),
                idempotencyKey = o.optString("idempotencyKey"),
                correlationId = o.optString("correlationId"),
                brokerOrderId = o.optString("brokerOrderId", "").takeIf { it.isNotBlank() },
                instrument = o.optString("instrument", "EUR/USD"),
                timeframe = o.optString("timeframe", "1m"),
                direction = o.optString("direction", "CALL"),
                amount = o.optDouble("amount", 25.0),
                executionMode = ExecutionMode.safeValueOf(o.optString("executionMode")),
                executionSource = ExecutionSource.safeValueOf(o.optString("executionSource")),
                lifecycleState = OrderLifecycleState.safeValueOf(o.optString("lifecycleState")),
                entryPrice = o.optDouble("entryPrice", 0.0),
                exitPrice = o.optDouble("exitPrice", 0.0),
                pnl = o.optDouble("pnl", 0.0),
                expiresAtMillis = o.optLong("expiresAtMillis", 0L),
                retryCount = o.optInt("retryCount", 0),
                lastError = o.optString("lastError", "").takeIf { it.isNotBlank() },
                createdAtMillis = o.optLong("createdAtMillis", 0L),
                updatedAtMillis = o.optLong("updatedAtMillis", 0L)
            )
        }

        val calArr = root.optJSONArray("mlCalibrations") ?: JSONArray()
        val calibrations = (0 until calArr.length()).map { idx ->
            val c = calArr.getJSONObject(idx)
            val weightsObj = c.optJSONObject("featureWeights") ?: JSONObject()
            val weights = mutableMapOf<String, Double>()
            weightsObj.keys().forEach { k ->
                weights[k] = weightsObj.optDouble(k, 1.0)
            }
            LocalMlCalibrationState(
                modelId = c.optString("modelId"),
                sampleCount = c.optInt("sampleCount", 0),
                plattSlope = c.optDouble("plattSlope", 0.62),
                plattIntercept = c.optDouble("plattIntercept", 0.0),
                outOfSampleAccuracy = c.optDouble("outOfSampleAccuracy", 0.58),
                brierScore = c.optDouble("brierScore", 0.24),
                expectedCalibrationError = c.optDouble("expectedCalibrationError", 0.05),
                baselineWinRate = c.optDouble("baselineWinRate", 0.55),
                liveWinRate = c.optDouble("liveWinRate", 0.55),
                driftStatus = DriftStatus.safeValueOf(c.optString("driftStatus")),
                driftScore = c.optDouble("driftScore", 0.0),
                driftNotes = c.optString("driftNotes", ""),
                featureWeights = weights,
                lastCalibratedAtMillis = c.optLong("lastCalibratedAtMillis", 0L)
            )
        }

        return metadata to LocalBackupSnapshot(
            userProfile = profile,
            strategies = strategies,
            riskPolicy = riskPolicy,
            trades = trades,
            dailySummaries = summaries,
            orderLedger = orderLedger,
            mlCalibrations = calibrations,
            recentCandlesCount = metadata.candleCount
        )
    }
}
