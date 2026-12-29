package com.anongram.app.features.settings.data_storage.data

import org.junit.Assert.assertEquals
import org.junit.Test

class TinyAsrTrafficTest {
    @Test fun tinyIsSeparateAndCountedExactlyOnce() {
        val snapshot=TrafficSnapshot(wifi=mapOf(
            TrafficCategory.TINY_ASR to TrafficCounter(receivedBytes=300L),
            TrafficCategory.MODULES to TrafficCounter(receivedBytes=100L)),
            mobile=mapOf(TrafficCategory.TINY_ASR to TrafficCounter(receivedBytes=50L)))
        assertEquals(350L,snapshot.breakdownFor(TrafficNetworkScope.ALL).getValue(TrafficCategory.TINY_ASR).receivedBytes)
        assertEquals(450L,snapshot.totalReceived(TrafficNetworkScope.ALL))
        assertEquals(400L,snapshot.totalReceived(TrafficNetworkScope.WIFI))
        assertEquals(50L,snapshot.totalReceived(TrafficNetworkScope.MOBILE))
    }
}
