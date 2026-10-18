package com.navapp.auto.data

import com.navapp.auto.nav.DriveController
import com.navapp.auto.nav.Fix
import com.navapp.auto.nav.RouteGeometry
import com.navapp.auto.nav.TurnSteps
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.time.Instant

/**
 * 확정 경로 패키지 — 웹앱이 만든 공용 시험 파일(tests/fixtures/route_package_sample.json)을
 * Android 가 같은 해시로 검증하는지, 경로 목록에 덮어 써서 확정 순서대로 달리는지 확인한다.
 * (시험 파일은 tests/route_package.test.js 가 index.html 의 buildRoutePackage 로 만든다)
 */
class RoutePackageTest {

    private val text = File("../../tests/fixtures/route_package_sample.json").readText()
    private val json = JSONObject(text)
    private val created = Instant.parse(json.getString("createdAt")).toEpochMilli()
    private val expires = Instant.parse(json.getString("expiresAt")).toEpochMilli()
    private val catalog = RouteCatalog.parse(File("../../routes.json").readText())

    private fun rejects(t: String, now: Long, expect: String) {
        try { RoutePackage.parse(t, now); fail("받으면 안 됩니다: $expect") }
        catch (e: IllegalArgumentException) { assertTrue("${e.message} ∌ $expect", e.message!!.contains(expect)) }
    }

    @Test
    fun `웹앱이 만든 패키지를 같은 SHA-256 으로 검증한다 — 두 기기가 같은 검증 코드`() {
        val pkg = RoutePackage.parse(text, created + 3_600_000)
        assertEquals(json.getJSONObject("integrity").getString("sha256"), pkg.sha256)
        assertEquals(3, pkg.legs.size)
        assertEquals(listOf("강남-a", "강남-a", "강남-c"), pkg.legs.map { it.scenarioKey })
        assertTrue(pkg.legs.all { it.route.coords.size >= 2 })
        assertTrue(pkg.legs[2].route.steps.isNotEmpty())
        assertEquals(pkg.sha256.take(4).uppercase(), pkg.code.take(4))
    }

    @Test
    fun `좌표 하나만 바뀌어도 SHA-256 검증 실패로 거부`() {
        val o = JSONObject(text)
        val p = o.getJSONArray("legs").getJSONObject(0).getJSONObject("route").getJSONArray("coords").getJSONArray(3)
        p.put(0, p.getDouble(0) + 0.0001)
        rejects(o.toString(), created + 3_600_000, "SHA-256")
    }

    @Test
    fun `만료 — TMAP 탐색 후 24시간이 지나면 거부`() {
        assertEquals(24 * 3_600_000L, expires - created)
        rejects(text, expires + 1000, "만료")
    }

    @Test
    fun `좌표 순서 뒤바뀜·비밀정보·패키지 아님은 거부`() {
        val swapped = JSONObject(text)
        val c = swapped.getJSONArray("legs").getJSONObject(1).getJSONObject("route").getJSONArray("coords")
        for (i in 0 until c.length()) { val p = c.getJSONArray(i); val a = p.getDouble(0); p.put(0, p.getDouble(1)); p.put(1, a) }
        rejects(swapped.toString(), created + 1000, "위도, 경도")
        val secret = JSONObject(text)
        secret.getJSONArray("legs").getJSONObject(2).getJSONObject("request").put("appKey", "x")
        rejects(secret.toString(), created + 1000, "비밀정보")
        rejects("{\"format\":\"x\"}", created, "패키지가 아닙니다")
        rejects("{not json", created, "JSON")
    }

    @Test
    fun `정규 직렬화 — 웹앱 c14n 과 같은 문자열`() {
        assertEquals("{\"a\":[37497861,\"x\\\"y\"],\"b\":1000000,\"c\":null}",
            RouteC14n.canonical(JSONObject("{\"b\":1,\"a\":[37.4978612,\"x\\\"y\"],\"c\":null}")))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", RouteC14n.sha256Hex("abc"))
    }

    @Test
    fun `경로 목록에 덮어 쓴다 — 확정 순서의 강남-P 시나리오, 원래 시나리오의 그 구간도 패키지 경로`() {
        val pkg = RoutePackage.parse(text, created + 1000)
        val cat = catalog.withPackage(pkg)
        val p = cat.scenario("강남-P")
        assertNotNull(p)
        assertEquals(pkg.legs.map { it.legId }, p!!.legs.map { it.leg.id })
        assertTrue(p.legs.all { it.selectable })
        val cLeg = cat.scenario("강남-c")!!.legs.first { it.leg.id == pkg.legs[2].legId }
        assertEquals(pkg.legs[2].route.coords, cLeg.route!!.coords)
        // 패키지 없이는 그대로
        assertTrue(catalog.withPackage(null).scenario("강남-P") == null)
    }

    @Test
    fun `시나리오가 섞인 확정 경로를 이어서 달린다 — 강남-a 1·2번 → 강남-c 1번, 안내 지점 그대로`() {
        val pkg = RoutePackage.parse(text, created + 1000)
        val sc = catalog.withPackage(pkg).scenario("강남-P")!!
        val advanced = mutableListOf<Int>()
        val dc = DriveController(onAutoAdvance = { _, i -> advanced += i })
        dc.start(sc, 0)
        var now = 1_000_000L
        repeat(sc.legs.size) {
            val g = dc.tracker!!.route
            var m = 0.0
            while (m <= g.totalM + 12) {
                val at = minOf(m, g.totalM)
                val b = g.segBearing[g.segmentAt(at)].let { if (it.isNaN()) 0.0 else it }
                now += 1000
                dc.onFix(Fix(g.pointAt(at), 5.0, now, if (m < g.totalM) 12.0 else 0.0, b), now)
                m += 12
            }
            repeat(5) { now += 1000; dc.onFix(Fix(g.coords.last(), 5.0, now, 0.0, null), now) }
        }
        assertEquals(listOf(1, 2), advanced)
        assertEquals(DriveController.Phase.FINISHED, dc.phase)
        val steps = TurnSteps.build(RouteGeometry(sc.legs[2].route!!.coords), sc.legs[2].route!!.steps)
        assertTrue("확정 경로의 회전 안내", steps.isNotEmpty())
    }

    /**
     * Route Viewer 수집 계획으로 만든 확정 경로 (tests/collection_plan.test.js 가 만든 공용 시험 파일).
     * 계획 연결 정보(plan · planItemId · passNo · legKind · mustPassCheck)가 더 있어도 같은 해시로 검증하고,
     * 계획 방문 순서 그대로 강남-P 로 끝까지 달린다.
     */
    @Test
    fun `추천 수집 계획 연결 패키지 — 같은 SHA-256, 방문 순서 그대로 끝까지 달린다`() {
        val planText = File("../../tests/fixtures/route_package_plan_sample.json").readText()
        val o = JSONObject(planText)
        val at = Instant.parse(o.getString("createdAt")).toEpochMilli() + 60_000
        val pkg = RoutePackage.parse(planText, at)
        assertEquals(o.getJSONObject("integrity").getString("sha256"), pkg.sha256)
        assertTrue(o.getJSONObject("plan").getString("planId").startsWith("cp-"))
        assertEquals(o.getJSONArray("legs").length(), pkg.legs.size)
        assertTrue(pkg.legs.all { it.scenarioKey == "강남-CP" && it.legId.startsWith("CP-") })
        // 계획 연결 값 하나만 바꿔도 해시가 달라져 거부 (보고서가 엉뚱한 계획 항목과 이어지지 않게)
        val forged = JSONObject(planText)
        forged.getJSONArray("legs").getJSONObject(0).put("planItemId", "pi-99")
        rejects(forged.toString(), at, "SHA-256")
        val sc = catalog.withPackage(pkg).scenario("강남-P")!!
        assertEquals(pkg.legs.map { it.legId }, sc.legs.map { it.leg.id })
        val dc = DriveController(onAutoAdvance = { _, _ -> })
        dc.start(sc, 0)
        var now = 1_000_000L
        repeat(sc.legs.size) {
            val g = dc.tracker!!.route
            var m = 0.0
            while (m <= g.totalM + 12) {
                val p = minOf(m, g.totalM)
                val b = g.segBearing[g.segmentAt(p)].let { if (it.isNaN()) 0.0 else it }
                now += 1000
                dc.onFix(Fix(g.pointAt(p), 5.0, now, if (m < g.totalM) 12.0 else 0.0, b), now)
                m += 12
            }
            repeat(5) { now += 1000; dc.onFix(Fix(g.coords.last(), 5.0, now, 0.0, null), now) }
        }
        assertEquals(DriveController.Phase.FINISHED, dc.phase)
    }
}
