package com.navapp.auto.phone

import org.junit.Assert.*
import org.junit.Test

class KakaoRouteChecksTest {
    private val path = listOf(37.50 to 127.00, 37.50 to 127.01, 37.51 to 127.01)
    @Test fun acceptsPointsAlongSegmentsInOrder() {
        assertTrue(KakaoRouteChecks.passesInOrder(path, listOf(37.50 to 127.005, 37.505 to 127.01)))
    }
    @Test fun rejectsMissingOrOutOfOrderPoints() {
        assertFalse(KakaoRouteChecks.passesInOrder(path, listOf(37.52 to 127.02)))
        assertFalse(KakaoRouteChecks.passesInOrder(path, listOf(37.505 to 127.01, 37.50 to 127.005)))
    }
    @Test fun rejectsAbsentGeometry() { assertFalse(KakaoRouteChecks.passesInOrder(emptyList(), emptyList())) }
}
