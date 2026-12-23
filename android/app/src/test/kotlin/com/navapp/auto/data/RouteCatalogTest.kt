package com.navapp.auto.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 저장소 루트의 실제 routes.json 으로 확인한다 (빌드 때 APK 에 들어가는 그 파일) */
class RouteCatalogTest {

    private val routesFile = File("../../routes.json")
    private val text = routesFile.readText()
    private val catalog = RouteCatalog.parse(text)

    @Test
    fun `강남 고정경로 56개 구간만 표시할 수 있다 (4개 시나리오 42 + HD 교차로 14)`() {
        assertEquals(56, catalog.selectableLegCount)   // 2026-12-21 HD 교차로·바깥차선 14구간(GN-HD-01~14) 추가
        for (key in listOf("강남-a", "강남-b", "강남-c", "강남-d")) {
            val sc = catalog.scenario(key)!!
            assertNull(sc.unavailableReason)
            assertTrue(key, sc.legs.all { it.selectable })
        }
    }

    @Test
    fun `출발·도착 좌표만 있는 구간은 경로를 만들지 않고 고정경로 없음으로 둔다`() {
        val pangyo = catalog.scenarios.filter { it.region == "판교" }
        val siheung = catalog.scenarios.filter { it.region == "시흥" && !it.isSector }
        assertTrue(pangyo.isNotEmpty() && siheung.isNotEmpty())
        for (sc in pangyo + siheung) {
            assertNotNull(sc.key, sc.unavailableReason)
            for (lr in sc.legs) {
                assertEquals(LegStatus.NO_FIXED_ROUTE, lr.status)
                assertNull("경로를 지어내면 안 된다", lr.route)
                assertFalse(lr.selectable)
            }
        }
        // 경유점이 있는 구간은 그 사실을 알려 준다 (경유점을 이어 경로처럼 그리지 않는다)
        val withWp = catalog.scenario("시흥-a")!!.legs.first { it.leg.waypointCount > 0 }
        assertTrue(withWp.problem!!.contains("경유점"))
    }

    @Test
    fun `자유주행 구역 시나리오는 이번 단계에서 표시하지 않는다`() {
        val sectors = catalog.scenarios.filter { it.isSector }
        assertTrue(sectors.size >= 10)
        sectors.forEach { assertTrue(it.unavailableReason!!.contains("자유주행")) }
    }

    @Test
    fun `고정경로 좌표는 routes_json 그대로 — 점 개수와 값이 같다`() {
        val fixed = JSONObject(text).getJSONObject("fixedRoutes")
        for (sc in catalog.scenarios) for (lr in sc.legs) {
            val r = lr.route ?: continue
            val src = fixed.getJSONObject(lr.leg.id).getJSONArray("coords")
            assertEquals(lr.leg.id, src.length(), r.coords.size)
            for (i in 0 until src.length()) {
                assertEquals(src.getJSONArray(i).getDouble(0), r.coords[i].lat, 0.0)
                assertEquals(src.getJSONArray(i).getDouble(1), r.coords[i].lng, 0.0)
            }
        }
    }

    @Test
    fun `고정경로 끝점이 구간 출발·도착과 150m 넘게 어긋나면 표시하지 않는다`() {
        val root = JSONObject(text)
        val leg = root.getJSONObject("customLegs").getJSONArray("강남-a").getJSONObject(0)
        // 웹앱에서 출발점을 300m 북쪽으로 고친 뒤 내보낸 상황
        val s = leg.getJSONArray("sLL")
        leg.put("sLL", JSONArray().put(s.getDouble(0) + 0.0027).put(s.getDouble(1)))
        val edited = RouteCatalog.parse(root.toString())
        val lr = edited.scenario("강남-a")!!.legs[0]
        assertEquals(LegStatus.ENDPOINT_MISMATCH, lr.status)
        assertNull(lr.route)
        assertEquals(55, edited.selectableLegCount)
    }

    @Test
    fun `깨진 항목은 건너뛰고 나머지는 읽는다`() {
        val json = """
            {"customLegs":{"X-a":[{"id":"A1","s":"가","e":"나","sLL":[37.5,127.0],"eLL":[37.51,127.0]},
                                   {"id":"A2","s":"나","e":"다","sLL":[37.51]}]},
             "scMeta":{"X-a":{"name":"시험"}},
             "fixedRoutes":{"A1":{"coords":[[37.5,127.0],[37.505,127.0],[37.51,127.0]],"totalM":1112},
                            "A2":{"coords":[[37.51,127.0]]}}}
        """.trimIndent()
        val c = RouteCatalog.parse(json)
        val legs = c.scenario("X-a")!!.legs
        assertEquals(LegStatus.FIXED, legs[0].status)
        assertEquals(LegStatus.BAD_DATA, legs[1].status)
        assertEquals(1112.0, legs[0].route!!.lengthM, 5.0)
    }

    @Test
    fun `시나리오는 강남·판교·시흥 순서`() {
        val regions = catalog.scenarios.map { it.region }.distinct()
        assertEquals(listOf("강남", "판교", "시흥"), regions)
    }

    @Test
    fun `배경 도로 hd_roads_json 을 읽는다`() {
        val roads = RoadNetwork.parse(File("../../hd_roads.json").readText())
        assertTrue(roads.roads.size > 4000)
        val gangnam = Bounds(37.50, 127.02, 37.52, 127.05)
        assertTrue(roads.visible(gangnam).count() > 100)
    }
}
