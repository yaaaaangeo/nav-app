package com.navapp.auto.gnss

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GnssTest {

    /** 체크섬을 붙인다 */
    private fun s(body: String): String {
        var x = 0
        for (c in body) x = x xor c.code
        return "$" + body + "*" + "%02X".format(x) + "\r\n"
    }

    // 강남역 근처 37°29.8000'N 127°01.6000'E
    private val gga4 = s("GNGGA,052310.00,3729.8000,N,12701.6000,E,4,18,0.7,35.2,M,25.0,M,1.0,0000")
    private val rmc = s("GNRMC,052310.00,A,3729.8000,N,12701.6000,E,21.6,90.0,231226,,,D")

    @Test fun `GGA·RMC → 위치·속도·방향·품질 (말머리 GN)`() {
        val r = NmeaReader()
        assertTrue(r.feed(rmc).isEmpty())
        val f = r.feed(gga4).single()
        assertEquals(37 + 29.8 / 60, f.lat, 1e-9)
        assertEquals(127 + 1.6 / 60, f.lng, 1e-9)
        assertEquals(4, f.quality)
        assertEquals("RTK 고정", f.qualityLabel)
        assertEquals(18, f.satellites)
        assertEquals(21.6 * 0.514444, f.speedMs!!, 1e-6)
        assertEquals(90.0, f.courseDeg!!, 1e-9)
        assertEquals(0.05, f.accuracyM, 1e-9)
    }

    @Test fun `줄이 잘려서 와도 이어 붙여 읽는다 · GP 말머리도 읽는다`() {
        val r = NmeaReader()
        val g = s("GPGGA,052311.00,3729.8000,N,12701.6000,E,1,9,1.2,35.2,M,25.0,M,,")
        assertTrue(r.feed(g.substring(0, 20)).isEmpty())
        val f = r.feed(g.substring(20)).single()
        assertEquals(1, f.quality)
        assertEquals(3.0, f.accuracyM, 1e-9)   // 단독: HDOP 1.2 × 2.5
        assertNull(f.speedMs)                  // RMC 없음
    }

    @Test fun `체크섬이 틀리거나 품질 0(측위 안 됨)이면 위치를 만들지 않는다`() {
        val r = NmeaReader()
        assertTrue(r.feed(gga4.replace("3729.8000", "3729.8001")).isEmpty())   // 내용이 바뀌어 체크섬 불일치
        assertTrue(r.feed(s("GNGGA,052310.00,,,,,0,0,,,M,,M,,")).isEmpty())
        assertTrue(r.feed("\$GNGGA,052310.00,3729.8000,N,12701.6000,E,4,18,0.7,35.2,M,25.0,M,1.0,0000*00\r\n").isEmpty())
    }

    @Test fun `GST 가 있으면 그 오차를 쓴다`() {
        val r = NmeaReader()
        r.feed(s("GNGST,052310.00,0.5,0.02,0.01,30,0.03,0.04,0.05"))
        assertEquals(0.05, r.feed(gga4).single().accuracyM, 1e-9)   // √(0.03²+0.04²)
    }

    @Test fun `남반구·서경은 음수, 이상한 값은 버린다`() {
        assertEquals(-(33 + 52.0 / 60), NmeaReader.coord("3352.0000", "S", 2)!!, 1e-9)
        assertEquals(-(151 + 12.0 / 60), NmeaReader.coord("15112.0000", "W", 3)!!, 1e-9)
        assertNull(NmeaReader.coord("", "N", 2))
        assertNull(NmeaReader.coord("3729.8", "X", 2))
    }

    @Test fun `위치 출처 — GNSS 우선, 2초 끊기면 태블릿 GPS, 다시 오면 GNSS`() {
        val p = PositionSource(staleMs = 2_000)
        assertEquals(PositionSource.Kind.PHONE, p.kind)
        assertTrue(p.acceptPhone(0))
        assertEquals(PositionSource.Change.TO_GNSS, p.onGnss(1_000))
        assertNull(p.onGnss(1_100))
        assertFalse(p.acceptPhone(2_500))                     // GNSS 살아 있음 — 태블릿 GPS(되돌아온 값 포함) 버림
        assertNull(p.tick(3_000))
        assertEquals(PositionSource.Change.TO_PHONE, p.tick(3_200))
        assertTrue(p.acceptPhone(3_200))
        assertEquals(PositionSource.Kind.PHONE, p.kind)
        assertNotNull(p.onGnss(10_000))
        assertEquals(PositionSource.Kind.GNSS, p.kind)
    }
}
