package com.example

import com.example.data.remote.InitializationSnapshot
import com.example.data.remote.IqOptionProtocolCodec
import com.example.data.remote.TradableActiveCandidate
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AssetAvailabilityV2Test {
    private val nowSec = System.currentTimeMillis() / 1000L

    @Test
    fun missingSnapshotDoesNotSynthesizeTradableAsset() {
        assertTrue(IqOptionProtocolCodec.resolveTradableTargets("EUR/USD", 60, null).isEmpty())
    }

    @Test
    fun closedScheduleIsNeverReturnedAsTradableFallback() {
        val json = JSONObject(
            """{"turbo":{"actives":{"1":{"id":1,"name":"front.EURUSD","enabled":true,"is_suspended":false,"schedule":[[1,2]],"option":{"profit":{"commission":15}}}}},"binary":{"actives":{}}}"""
        )
        val snapshot = IqOptionProtocolCodec.parseInitializationData(json, nowSec)
        assertNotNull(snapshot)
        assertTrue(IqOptionProtocolCodec.resolveTradableTargets("EUR/USD", 60, snapshot).isEmpty())
    }

    @Test
    fun missingBrokerFlagsAreNotTreatedAsOpen() {
        val json = JSONObject(
            """{"turbo":{"actives":{"1":{"id":1,"name":"front.EURUSD","option":{"profit":{"commission":15}}}}},"binary":{"actives":{}}}"""
        )
        val snapshot = IqOptionProtocolCodec.parseInitializationData(json, nowSec)
        assertNotNull(snapshot)
        assertTrue(IqOptionProtocolCodec.resolveTradableTargets("EUR/USD", 60, snapshot).isEmpty())
    }

    @Test
    fun freshBrokerConfirmedOpenAssetCanBeSelected() {
        val json = JSONObject(
            """{"turbo":{"actives":{"76":{"id":76,"name":"front.EURUSD-OTC","enabled":true,"is_suspended":false,"schedule":[[1,4102444800]],"option":{"profit":{"commission":13}}}}},"binary":{"actives":{}}}"""
        )
        val snapshot = IqOptionProtocolCodec.parseInitializationData(json, nowSec)
        val targets = IqOptionProtocolCodec.resolveTradableTargets("EUR/USD", 60, snapshot)
        assertEquals(1, targets.size)
        assertEquals(76, targets.first().activeId)
        assertEquals(87, targets.first().profitPercent)
        assertTrue(targets.first().payoutVerified)
    }

    @Test
    fun staleSnapshotCannotAuthorizeTrade() {
        val candidate = TradableActiveCandidate(
            activeId = 1,
            rawName = "EURUSD",
            normalizedTicker = "EURUSD",
            optionTypeId = 3,
            isOtc = false,
            enabled = true,
            isSuspended = false,
            scheduleOpen = true,
            profitPercent = 85,
            payoutVerified = true
        )
        val stale = InitializationSnapshot(
            fetchedAtMs = System.currentTimeMillis() - 120_000L,
            candidates = listOf(candidate)
        )
        assertTrue(IqOptionProtocolCodec.resolveTradableTargets("EUR/USD", 60, stale).isEmpty())
    }
}
