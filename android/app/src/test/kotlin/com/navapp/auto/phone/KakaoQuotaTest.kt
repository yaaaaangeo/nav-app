package com.navapp.auto.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KakaoQuotaTest {
    @Test fun allTabletsTogetherStayUnderTheFreeDailyQuota() {
        // 카카오 무료 범위: 하루 10만 건. 앱 키 하나를 최대 9대가 같이 쓴다.
        assertTrue(KakaoQuota.DAILY_LIMIT * 9 < 100_000)
    }

    @Test fun countResetsWhenTheKoreanDayChanges() {
        assertEquals(500, KakaoQuota.usedToday("2026-12-18", 500, "2026-12-18"))
        assertEquals(0, KakaoQuota.usedToday("2026-12-17", 9_999, "2026-12-18"))
        assertEquals(0, KakaoQuota.usedToday(null, 0, "2026-12-18"))
    }

    @Test fun requestsStopAtTheLimit() {
        assertTrue(KakaoQuota.allows(9_997, 3))
        assertFalse(KakaoQuota.allows(9_998, 3))
        assertFalse(KakaoQuota.allows(KakaoQuota.DAILY_LIMIT, 1))
    }
}
