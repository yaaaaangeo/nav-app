package com.navapp.auto.car

import com.navapp.auto.data.Bounds
import com.navapp.auto.data.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MapViewportTest {

    private fun vp() = MapViewport().apply { width = 800; height = 480; anchorX = 400.0; anchorY = 240.0 }

    @Test
    fun `화면 좌표와 위경도 왕복`() {
        val v = vp()
        v.centerOn(LatLng(37.5, 127.0))
        val p = LatLng(37.503, 127.004)
        val back = v.toLatLng(v.x(p).toDouble(), v.y(p).toDouble())
        assertEquals(p.lat, back.lat, 1e-6)
        assertEquals(p.lng, back.lng, 1e-6)
        assertTrue("북쪽은 위", v.y(LatLng(37.51, 127.0)) < v.y(LatLng(37.49, 127.0)))
        assertTrue("동쪽은 오른쪽", v.x(LatLng(37.5, 127.01)) > v.x(LatLng(37.5, 126.99)))
    }

    @Test
    fun `fit 하면 범위 전체가 지정 영역 안에 들어온다`() {
        val v = vp()
        val b = Bounds(37.50, 127.00, 37.53, 127.06)
        v.fit(b, 100, 50, 700, 430, 20)
        for (p in listOf(LatLng(b.south, b.west), LatLng(b.north, b.east))) {
            assertTrue(v.x(p) in 119f..681f)
            assertTrue(v.y(p) in 69f..411f)
        }
    }

    @Test
    fun `확대해도 손가락 아래 지점은 그대로`() {
        val v = vp()
        v.centerOn(LatLng(37.5, 127.0))
        val focus = v.toLatLng(600.0, 100.0)
        v.zoomAt(2.0, 600.0, 100.0)
        assertEquals(600f, v.x(focus), 0.01f)
        assertEquals(100f, v.y(focus), 0.01f)
        assertEquals(2.0, v.metersPerPx, 1e-9)
    }

    @Test
    fun `끌기 방향 — 손가락을 왼쪽으로 밀면(distanceX 양수) 지도는 동쪽을 보여 준다`() {
        val v = vp()
        v.centerOn(LatLng(37.5, 127.0))
        val east = LatLng(37.5, 127.001)
        val before = v.x(east)
        v.scrollBy(50.0, 0.0)
        assertEquals(before - 50f, v.x(east), 0.01f)
    }

    @Test
    fun `축척 제한`() {
        val v = vp()
        v.zoomAt(1e6, 0.0, 0.0)
        assertEquals(MapViewport.MIN_M_PER_PX, v.metersPerPx, 0.0)
        v.zoomAt(1e-6, 0.0, 0.0)
        assertEquals(MapViewport.MAX_M_PER_PX, v.metersPerPx, 0.0)
    }

    @Test
    fun `축척 막대 길이는 1·2·5 단위`() {
        assertEquals(200.0, MapSurfaceRenderer.niceMeters(370.0), 0.0)
        assertEquals(500.0, MapSurfaceRenderer.niceMeters(999.0), 0.0)
        assertEquals(1000.0, MapSurfaceRenderer.niceMeters(1000.0), 0.0)
    }
}
