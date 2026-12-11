package com.example.data.remote

import com.example.model.Candle
import com.example.model.SUPPORTED_INSTRUMENTS
import com.example.security.SecretRedactor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

data class PracticeBalanceInfo(
    val balanceId: Long,
    val amount: Double,
    val currency: String
)

data class IqOptionOrderAck(
    val brokerOrderId: String,
    val entryPrice: Double,
    val expiresAtSec: Long,
    val optionTypeId: Int,
    val activeId: Int,
    val rejectedReason: String? = null,
    val activeLabel: String = "",
    val profitPercent: Int = 85,
    val isDigital: Boolean = false
) {
    val accepted: Boolean
        get() = rejectedReason == null && brokerOrderId.isNotBlank()
}

data class TradableActiveCandidate(
    val activeId: Int,
    val rawName: String,
    val normalizedTicker: String,
    val optionTypeId: Int,
    val isOtc: Boolean,
    val enabled: Boolean,
    val isSuspended: Boolean,
    val scheduleOpen: Boolean,
    val profitPercent: Int
) {
    val isTradableNow: Boolean
        get() = enabled && !isSuspended && scheduleOpen
}

data class InitializationSnapshot(
    val fetchedAtMs: Long,
    val candidates: List<TradableActiveCandidate>
)

data class DigitalInstrumentSelection(
    val activeId: Int,
    val instrumentId: String,
    val instrumentIndex: Long,
    val expirationSec: Long,
    val activeLabel: String
)

data class IqOptionSettlement(
    val optionId: String,
    val won: Boolean,
    val isDraw: Boolean,
    val pnl: Double,
    val entryPrice: Double,
    val exitPrice: Double
)

sealed interface IqOptionAuthOutcome {
    data class Success(
        val ssid: String,
        val sessionId: String,
        val balanceInfo: PracticeBalanceInfo,
        val emailMasked: String,
        val latencyMs: Double
    ) : IqOptionAuthOutcome

    data class RequiresTwoFactor(
        val twoFactorToken: String,
        val method: String,
        val detail: String
    ) : IqOptionAuthOutcome

    data class Error(
        val message: String
    ) : IqOptionAuthOutcome
}

sealed interface AuthParseResult {
    data class Success(val ssid: String) : AuthParseResult
    data class RequiresTwoFactor(val token: String, val method: String, val detail: String) : AuthParseResult
    data class Failure(val message: String) : AuthParseResult
}

/**
 * Pure protocol codec & parser for IQ Option HTTP v2 Auth and WebSocket trading frames.
 * Strictly enforces Practice (`type == 4`) account isolation.
 */
object IqOptionProtocolCodec {
    const val DEFAULT_LOGIN_URL = "https://auth.iqoption.com/api/v2/login"
    const val DEFAULT_VERIFY_2FA_URL = "https://auth.iqoption.com/api/v2/verify/2fa"
    const val DEFAULT_WS_URL = "wss://iqoption.com/echo/websocket"

    val PRIMARY_ACTIVE_IDS: Map<String, Int> = mapOf(
        "EUR/USD" to 1,
        "EUR/USD-OTC" to 76,
        "GBP/USD" to 5,
        "GBP/USD-OTC" to 77,
        "USD/JPY" to 6,
        "USD/JPY-OTC" to 79,
        "BTC/USD" to 816,
        "XAU/USD" to 74,
        "XAU/USD-OTC" to 829
    )

    val OTC_ACTIVE_IDS: Map<String, Int> = mapOf(
        "EUR/USD" to 76,
        "EUR/USD-OTC" to 76,
        "GBP/USD" to 77,
        "GBP/USD-OTC" to 77,
        "USD/JPY" to 79,
        "USD/JPY-OTC" to 79,
        "BTC/USD" to 816,
        "XAU/USD" to 829,
        "XAU/USD-OTC" to 829
    )

    fun normalizeTicker(rawName: String): String {
        var clean = rawName.trim().uppercase()
        for (prefix in listOf("FRONT.", "CRYPTO.", "FOREX.", "STOCKS.", "COMMODITIES.")) {
            if (clean.startsWith(prefix)) {
                clean = clean.removePrefix(prefix)
            }
        }
        clean = clean
            .replace("(OTC)", "-OTC")
            .replace(" OTC", "-OTC")
            .replace("/", "")
            .replace("_", "")
            .replace(" ", "")
        while (clean.contains("--")) {
            clean = clean.replace("--", "-")
        }
        return clean
    }

    fun isExplicitOtcInstrument(instrument: String): Boolean =
        normalizeTicker(instrument).endsWith("-OTC")

    fun candidateActiveIds(instrument: String, cachedActiveId: Int? = null): List<Int> {
        val list = mutableListOf<Int>()
        if (cachedActiveId != null && cachedActiveId > 0) list.add(cachedActiveId)
        if (isExplicitOtcInstrument(instrument)) {
            OTC_ACTIVE_IDS[instrument]?.let { if (it !in list) list.add(it) }
        } else {
            PRIMARY_ACTIVE_IDS[instrument]?.let { if (it !in list) list.add(it) }
            OTC_ACTIVE_IDS[instrument]?.let { if (it !in list) list.add(it) }
        }
        if (list.isEmpty()) list.add(1)
        return list
    }

    fun isWithinSchedule(scheduleArray: JSONArray?, nowEpochSec: Long): Boolean {
        if (scheduleArray == null || scheduleArray.length() == 0) return true
        for (i in 0 until scheduleArray.length()) {
            var openSec = -1L
            var closeSec = -1L
            val pairArr = scheduleArray.optJSONArray(i)
            if (pairArr != null && pairArr.length() >= 2) {
                openSec = pairArr.optLong(0, -1L)
                closeSec = pairArr.optLong(1, -1L)
            } else {
                val obj = scheduleArray.optJSONObject(i)
                if (obj != null) {
                    openSec = obj.optLong("open", -1L)
                    closeSec = obj.optLong("close", -1L)
                }
            }
            if (openSec > 10_000_000_000L) openSec /= 1000L
            if (closeSec > 10_000_000_000L) closeSec /= 1000L
            if (openSec > 0L && closeSec > openSec && nowEpochSec in openSec until closeSec) {
                return true
            }
        }
        return false
    }

    fun parseInitializationData(msgObj: JSONObject?, nowEpochSec: Long): InitializationSnapshot? {
        if (msgObj == null) return null
        val collected = mutableListOf<TradableActiveCandidate>()

        fun parseBucket(bucketName: String, optionTypeId: Int) {
            val bucket = msgObj.optJSONObject(bucketName) ?: return
            val activesObj = bucket.optJSONObject("actives")
            if (activesObj != null) {
                val keys = activesObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val item = activesObj.optJSONObject(key) ?: continue
                    extractActiveCandidate(item, key.toIntOrNull(), optionTypeId, nowEpochSec)?.let {
                        collected.add(it)
                    }
                }
            } else {
                val activesArr = bucket.optJSONArray("actives") ?: return
                for (i in 0 until activesArr.length()) {
                    val item = activesArr.optJSONObject(i) ?: continue
                    extractActiveCandidate(item, null, optionTypeId, nowEpochSec)?.let {
                        collected.add(it)
                    }
                }
            }
        }

        parseBucket("turbo", 3)
        parseBucket("binary", 1)
        if (collected.isEmpty()) return null
        return InitializationSnapshot(
            fetchedAtMs = System.currentTimeMillis(),
            candidates = collected
        )
    }

    private fun extractActiveCandidate(
        item: JSONObject,
        fallbackId: Int?,
        optionTypeId: Int,
        nowEpochSec: Long
    ): TradableActiveCandidate? {
        val activeId = item.optInt("id", fallbackId ?: -1)
        if (activeId <= 0) return null
        val rawName = item.optString("name", "").trim()
        val normalized = normalizeTicker(rawName)
        if (normalized.isBlank()) return null
        val enabled = item.optBoolean("enabled", true)
        val isSuspended = item.optBoolean("is_suspended", false)
        val scheduleOpen = isWithinSchedule(item.optJSONArray("schedule"), nowEpochSec)
        val commission = item.optJSONObject("option")
            ?.optJSONObject("profit")
            ?.optDouble("commission", Double.NaN)
        val profitPercent = if (commission != null && !commission.isNaN() && commission in 0.0..75.0) {
            (100.0 - commission).roundToInt().coerceIn(25, 99)
        } else {
            85
        }
        val isOtc = normalized.endsWith("-OTC")
        return TradableActiveCandidate(
            activeId = activeId,
            rawName = rawName,
            normalizedTicker = normalized,
            optionTypeId = optionTypeId,
            isOtc = isOtc,
            enabled = enabled,
            isSuspended = isSuspended,
            scheduleOpen = scheduleOpen,
            profitPercent = profitPercent
        )
    }

    fun resolveTradableTargets(
        instrument: String,
        expirySeconds: Int,
        initSnapshot: InitializationSnapshot?,
        cachedActiveId: Int? = null,
        fallbackProfitPercent: Int = 85
    ): List<TradableActiveCandidate> {
        val allowedTypes = when {
            expirySeconds > 300 -> listOf(1) // >5m: Binary only (never downgrade 15m to 5m/1m Turbo)
            expirySeconds >= 240 -> listOf(3) // 5m: Turbo 5m first (fallback tries Digital 5m, not 15m+ Binary)
            else -> listOf(3, 1) // 1m / 30s
        }
        val baseTicker = normalizeTicker(instrument)
        val explicitOtc = baseTicker.endsWith("-OTC")
        val rootTicker = baseTicker.removeSuffix("-OTC")
        val otcTicker = "$rootTicker-OTC"

        val ordered = mutableListOf<TradableActiveCandidate>()
        val seenKeys = HashSet<Pair<Int, Int>>()

        fun addCandidate(c: TradableActiveCandidate) {
            val key = c.activeId to c.optionTypeId
            if (seenKeys.add(key)) ordered.add(c)
        }

        if (initSnapshot != null) {
            val openMatches = initSnapshot.candidates.filter { it.isTradableNow }
            val fallbackEnabledMatches = initSnapshot.candidates.filter { it.enabled && !it.isSuspended }
            for (pool in listOf(openMatches, fallbackEnabledMatches)) {
                if (pool.isEmpty()) continue
                for (optType in allowedTypes) {
                    if (explicitOtc) {
                        pool.filter { it.normalizedTicker == otcTicker && it.optionTypeId == optType }.forEach(::addCandidate)
                    } else {
                        pool.filter { it.normalizedTicker == rootTicker && it.optionTypeId == optType }.forEach(::addCandidate)
                        pool.filter { it.normalizedTicker == otcTicker && it.optionTypeId == optType }.forEach(::addCandidate)
                    }
                }
                if (ordered.isNotEmpty()) break
            }
        }

        if (ordered.isEmpty()) {
            val fallbackIds = candidateActiveIds(instrument, cachedActiveId)
            for (optType in allowedTypes) {
                for (aid in fallbackIds) {
                    val isOtc = OTC_ACTIVE_IDS[instrument] == aid && PRIMARY_ACTIVE_IDS[instrument] != aid
                    addCandidate(
                        TradableActiveCandidate(
                            activeId = aid,
                            rawName = if (isOtc) otcTicker else rootTicker,
                            normalizedTicker = if (isOtc) otcTicker else rootTicker,
                            optionTypeId = optType,
                            isOtc = isOtc,
                            enabled = true,
                            isSuspended = false,
                            scheduleOpen = true,
                            profitPercent = fallbackProfitPercent
                        )
                    )
                }
            }
        }
        return ordered
    }

    fun summarizeOpenSupportedPairs(initSnapshot: InitializationSnapshot?): List<String> {
        if (initSnapshot == null) return emptyList()
        val openTickers = initSnapshot.candidates.filter { it.isTradableNow }.map { it.normalizedTicker }.toSet()
        return SUPPORTED_INSTRUMENTS.mapNotNull { spec ->
            val t = normalizeTicker(spec.symbol)
            when {
                t in openTickers -> spec.symbol
                !t.endsWith("-OTC") && "$t-OTC" in openTickers -> "${spec.symbol} (OTC)"
                else -> null
            }
        }.distinct()
    }

    fun isTerminalAccountOrStakeError(reason: String?): Boolean {
        val lower = reason.orEmpty().lowercase()
        if (lower.isBlank()) return false
        return lower.contains("insufficient") ||
            lower.contains("not enough") ||
            lower.contains("balance") ||
            lower.contains("unauthorized") ||
            lower.contains("forbidden") ||
            lower.contains("blocked") ||
            lower.contains("minimum amount") ||
            lower.contains("min amount") ||
            lower.contains("maximum amount") ||
            lower.contains("max amount")
    }

    fun isRetryableAvailabilityError(reason: String?): Boolean {
        if (isTerminalAccountOrStakeError(reason)) return false
        val lower = reason.orEmpty().lowercase()
        return lower.isBlank() ||
            lower.contains("not available") ||
            lower.contains("cannot purchase") ||
            lower.contains("purchase") ||
            lower.contains("suspended") ||
            lower.contains("closed") ||
            lower.contains("expired") ||
            lower.contains("disabled") ||
            lower.contains("active") ||
            lower.contains("asset") ||
            lower.contains("market") ||
            lower.contains("commission") ||
            lower.contains("profit") ||
            lower.contains("time") ||
            lower.contains("late") ||
            lower.contains("status=") ||
            lower == "false"
    }

    private val digitalIsoPeriodRegex = Regex("PT(\\d+)M", RegexOption.IGNORE_CASE)
    private val digitalShortPeriodRegex = Regex("T(\\d+)M[CPS]", RegexOption.IGNORE_CASE)

    fun inferDigitalBucketPeriodSec(
        bucket: JSONObject,
        expEpochSec: Long,
        nowEpochSec: Long
    ): Long {
        val explicitPeriod = bucket.optLong("period", 0L)
        if (explicitPeriod > 0L) return explicitPeriod

        val dataArr = bucket.optJSONArray("data")
        if (dataArr != null) {
            for (j in 0 until dataArr.length()) {
                val entry = dataArr.optJSONObject(j) ?: continue
                val sym = entry.optString("symbol", "")
                    .ifBlank { entry.optString("instrument_id", "") }
                    .trim()
                if (sym.isBlank()) continue
                digitalIsoPeriodRegex.find(sym)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { mins ->
                    if (mins > 0L) return mins * 60L
                }
                digitalShortPeriodRegex.find(sym)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { mins ->
                    if (mins > 0L) return mins * 60L
                }
                break
            }
        }

        val remaining = (expEpochSec - nowEpochSec).coerceAtLeast(60L)
        return when {
            remaining >= 600L -> 900L
            remaining >= 180L -> 300L
            else -> 60L
        }
    }

    fun selectDigitalInstrument(
        instrumentsArray: JSONArray?,
        activeId: Int,
        activeLabel: String,
        direction: String,
        periodSec: Int,
        spotPrice: Double,
        nowEpochSec: Long
    ): DigitalInstrumentSelection? {
        if (instrumentsArray == null || instrumentsArray.length() == 0) return null
        val dirLower = direction.trim().lowercase()
        data class BucketMatch(
            val periodPenalty: Long,
            val remainingPenalty: Long,
            val expSec: Long,
            val bucket: JSONObject
        )
        val buckets = mutableListOf<BucketMatch>()
        for (i in 0 until instrumentsArray.length()) {
            val item = instrumentsArray.optJSONObject(i) ?: continue
            var exp = item.optLong("expiration", 0L)
            if (exp > 10_000_000_000L) exp /= 1000L
            val deadtime = item.optLong("deadtime", 30L).coerceAtLeast(10L)
            val remainingSec = exp - nowEpochSec
            if (remainingSec <= deadtime + 5L) continue

            val inferredPeriod = inferDigitalBucketPeriodSec(item, exp, nowEpochSec)
            // Strictly prevent 5m/15m requests from silently falling back to a 1m Digital bucket
            if (periodSec >= 600 && (inferredPeriod < 540L || remainingSec < 300L)) continue
            if (periodSec >= 240 && (inferredPeriod < 180L || remainingSec < 120L)) continue

            val periodPenalty = kotlin.math.abs(inferredPeriod - periodSec.toLong())
            val remainingPenalty = kotlin.math.abs(remainingSec - periodSec.toLong())
            buckets.add(BucketMatch(periodPenalty, remainingPenalty, exp, item))
        }
        if (buckets.isEmpty()) return null
        val sortedBuckets = buckets.sortedWith(
            compareBy<BucketMatch> { it.periodPenalty }
                .thenBy { it.remainingPenalty }
                .thenBy { it.expSec }
        )

        for ((_, _, exp, bucket) in sortedBuckets) {
            val dataArr = bucket.optJSONArray("data") ?: continue
            var sptMatch: DigitalInstrumentSelection? = null
            var nearestMatch: DigitalInstrumentSelection? = null
            var bestStrikeDiff = Double.MAX_VALUE

            for (j in 0 until dataArr.length()) {
                val entry = dataArr.optJSONObject(j) ?: continue
                val entryDir = entry.optString("direction", "").lowercase()
                if (entryDir.isNotEmpty() && entryDir != dirLower) continue
                val symbol = entry.optString("symbol", "")
                    .ifBlank { entry.optString("instrument_id", "") }
                    .trim()
                if (symbol.isBlank()) continue
                val idx = entry.optLong("instrument_index", bucket.optLong("index", 0L))
                val candidate = DigitalInstrumentSelection(
                    activeId = activeId,
                    instrumentId = symbol,
                    instrumentIndex = idx,
                    expirationSec = exp,
                    activeLabel = activeLabel
                )
                if (symbol.endsWith("SPT", ignoreCase = true)) {
                    sptMatch = candidate
                    break
                }
                val strike = entry.optString("strike", "").toDoubleOrNull()
                    ?: entry.optDouble("strike", Double.NaN).takeIf { !it.isNaN() }
                if (strike != null && spotPrice > 0.0) {
                    val diff = kotlin.math.abs(strike - spotPrice)
                    if (diff < bestStrikeDiff) {
                        bestStrikeDiff = diff
                        nearestMatch = candidate
                    }
                } else if (nearestMatch == null) {
                    nearestMatch = candidate
                }
            }
            if (sptMatch != null) return sptMatch
            if (nearestMatch != null) return nearestMatch
        }
        return null
    }

    fun buildLoginPayload(email: String, password: String): String =
        JSONObject()
            .put("identifier", email.trim())
            .put("password", password)
            .toString()

    fun buildVerify2faPayload(token: String, otpCode: String): String =
        JSONObject()
            .put("token", token.trim())
            .put("code", otpCode.trim())
            .toString()

    fun parseAuthResponse(
        statusCode: Int,
        rawBody: String,
        setCookieHeaders: List<String> = emptyList(),
        secretsToRedact: Array<String?> = emptyArray()
    ): AuthParseResult {
        val json = runCatching { JSONObject(rawBody) }.getOrNull()
        val dataObj = json?.optJSONObject("data")
        val codeStr = json?.optString("code", "").orEmpty().lowercase()

        var ssid = dataObj?.optString("ssid", "").orEmpty().ifBlank {
            json?.optString("ssid", "").orEmpty()
        }.trim()

        if (ssid.isBlank()) {
            for (cookieLine in setCookieHeaders) {
                for (part in cookieLine.split(";")) {
                    val trimmed = part.trim()
                    if (trimmed.startsWith("ssid=", ignoreCase = true)) {
                        val candidate = trimmed.substringAfter("=").trim()
                        if (candidate.isNotBlank()) {
                            ssid = candidate
                            break
                        }
                    }
                }
                if (ssid.isNotBlank()) break
            }
        }

        if (ssid.isNotBlank() && statusCode < 400) {
            return AuthParseResult.Success(ssid)
        }

        val twoFactorToken = dataObj?.optString("token", "").orEmpty().ifBlank {
            json?.optString("token", "").orEmpty()
        }.trim()
        val requires2fa = codeStr in setOf("verify", "verify_required", "two_factor") ||
            (twoFactorToken.isNotBlank() && ssid.isBlank())

        if (requires2fa && twoFactorToken.isNotBlank()) {
            val method = dataObj?.optString("method", "sms").orEmpty().ifBlank { "sms" }
            return AuthParseResult.RequiresTwoFactor(
                token = twoFactorToken,
                method = method,
                detail = "กรุณากรอกรหัสยืนยัน 2FA (${method.uppercase()}) จาก IQ Option"
            )
        }

        val errMsg = dataObj?.optString("message", "")?.takeIf { it.isNotBlank() }
            ?: json?.optString("message", "")?.takeIf { it.isNotBlank() }
            ?: if (statusCode in 401..403) "อีเมลหรือรหัสผ่าน IQ Option ไม่ถูกต้อง"
            else "IQ Option login failed (HTTP $statusCode)"

        val safeMsg = SecretRedactor.redact(errMsg, *secretsToRedact)
        return AuthParseResult.Failure(safeMsg)
    }

    /**
     * Strictly selects ONLY IQ Option PRACTICE balance (`type == 4`).
     * Never selects REAL money (`type == 1`). Returns null if no Practice balance exists.
     */
    fun selectPracticeBalance(balancesArray: JSONArray?): PracticeBalanceInfo? {
        if (balancesArray == null) return null
        for (i in 0 until balancesArray.length()) {
            val item = balancesArray.optJSONObject(i) ?: continue
            if (item.optInt("type", -1) == 4) {
                val id = item.optLong("id", -1L)
                if (id <= 0L) continue
                val amount = (item.optDouble("amount", 0.0) * 100.0).roundToLong() / 100.0
                val currency = item.optString("currency", "USD").ifBlank { "USD" }.uppercase()
                return PracticeBalanceInfo(balanceId = id, amount = amount, currency = currency)
            }
        }
        return null
    }

    /**
     * Computes IQ Option's aligned expiration Unix timestamp and option_type_id.
     * - `3` = Turbo options (<= 5 min): minute-aligned with 30s purchase cutoff.
     * - `1` = Binary options (> 5 min): 15-minute (900s) slot-aligned with >= 300s buffer.
     */
    fun computeExpirationTimestamp(nowEpochSec: Long, expirySeconds: Int): Pair<Long, Int> {
        val minutes = max(1, (expirySeconds + 59) / 60)
        val optionTypeId = if (minutes <= 5) 3 else 1
        if (optionTypeId == 3) {
            val currentMinute = nowEpochSec - (nowEpochSec % 60L)
            val secondsLeft = 60L - (nowEpochSec % 60L)
            val baseMinute = currentMinute + if (secondsLeft < 35L) 120L else 60L
            // IQ Option Turbo only exposes 5 slots (+1m..+5m from currentMinute).
            // Cap at +300s so 5m trades stay within Turbo slot 5 instead of requesting invalid +6m.
            val maxTurboSlot = currentMinute + 300L
            val expired = min(baseMinute + (minutes - 1) * 60L, maxTurboSlot)
            return expired to optionTypeId
        }
        val slotStep = 900L
        var binaryExpired = ((nowEpochSec / slotStep) + 1L) * slotStep
        val minLeadSec = max(300L, minutes * 60L - 120L)
        while ((binaryExpired - nowEpochSec) < minLeadSec) {
            binaryExpired += slotStep
        }
        return binaryExpired to optionTypeId
    }

    fun buildOpenOptionBody(
        practiceBalanceId: Long,
        activeId: Int,
        optionTypeId: Int,
        direction: String,
        expiredEpochSec: Long,
        amount: Double,
        profitPercent: Int
    ): JSONObject {
        val roundedAmount = (amount * 100.0).roundToLong() / 100.0
        return JSONObject()
            .put("user_balance_id", practiceBalanceId)
            .put("active_id", activeId)
            .put("option_type_id", optionTypeId)
            .put("direction", direction.lowercase())
            .put("expired", expiredEpochSec)
            .put("price", roundedAmount)
            .put("profit_percent", profitPercent)
    }

    fun normalizeCandleJson(raw: JSONObject?): Candle? {
        if (raw == null) return null
        val tsRaw = raw.optLong("from", 0L).takeIf { it > 0L }
            ?: raw.optLong("timestamp", 0L)
        if (tsRaw <= 0L) return null
        val tsMs = if (tsRaw > 10_000_000_000L) tsRaw else tsRaw * 1000L
        val openP = raw.optDouble("open", 0.0)
        val closeP = raw.optDouble("close", 0.0)
        if (openP <= 0.0 || closeP <= 0.0 || openP.isNaN() || closeP.isNaN()) return null
        val rawHigh = raw.optDouble("max", raw.optDouble("high", max(openP, closeP)))
        val rawLow = raw.optDouble("min", raw.optDouble("low", min(openP, closeP)))
        val volume = max(0.0, raw.optDouble("volume", 0.0))
        return Candle(
            timestampMillis = tsMs,
            open = openP,
            high = max(rawHigh, max(openP, closeP)),
            low = min(rawLow, min(openP, closeP)),
            close = closeP,
            volume = volume
        )
    }

    fun parseCandlesArray(candlesArray: JSONArray?): List<Candle> {
        if (candlesArray == null) return emptyList()
        val parsed = mutableListOf<Candle>()
        for (i in 0 until candlesArray.length()) {
            normalizeCandleJson(candlesArray.optJSONObject(i))?.let { parsed.add(it) }
        }
        return parsed.sortedBy { it.timestampMillis }
    }

    fun parseCandleGeneratedTick(msg: JSONObject?): Triple<Int, Int, Candle>? {
        if (msg == null) return null
        val activeId = msg.optInt("active_id", 0)
        val size = msg.optInt("size", 60)
        if (activeId <= 0) return null
        val candle = normalizeCandleJson(msg) ?: return null
        return Triple(activeId, size, candle)
    }

    fun parseOpenOptionResponse(
        frame: JSONObject,
        expiredEpochSec: Long,
        optionTypeId: Int,
        activeId: Int,
        fallbackEntryPrice: Double
    ): IqOptionOrderAck {
        val statusCode = frame.optInt("status", 0)
        val msg = frame.optJSONObject("msg")
        val optionId = msg?.opt("id")?.toString()?.takeIf { it.isNotBlank() && it != "null" }
            ?: msg?.opt("option_id")?.toString()?.takeIf { it.isNotBlank() && it != "null" }

        if ((statusCode >= 4000) || optionId == null) {
            val errorsFirst = msg?.optJSONArray("errors")?.opt(0)?.toString()?.takeIf { it.isNotBlank() && it != "null" }
            val detail = msg?.optString("message", "")?.takeIf { it.isNotBlank() }
                ?: msg?.optString("reason", "")?.takeIf { it.isNotBlank() }
                ?: msg?.optString("error", "")?.takeIf { it.isNotBlank() }
                ?: msg?.optString("text", "")?.takeIf { it.isNotBlank() }
                ?: errorsFirst
                ?: frame.opt("msg")?.toString()?.takeIf { it.isNotBlank() && it != "null" && it != "false" }
                ?: "IQ Option ปฏิเสธคำสั่ง Practice (status=$statusCode)"
            return IqOptionOrderAck(
                brokerOrderId = "",
                entryPrice = fallbackEntryPrice,
                expiresAtSec = expiredEpochSec,
                optionTypeId = optionTypeId,
                activeId = activeId,
                rejectedReason = detail
            )
        }

        val rawEntryPrice = msg?.optDouble("value", Double.NaN)?.takeIf { !it.isNaN() && it > 0.0 }
            ?: msg?.optDouble("price_open", Double.NaN)?.takeIf { !it.isNaN() && it > 0.0 }
            ?: msg?.optDouble("open_quote", Double.NaN)?.takeIf { !it.isNaN() && it > 0.0 }
            ?: fallbackEntryPrice
        val entryPrice = normalizeQuoteScale(rawEntryPrice, fallbackEntryPrice)

        return IqOptionOrderAck(
            brokerOrderId = optionId,
            entryPrice = entryPrice,
            expiresAtSec = expiredEpochSec,
            optionTypeId = optionTypeId,
            activeId = activeId,
            rejectedReason = null
        )
    }

    fun normalizeQuoteScale(rawQuote: Double, referenceQuote: Double): Double {
        if (rawQuote.isNaN() || rawQuote.isInfinite() || rawQuote <= 0.0) return referenceQuote
        if (referenceQuote.isNaN() || referenceQuote.isInfinite() || referenceQuote <= 0.0) return rawQuote
        val ratio = rawQuote / referenceQuote
        if (ratio in 0.2..5.0) return rawQuote
        for (divisor in doubleArrayOf(1_000_000.0, 100_000.0, 10_000.0, 1_000.0, 100.0)) {
            val scaled = rawQuote / divisor
            if (scaled / referenceQuote in 0.5..2.0) return scaled
        }
        return rawQuote
    }

    fun JSONObject.optCleanString(key: String): String {
        if (!has(key) || isNull(key)) return ""
        val raw = optString(key, "").trim()
        return if (raw.equals("null", ignoreCase = true)) "" else raw
    }

    fun extractCandidateIds(obj: JSONObject?, vararg keys: String): List<String> {
        if (obj == null) return emptyList()
        val out = mutableListOf<String>()
        for (key in keys) {
            if (!obj.has(key) || obj.isNull(key)) continue
            val value = obj.opt(key) ?: continue
            when (value) {
                is JSONArray -> {
                    for (i in 0 until value.length()) {
                        val el = value.opt(i)?.toString()?.trim()
                        if (!el.isNullOrBlank() && !el.equals("null", ignoreCase = true)) {
                            out.add(el)
                        }
                    }
                }
                else -> {
                    val str = value.toString().trim()
                    if (str.isNotBlank() && !str.equals("null", ignoreCase = true)) {
                        if (str.startsWith("[") && str.endsWith("]")) {
                            str.removeSurrounding("[", "]").split(",").forEach { part ->
                                val cleanPart = part.trim().removeSurrounding("\"")
                                if (cleanPart.isNotBlank() && !cleanPart.equals("null", ignoreCase = true)) {
                                    out.add(cleanPart)
                                }
                            }
                        } else {
                            out.add(str)
                        }
                    }
                }
            }
        }
        return out.distinct()
    }

    fun normalizeBrokerAmount(rawValue: Double?, referenceStake: Double): Double {
        if (rawValue == null || rawValue.isNaN() || rawValue.isInfinite()) return 0.0
        val sign = if (rawValue < 0.0) -1.0 else 1.0
        val absVal = kotlin.math.abs(rawValue)
        if (absVal == 0.0) return 0.0
        val ref = if (referenceStake > 0.0 && !referenceStake.isNaN() && !referenceStake.isInfinite()) referenceStake else 0.0

        val candidates = buildList {
            add(absVal)
            if (absVal >= 1_000.0) add(absVal / 1_000_000.0)
        }

        if (ref > 0.0) {
            val plausible = candidates.filter { it in (ref * 0.1)..(ref * 5.0) }
            if (plausible.isNotEmpty()) {
                val best = plausible.minByOrNull { cand ->
                    if (cand > ref) cand / ref else ref / cand
                }!!
                return sign * ((best * 100.0).roundToLong() / 100.0)
            }
            if (absVal >= 50_000.0 && absVal >= ref * 500.0) {
                val micro = absVal / 1_000_000.0
                return sign * ((micro * 100.0).roundToLong() / 100.0)
            }
        } else if (absVal >= 100_000.0) {
            val micro = absVal / 1_000_000.0
            return sign * ((micro * 100.0).roundToLong() / 100.0)
        }
        return sign * ((absVal * 100.0).roundToLong() / 100.0)
    }

    fun normalizeInvestAmount(rawValue: Double?, fallbackStake: Double): Double {
        val safeFallback = fallbackStake.takeIf { !it.isNaN() && !it.isInfinite() && it > 0.0 } ?: 0.0
        if (rawValue == null || rawValue.isNaN() || rawValue.isInfinite() || rawValue <= 0.0) {
            return safeFallback
        }
        val normalized = normalizeBrokerAmount(rawValue, safeFallback)
        if (safeFallback > 0.0 && normalized !in (safeFallback * 0.2)..(safeFallback * 5.0)) {
            return safeFallback
        }
        return if (normalized > 0.0) normalized else safeFallback
    }

    fun normalizeSignedBrokerPnl(rawPnl: Double, invested: Double): Double {
        if (rawPnl.isNaN() || rawPnl.isInfinite()) return 0.0
        val sign = if (rawPnl < 0.0) -1.0 else 1.0
        val absPnl = kotlin.math.abs(rawPnl)
        val scaled = when {
            invested > 0.0 && absPnl > invested * 5.0 -> normalizeBrokerAmount(absPnl, invested)
            absPnl >= 100_000.0 -> absPnl / 1_000_000.0
            else -> absPnl
        }
        val signed = sign * scaled
        val bounded = if (invested > 0.0) {
            signed.coerceIn(-invested, invested * 5.0)
        } else {
            signed.coerceIn(-100_000.0, 200_000.0)
        }
        return (bounded * 100.0).roundToLong() / 100.0
    }

    fun parseOptionSettlement(
        msg: JSONObject,
        fallbackStake: Double,
        fallbackEntryPrice: Double,
        fallbackOptionId: String? = null
    ): IqOptionSettlement? {
        val resultObj = msg.optJSONObject("result")
            ?: msg.optJSONObject("option")
            ?: msg
        val winStr = resultObj.optCleanString("win")
            .ifBlank { resultObj.optCleanString("result") }
            .ifBlank { msg.optCleanString("win") }
            .ifBlank { msg.optCleanString("result") }
            .lowercase()
        val statusStr = resultObj.optCleanString("status")
            .ifBlank { msg.optCleanString("status") }
            .lowercase()
        val closeTime = resultObj.optLong("close_time", 0L)
        val hasCloseQuote = !resultObj.optDouble("close_value", Double.NaN).isNaN() ||
            !resultObj.optDouble("exp_value", Double.NaN).isNaN() ||
            !resultObj.optDouble("close_quote", Double.NaN).isNaN()
        val isClosed = resultObj.optBoolean("is_closed", false) ||
            msg.optBoolean("is_closed", false) ||
            statusStr in setOf("closed", "finished", "settled") ||
            winStr in setOf("win", "loose", "loss", "lose", "equal", "draw") ||
            (closeTime > 0L && hasCloseQuote)
        if (!isClosed) {
            return null
        }

        val candidateIds = (
            extractCandidateIds(resultObj, "id", "option_id", "external_id") +
                extractCandidateIds(msg, "id", "option_id", "external_id")
            ).distinct()
        val optId = candidateIds.firstOrNull { id ->
            fallbackOptionId.isNullOrBlank() || id == fallbackOptionId.trim()
        } ?: fallbackOptionId?.trim()?.takeIf { it.isNotBlank() } ?: return null

        val rawInvested = resultObj.optDouble("amount", Double.NaN)
            .takeIf { !it.isNaN() && it > 0.0 }
            ?: resultObj.optDouble("invest", Double.NaN).takeIf { !it.isNaN() && it > 0.0 }
            ?: resultObj.optDouble("price", Double.NaN).takeIf { !it.isNaN() && it > 0.0 }
            ?: msg.optDouble("amount", Double.NaN).takeIf { !it.isNaN() && it > 0.0 }
        val invested = normalizeInvestAmount(rawInvested, fallbackStake)
        val rawWinAmount = listOf(
            resultObj.optDouble("win_amount", Double.NaN),
            resultObj.optDouble("win_enrolled_amount", Double.NaN),
            resultObj.optDouble("profit_amount", Double.NaN),
            resultObj.optDouble("profit_enrolled", Double.NaN),
            resultObj.optDouble("close_profit", Double.NaN),
            resultObj.optDouble("close_profit_enrolled", Double.NaN),
            msg.optDouble("win_amount", Double.NaN),
            msg.optDouble("win_enrolled_amount", Double.NaN),
            msg.optDouble("profit_amount", Double.NaN),
            msg.optDouble("close_profit", Double.NaN)
        ).firstOrNull { !it.isNaN() && it >= 0.0 }
        val winAmount = rawWinAmount?.let { normalizeBrokerAmount(it, invested) }
        val explicitNetPnl = listOf(
            resultObj.optDouble("pnl_realized", Double.NaN),
            resultObj.optDouble("pnl_net", Double.NaN),
            msg.optDouble("pnl_realized", Double.NaN),
            msg.optDouble("pnl_net", Double.NaN)
        ).firstOrNull { !it.isNaN() }?.let { normalizeSignedBrokerPnl(it, invested) }

        val entryRaw = resultObj.optDouble("value", Double.NaN)
            .takeIf { !it.isNaN() && it > 0.0 }
            ?: resultObj.optDouble("price_open", Double.NaN).takeIf { !it.isNaN() && it > 0.0 }
            ?: resultObj.optDouble("open_quote", Double.NaN).takeIf { !it.isNaN() && it > 0.0 }
            ?: fallbackEntryPrice
        val entryP = normalizeQuoteScale(entryRaw, fallbackEntryPrice)
        val exitRaw = resultObj.optDouble("close_value", Double.NaN)
            .takeIf { !it.isNaN() && it > 0.0 }
            ?: resultObj.optDouble("exp_value", Double.NaN).takeIf { !it.isNaN() && it > 0.0 }
            ?: resultObj.optDouble("close_quote", Double.NaN).takeIf { !it.isNaN() && it > 0.0 }
            ?: entryP
        val exitP = normalizeQuoteScale(exitRaw, entryP)

        val explicitDraw = winStr in setOf("equal", "draw")
        val explicitLoss = winStr in setOf("loose", "loss", "lose")
        val explicitWin = winStr == "win"
        val inferredDraw = !explicitLoss && !explicitWin && winAmount != null && winAmount > 0.0 && kotlin.math.abs(winAmount - invested) < 0.01
        val isDraw = explicitDraw || inferredDraw
        val inferredWin = !explicitLoss && !isDraw && (
            (winAmount != null && winAmount > invested + 0.01) ||
                (explicitNetPnl != null && explicitNetPnl > 0.01)
            )
        val inferredLoss = !explicitWin && !isDraw && !inferredWin && (
            (winAmount != null && winAmount == 0.0) ||
                (explicitNetPnl != null && explicitNetPnl < -0.01)
            )
        if (!explicitWin && !explicitLoss && !isDraw && !inferredWin && !inferredLoss) {
            return null
        }

        val won = explicitWin || inferredWin
        val rawPnl = when {
            isDraw -> 0.0
            won -> when {
                explicitNetPnl != null && explicitNetPnl > 0.0 -> explicitNetPnl
                winAmount != null && winAmount > invested + 0.01 -> winAmount - invested
                winAmount != null && winAmount > 0.0 && winAmount < invested - 0.01 -> winAmount
                else -> invested * 0.85
            }
            else -> -invested
        }
        val boundedPnl = normalizeSignedBrokerPnl(rawPnl, invested)

        return IqOptionSettlement(
            optionId = optId,
            won = won || isDraw,
            isDraw = isDraw,
            pnl = boundedPnl,
            entryPrice = entryP,
            exitPrice = exitP
        )
    }

    fun positionMatchesOptionId(pos: JSONObject, optionId: String): Boolean {
        val target = optionId.trim()
        if (target.isBlank()) return false
        if (target in extractCandidateIds(pos, "id", "external_id", "option_id", "order_ids")) {
            return true
        }
        val rawEvent = pos.optJSONObject("raw_event") ?: return false
        return target in extractCandidateIds(rawEvent, "id", "option_id", "external_id", "order_ids")
    }

    fun parsePositionSettlement(
        optionId: String,
        pos: JSONObject,
        fallbackStake: Double,
        fallbackEntryPrice: Double
    ): IqOptionSettlement? {
        val rawEvent = pos.optJSONObject("raw_event")
        val posStatus = pos.optCleanString("status").lowercase()
        val rawStatus = rawEvent?.optCleanString("status")?.lowercase().orEmpty()
        val rawWin = rawEvent?.optCleanString("win")
            ?.ifBlank { rawEvent.optCleanString("result") }
            ?.ifBlank { pos.optCleanString("win") }
            ?.ifBlank { pos.optCleanString("result") }
            ?.lowercase()
            .orEmpty()
        val isClosed = posStatus in setOf("closed", "finished", "settled") ||
            rawStatus in setOf("closed", "finished", "settled") ||
            rawEvent?.optBoolean("is_closed", false) == true ||
            rawWin in setOf("win", "loose", "loss", "lose", "equal", "draw") ||
            pos.optCleanString("close_reason").isNotBlank()
        if (!isClosed) return null

        val rawInvest = pos.optDouble("invest", Double.NaN).takeIf { !it.isNaN() && it > 0.0 }
            ?: pos.optDouble("invest_enrolled", Double.NaN).takeIf { !it.isNaN() && it > 0.0 }
            ?: rawEvent?.optDouble("amount", Double.NaN)?.takeIf { !it.isNaN() && it > 0.0 }
            ?: pos.optDouble("amount", Double.NaN).takeIf { !it.isNaN() && it > 0.0 }
        val invest = normalizeInvestAmount(rawInvest, fallbackStake)

        val openQRaw = pos.optDouble("open_quote", Double.NaN).takeIf { !it.isNaN() && it > 0.0 }
            ?: rawEvent?.optDouble("value", Double.NaN)?.takeIf { !it.isNaN() && it > 0.0 }
            ?: fallbackEntryPrice
        val openQ = normalizeQuoteScale(openQRaw, fallbackEntryPrice)
        val closeQRaw = pos.optDouble("close_quote", Double.NaN).takeIf { !it.isNaN() && it > 0.0 }
            ?: rawEvent?.optDouble("close_value", Double.NaN)?.takeIf { !it.isNaN() && it > 0.0 }
            ?: rawEvent?.optDouble("exp_value", Double.NaN)?.takeIf { !it.isNaN() && it > 0.0 }
            ?: openQ
        val closeQ = normalizeQuoteScale(closeQRaw, openQ)

        val rawCloseProfit = listOf(
            pos.optDouble("close_profit_enrolled", Double.NaN),
            pos.optDouble("close_profit", Double.NaN),
            rawEvent?.optDouble("win_enrolled_amount", Double.NaN) ?: Double.NaN,
            rawEvent?.optDouble("win_amount", Double.NaN) ?: Double.NaN,
            rawEvent?.optDouble("profit_amount", Double.NaN) ?: Double.NaN
        ).firstOrNull { !it.isNaN() && it >= 0.0 }
        val closeProfit = rawCloseProfit?.let { normalizeBrokerAmount(it, invest) }

        val realizedPnl = listOf(
            pos.optDouble("pnl_realized", Double.NaN),
            pos.optDouble("pnl_net", Double.NaN)
        ).firstOrNull { !it.isNaN() }?.let { normalizeSignedBrokerPnl(it, invest) }

        val genericPnl = listOf(
            pos.optDouble("pnl", Double.NaN),
            rawEvent?.optDouble("pnl", Double.NaN) ?: Double.NaN
        ).firstOrNull { !it.isNaN() }?.let { normalizeSignedBrokerPnl(it, invest) }

        val explicitPnl = realizedPnl ?: genericPnl?.takeIf { kotlin.math.abs(it) > 0.01 || closeProfit == null }

        val rawPnl = when {
            rawWin == "win" -> when {
                realizedPnl != null && realizedPnl > 0.01 -> realizedPnl
                closeProfit != null && closeProfit > invest + 0.01 -> closeProfit - invest
                explicitPnl != null && explicitPnl > 0.01 -> explicitPnl
                else -> invest * 0.85
            }
            rawWin in setOf("loose", "loss", "lose") -> -invest
            rawWin in setOf("equal", "draw") -> 0.0
            closeProfit != null && closeProfit > invest + 0.01 -> closeProfit - invest
            realizedPnl != null -> realizedPnl
            closeProfit != null && closeProfit == 0.0 -> -invest
            closeProfit != null && kotlin.math.abs(closeProfit - invest) <= 0.01 -> 0.0
            explicitPnl != null -> explicitPnl
            else -> return null
        }

        val roundedPnl = normalizeSignedBrokerPnl(rawPnl, invest)
        val isDraw = rawWin in setOf("equal", "draw") ||
            (rawWin !in setOf("loose", "loss", "lose") && kotlin.math.abs(roundedPnl) < 0.01 && closeProfit != null && closeProfit > 0.0)
        val won = rawWin == "win" || isDraw || (rawWin !in setOf("loose", "loss", "lose") && roundedPnl > 0.01)

        return IqOptionSettlement(
            optionId = optionId,
            won = won,
            isDraw = isDraw,
            pnl = roundedPnl,
            entryPrice = openQ,
            exitPrice = closeQ
        )
    }

    fun parseGetOptionsSettlement(
        msgObj: JSONObject,
        optionId: String,
        fallbackStake: Double,
        fallbackEntryPrice: Double
    ): IqOptionSettlement? {
        val root = msgObj.optJSONObject("result") ?: msgObj
        val turboObj = root.optJSONObject("turbo") ?: msgObj.optJSONObject("turbo")
        val binaryObj = root.optJSONObject("binary") ?: msgObj.optJSONObject("binary")
        val blitzObj = root.optJSONObject("blitz") ?: msgObj.optJSONObject("blitz")
        val candidateArrays = listOfNotNull(
            root.optJSONArray("closed_options"),
            msgObj.optJSONArray("closed_options"),
            root.optJSONArray("items"),
            msgObj.optJSONArray("items"),
            root.optJSONArray("options"),
            msgObj.optJSONArray("options"),
            msgObj.optJSONArray("result"),
            turboObj?.optJSONArray("closed_options"),
            turboObj?.optJSONArray("options"),
            turboObj?.optJSONArray("items"),
            binaryObj?.optJSONArray("closed_options"),
            binaryObj?.optJSONArray("options"),
            binaryObj?.optJSONArray("items"),
            blitzObj?.optJSONArray("closed_options"),
            blitzObj?.optJSONArray("options")
        )
        val cleanTarget = optionId.trim()
        for (arr in candidateArrays) {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val ids = extractCandidateIds(item, "id", "option_id", "external_id")
                if (cleanTarget !in ids) continue
                parseOptionSettlement(item, fallbackStake, fallbackEntryPrice, fallbackOptionId = cleanTarget)?.let {
                    return it
                }
            }
        }
        return null
    }

    fun maskEmail(email: String): String {
        val clean = email.trim()
        val at = clean.indexOf('@')
        if (at <= 0) return "practice@local"
        val local = clean.substring(0, at)
        val domain = clean.substring(at + 1)
        return if (local.length <= 2) "${local.first()}***@$domain" else "${local.take(2)}***@$domain"
    }
}

/**
 * Direct on-phone IQ Option Practice connector over HTTPS v2 + WSS (`wss://iqoption.com/echo/websocket`).
 * Strictly restricted to IQ Option's PRACTICE (`type == 4`) account balance.
 */
class IqOptionDirectClient(
    private val loginUrl: String = IqOptionProtocolCodec.DEFAULT_LOGIN_URL,
    private val verify2faUrl: String = IqOptionProtocolCodec.DEFAULT_VERIFY_2FA_URL,
    private val wsUrl: String = IqOptionProtocolCodec.DEFAULT_WS_URL,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val pendingRequests = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    private val closedOptions = ConcurrentHashMap<String, JSONObject>()
    private val closedPositions = ConcurrentHashMap<String, JSONObject>()
    private val activeIdCache = ConcurrentHashMap<String, Int>()
    private val activeLabelCache = ConcurrentHashMap<String, String>()
    private val digitalOrderMap = ConcurrentHashMap<String, Double>()

    @Volatile
    private var initSnapshot: InitializationSnapshot? = null

    @Volatile
    private var serverClockOffsetMs: Long = 0L

    @Volatile
    private var webSocket: WebSocket? = null

    @Volatile
    private var tickListener: ((Int, Int, Candle) -> Unit)? = null

    @Volatile
    private var disconnectListener: ((String) -> Unit)? = null

    @Volatile
    private var activeSubscribedCandleFilter: Pair<Int, Int>? = null

    @Volatile
    var isConnected: Boolean = false
        private set

    @Volatile
    var currentSsid: String = ""
        private set

    @Volatile
    var practiceBalanceId: Long? = null
        private set

    @Volatile
    var iqUserId: Long? = null
        private set

    @Volatile
    var currentPracticeBalance: Double = 0.0
        private set

    @Volatile
    var currentCurrency: String = "USD"
        private set

    @Volatile
    var currentSessionId: String = ""
        private set

    fun serverNowEpochSec(): Long =
        ((System.currentTimeMillis() + serverClockOffsetMs) / 1000L).coerceAtLeast(1L)

    fun resolvedActiveId(instrument: String): Int =
        activeIdCache[instrument] ?: IqOptionProtocolCodec.PRIMARY_ACTIVE_IDS[instrument] ?: 1

    fun resolvedActiveLabel(instrument: String): String =
        activeLabelCache[instrument] ?: instrument

    fun openSupportedInstrumentsHint(): List<String> =
        IqOptionProtocolCodec.summarizeOpenSupportedPairs(initSnapshot)

    suspend fun signInAndConnect(
        email: String,
        password: String,
        otpCode: String = "",
        twoFactorToken: String = ""
    ): IqOptionAuthOutcome = withContext(Dispatchers.IO) {
        val startedNs = System.nanoTime()
        val cleanEmail = email.trim()
        val cleanOtp = otpCode.trim()
        val cleanTfToken = twoFactorToken.trim()

        if (cleanEmail.isBlank() || !cleanEmail.contains("@")) {
            return@withContext IqOptionAuthOutcome.Error("กรุณากรอกอีเมลบัญชี IQ Option ที่ถูกต้อง")
        }
        if (password.isBlank() && (cleanTfToken.isBlank() || cleanOtp.isBlank())) {
            return@withContext IqOptionAuthOutcome.Error("กรุณากรอกรหัสผ่านบัญชี IQ Option")
        }

        disconnect()

        val authResult = try {
            if (cleanTfToken.isNotBlank() && cleanOtp.isNotBlank()) {
                postAuthJson(verify2faUrl, IqOptionProtocolCodec.buildVerify2faPayload(cleanTfToken, cleanOtp), password, cleanOtp)
            } else {
                val first = postAuthJson(loginUrl, IqOptionProtocolCodec.buildLoginPayload(cleanEmail, password), password, cleanOtp)
                if (first is AuthParseResult.RequiresTwoFactor && cleanOtp.isNotBlank()) {
                    postAuthJson(verify2faUrl, IqOptionProtocolCodec.buildVerify2faPayload(first.token, cleanOtp), password, cleanOtp)
                } else {
                    first
                }
            }
        } catch (e: Exception) {
            val safeErr = SecretRedactor.redact(e.localizedMessage, password, cleanOtp, cleanTfToken)
                .ifBlank { "ไม่สามารถติดต่อ auth.iqoption.com ได้" }
            return@withContext IqOptionAuthOutcome.Error("เชื่อมต่อ IQ Option Auth ไม่สำเร็จ: $safeErr")
        }

        when (authResult) {
            is AuthParseResult.RequiresTwoFactor -> {
                return@withContext IqOptionAuthOutcome.RequiresTwoFactor(
                    twoFactorToken = authResult.token,
                    method = authResult.method,
                    detail = authResult.detail
                )
            }
            is AuthParseResult.Failure -> {
                return@withContext IqOptionAuthOutcome.Error(authResult.message)
            }
            is AuthParseResult.Success -> {
                return@withContext completeWebSocketHandshake(
                    ssid = authResult.ssid,
                    email = cleanEmail,
                    startedNs = startedNs
                )
            }
        }
    }

    suspend fun reconnectWithSavedCredentials(
        savedSsid: String?,
        email: String,
        savedPassword: String?
    ): IqOptionAuthOutcome = withContext(Dispatchers.IO) {
        val startedNs = System.nanoTime()
        if (!savedSsid.isNullOrBlank()) {
            disconnect()
            val wsRes = completeWebSocketHandshake(savedSsid.trim(), email.trim(), startedNs)
            if (wsRes is IqOptionAuthOutcome.Success) {
                return@withContext wsRes
            }
        }
        if (!savedPassword.isNullOrBlank() && email.isNotBlank()) {
            return@withContext signInAndConnect(email = email, password = savedPassword)
        }
        IqOptionAuthOutcome.Error("เซสชัน IQ Option หมดอายุ กรุณาลงชื่อเข้าใช้อีกครั้ง")
    }

    private suspend fun completeWebSocketHandshake(
        ssid: String,
        email: String,
        startedNs: Long
    ): IqOptionAuthOutcome {
        return try {
            openWebSocket()
            val ssidResp = sendWsRaw(
                name = "ssid",
                msg = ssid,
                requestId = "ssid_${UUID.randomUUID().toString().take(8)}",
                timeoutMs = 12_000L
            )
            if (ssidResp.opt("msg") == false) {
                disconnect()
                return IqOptionAuthOutcome.Error("IQ Option WebSocket ปฏิเสธ session token (ssid)")
            }

            val balInfo = fetchPracticeBalanceInternal()
                ?: run {
                    disconnect()
                    return IqOptionAuthOutcome.Error("ไม่พบยอดบัญชี Practice (type=4) ในบัญชี IQ Option นี้ — ปฏิเสธการใช้บัญชีจริง")
                }

            currentSsid = ssid
            practiceBalanceId = balInfo.balanceId
            currentPracticeBalance = balInfo.amount
            currentCurrency = balInfo.currency
            currentSessionId = "iq_mob_${UUID.randomUUID().toString().take(10)}"
            isConnected = true

            // Preload market initialization schedule, profile user_id & position push subscriptions
            runCatching { ensureInitializationData(force = true) }
            runCatching { subscribePositionUpdates() }

            val latencyMs = ((System.nanoTime() - startedNs) / 1_000_000.0).coerceAtLeast(1.0)
            IqOptionAuthOutcome.Success(
                ssid = ssid,
                sessionId = currentSessionId,
                balanceInfo = balInfo,
                emailMasked = IqOptionProtocolCodec.maskEmail(email),
                latencyMs = latencyMs
            )
        } catch (e: Exception) {
            disconnect()
            val safeErr = SecretRedactor.redact(e.localizedMessage, ssid)
                .ifBlank { "WebSocket handshake failed" }
            IqOptionAuthOutcome.Error("เชื่อมต่อ IQ Option WebSocket ไม่สำเร็จ: $safeErr")
        }
    }

    private fun postAuthJson(
        url: String,
        jsonBody: String,
        vararg secrets: String?
    ): AuthParseResult {
        val req = Request.Builder()
            .url(url)
            .post(jsonBody.toRequestBody(jsonMediaType))
            .addHeader("Accept", "application/json")
            .addHeader("Content-Type", "application/json")
            .addHeader("User-Agent", "Mozilla/5.0")
            .build()

        httpClient.newCall(req).execute().use { resp ->
            val rawBody = resp.body?.string().orEmpty()
            val cookies = resp.headers("Set-Cookie")
            return IqOptionProtocolCodec.parseAuthResponse(
                statusCode = resp.code,
                rawBody = rawBody,
                setCookieHeaders = cookies,
                secretsToRedact = arrayOf(*secrets)
            )
        }
    }

    private suspend fun openWebSocket() {
        val openSignal = CompletableDeferred<Unit>()
        val req = Request.Builder()
            .url(wsUrl)
            .addHeader("Origin", "https://iqoption.com")
            .addHeader("User-Agent", "Mozilla/5.0")
            .build()

        val ws = httpClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                openSignal.complete(Unit)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleIncomingFrame(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val safeMsg = SecretRedactor.redact(t.localizedMessage, currentSsid)
                    .ifBlank { "IQ Option WebSocket connection lost" }
                if (!openSignal.isCompleted) {
                    openSignal.completeExceptionally(IllegalStateException(safeMsg))
                }
                isConnected = false
                failPendingRequests(safeMsg)
                disconnectListener?.invoke(safeMsg)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                isConnected = false
                val msg = if (code != 1000) "IQ Option WebSocket closed ($code)" else ""
                if (msg.isNotEmpty()) {
                    failPendingRequests(msg)
                    disconnectListener?.invoke(msg)
                }
            }
        })
        webSocket = ws
        withTimeout(12_000L) {
            openSignal.await()
        }
    }

    private fun handleIncomingFrame(rawText: String) {
        val frame = runCatching { JSONObject(rawText) }.getOrNull() ?: return
        val reqId = frame.optString("request_id", "").trim()
        if (reqId.isNotEmpty()) {
            pendingRequests.remove(reqId)?.complete(frame)
        }

        val name = frame.optString("name", "")
        when (name) {
            "timeSync" -> {
                val rawTime = frame.optLong("msg", 0L)
                if (rawTime > 0L) {
                    val serverMs = if (rawTime > 10_000_000_000L) rawTime else rawTime * 1000L
                    serverClockOffsetMs = serverMs - System.currentTimeMillis()
                }
            }
            "profile" -> {
                val msg = frame.optJSONObject("msg") ?: return
                val resultObj = msg.optJSONObject("result") ?: msg
                val uid = resultObj.optLong("id", -1L).takeIf { it > 0L }
                    ?: resultObj.optLong("user_id", -1L).takeIf { it > 0L }
                if (uid != null) iqUserId = uid
                val balances = resultObj.optJSONArray("balances") ?: return
                IqOptionProtocolCodec.selectPracticeBalance(balances)?.let { info ->
                    practiceBalanceId = info.balanceId
                    currentPracticeBalance = info.amount
                    currentCurrency = info.currency
                }
            }
            "socket-option-closed", "option-closed", "option-changed", "binary-options.option-changed", "option-archived" -> {
                val msg = frame.optJSONObject("msg") ?: return
                val payload = msg.optJSONObject("result") ?: msg.optJSONObject("option") ?: msg
                val winStr = payload.optString("win", "").let { if (it.equals("null", true)) "" else it }
                    .ifBlank { payload.optString("result", "").let { if (it.equals("null", true)) "" else it } }
                    .trim().lowercase()
                val statusStr = payload.optString("status", "").let { if (it.equals("null", true)) "" else it }.trim().lowercase()
                val isClosed = name == "socket-option-closed" ||
                    name == "option-closed" ||
                    name == "option-archived" ||
                    payload.optBoolean("is_closed", false) ||
                    statusStr in setOf("closed", "finished", "settled") ||
                    winStr in setOf("win", "loose", "loss", "lose", "equal", "draw")
                if (!isClosed) return
                val keys = (
                    IqOptionProtocolCodec.extractCandidateIds(payload, "id", "option_id", "external_id") +
                        IqOptionProtocolCodec.extractCandidateIds(msg, "id", "option_id", "external_id")
                    ).distinct()
                keys.forEach { key -> closedOptions[key] = payload }
            }
            "position-changed", "portfolio.position-changed", "positions-state" -> {
                val msg = frame.optJSONObject("msg") ?: return
                fun cacheClosedPos(pos: JSONObject) {
                    val rawEvent = pos.optJSONObject("raw_event")
                    val msgStatus = pos.optString("status", "").let { if (it.equals("null", true)) "" else it }.trim().lowercase()
                    val rawStatus = rawEvent?.optString("status", "")?.let { if (it.equals("null", true)) "" else it }?.trim()?.lowercase().orEmpty()
                    val rawWin = rawEvent?.optString("win", "")?.let { if (it.equals("null", true)) "" else it }?.trim()?.lowercase().orEmpty()
                    val isClosed = msgStatus in setOf("closed", "finished", "settled") ||
                        rawStatus in setOf("closed", "finished", "settled") ||
                        rawWin in setOf("win", "loose", "loss", "lose", "equal", "draw") ||
                        rawEvent?.optBoolean("is_closed", false) == true ||
                        pos.has("close_profit") ||
                        pos.has("close_quote")
                    if (!isClosed) return
                    val keys = (
                        IqOptionProtocolCodec.extractCandidateIds(pos, "id", "external_id", "option_id", "order_ids") +
                            IqOptionProtocolCodec.extractCandidateIds(rawEvent, "id", "option_id", "external_id", "order_ids")
                        ).distinct()
                    keys.forEach { key -> closedPositions[key] = pos }
                }
                val posArr = msg.optJSONArray("positions")
                if (posArr != null) {
                    for (i in 0 until posArr.length()) {
                        posArr.optJSONObject(i)?.let(::cacheClosedPos)
                    }
                } else {
                    cacheClosedPos(msg)
                }
            }
            "candle-generated" -> {
                val msg = frame.optJSONObject("msg") ?: return
                val parsed = IqOptionProtocolCodec.parseCandleGeneratedTick(msg) ?: return
                val listener = tickListener ?: return
                runCatching { listener.invoke(parsed.first, parsed.second, parsed.third) }
            }
        }
    }

    private fun failPendingRequests(reason: String) {
        val ex = IllegalStateException(reason)
        pendingRequests.values.forEach { it.completeExceptionally(ex) }
        pendingRequests.clear()
    }

    private suspend fun sendWsRaw(
        name: String,
        msg: Any,
        requestId: String = "req_${UUID.randomUUID().toString().take(10)}",
        timeoutMs: Long = 12_000L
    ): JSONObject = withContext(Dispatchers.IO) {
        val ws = webSocket ?: throw IllegalStateException("IQ Option WebSocket is not connected.")
        val deferred = CompletableDeferred<JSONObject>()
        pendingRequests[requestId] = deferred
        val payload = JSONObject()
            .put("name", name)
            .put("request_id", requestId)
            .put("msg", msg)
            .toString()
        val sent = ws.send(payload)
        if (!sent) {
            pendingRequests.remove(requestId)
            throw IllegalStateException("ไม่สามารถส่งคำสั่งผ่าน IQ Option WebSocket ได้")
        }
        try {
            withTimeout(timeoutMs) {
                deferred.await()
            }
        } finally {
            pendingRequests.remove(requestId)
        }
    }

    private suspend fun sendMessage(
        msgName: String,
        body: JSONObject,
        version: String = "1.0",
        timeoutMs: Long = 12_000L
    ): JSONObject {
        val envelope = JSONObject()
            .put("name", msgName)
            .put("version", version)
            .put("body", body)
        return sendWsRaw("sendMessage", envelope, timeoutMs = timeoutMs)
    }

    private suspend fun ensureInitializationData(force: Boolean = false): InitializationSnapshot? {
        val current = initSnapshot
        val nowMs = System.currentTimeMillis()
        if (!force && current != null && (nowMs - current.fetchedAtMs) < 45_000L) {
            return current
        }
        for (ver in listOf("3.0", "1.0")) {
            val resp = runCatching {
                sendMessage("get-initialization-data", JSONObject(), version = ver, timeoutMs = 12_000L)
            }.getOrNull() ?: continue
            val parsed = IqOptionProtocolCodec.parseInitializationData(resp.optJSONObject("msg"), serverNowEpochSec())
            if (parsed != null) {
                initSnapshot = parsed
                return parsed
            }
        }
        return current
    }

    private suspend fun fetchPracticeBalanceInternal(): PracticeBalanceInfo? {
        var foundFromBilling: PracticeBalanceInfo? = null
        runCatching {
            val balBody = JSONObject()
                .put("types_ids", JSONArray().put(1).put(4))
                .put("tournaments_statuses_ids", JSONArray().put(3).put(2))
            val resp = sendMessage("internal-billing.get-balances", balBody, version = "1.0")
            val arr = resp.optJSONArray("msg")
            foundFromBilling = IqOptionProtocolCodec.selectPracticeBalance(arr)
        }

        if (foundFromBilling != null && iqUserId != null) {
            return foundFromBilling
        }

        val profResp = runCatching { sendMessage("core.get-profile", JSONObject(), version = "1.0") }.getOrNull()
        val msgObj = profResp?.optJSONObject("msg")
        val resultObj = msgObj?.optJSONObject("result") ?: msgObj
        val uid = resultObj?.optLong("id", -1L)?.takeIf { it > 0L }
            ?: resultObj?.optLong("user_id", -1L)?.takeIf { it > 0L }
        if (uid != null) {
            iqUserId = uid
        }
        if (foundFromBilling != null) {
            return foundFromBilling
        }
        val arr = resultObj?.optJSONArray("balances")
        return IqOptionProtocolCodec.selectPracticeBalance(arr)
    }

    suspend fun refreshPracticeBalance(): Result<PracticeBalanceInfo> = runCatching {
        if (!isConnected) throw IllegalStateException("ยังไม่ได้เชื่อมต่อ IQ Option Practice")
        val info = fetchPracticeBalanceInternal()
            ?: throw IllegalStateException("ไม่พบบัญชี Practice (type=4)")
        practiceBalanceId = info.balanceId
        currentPracticeBalance = info.amount
        currentCurrency = info.currency
        info
    }

    suspend fun fetchCandles(
        instrument: String,
        timeframeSec: Int,
        count: Int = 120
    ): Result<List<Candle>> = runCatching {
        if (!isConnected) throw IllegalStateException("IQ Option Practice ยังไม่ได้เชื่อมต่อ")
        val initSnap = runCatching { ensureInitializationData(force = false) }.getOrNull()
        val nowSec = serverNowEpochSec()

        val preferredTargets = IqOptionProtocolCodec.resolveTradableTargets(
            instrument = instrument,
            expirySeconds = timeframeSec,
            initSnapshot = initSnap,
            cachedActiveId = activeIdCache[instrument]
        )
        val orderedIds = mutableListOf<Pair<Int, String>>()
        val seen = HashSet<Int>()
        for (target in preferredTargets) {
            if (seen.add(target.activeId)) {
                val label = if (target.isOtc && !IqOptionProtocolCodec.isExplicitOtcInstrument(instrument)) {
                    "$instrument (OTC #${target.activeId})"
                } else {
                    instrument
                }
                orderedIds.add(target.activeId to label)
            }
        }
        for (aid in IqOptionProtocolCodec.candidateActiveIds(instrument, activeIdCache[instrument])) {
            if (seen.add(aid)) {
                val isOtcFallback = IqOptionProtocolCodec.OTC_ACTIVE_IDS[instrument] == aid &&
                    IqOptionProtocolCodec.PRIMARY_ACTIVE_IDS[instrument] != aid
                orderedIds.add(aid to if (isOtcFallback) "$instrument (OTC #$aid)" else instrument)
            }
        }

        for ((activeId, label) in orderedIds) {
            val body = JSONObject()
                .put("active_id", activeId)
                .put("size", timeframeSec)
                .put("to", nowSec)
                .put("count", count.coerceIn(30, 300))
            val resp = sendMessage("get-candles", body, version = "2.0")
            val msgObj = resp.optJSONObject("msg")
            val parsed = IqOptionProtocolCodec.parseCandlesArray(msgObj?.optJSONArray("candles"))
            if (parsed.isNotEmpty()) {
                activeIdCache[instrument] = activeId
                activeLabelCache[instrument] = label
                return@runCatching parsed
            }
        }
        throw IllegalStateException("IQ Option ไม่ส่งข้อมูลแท่งเทียนสำหรับ $instrument")
    }

    suspend fun fetchCandlesForActiveId(
        activeId: Int,
        timeframeSec: Int,
        count: Int = 30
    ): Result<List<Candle>> = runCatching {
        if (!isConnected) throw IllegalStateException("IQ Option Practice ยังไม่ได้เชื่อมต่อ")
        val nowSec = serverNowEpochSec()
        val body = JSONObject()
            .put("active_id", activeId)
            .put("size", timeframeSec)
            .put("to", nowSec)
            .put("count", count.coerceIn(10, 300))
        val resp = sendMessage("get-candles", body, version = "2.0")
        val msgObj = resp.optJSONObject("msg")
        val parsed = IqOptionProtocolCodec.parseCandlesArray(msgObj?.optJSONArray("candles"))
        if (parsed.isEmpty()) {
            throw IllegalStateException("ไม่พบแท่งเทียนสำหรับ active_id=$activeId")
        }
        parsed
    }

    /**
     * Fetches extended historical candles from IQ Option by paginating backwards via `to` epoch
     * so custom strategies can be backtested across 120–1000 real historical bars.
     */
    suspend fun fetchHistoricalCandles(
        instrument: String,
        timeframeSec: Int,
        totalCount: Int = 400
    ): Result<List<Candle>> = runCatching {
        if (!isConnected) throw IllegalStateException("IQ Option Practice ยังไม่ได้เชื่อมต่อ")
        val targetCount = totalCount.coerceIn(60, 1000)
        val firstBatch = fetchCandles(
            instrument = instrument,
            timeframeSec = timeframeSec,
            count = min(300, targetCount)
        ).getOrThrow()

        if (firstBatch.size >= targetCount) {
            return@runCatching firstBatch
                .distinctBy { it.timestampMillis }
                .sortedBy { it.timestampMillis }
                .takeLast(targetCount)
        }

        val activeId = activeIdCache[instrument]
            ?: IqOptionProtocolCodec.candidateActiveIds(instrument, activeIdCache[instrument]).firstOrNull()
            ?: 1
        val collected = LinkedHashMap<Long, Candle>()
        firstBatch.forEach { collected[it.timestampMillis] = it }

        var earliestEpochSec = (firstBatch.minOfOrNull { it.timestampMillis } ?: (serverNowEpochSec() * 1000L)) / 1000L
        var batchCalls = 1
        while (collected.size < targetCount && batchCalls < 4) {
            val remaining = (targetCount - collected.size).coerceIn(30, 300)
            val queryToSec = max(1L, earliestEpochSec - 1L)
            val body = JSONObject()
                .put("active_id", activeId)
                .put("size", timeframeSec)
                .put("to", queryToSec)
                .put("count", remaining)
            val resp = sendMessage("get-candles", body, version = "2.0")
            val msgObj = resp.optJSONObject("msg")
            val older = IqOptionProtocolCodec.parseCandlesArray(msgObj?.optJSONArray("candles"))
            if (older.isEmpty()) break

            var addedNew = 0
            for (bar in older) {
                if (!collected.containsKey(bar.timestampMillis)) {
                    collected[bar.timestampMillis] = bar
                    addedNew++
                }
            }
            val nextEarliestSec = (older.minOfOrNull { it.timestampMillis } ?: 0L) / 1000L
            if (addedNew == 0 || nextEarliestSec <= 0L || nextEarliestSec >= earliestEpochSec) break
            earliestEpochSec = nextEarliestSec
            batchCalls++
        }

        collected.values
            .sortedBy { it.timestampMillis }
            .takeLast(targetCount)
    }

    fun subscribePositionUpdates() {
        val ws = webSocket ?: return
        if (!isConnected) return
        val balId = practiceBalanceId
        val uid = iqUserId
        val instrumentTypes = listOf("turbo-option", "binary-option", "digital-option", "blitz-option")
        for (instType in instrumentTypes) {
            val filters = JSONObject().put("instrument_type", instType)
            if (uid != null && uid > 0L) filters.put("user_id", uid)
            if (balId != null && balId > 0L) filters.put("user_balance_id", balId)
            for (ver in listOf("3.0", "2.0")) {
                val payload = JSONObject()
                    .put("name", "subscribeMessage")
                    .put("request_id", "subpos_${instType}_${UUID.randomUUID().toString().take(6)}")
                    .put(
                        "msg",
                        JSONObject()
                            .put("name", "portfolio.position-changed")
                            .put("version", ver)
                            .put("params", JSONObject().put("routingFilters", filters))
                    )
                    .toString()
                runCatching { ws.send(payload) }
            }
        }
        // Subscribe to binary/turbo option-changed & socket-option-closed events
        for (optEvent in listOf("socket-option-closed", "binary-options.option-changed", "option-closed")) {
            val optFilters = JSONObject().apply {
                if (uid != null && uid > 0L) put("user_id", uid)
                if (balId != null && balId > 0L) put("user_balance_id", balId)
            }
            val payload = JSONObject()
                .put("name", "subscribeMessage")
                .put("request_id", "subopt_${UUID.randomUUID().toString().take(6)}")
                .put(
                    "msg",
                    JSONObject()
                        .put("name", optEvent)
                        .put("version", "1.0")
                        .put("params", JSONObject().put("routingFilters", optFilters))
                )
                .toString()
            runCatching { ws.send(payload) }
        }
    }

    fun clearCandleSubscription() {
        tickListener = null
        disconnectListener = null
        val prev = activeSubscribedCandleFilter
        activeSubscribedCandleFilter = null
        val ws = webSocket
        if (prev != null && ws != null && isConnected) {
            val unsubPayload = JSONObject()
                .put("name", "unsubscribeMessage")
                .put("request_id", "unsub_${UUID.randomUUID().toString().take(8)}")
                .put(
                    "msg",
                    JSONObject()
                        .put("name", "candle-generated")
                        .put(
                            "params",
                            JSONObject().put(
                                "routingFilters",
                                JSONObject()
                                    .put("active_id", prev.first)
                                    .put("size", prev.second)
                            )
                        )
                )
                .toString()
            runCatching { ws.send(unsubPayload) }
        }
    }

    fun subscribeLiveCandles(
        instrument: String,
        timeframeSec: Int,
        onCandle: (Candle) -> Unit,
        onDisconnected: (String) -> Unit
    ) {
        val activeId = activeIdCache[instrument] ?: IqOptionProtocolCodec.PRIMARY_ACTIVE_IDS[instrument] ?: 1
        val prev = activeSubscribedCandleFilter
        if (prev != null && prev != (activeId to timeframeSec)) {
            clearCandleSubscription()
        }
        tickListener = { incomingActiveId, incomingSize, candle ->
            if (incomingActiveId == activeId && incomingSize == timeframeSec) {
                onCandle(candle)
            }
        }
        disconnectListener = onDisconnected
        val ws = webSocket ?: return
        activeSubscribedCandleFilter = activeId to timeframeSec
        val subPayload = JSONObject()
            .put("name", "subscribeMessage")
            .put("request_id", "sub_${UUID.randomUUID().toString().take(8)}")
            .put(
                "msg",
                JSONObject()
                    .put("name", "candle-generated")
                    .put(
                        "params",
                        JSONObject().put(
                            "routingFilters",
                            JSONObject()
                                .put("active_id", activeId)
                                .put("size", timeframeSec)
                        )
                    )
            )
            .toString()
        runCatching { ws.send(subPayload) }
        runCatching { subscribePositionUpdates() }
    }

    suspend fun placePracticeOption(
        instrument: String,
        direction: String,
        amount: Double,
        expirySeconds: Int,
        fallbackEntryPrice: Double,
        preferDigital: Boolean = false
    ): Result<IqOptionOrderAck> = runCatching {
        val balId = practiceBalanceId
        if (!isConnected || balId == null || balId <= 0L) {
            throw IllegalStateException("บัญชี IQ Option Practice ยังไม่ได้เชื่อมต่อ")
        }

        val refreshed = refreshPracticeBalance().getOrNull()
        val usableBal = refreshed?.amount ?: currentPracticeBalance
        if (amount > usableBal) {
            throw IllegalArgumentException(
                "ยอด Practice คงเหลือ ($${String.format("%.2f", usableBal)}) ไม่พอสำหรับไม้ละ $${String.format("%.2f", amount)}"
            )
        }

        if (preferDigital) {
            val preferredDigitalAck = runCatching {
                tryPlaceDigitalOption(
                    balId = balId,
                    instrument = instrument,
                    direction = direction,
                    amount = amount,
                    expirySeconds = expirySeconds,
                    fallbackEntryPrice = fallbackEntryPrice
                )
            }.getOrNull()
            if (preferredDigitalAck != null && preferredDigitalAck.accepted) {
                activeIdCache[instrument] = preferredDigitalAck.activeId
                activeLabelCache[instrument] = preferredDigitalAck.activeLabel
                refreshPracticeBalance()
                return@runCatching preferredDigitalAck
            }
            if (preferredDigitalAck != null &&
                IqOptionProtocolCodec.isTerminalAccountOrStakeError(preferredDigitalAck.rejectedReason)
            ) {
                return@runCatching preferredDigitalAck
            }
        }

        val spec = SUPPORTED_INSTRUMENTS.firstOrNull { it.symbol == instrument } ?: SUPPORTED_INSTRUMENTS.first()
        val defaultProfit = (spec.payoutRate * 100.0).roundToInt()

        var snap = runCatching { ensureInitializationData(force = false) }.getOrNull()
        val cachedId = activeIdCache[instrument]?.takeIf { aid ->
            snap == null || snap.candidates.any { it.activeId == aid && it.isTradableNow }
        }
        val triedKeys = HashSet<Triple<Int, Int, Int>>()
        var targets = IqOptionProtocolCodec.resolveTradableTargets(
            instrument = instrument,
            expirySeconds = expirySeconds,
            initSnapshot = snap,
            cachedActiveId = cachedId,
            fallbackProfitPercent = defaultProfit
        )

        var lastRejectedAck: IqOptionOrderAck? = null
        var refreshedOnce = false
        var idx = 0
        while (idx < targets.size) {
            val target = targets[idx]
            idx++
            val key = Triple(target.activeId, target.optionTypeId, target.profitPercent)
            if (!triedKeys.add(key)) continue

            val effectiveExpirySec = if (target.optionTypeId == 1) max(expirySeconds, 600) else min(max(expirySeconds, 60), 300)
            val nowSec = serverNowEpochSec()
            val (expiredSec, optionTypeId) = IqOptionProtocolCodec.computeExpirationTimestamp(nowSec, effectiveExpirySec)
            val body = IqOptionProtocolCodec.buildOpenOptionBody(
                practiceBalanceId = balId,
                activeId = target.activeId,
                optionTypeId = optionTypeId,
                direction = direction,
                expiredEpochSec = expiredSec,
                amount = amount,
                profitPercent = target.profitPercent
            )
            val resp = sendMessage("binary-options.open-option", body, version = "1.0")
            val ack = IqOptionProtocolCodec.parseOpenOptionResponse(
                frame = resp,
                expiredEpochSec = expiredSec,
                optionTypeId = optionTypeId,
                activeId = target.activeId,
                fallbackEntryPrice = fallbackEntryPrice
            )
            val targetLabel = if (target.isOtc && !IqOptionProtocolCodec.isExplicitOtcInstrument(instrument)) {
                "$instrument (OTC #${target.activeId})"
            } else {
                instrument
            }

            if (ack.accepted) {
                activeIdCache[instrument] = target.activeId
                activeLabelCache[instrument] = targetLabel
                refreshPracticeBalance()
                return@runCatching ack.copy(
                    activeLabel = targetLabel,
                    profitPercent = target.profitPercent
                )
            }

            if (activeIdCache[instrument] == target.activeId) {
                activeIdCache.remove(instrument)
            }
            lastRejectedAck = ack.copy(activeLabel = targetLabel)
            if (IqOptionProtocolCodec.isTerminalAccountOrStakeError(ack.rejectedReason)) {
                return@runCatching lastRejectedAck
            }

            if (!refreshedOnce) {
                refreshedOnce = true
                val freshSnap = runCatching { ensureInitializationData(force = true) }.getOrNull()
                if (freshSnap != null) {
                    snap = freshSnap
                    val freshTargets = IqOptionProtocolCodec.resolveTradableTargets(
                        instrument = instrument,
                        expirySeconds = expirySeconds,
                        initSnapshot = freshSnap,
                        cachedActiveId = null,
                        fallbackProfitPercent = defaultProfit
                    )
                    if (freshTargets.isNotEmpty()) {
                        targets = targets + freshTargets
                    }
                }
            }
        }

        // Classic Turbo/Binary unavailable right now -> probe IQ Option Digital Options fallback
        val digitalAck = if (!preferDigital) {
            runCatching {
                tryPlaceDigitalOption(
                    balId = balId,
                    instrument = instrument,
                    direction = direction,
                    amount = amount,
                    expirySeconds = expirySeconds,
                    fallbackEntryPrice = fallbackEntryPrice
                )
            }.getOrNull()
        } else {
            null
        }

        if (digitalAck != null && digitalAck.accepted) {
            activeIdCache[instrument] = digitalAck.activeId
            activeLabelCache[instrument] = digitalAck.activeLabel
            refreshPracticeBalance()
            return@runCatching digitalAck
        }

        val openHints = IqOptionProtocolCodec.summarizeOpenSupportedPairs(snap)
        val hintText = if (openHints.isNotEmpty()) {
            " • คู่ที่เปิดเทรดได้ตอนนี้: ${openHints.take(5).joinToString(", ")}"
        } else {
            ""
        }
        val baseReject = lastRejectedAck?.rejectedReason
            ?: digitalAck?.rejectedReason
            ?: "สินทรัพย์ $instrument ปิดชั่วคราวบน IQ Option"

        (lastRejectedAck ?: IqOptionOrderAck(
            brokerOrderId = "",
            entryPrice = fallbackEntryPrice,
            expiresAtSec = serverNowEpochSec() + expirySeconds,
            optionTypeId = if (expirySeconds <= 300) 3 else 1,
            activeId = resolvedActiveId(instrument)
        )).copy(rejectedReason = "$baseReject$hintText")
    }

    private suspend fun tryPlaceDigitalOption(
        balId: Long,
        instrument: String,
        direction: String,
        amount: Double,
        expirySeconds: Int,
        fallbackEntryPrice: Double
    ): IqOptionOrderAck? {
        val underlyingResp = sendMessage(
            "digital-option-instruments.get-underlying-list",
            JSONObject().put("filter_suspended", true),
            version = "1.0",
            timeoutMs = 5_000L
        )
        val underlyingArr = underlyingResp.optJSONObject("msg")?.optJSONArray("underlying") ?: return null
        val baseTicker = IqOptionProtocolCodec.normalizeTicker(instrument)
        val explicitOtc = baseTicker.endsWith("-OTC")
        val rootTicker = baseTicker.removeSuffix("-OTC")
        val otcTicker = "$rootTicker-OTC"

        val candidateUnderlyings = mutableListOf<Pair<Int, String>>()
        for (pass in 0..1) {
            for (i in 0 until underlyingArr.length()) {
                val item = underlyingArr.optJSONObject(i) ?: continue
                if (item.optBoolean("is_suspended", false)) continue
                val aid = item.optInt("active_id", -1)
                if (aid <= 0) continue
                val name = IqOptionProtocolCodec.normalizeTicker(item.optString("name", ""))
                val matches = when {
                    explicitOtc -> pass == 0 && name == otcTicker
                    pass == 0 -> name == rootTicker
                    else -> name == otcTicker
                }
                if (matches) {
                    val label = if (name.endsWith("-OTC") && !explicitOtc) "$instrument (Digital OTC #$aid)" else "$instrument (Digital #$aid)"
                    candidateUnderlyings.add(aid to label)
                }
            }
        }

        val nowSec = serverNowEpochSec()
        for ((aid, label) in candidateUnderlyings) {
            val instResp = sendMessage(
                "digital-option-instruments.get-instruments",
                JSONObject()
                    .put("instrument_type", "digital-option")
                    .put("asset_id", aid),
                version = "1.0",
                timeoutMs = 5_000L
            )
            val instArr = instResp.optJSONObject("msg")?.optJSONArray("instruments")
            val picked = IqOptionProtocolCodec.selectDigitalInstrument(
                instrumentsArray = instArr,
                activeId = aid,
                activeLabel = label,
                direction = direction,
                periodSec = expirySeconds,
                spotPrice = fallbackEntryPrice,
                nowEpochSec = nowSec
            ) ?: continue

            val roundedAmount = (amount * 100.0).roundToLong() / 100.0
            val amountStr = if (roundedAmount % 1.0 == 0.0) roundedAmount.toLong().toString() else roundedAmount.toString()
            val placeBody = JSONObject()
                .put("user_balance_id", balId)
                .put("instrument_id", picked.instrumentId)
                .put("amount", amountStr)
                .put("asset_id", aid)
                .put("instrument_index", picked.instrumentIndex)

            var lastDigitalError: String? = null
            for (ver in listOf("2.0", "1.0")) {
                val placeResp = sendMessage("digital-options.place-digital-option", placeBody, version = ver, timeoutMs = 8_000L)
                val statusCode = placeResp.optInt("status", 0)
                val msgObj = placeResp.optJSONObject("msg")
                val rawMsgVal = placeResp.opt("msg")
                val digId = msgObj?.opt("id")?.toString()?.takeIf { it.isNotBlank() && it != "null" }
                    ?: if (msgObj == null && rawMsgVal != null && rawMsgVal !is Boolean && rawMsgVal !is JSONArray) {
                        rawMsgVal.toString().takeIf { it.isNotBlank() && it != "null" && it.all { ch -> ch.isDigit() } }
                    } else null

                if (statusCode < 4000 && digId != null) {
                    digitalOrderMap[digId] = roundedAmount
                    return IqOptionOrderAck(
                        brokerOrderId = digId,
                        entryPrice = fallbackEntryPrice,
                        expiresAtSec = picked.expirationSec,
                        optionTypeId = 8,
                        activeId = aid,
                        rejectedReason = null,
                        activeLabel = label,
                        profitPercent = 85,
                        isDigital = true
                    )
                }
                lastDigitalError = msgObj?.optString("message", "")?.takeIf { it.isNotBlank() }
                    ?: msgObj?.optString("reason", "")?.takeIf { it.isNotBlank() }
                    ?: msgObj?.optString("error", "")?.takeIf { it.isNotBlank() }
                    ?: rawMsgVal?.toString()?.takeIf { it.isNotBlank() && it != "null" && it != "false" }
            }
            if (!lastDigitalError.isNullOrBlank() && IqOptionProtocolCodec.isTerminalAccountOrStakeError(lastDigitalError)) {
                return IqOptionOrderAck(
                    brokerOrderId = "",
                    entryPrice = fallbackEntryPrice,
                    expiresAtSec = picked.expirationSec,
                    optionTypeId = 8,
                    activeId = aid,
                    rejectedReason = lastDigitalError,
                    activeLabel = label
                )
            }
        }
        return null
    }

    suspend fun queryOptionResult(
        optionId: String,
        stake: Double,
        fallbackEntryPrice: Double
    ): Result<IqOptionSettlement?> = runCatching {
        val cleanId = optionId.trim()
        if (cleanId.isBlank()) return@runCatching null

        suspend fun finalizeSettlement(settlement: IqOptionSettlement): IqOptionSettlement {
            digitalOrderMap.remove(cleanId)
            runCatching { refreshPracticeBalance() }
            return settlement
        }

        // 1. Check real-time WebSocket push caches first
        closedOptions[cleanId]?.let { cached ->
            IqOptionProtocolCodec.parseOptionSettlement(cached, stake, fallbackEntryPrice, fallbackOptionId = cleanId)?.let {
                return@runCatching finalizeSettlement(it)
            }
        }
        closedPositions[cleanId]?.let { pos ->
            IqOptionProtocolCodec.parsePositionSettlement(cleanId, pos, stake, fallbackEntryPrice)?.let {
                return@runCatching finalizeSettlement(it)
            }
        }
        if (!isConnected) return@runCatching null

        val isKnownDigital = digitalOrderMap.containsKey(cleanId)
        val numericId = cleanId.toLongOrNull()

        // 2. Try binary-options.get-option + legacy get-option (standard for Turbo / Binary / Blitz)
        if (!isKnownDigital) {
            for (msgName in listOf("binary-options.get-option", "get-option")) {
                val body = JSONObject().apply {
                    if (numericId != null) put("option_id", numericId) else put("option_id", cleanId)
                }
                val resp = runCatching {
                    sendMessage(msgName, body, version = "1.0", timeoutMs = 3_000L)
                }.getOrNull()
                val msgObj = resp?.optJSONObject("msg")
                if (msgObj != null) {
                    IqOptionProtocolCodec.parseOptionSettlement(msgObj, stake, fallbackEntryPrice, fallbackOptionId = cleanId)?.let {
                        return@runCatching finalizeSettlement(it)
                    }
                }
            }
        }

        // 3. Query portfolio.get-history-positions across ALL IQ Option option types (Turbo, Binary, Digital, Blitz)
        val balId = practiceBalanceId
        val uid = iqUserId
        if (balId != null && balId > 0L) {
            val allInstrumentTypes = JSONArray()
                .put("turbo-option")
                .put("binary-option")
                .put("digital-option")
                .put("blitz-option")

            val historyBodies = listOf(
                "2.0" to JSONObject().apply {
                    if (uid != null && uid > 0L) put("user_id", uid)
                    put("user_balance_id", balId)
                    put("instrument_types", allInstrumentTypes)
                    put("limit", 50)
                    put("offset", 0)
                },
                "1.0" to JSONObject().apply {
                    if (uid != null && uid > 0L) put("user_id", uid)
                    put("user_balance_id", balId)
                    put("instrument_types", allInstrumentTypes)
                    put("limit", 50)
                    put("offset", 0)
                },
                "2.0" to JSONObject().apply {
                    put("user_balance_id", balId)
                    put("limit", 50)
                    put("offset", 0)
                }
            )
            for ((ver, histBody) in historyBodies) {
                val histResp = runCatching {
                    sendMessage(
                        "portfolio.get-history-positions",
                        histBody,
                        version = ver,
                        timeoutMs = 3_000L
                    )
                }.getOrNull()
                val posArr = histResp?.optJSONObject("msg")?.optJSONArray("positions")
                    ?: histResp?.optJSONObject("msg")?.optJSONObject("result")?.optJSONArray("positions")
                if (posArr != null && posArr.length() > 0) {
                    for (i in 0 until posArr.length()) {
                        val pos = posArr.optJSONObject(i) ?: continue
                        if (IqOptionProtocolCodec.positionMatchesOptionId(pos, cleanId)) {
                            IqOptionProtocolCodec.parsePositionSettlement(cleanId, pos, stake, fallbackEntryPrice)?.let {
                                return@runCatching finalizeSettlement(it)
                            }
                        }
                    }
                }
            }

            // 4. Query portfolio.get-position by external_id / position_id
            val getPosBody = JSONObject().apply {
                if (numericId != null) put("external_id", numericId) else put("position_id", cleanId)
            }
            val singlePosResp = runCatching {
                sendMessage("portfolio.get-position", getPosBody, version = "1.0", timeoutMs = 2_500L)
            }.getOrNull()
            val singlePosObj = singlePosResp?.optJSONObject("msg")?.optJSONObject("position")
                ?: singlePosResp?.optJSONObject("msg")
            if (singlePosObj != null && IqOptionProtocolCodec.positionMatchesOptionId(singlePosObj, cleanId)) {
                IqOptionProtocolCodec.parsePositionSettlement(cleanId, singlePosObj, stake, fallbackEntryPrice)?.let {
                    return@runCatching finalizeSettlement(it)
                }
            }

            // 5. Query get-options & get-options-v2 (turbo/binary closed_options buckets)
            if (!isKnownDigital) {
                val getOptionsRequests = listOf(
                    Triple("get-options-v2", "1.0", JSONObject().put("type", "turbo").put("user_balance_id", balId).put("limit", 50).put("offset", 0)),
                    Triple("get-options-v2", "1.0", JSONObject().put("type", "binary").put("user_balance_id", balId).put("limit", 50).put("offset", 0)),
                    Triple("get-options", "1.0", JSONObject().put("user_balance_id", balId).put("limit", 50).put("offset", 0))
                )
                for ((optCmd, ver, reqBody) in getOptionsRequests) {
                    val getOptsResp = runCatching {
                        sendMessage(optCmd, reqBody, version = ver, timeoutMs = 3_000L)
                    }.getOrNull()
                    val getOptsMsg = getOptsResp?.optJSONObject("msg")
                    if (getOptsMsg != null) {
                        IqOptionProtocolCodec.parseGetOptionsSettlement(
                            msgObj = getOptsMsg,
                            optionId = cleanId,
                            fallbackStake = stake,
                            fallbackEntryPrice = fallbackEntryPrice
                        )?.let {
                            return@runCatching finalizeSettlement(it)
                        }
                    }
                }
            }

            // 6. Query portfolio.get-positions in case position just flipped to closed before entering history
            val openPosResp = runCatching {
                sendMessage(
                    "portfolio.get-positions",
                    JSONObject()
                        .put("user_balance_id", balId)
                        .put("instrument_types", allInstrumentTypes),
                    version = "2.0",
                    timeoutMs = 3_000L
                )
            }.getOrNull()
            val openPosArr = openPosResp?.optJSONObject("msg")?.optJSONArray("positions")
            if (openPosArr != null) {
                for (i in 0 until openPosArr.length()) {
                    val pos = openPosArr.optJSONObject(i) ?: continue
                    if (IqOptionProtocolCodec.positionMatchesOptionId(pos, cleanId)) {
                        IqOptionProtocolCodec.parsePositionSettlement(cleanId, pos, stake, fallbackEntryPrice)?.let {
                            return@runCatching finalizeSettlement(it)
                        }
                    }
                }
            }
        }

        null
    }

    /**
     * Fetches one batch of recent closed positions & closed binary/turbo options from IQ Option
     * so multiple pending or candle-fallback trades can be reconciled against broker history in one pass.
     */
    suspend fun fetchRecentClosedSettlementBatch(
        targets: List<Triple<String, Double, Double>> // (brokerOrderId, stake, entryPrice)
    ): Map<String, IqOptionSettlement> = withContext(Dispatchers.IO) {
        if (!isConnected || targets.isEmpty()) return@withContext emptyMap()
        val resolved = linkedMapOf<String, IqOptionSettlement>()

        // 1. Check real-time WebSocket push caches first
        for ((optId, stake, entryP) in targets) {
            val cleanId = optId.trim()
            if (cleanId.isBlank()) continue
            closedOptions[cleanId]?.let { cached ->
                IqOptionProtocolCodec.parseOptionSettlement(cached, stake, entryP, fallbackOptionId = cleanId)?.let {
                    resolved[cleanId] = it
                }
            }
            if (!resolved.containsKey(cleanId)) {
                closedPositions[cleanId]?.let { pos ->
                    IqOptionProtocolCodec.parsePositionSettlement(cleanId, pos, stake, entryP)?.let {
                        resolved[cleanId] = it
                    }
                }
            }
        }
        if (resolved.size == targets.size) return@withContext resolved

        val balId = practiceBalanceId ?: return@withContext resolved
        val uid = iqUserId
        val allInstrumentTypes = JSONArray()
            .put("turbo-option")
            .put("binary-option")
            .put("digital-option")
            .put("blitz-option")

        val histPositions = mutableListOf<JSONObject>()
        val histBodies = listOf(
            JSONObject().apply {
                if (uid != null && uid > 0L) put("user_id", uid)
                put("user_balance_id", balId)
                put("instrument_types", allInstrumentTypes)
                put("limit", 60)
                put("offset", 0)
            },
            JSONObject().apply {
                put("user_balance_id", balId)
                put("limit", 60)
                put("offset", 0)
            }
        )
        for (histBody in histBodies) {
            val resp = runCatching {
                sendMessage("portfolio.get-history-positions", histBody, version = "2.0", timeoutMs = 3_500L)
            }.getOrNull()
            val posArr = resp?.optJSONObject("msg")?.optJSONArray("positions")
                ?: resp?.optJSONObject("msg")?.optJSONObject("result")?.optJSONArray("positions")
            if (posArr != null) {
                for (i in 0 until posArr.length()) {
                    posArr.optJSONObject(i)?.let { histPositions.add(it) }
                }
                if (histPositions.isNotEmpty()) break
            }
        }

        for ((optId, stake, entryP) in targets) {
            val cleanId = optId.trim()
            if (cleanId.isBlank() || resolved.containsKey(cleanId)) continue
            val matchedPos = histPositions.firstOrNull { IqOptionProtocolCodec.positionMatchesOptionId(it, cleanId) }
            if (matchedPos != null) {
                IqOptionProtocolCodec.parsePositionSettlement(cleanId, matchedPos, stake, entryP)?.let {
                    resolved[cleanId] = it
                }
            }
        }
        if (resolved.size == targets.size) return@withContext resolved

        // Query get-options-v2 (turbo/binary) + get-options for any remaining targets
        val optionMsgs = mutableListOf<JSONObject>()
        for ((cmd, reqBody) in listOf(
            "get-options-v2" to JSONObject().put("type", "turbo").put("user_balance_id", balId).put("limit", 60).put("offset", 0),
            "get-options-v2" to JSONObject().put("type", "binary").put("user_balance_id", balId).put("limit", 60).put("offset", 0),
            "get-options" to JSONObject().put("user_balance_id", balId).put("limit", 60).put("offset", 0)
        )) {
            val resp = runCatching { sendMessage(cmd, reqBody, version = "1.0", timeoutMs = 3_000L) }.getOrNull()
            resp?.optJSONObject("msg")?.let { optionMsgs.add(it) }
        }
        for ((optId, stake, entryP) in targets) {
            val cleanId = optId.trim()
            if (cleanId.isBlank() || resolved.containsKey(cleanId)) continue
            for (msgObj in optionMsgs) {
                val found = IqOptionProtocolCodec.parseGetOptionsSettlement(msgObj, cleanId, stake, entryP)
                if (found != null) {
                    resolved[cleanId] = found
                    break
                }
            }
        }
        resolved
    }

    suspend fun queryPersistedOrderSettlement(
        optionId: String,
        stake: Double,
        fallbackEntryPrice: Double
    ): Result<IqOptionSettlement?> = queryOptionResult(optionId, stake, fallbackEntryPrice)

    fun pingKeepAlive(): Boolean {
        val ws = webSocket ?: return false
        if (!isConnected) return false
        return runCatching {
            val frame = JSONObject()
                .put("name", "heartbeat")
                .put("msg", JSONObject().put("userTime", System.currentTimeMillis()))
            ws.send(frame.toString())
        }.getOrDefault(false)
    }

    fun disconnect() {
        isConnected = false
        currentSsid = ""
        practiceBalanceId = null
        iqUserId = null
        currentSessionId = ""
        initSnapshot = null
        serverClockOffsetMs = 0L
        activeSubscribedCandleFilter = null
        tickListener = null
        disconnectListener = null
        failPendingRequests("Disconnected")
        webSocket?.close(1000, "Practice session closed")
        webSocket = null
    }
}
