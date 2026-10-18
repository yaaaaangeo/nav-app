package com.navapp.auto.nav

import com.navapp.auto.data.Geo
import com.navapp.auto.data.LatLng
import com.navapp.auto.data.LegRoute
import com.navapp.auto.data.RouteCatalog
import com.navapp.auto.data.Scenario
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * GPS 재생 테스트 — 저장소의 실제 routes.json 고정경로를 따라 1초 간격 측위를 만들어 넣는다.
 * 시계는 테스트가 직접 돌린다 (측위 시각 = 현재 시각, 끊김·지연은 따로 만든다).
 */
class DriveReplayTest {

    private val catalog = RouteCatalog.parse(File("../../routes.json").readText())
    private val gangnamA = catalog.scenario("강남-a")!!
    private val gangnamB = catalog.scenario("강남-b")!!
    private val gangnamC = catalog.scenario("강남-c")!!
    private val gangnamD = catalog.scenario("강남-d")!!

    /* ── 재생 도구 ── */

    private class Clock(var now: Long = 1_000_000L)

    /** 경로를 따라 m 지점에서, 진행 방향 기준 오른쪽으로 offsetM 떨어진 점 */
    private fun along(g: RouteGeometry, m: Double, offsetM: Double = 0.0): LatLng {
        val p = g.pointAt(m)
        if (offsetM == 0.0) return p
        val b = Math.toRadians(g.segBearing[g.segmentAt(m)].let { if (it.isNaN()) 0.0 else it } + 90)
        return LatLng(p.lat + offsetM * cos(b) / 111_320.0,
                      p.lng + offsetM * sin(b) / (111_320.0 * cos(Math.toRadians(p.lat))))
    }

    private fun courseAt(g: RouteGeometry, m: Double, reverse: Boolean = false): Double {
        val b = g.segBearing[g.segmentAt(m)].let { if (it.isNaN()) 0.0 else it }
        return if (reverse) (b + 180) % 360 else b
    }

    private val rnd = Random(42)
    private fun jitter(p: LatLng, m: Double) = LatLng(
        p.lat + (rnd.nextDouble() * 2 - 1) * m / 111_320.0,
        p.lng + (rnd.nextDouble() * 2 - 1) * m / 88_000.0)

    private fun fix(c: Clock, p: LatLng, speed: Double?, course: Double?, acc: Double = 5.0, ageMs: Long = 0) =
        Fix(p, acc, c.now - ageMs, speed, course)

    /** 현재 구간을 처음부터 fromM~toM 까지 speed(m/s)로 1초 간격 주행 */
    private fun drive(dc: DriveController, c: Clock, fromM: Double, toM: Double, speed: Double = 12.0,
                      jitterM: Double = 3.0, offsetM: Double = 0.0) {
        val g = dc.tracker!!.route
        var m = fromM
        while (m <= toM) {
            c.now += 1000
            dc.onFix(fix(c, jitter(along(g, m, offsetM), jitterM), speed, courseAt(g, m)), c.now)
            m += speed
        }
    }

    private fun driveToEnd(dc: DriveController, c: Clock, extraStopS: Int = 5) {
        val g = dc.tracker!!.route
        drive(dc, c, 0.0, g.totalM)
        repeat(extraStopS) { c.now += 1000; dc.onFix(fix(c, jitter(g.coords.last(), 3.0), 0.0, null), c.now) }
    }

    private fun legIndexOf(sc: Scenario, id: String) = sc.legs.indexOfFirst { it.leg.id == id }

    /* ── 정상 주행과 다음 구간 전환 ── */

    @Test
    fun `정상 주행 — 구간 끝에서 한 번 완료하고 다음 구간으로 넘어간다`() {
        val advanced = mutableListOf<Int>()
        val dc = DriveController(onAutoAdvance = { _, i -> advanced += i })
        val c = Clock()
        dc.start(gangnamA, 0)
        val total = dc.tracker!!.route.totalM

        drive(dc, c, 0.0, total / 2)
        assertEquals(DriveController.Phase.DRIVING, dc.phase)
        assertEquals(0, dc.legIndex)
        assertTrue("진행률 50% 근처", abs(dc.tracker!!.ratio - 0.5) < 0.03)
        assertEquals(TrackStatus.ON_ROUTE, dc.tracker!!.status)

        drive(dc, c, total / 2 + 12, total)
        assertEquals(listOf(1), advanced)
        assertEquals(1, dc.legIndex)
        assertEquals(DriveController.Phase.DRIVING, dc.phase)
        assertTrue(gangnamA.legs[0].leg.id in dc.completedLegIds)
        assertTrue("새 구간은 처음부터", dc.tracker!!.progressM < 50)
    }

    @Test
    fun `도착점에 서 있어도 같은 구간을 다시 완료하거나 다음 구간을 연달아 건너뛰지 않는다`() {
        val advanced = mutableListOf<Int>()
        val dc = DriveController(onAutoAdvance = { _, i -> advanced += i })
        val c = Clock()
        dc.start(gangnamA, 0)
        driveToEnd(dc, c, extraStopS = 180)   // 끝에서 3분 정차 (흔들림 ±3m)
        assertEquals(listOf(1), advanced)
        assertEquals(1, dc.legIndex)
        assertEquals(1, dc.completedLegIds.size)
        assertFalse(dc.completion!!.completed)
    }

    @Test
    fun `마지막 구간 완료 — FINISHED 로 멈춘다`() {
        val dc = DriveController()
        val c = Clock()
        val last = gangnamA.legs.size - 1
        dc.start(gangnamA, last)
        driveToEnd(dc, c, extraStopS = 30)
        assertEquals(DriveController.Phase.FINISHED, dc.phase)
        assertEquals(last, dc.legIndex)
    }

    @Test
    fun `시나리오 전체(강남-a 12구간)를 이어서 주행하면 12번 완료하고 끝난다`() {
        val dc = DriveController()
        val c = Clock()
        dc.start(gangnamA, 0)
        repeat(gangnamA.legs.size) { driveToEnd(dc, c) }
        assertEquals(DriveController.Phase.FINISHED, dc.phase)
        assertEquals(gangnamA.legs.map { it.leg.id }, dc.completedLegIds.toList())
    }

    /* ── 도착점 근처 반대편 도로 ── */

    @Test
    fun `도착점 근처 반대편 도로를 지나가도 완료하지 않는다`() {
        val dc = DriveController()
        val c = Clock()
        dc.start(gangnamA, 0)
        val g = dc.tracker!!.route
        drive(dc, c, 0.0, 800.0)                  // 구간 앞부분만 진행
        val before = dc.tracker!!.progressM
        // 도착점 300m 전부터 도착점까지, 반대 차로(왼쪽 15m)를 반대 방향으로 지나감
        var m = g.totalM
        while (m >= g.totalM - 300) {
            c.now += 1000
            dc.onFix(fix(c, along(g, m, -15.0), 12.0, courseAt(g, m, reverse = true)), c.now)
            m -= 12
        }
        assertEquals(DriveController.Phase.DRIVING, dc.phase)
        assertFalse(dc.completion!!.completed)
        assertTrue("진행률이 도착점으로 점프하지 않는다", dc.tracker!!.progressM < before + 100)
    }

    @Test
    fun `거의 다 와서 반대 차로로 도착점 옆을 지나가도 완료하지 않는다 (방향 조건)`() {
        val dc = DriveController()
        val c = Clock()
        dc.start(gangnamA, 0)
        val g = dc.tracker!!.route
        drive(dc, c, 0.0, g.totalM - 120)          // 도착 120m 전까지 정상 진행
        // 같은 지점 옆 반대 차로를 반대 방향으로 (가까운 도로지만 방향이 반대)
        var m = g.totalM - 10
        repeat(8) {
            c.now += 1000
            dc.onFix(fix(c, along(g, m, -12.0), 10.0, courseAt(g, m, reverse = true)), c.now)
            m -= 10
        }
        assertFalse(dc.completion!!.completed)
        assertEquals(0, dc.legIndex)
    }

    /* ── 교차·왕복·순환 경로 (실제 데이터) ── */

    private fun assertNoBigJumps(scenario: Scenario, legId: String) {
        val dc = DriveController()
        val c = Clock()
        dc.start(scenario, legIndexOf(scenario, legId))
        val g = dc.tracker!!.route
        var m = 0.0
        var prev = -1.0
        while (m <= g.totalM - 80) {
            c.now += 1000
            dc.onFix(fix(c, jitter(along(g, m), 4.0), 12.0, courseAt(g, m)), c.now)
            val p = dc.tracker!!.progressM
            if (prev >= 0) assertTrue("$legId: ${prev.toInt()} → ${p.toInt()} 점프", p - prev < 60 && prev - p < 45)
            prev = p
            m += 12
        }
        assertTrue("$legId 거의 끝까지 진행", dc.tracker!!.progressM > g.totalM - 150)
        assertFalse("$legId 끝 80m 전에서는 아직 완료하지 않는다", dc.completion!!.completed)
    }

    @Test
    fun `같은 교차로를 두 번 지나는 경로(GN-M-BASE-01, 1927m·7208m)에서 진행률이 점프하지 않는다`() =
        assertNoBigJumps(gangnamB, "GN-M-BASE-01")

    @Test
    fun `되돌아오는 경로(GN-RING-BASE-05, 5399m·5720m)에서 진행률이 점프하지 않는다`() =
        assertNoBigJumps(gangnamC, "GN-RING-BASE-05")

    @Test
    fun `출발 직후 같은 곳을 다시 지나는 경로(GN-L-BASE-07, 7m·574m)와 GN-RING-REV-04 도 점프하지 않는다`() {
        assertNoBigJumps(gangnamA, "GN-L-BASE-07")
        assertNoBigJumps(gangnamD, "GN-RING-REV-04")
    }

    @Test
    fun `교차 지점에서 방향 없이 정차해도 먼 쪽 통과 지점으로 넘어가지 않는다`() {
        val dc = DriveController()
        val c = Clock()
        dc.start(gangnamB, legIndexOf(gangnamB, "GN-M-BASE-01"))
        drive(dc, c, 0.0, 1927.0)
        val atCross = dc.tracker!!.progressM
        repeat(120) {   // 2분 정차, 방향 없음, 흔들림 ±6m
            c.now += 1000
            dc.onFix(fix(c, jitter(dc.tracker!!.route.pointAt(1927.0), 6.0), 0.0, null), c.now)
        }
        assertTrue("진행 위치 유지: ${atCross.toInt()} → ${dc.tracker!!.progressM.toInt()}",
            abs(dc.tracker!!.progressM - atCross) < 40)
    }

    @Test
    fun `순환 경로 — 출발점과 도착점이 같아도 출발할 때 완료하지 않고 한 바퀴 돌면 완료한다`() {
        // 한 변 400m 정사각형 (출발 = 도착)
        val o = LatLng(37.5, 127.0)
        val dLat = 400 / 111_320.0; val dLng = 400 / (111_320.0 * cos(Math.toRadians(37.5)))
        val ring = listOf(o, LatLng(o.lat + dLat, o.lng), LatLng(o.lat + dLat, o.lng + dLng), LatLng(o.lat, o.lng + dLng), o)
        val sc = syntheticScenario("RING", listOf(ring))
        val dc = DriveController()
        val c = Clock()
        dc.start(sc, 0)
        repeat(10) { c.now += 1000; dc.onFix(fix(c, jitter(o, 3.0), 0.0, null), c.now) }
        assertTrue("출발점에서 진행률 0 근처", dc.tracker!!.progressM < 30)
        assertFalse(dc.completion!!.completed)
        driveToEnd(dc, c)
        assertEquals(DriveController.Phase.FINISHED, dc.phase)
    }

    @Test
    fun `왕복 경로 — 되돌아오는 평행 도로로 옮겨 가도 진행률이 그쪽으로 점프하지 않는다`() {
        // 북쪽 500m → 동쪽 60m → 남쪽 500m (가는 길과 오는 길이 60m 떨어져 나란함)
        val o = LatLng(37.5, 127.0)
        val dLat = 500 / 111_320.0; val dLng = 60 / (111_320.0 * cos(Math.toRadians(37.5)))
        val uRoute = listOf(o, LatLng(o.lat + dLat, o.lng), LatLng(o.lat + dLat, o.lng + dLng), LatLng(o.lat, o.lng + dLng))
        val dc = DriveController()
        val c = Clock()
        dc.start(syntheticScenario("U", listOf(uRoute)), 0)
        drive(dc, c, 0.0, 200.0)
        val p0 = dc.tracker!!.progressM
        // 오는 길 위, 같은 높이(경로상 약 860m 지점)에 방향 없이 머문다
        val g = dc.tracker!!.route
        repeat(8) { c.now += 1000; dc.onFix(fix(c, g.pointAt(860.0), 0.0, null), c.now) }
        assertTrue("가장 가까운 점(860m)으로 점프하지 않는다: ${dc.tracker!!.progressM.toInt()}", dc.tracker!!.progressM < p0 + 60)
        assertTrue(dc.tracker!!.status == TrackStatus.CHECKING || dc.tracker!!.status == TrackStatus.OFF_ROUTE)
    }

    @Test
    fun `구간을 고른 직후 도착점 근처에 있으면 바로 완료하지 않는다 (실제 진행 거리 조건)`() {
        val dc = DriveController()
        val c = Clock()
        dc.start(gangnamA, 0)
        val g = dc.tracker!!.route
        drive(dc, c, g.totalM - 40, g.totalM)
        repeat(30) { c.now += 1000; dc.onFix(fix(c, jitter(g.coords.last(), 3.0), 0.0, null), c.now) }
        assertFalse(dc.completion!!.completed)
        assertTrue(dc.completion!!.lastReason.startsWith("진행 거리 부족"))
        assertEquals(0, dc.legIndex)
    }

    /* ── 정차·흔들림·끊김·복구 ── */

    @Test
    fun `정차 중 흔들림 — 진행률이 크게 움직이지 않고 완료되지 않는다`() {
        val dc = DriveController()
        val c = Clock()
        dc.start(gangnamA, 0)
        drive(dc, c, 0.0, 2000.0)
        val p0 = dc.tracker!!.progressM
        val stop = dc.tracker!!.route.pointAt(2000.0)
        repeat(300) { c.now += 1000; dc.onFix(fix(c, jitter(stop, 8.0), 0.3, null, acc = 12.0), c.now) }
        assertTrue(abs(dc.tracker!!.progressM - p0) < 25)
        assertFalse(dc.completion!!.completed)
    }

    @Test
    fun `GPS 끊김 — 오래된 측위는 쓰지 않고, 복구되면 그 자리에서 이어 간다`() {
        val dc = DriveController()
        val c = Clock()
        dc.start(gangnamA, 0)
        val g = dc.tracker!!.route
        drive(dc, c, 0.0, 1000.0)
        val p0 = dc.tracker!!.progressM
        // 40초 동안 측위가 안 들어온다 — 마지막 측위가 점점 오래된다
        repeat(40) { c.now += 1000; dc.onTick(c.now) }
        assertEquals(TrackStatus.STALE, dc.tracker!!.status)
        // 오래된 측위(10초 전 것)가 늦게 들어와도 쓰지 않는다
        dc.onFix(fix(c, along(g, 1300.0), 12.0, courseAt(g, 1300.0), ageMs = 10_000), c.now)
        assertEquals(TrackStatus.STALE, dc.tracker!!.status)
        assertEquals(p0, dc.tracker!!.progressM, 0.001)
        // 복구: 40초 × 12m/s 앞에서 측위가 다시 들어온다
        drive(dc, c, 1000.0 + 41 * 12, 1000.0 + 41 * 12 + 60)
        assertEquals(TrackStatus.ON_ROUTE, dc.tracker!!.status)
        assertTrue("복구 위치로 이어짐: ${dc.tracker!!.progressM.toInt()}", abs(dc.tracker!!.progressM - (1000 + 41 * 12 + 60)) < 30)
    }

    @Test
    fun `위치 튐 — 한 번 크게 튄 측위는 버리고 진행을 이어 간다`() {
        val dc = DriveController()
        val c = Clock()
        dc.start(gangnamA, 0)
        val g = dc.tracker!!.route
        drive(dc, c, 0.0, 1500.0)
        val p0 = dc.tracker!!.progressM
        c.now += 1000
        dc.onFix(fix(c, along(g, g.totalM), 12.0, courseAt(g, g.totalM)), c.now)   // 1초 만에 도착점으로 튐
        assertEquals(TrackStatus.JUMP, dc.tracker!!.status)
        assertEquals(p0, dc.tracker!!.progressM, 0.001)
        drive(dc, c, 1512.0, 1600.0)
        assertEquals(TrackStatus.ON_ROUTE, dc.tracker!!.status)
        assertFalse(dc.completion!!.completed)
    }

    @Test
    fun `부정확한 측위로는 도착점에서도 완료하지 않는다`() {
        val dc = DriveController()
        val c = Clock()
        dc.start(gangnamA, 0)
        val g = dc.tracker!!.route
        drive(dc, c, 0.0, g.totalM - 200)
        var m = g.totalM - 200
        while (m <= g.totalM) {
            c.now += 1000
            dc.onFix(fix(c, along(g, m), 12.0, courseAt(g, m), acc = 80.0), c.now)
            m += 12
        }
        repeat(20) { c.now += 1000; dc.onFix(fix(c, g.coords.last(), 0.0, null, acc = 80.0), c.now) }
        assertEquals(TrackStatus.INACCURATE, dc.tracker!!.status)
        assertFalse(dc.completion!!.completed)
    }

    /* ── 경로 이탈 ── */

    @Test
    fun `경로 이탈 — 이탈 중에는 진행을 멈추고, 도착점 근처라도 완료하지 않으며, 돌아오면 이어 간다`() {
        val dc = DriveController()
        val c = Clock()
        dc.start(gangnamA, 0)
        val g = dc.tracker!!.route
        drive(dc, c, 0.0, 1000.0)
        drive(dc, c, 1012.0, 1300.0, offsetM = 150.0)          // 150m 옆 길로 이탈
        assertEquals(TrackStatus.OFF_ROUTE, dc.tracker!!.status)
        assertTrue(dc.tracker!!.offRoute)
        val pOff = dc.tracker!!.progressM
        assertTrue("이탈 중 진행 멈춤", pOff < 1050)
        drive(dc, c, 1312.0, 1500.0)                           // 경로로 복귀
        assertEquals(TrackStatus.ON_ROUTE, dc.tracker!!.status)
        assertTrue(dc.tracker!!.progressM > 1400)

        // 도착점 근처에서 경로와 60m 떨어진 길로 이탈 — 완료하지 않는다
        drive(dc, c, 1512.0, g.totalM - 300)
        drive(dc, c, g.totalM - 288, g.totalM, offsetM = 60.0)
        repeat(20) { c.now += 1000; dc.onFix(fix(c, along(g, g.totalM, 60.0), 0.0, null), c.now) }
        assertFalse(dc.completion!!.completed)
        assertEquals(0, dc.legIndex)
    }

    /* ── 다음 구간 준비 실패·응답 순서 역전 ── */

    @Test
    fun `다음 구간 고정경로가 없으면 넘어가지 않고 실패를 표시한다`() {
        val o = LatLng(37.5, 127.0)
        val north = LatLng(37.505, 127.0)
        val sc = syntheticScenario("FAIL", listOf(listOf(o, north), null))   // 2번 구간은 고정경로 없음
        val dc = DriveController()
        val c = Clock()
        dc.start(sc, 0)
        driveToEnd(dc, c)
        assertEquals(DriveController.Phase.NEXT_FAILED, dc.phase)
        assertEquals(0, dc.legIndex)
        assertNotNull(dc.failure)
        assertTrue(dc.failure!!.contains("고정경로"))
        // 실패 뒤에도 같은 구간을 다시 완료하지 않는다
        driveToEnd(dc, c, extraStopS = 30)
        assertEquals(1, dc.completedLegIds.size)
    }

    @Test
    fun `늦게 도착한 이전 요청은 사용자가 새로 고른 구간을 덮어쓰지 않는다`() {
        val pending = mutableListOf<Pair<NextLegRequest, (PrepareResult) -> Unit>>()
        val dc = DriveController(preparer = { req, cb -> pending += req to cb })
        val c = Clock()
        dc.start(gangnamA, 0)
        driveToEnd(dc, c)
        assertEquals(DriveController.Phase.PREPARING_NEXT, dc.phase)
        assertEquals(1, pending.size)
        // 응답이 오기 전에 사용자가 휴대폰에서 5번 구간을 골랐다
        dc.start(gangnamA, 4)
        pending[0].second(PrepareResult.Ready(gangnamA.legs[1].route!!))   // 늦게 온 응답
        assertEquals(4, dc.legIndex)
        assertEquals(DriveController.Phase.DRIVING, dc.phase)
        assertEquals(gangnamA.legs[4].route!!.coords, dc.tracker!!.route.coords)
    }

    @Test
    fun `응답 순서가 바뀌어도 마지막 요청의 결과만 반영한다`() {
        val pending = mutableListOf<(PrepareResult) -> Unit>()
        val dc = DriveController(preparer = { _, cb -> pending += cb })
        val c = Clock()
        dc.start(gangnamA, 0); driveToEnd(dc, c)      // 요청 A
        dc.start(gangnamA, 0); driveToEnd(dc, c)      // 같은 구간을 다시 고르고 완료 → 요청 B
        assertEquals(2, pending.size)
        pending[1](PrepareResult.Failed("시간 초과"))   // B 가 먼저 실패로 도착
        pending[0](PrepareResult.Ready(gangnamA.legs[1].route!!))   // A 가 늦게 성공으로 도착 — 버린다
        assertEquals(0, dc.legIndex)
        assertEquals(DriveController.Phase.NEXT_FAILED, dc.phase)
        assertTrue(dc.failure!!.contains("시간 초과"))
    }

    /* ── 다시 열었을 때 이어 가기 ── */

    @Test
    fun `저장된 진행 위치에서 이어 간다 — 처음부터 다시 세지 않는다`() {
        val dc = DriveController()
        val c = Clock()
        dc.start(gangnamA, 0, ProgressHint(progressM = 3000.0, traveledM = 3000.0))
        drive(dc, c, 3000.0, 3100.0)
        assertTrue(dc.tracker!!.locked)
        assertTrue(abs(dc.tracker!!.progressM - 3100) < 20)
        assertTrue(dc.tracker!!.traveledM >= 3000)
        driveToEnd(dc, c)   // 나머지만 달려도 완료 (주행 거리 이어짐)
        assertEquals(1, dc.legIndex)
    }

    @Test
    fun `완료 상태로 저장된 마지막 구간은 다시 완료하지 않는다`() {
        val dc = DriveController()
        dc.start(gangnamA, gangnamA.legs.size - 1, alreadyCompleted = true)
        assertEquals(DriveController.Phase.FINISHED, dc.phase)
    }

    /* ── 출발 방향 (웹앱 legTransitionStart 규칙) ── */

    @Test
    fun `다음 구간 요청의 출발 방향 — 이전 경로 끝 방향, 이탈·반대 방향이면 뺀다`() {
        val prev = gangnamA.legs[0].route!!.coords
        val next = gangnamA.legs[1].leg.sLL
        val h = StartHint.from(prev, next, offRoute = false, carHeading = null, speedMs = 10.0)
        assertNotNull(h.angleDeg)
        assertEquals(36, h.speedKmh)
        assertEquals(null, StartHint.from(prev, next, offRoute = true, carHeading = null, speedMs = 10.0).angleDeg)
        val opposite = (h.angleDeg!! + 180) % 360.0
        assertEquals(null, StartHint.from(prev, next, false, opposite, 10.0).angleDeg)
        assertEquals(null, StartHint.from(prev, LatLng(37.6, 127.1), false, null, 10.0).angleDeg)   // 끝과 이어지지 않음
    }

    @Test
    fun `완료 요청에 출발 방향이 실린다`() {
        var req: NextLegRequest? = null
        val dc = DriveController(preparer = { r, cb -> req = r; FixedRoutePreparer.prepare(r, cb) })
        val c = Clock()
        dc.start(gangnamA, 0)
        driveToEnd(dc, c, extraStopS = 0)
        assertNotNull(req)
        assertEquals(1, req!!.legIndex)
        assertNotNull(req!!.start.angleDeg)
    }

    /* ── 다음 구간 미리보기 (남은 거리 200m) ── */

    /** 지금 구간을 경로 m 지점까지 한 번에 옮기는 측위 하나 (흔들림 없음) */
    private fun at(dc: DriveController, c: Clock, m: Double, offsetM: Double = 0.0) {
        val g = dc.tracker!!.route
        c.now += 1000
        dc.onFix(fix(c, along(g, m, offsetM), 12.0, courseAt(g, m)), c.now)
    }

    @Test
    fun `남은 거리 201m 에서는 다음 구간을 그리지 않고, 200m 이하에서 함께 그린다 — 활성 구간은 그대로`() {
        val dc = DriveController()
        val c = Clock()
        dc.start(gangnamA, 0)
        val total = dc.tracker!!.route.totalM
        drive(dc, c, 0.0, total - 215, jitterM = 0.0)
        at(dc, c, total - 202)
        assertTrue(dc.tracker!!.remainingM > 200)
        assertNull("201m 이상 남았으면 미리보기 없음", dc.previewLeg)
        at(dc, c, total - 199)
        assertTrue(dc.tracker!!.remainingM <= 200)
        assertSame(gangnamA.legs[1], dc.previewLeg)
        assertEquals("미리보기는 활성 구간을 바꾸지 않는다", 0, dc.legIndex)
        assertEquals(DriveController.Phase.DRIVING, dc.phase)
    }

    @Test
    fun `200m 부근 GPS 흔들림 — 한 번 띄운 미리보기는 구간이 끝날 때까지 그대로`() {
        val dc = DriveController()
        val c = Clock()
        dc.start(gangnamA, 0)
        val total = dc.tracker!!.route.totalM
        drive(dc, c, 0.0, total - 215, jitterM = 0.0)
        at(dc, c, total - 199)
        assertSame(gangnamA.legs[1], dc.previewLeg)
        // 측위가 200m 밖으로 흔들려도(뒤로 최대 15m) 지웠다 그렸다 하지 않는다
        listOf(206.0, 197.0, 212.0, 203.0, 190.0).forEach { r ->
            at(dc, c, total - r)
            assertSame("남은 ${r}m", gangnamA.legs[1], dc.previewLeg)
        }
    }

    @Test
    fun `구간 완료 — 미리보던 구간이 활성이 되고, 그 다음 구간은 다시 200m 전부터`() {
        val dc = DriveController()
        val c = Clock()
        dc.start(gangnamA, 0)
        driveToEnd(dc, c)
        assertEquals(1, dc.legIndex)
        assertNull("B 활성 직후에는 C 가 없다", dc.previewLeg)
        val total = dc.tracker!!.route.totalM
        drive(dc, c, 0.0, total - 300)
        assertNull(dc.previewLeg)
        drive(dc, c, total - 300 + 12, total - 150)
        assertSame(gangnamA.legs[2], dc.previewLeg)
    }

    @Test
    fun `마지막 구간·다음 구간 고정경로 없음 — 미리보기를 그리지 않는다 (직선으로 꾸미지 않음)`() {
        val last = gangnamA.legs.size - 1
        val dc = DriveController()
        val c = Clock()
        dc.start(gangnamA, last)
        driveToEnd(dc, c)
        assertNull(dc.previewLeg)

        val o = LatLng(37.5, 127.0)
        val sc = syntheticScenario("NP", listOf(listOf(o, LatLng(37.505, 127.0)), null))
        val dc2 = DriveController()
        dc2.start(sc, 0)
        driveToEnd(dc2, c)
        assertNull(dc2.previewLeg)
        assertEquals("다음 구간 준비 실패 — 현재 구간 유지", 0, dc2.legIndex)
    }

    @Test
    fun `경로를 벗어나 도착점 근처에 있어도(직선거리 200m 안) 미리보기를 띄우지 않는다`() {
        val dc = DriveController()
        val c = Clock()
        dc.start(gangnamA, 0)
        val total = dc.tracker!!.route.totalM
        drive(dc, c, 0.0, total - 450, jitterM = 0.0)
        drive(dc, c, total - 440, total - 60, jitterM = 0.0, offsetM = 90.0)   // 90m 옆 길로
        assertTrue(dc.tracker!!.offRoute)
        assertNull(dc.previewLeg)
    }

    /* ── 판정 근거 ── */

    @Test
    fun `완료가 안 되는 이유를 알려 준다`() {
        val dc = DriveController()
        val c = Clock()
        dc.start(gangnamA, 0)
        drive(dc, c, 0.0, 500.0)
        assertTrue(dc.completion!!.lastReason.startsWith("남은 거리"))
    }

    /* ── 합성 시나리오 ── */

    private fun syntheticScenario(key: String, routes: List<List<LatLng>?>): Scenario {
        val legs = routes.mapIndexed { i, coords ->
            val s = coords?.first() ?: LatLng(37.51, 127.0)
            val e = coords?.last() ?: LatLng(37.515, 127.0)
            val leg = com.navapp.auto.data.Leg("$key-$i", "S$i", "E$i", s, e, null, 0)
            if (coords == null) LegRoute(leg, com.navapp.auto.data.LegStatus.NO_FIXED_ROUTE, null, "고정경로 없음")
            else LegRoute(leg, com.navapp.auto.data.LegStatus.FIXED,
                com.navapp.auto.data.FixedRoute(coords, Geo.lengthM(coords), null), null)
        }
        return Scenario(key, "시험", key, null, false, legs)
    }
}
