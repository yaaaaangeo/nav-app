package com.navapp.auto.nav

import com.navapp.auto.data.FixedRoute
import com.navapp.auto.data.Geo
import com.navapp.auto.data.LatLng
import com.navapp.auto.data.Leg
import com.navapp.auto.data.LegRoute
import com.navapp.auto.data.LegStatus
import com.navapp.auto.data.RawStep
import com.navapp.auto.data.RouteCatalog
import com.navapp.auto.data.Scenario
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.random.Random

/** 회전 안내·음성·안내 시작/종료 — 실제 routes.json 으로 GPS 재생 */
class GuidanceReplayTest {

    private val catalog = RouteCatalog.parse(File("../../routes.json").readText())
    private val allLegs: List<Pair<Scenario, LegRoute>> =
        catalog.scenarios.flatMap { sc -> sc.legs.filter { it.selectable }.map { sc to it } }

    /* ── 재생 도구 ── */

    private class Rig(sc: Scenario, legIndex: Int) {
        var now = 1_000_000L
        val said = mutableListOf<String?>()       // null = STOP
        val drive: DriveController
        val guidance: Guidance
        val views = mutableListOf<Pair<Int, Double>>()   // (지점번호, 거리)
        init {
            lateinit var g: Guidance
            drive = DriveController(onAutoAdvance = { _, _ -> g.onAutoAdvance() })
            guidance = Guidance(drive) { said += it.text }
            g = guidance
            drive.start(sc, legIndex)
            guidance.onLegSelected()
        }
        val route get() = drive.tracker!!.route
        fun fix(p: LatLng, speed: Double?, course: Double?, acc: Double = 5.0) {
            now += 1000
            drive.onFix(Fix(p, acc, now, speed, course), now)
            guidance.afterUpdate()
            guidance.view?.let { views += it.step.index to it.distanceM }
        }
        fun tick() { now += 1000; drive.onTick(now); guidance.afterUpdate() }
        fun texts() = said.filterNotNull()
    }

    private val rnd = Random(7)
    private fun jitter(p: LatLng, m: Double) =
        LatLng(p.lat + (rnd.nextDouble() * 2 - 1) * m / 111_320.0, p.lng + (rnd.nextDouble() * 2 - 1) * m / 88_000.0)

    private fun course(g: RouteGeometry, m: Double) = g.segBearing[g.segmentAt(m)].let { if (it.isNaN()) 0.0 else it }

    private fun Rig.drive(from: Double, to: Double, speed: Double = 11.0, jitterM: Double = 2.0) {
        val g = route
        var m = from
        while (m <= to) { fix(jitter(g.pointAt(m), jitterM), speed, course(g, m)); m += speed }
    }

    private fun Rig.driveToEnd() {
        val g = route
        drive(0.0, g.totalM)
        repeat(5) { fix(jitter(g.coords.last(), 2.0), 0.0, null) }
    }

    private fun legOf(id: String) = allLegs.first { it.second.leg.id == id }
    private fun rigFor(id: String): Rig { val (sc, lr) = legOf(id); return Rig(sc, sc.legs.indexOf(lr)) }
    private fun stepsOf(id: String): List<TurnStep> {
        val r = legOf(id).second.route!!
        return TurnSteps.build(RouteGeometry(r.coords), r.steps)
    }

    /* ── 1. 회전 데이터 읽기 ── */

    @Test
    fun `고정경로 56개 구간 모두 회전 데이터를 읽고, 거리 순서가 앞에서 뒤로 정렬된다`() {
        assertEquals(56, allLegs.size)   // 강남 4개 시나리오 42 + HD 교차로 14 (2026-12-21)
        var total = 0
        for ((_, lr) in allLegs) {
            val r = lr.route!!
            assertTrue("${lr.leg.id} steps 없음", r.steps.isNotEmpty())
            val steps = TurnSteps.build(RouteGeometry(r.coords), r.steps)
            total += steps.size
            for (i in 1 until steps.size) assertTrue("${lr.leg.id} 순서", steps[i].atM >= steps[i - 1].atM)
            assertTrue("${lr.leg.id} 마지막은 목적지", steps.last().isDestination)
        }
        assertTrue("회전 수 $total", total in 270..330)   // 56구간 실측 296 (2026-12-23)
    }

    @Test
    fun `atMeters 는 ProgressTracker 와 같은 경로 거리 기준 — 좌표를 대응시킨 거리와 1m 안에서 같다`() {
        for ((_, lr) in allLegs) {
            val r = lr.route!!
            val g = RouteGeometry(r.coords)
            var prev = 0.0
            for (s in r.steps) {
                val aligned = TurnSteps.alignedDistance(g, s, prev) ?: continue
                if (s.atMeters >= prev - 1) assertEquals("${lr.leg.id} ${s.label}", s.atMeters, aligned, 1.0)
                prev = aligned
            }
        }
    }

    @Test
    fun `같은 곳을 두 번 지나며 거리가 거꾸로 저장된 3곳을 바로잡는다`() {
        // GN-M-BASE-08: 2867m 우회전 다음 좌회전이 2354m 로 저장됨 (2317·3048m 에서 같은 교차로 재통과)
        val s = stepsOf("GN-M-BASE-08")
        val after = s.dropWhile { it.atM < 2867 - 1 }
        assertTrue(after.size >= 2)
        assertTrue("좌회전이 2867m 뒤로", after[1].atM > 2867)
        val ring = stepsOf("GN-RING-BASE-05")
        for (i in 1 until ring.size) assertTrue(ring[i].atM >= ring[i - 1].atM)
    }

    @Test
    fun `회전 종류 매핑 — 좌·우회전은 실제 경로 꺾임 방향과 일치한다`() {
        for ((_, lr) in allLegs) for (s in stepsOf(lr.leg.id)) {
            val a = s.angleDeg ?: continue
            when (s.turnType) {
                // 측정 범위(앞뒤 25m) 밖에서 꺾이는 회전은 각도가 작게 나온다 — 반대쪽으로 뚜렷이 꺾였는지만 본다
                12 -> assertTrue("${lr.leg.id} 좌회전 각도 $a", a < 10)
                13 -> assertTrue("${lr.leg.id} 우회전 각도 $a", a > -10)
            }
        }
    }

    @Test
    fun `분기점 117·118 은 직진이 아니라 차로 유지, 18 은 2시 방향 우회전`() {
        assertEquals(ManeuverType.KEEP_RIGHT, TurnMapper.spec(117, "", 3.0)!!.type)
        assertEquals(ManeuverType.KEEP_LEFT, TurnMapper.spec(118, "", 0.0)!!.type)
        assertEquals(ManeuverType.TURN_NORMAL_RIGHT, TurnMapper.spec(18, "", null)!!.type)
        assertEquals("2시 방향 우회전", TurnMapper.spec(18, "", null)!!.text)
        assertEquals(ManeuverType.ON_RAMP_SLIGHT_RIGHT, TurnMapper.spec(113, "", 39.0)!!.type)   // '전방' 입구지만 실제로 오른쪽
        assertEquals(ManeuverType.OFF_RAMP_SLIGHT_RIGHT, TurnMapper.spec(114, "", 7.0)!!.type)
        assertEquals(ManeuverType.STRAIGHT, TurnMapper.spec(121, "", -4.0)!!.type)                // 터널 — 실제 경로가 곧다
        assertEquals(ManeuverType.U_TURN_LEFT, TurnMapper.spec(14, "", null)!!.type)
    }

    @Test
    fun `알 수 없는 코드는 직진으로 바꾸지 않고, 회전이 아닌 코드는 안내하지 않는다`() {
        val u = TurnMapper.spec(999, "서울역에서 시청 방면으로 특수 안내 후 세종대로를 따라 100m 이동", 0.0)!!
        assertEquals(ManeuverType.UNKNOWN, u.type)
        assertEquals("특수 안내", u.text)
        assertFalse(u.voiced)
        for (code in listOf(0, 11, 200, 203, 185)) assertNull("$code", TurnMapper.spec(code, "", 0.0))
    }

    /* ── 2. 다음 회전 표시 ── */

    @Test
    fun `정상 주행 — 다음 회전 거리가 줄어들고, 지난 회전이 다시 나타나지 않는다`() {
        val r = rigFor("GN-L-BASE-03")
        r.guidance.start()
        r.drive(0.0, r.route.totalM - 60)   // 끝까지 가면 다음 구간으로 넘어가 지점 번호가 처음부터 다시 시작한다
        assertTrue(r.views.size > 100)
        for (i in 1 until r.views.size) {
            val (pi, pd) = r.views[i - 1]; val (ci, cd) = r.views[i]
            assertTrue("지점이 뒤로 가지 않는다", ci >= pi)
            if (ci == pi) assertTrue("같은 지점이면 거리가 크게 늘지 않는다 $pd→$cd", cd <= pd + 10)
        }
    }

    @Test
    fun `GPS 정차·흔들림 — 다음 회전이 바뀌지 않고 같은 안내를 반복하지 않는다`() {
        val r = rigFor("GN-L-BASE-03")
        r.guidance.start()
        val steps = r.guidance.turnGuide!!.steps
        val target = steps.first { !it.isDestination && it.spec.voiced && it.atM > 400 }
        r.drive(0.0, target.atM - 105)
        val stop = r.route.pointAt(target.atM - 105)
        repeat(180) { r.fix(jitter(stop, 8.0), 0.2, null, acc = 12.0) }
        val idx = r.views.takeLast(180).map { it.first }.toSet()
        assertEquals("정차 중 다음 회전 고정", 1, idx.size)
        r.drive(target.atM - 100, target.atM + 30)
        val forTarget = r.texts().filter { VoiceGuide.phrase(target) in it }
        assertEquals("단계마다 한 번: $forTarget", forTarget.size, forTarget.toSet().size)
        assertTrue(forTarget.size <= 4)
    }

    @Test
    fun `GPS 끊김 중에는 회전 안내를 하지 않고, 여러 단계를 건너뛰면 가장 적절한 안내 하나만 한다`() {
        val r = rigFor("GN-L-BASE-03")
        r.guidance.start()
        val target = r.guidance.turnGuide!!.steps.first { !it.isDestination && it.spec.voiced && it.atM > 900 }
        r.drive(0.0, target.atM - 700)
        val before = r.texts().size
        repeat(60) { r.tick() }                       // 1분 끊김
        assertNull("끊김 중 회전 표시 없음", r.guidance.view)
        assertEquals("끊김 중 음성 없음", before, r.texts().size)
        r.drive(target.atM - 60, target.atM - 30)     // 회전 60m 앞에서 복구
        val forTarget = r.texts().drop(before).filter { VoiceGuide.phrase(target) in it }
        assertEquals("하나만: $forTarget", 1, forTarget.size)
        assertTrue(forTarget[0], forTarget[0].startsWith("60미터 앞") || forTarget[0].startsWith("50미터 앞"))
    }

    @Test
    fun `경로 이탈 — 대기 음성을 멈추고 한 번만 알리며, 이탈 중에는 회전 안내를 하지 않는다`() {
        val r = rigFor("GN-L-BASE-03")
        r.guidance.start()
        r.drive(0.0, 600.0)
        val before = r.said.size
        r.drive(611.0, 1100.0, jitterM = 0.0).also { }
        // 위 주행은 경로 위 — 이번에는 150m 옆으로 이탈
        val g = r.route
        var m = 1100.0
        repeat(40) {
            val p = g.pointAt(m); val off = LatLng(p.lat + 150 / 111_320.0, p.lng)
            r.fix(off, 11.0, course(g, m)); m += 11
        }
        val after = r.said.drop(before)
        assertEquals(1, after.count { it == "경로를 벗어났습니다" })
        assertTrue("이탈 직전 STOP", after.contains(null))
        val offIdx = after.indexOf("경로를 벗어났습니다")
        assertTrue("이탈 뒤 회전 음성 없음: ${after.drop(offIdx + 1)}", after.drop(offIdx + 1).none { it != null && "미터 앞" in it })
        assertNull(r.guidance.view)
    }

    @Test
    fun `연속된 가까운 회전 — 앞 회전 안내에 이어서 다음 회전을 함께 말한다`() {
        // 저장소 데이터에서 음성 안내 회전 두 개가 30m 안에 붙어 있는 곳을 찾는다
        val (legId, first) = allLegs.asSequence().mapNotNull { (_, lr) ->
            val s = stepsOf(lr.leg.id).filter { it.spec.voiced && !it.isDestination }
            s.zipWithNext().firstOrNull { (a, b) -> b.atM - a.atM in 3.0..30.0 && a.atM > 300 }?.let { lr.leg.id to it }
        }.first()
        val r = rigFor(legId)
        r.guidance.start()
        r.drive(0.0, first.second.atM + 30)
        assertTrue("이어서 안내: ${r.texts()}", r.texts().any { "이어서" in it && VoiceGuide.phrase(first.second) in it })
    }

    @Test
    fun `자동 구간 전환 — 이전 구간 회전이 남지 않고, 구간 완료와 다음 안내를 한 번 말한다`() {
        val sc = catalog.scenario("강남-a")!!
        val r = Rig(sc, 0)
        r.guidance.start()
        r.driveToEnd()
        assertEquals(1, r.drive.legIndex)
        val newSteps = TurnSteps.build(r.route, sc.legs[1].route!!.steps).map { it.atM }
        assertEquals(newSteps, r.guidance.turnGuide!!.steps.map { it.atM })
        assertEquals(1, r.texts().count { it.startsWith("구간 완료") })
        // 중간 구간의 끝은 "목적지"라고 하지 않는다 (주행이 끝난 줄 알고 다음 회전을 놓치지 않게)
        assertTrue("중간 구간에서 목적지라고 하지 않음: ${r.texts()}", r.texts().none { "목적지" in it })
        assertTrue("'이어서'는 회전마다 한 번", r.texts().count { "이어서 올림픽대로 방면 전방 도시고속도로 입구" in it } <= 1)
        r.drive(0.0, 300.0)
        r.views.lastOrNull()?.let { assertTrue(r.guidance.turnGuide!!.steps.any { s -> s.index == it.first }) }
    }

    @Test
    fun `구간 시작부터 회전이 가까우면 '구간 완료, 이어서 곧 …' 한 번만 말한다`() {
        // 첫 음성 회전이 40m 안인 구간 바로 앞 구간에서 출발
        val (sc, idx) = catalog.scenarios.flatMap { s -> s.legs.indices.map { s to it } }.first { (s, i) ->
            i > 0 && s.legs[i].selectable && s.legs[i - 1].selectable &&
                TurnSteps.build(RouteGeometry(s.legs[i].route!!.coords), s.legs[i].route!!.steps)
                    .firstOrNull { it.spec.voiced }?.let { it.atM <= 40 && !it.isDestination } == true
        }
        val r = Rig(sc, idx - 1)
        r.guidance.start()
        r.driveToEnd()
        val first = r.guidance.turnGuide!!.steps.first { it.spec.voiced }
        val done = r.texts().filter { it.startsWith("구간 완료") }
        assertEquals(1, done.size)
        assertTrue(done[0], done[0].contains("이어서 곧 ") && VoiceGuide.phrase(first) in done[0])
        val before = r.texts().size
        r.drive(0.0, first.atM + 20)
        val again = r.texts().drop(before).filter { it.startsWith("곧 " + VoiceGuide.phrase(first)) || it.startsWith("50미터 앞 " + VoiceGuide.phrase(first)) }
        assertEquals("같은 회전을 또 말하지 않는다: $again", 0, again.size)
    }

    @Test
    fun `회전 데이터가 없는 구간과 알 수 없는 코드만 있는 구간도 오류 없이 처리한다`() {
        val o = LatLng(37.5, 127.0)
        val north = LatLng(37.51, 127.0)
        fun scen(steps: List<RawStep>): Scenario {
            val leg = Leg("X", "가", "나", o, north, null, 0)
            return Scenario("X-a", "시험", "시험", null, false,
                listOf(LegRoute(leg, LegStatus.FIXED, FixedRoute(listOf(o, north), null, null, steps), null)))
        }
        val r1 = Rig(scen(emptyList()), 0)
        r1.guidance.start()
        r1.drive(0.0, 500.0)
        assertNull(r1.guidance.view)
        val r2 = Rig(scen(listOf(RawStep(999, LatLng(37.505, 127.0), Geo.distanceM(o, LatLng(37.505, 127.0)), "", "", "무엇 후 이동"))), 0)
        r2.guidance.start()
        r2.drive(0.0, 400.0)
        assertEquals(ManeuverType.UNKNOWN, r2.guidance.view!!.step.spec.type)
        assertTrue("알 수 없는 코드는 말하지 않는다", r2.texts().none { "미터 앞" in it })
    }

    @Test
    fun `뜻을 모르는 코드가 바로 앞에 있어도 뒤 실제 회전의 500·200·100·50m 음성을 놓치지 않는다`() {
        val o = LatLng(37.5, 127.0)
        val north = LatLng(37.52, 127.0)
        fun at(m: Double) = LatLng(37.5 + m / 111_195.0, 127.0)
        val steps = listOf(
            RawStep(999, at(900.0), Geo.distanceM(o, at(900.0)), "", "", "무엇 후 이동"),
            RawStep(12, at(1000.0), Geo.distanceM(o, at(1000.0)), "테헤란로", "좌회전", "좌회전 후 테헤란로를 따라 900m 이동"),
        )
        val leg = Leg("X", "가", "나", o, north, null, 0)
        val sc = Scenario("X-a", "시험", "시험", null, false,
            listOf(LegRoute(leg, LegStatus.FIXED, FixedRoute(listOf(o, north), null, null, steps), null)))
        val r = Rig(sc, 0)
        r.guidance.start()
        r.drive(0.0, 990.0)
        val turn = r.texts().filter { it.endsWith("테헤란로 방면 좌회전") }
        assertEquals(listOf("500미터 앞", "200미터 앞", "100미터 앞", "50미터 앞"),
            turn.map { it.substringBefore(" 테헤란로") })
        // 화면 카드는 바로 앞 지점(알 수 없는 코드)을 보여 준다 — 표시는 바뀌지 않는다
        assertTrue(r.views.any { it.first == 0 })
    }

    @Test
    fun `웹앱과 같은 코드표 — 정보 표식(교량·횡단보도·주의 구간)은 안내 지점이 아니다`() {
        listOf(0, 203, 122, 150, 151, 191, 211, 217, 233).forEach {
            assertFalse("$it 은 안내가 아니다", TurnMapper.isGuidance(it))
        }
        assertEquals(ManeuverType.KEEP_RIGHT, TurnMapper.spec(43, "", null)!!.type)
        assertEquals("고가도로 진입", TurnMapper.spec(120, "", 0.0)!!.text)
        assertEquals("고가도로 옆길", TurnMapper.spec(124, "", 20.0)!!.text)
    }

    @Test
    fun `중간 구간의 끝은 '구간 끝', 마지막 구간의 끝만 '목적지'라고 한다`() {
        // GN-L-BASE-03 (강남-a 3번, 마지막 회전 2869m · 도착 3456m — 끝 안내 단계를 모두 지난다)
        val r = rigFor("GN-L-BASE-03")
        r.guidance.start()
        r.drive(0.0, r.route.totalM - 20)
        val endCalls = r.texts().filter { it.endsWith("구간 끝입니다") }
        assertTrue("구간 끝 안내: ${r.texts()}", endCalls.isNotEmpty())
        assertTrue(r.texts().none { "목적지" in it })
    }

    @Test
    fun `구간 완료 안내에서 말한 거리 단계를 곧이어 다시 말하지 않는다`() {
        // 강남-b 2번 → 3번: 3번 구간 첫 좌회전이 약 100m 앞 (실기기에서 "100미터 앞"이 두 번 나오던 경우)
        val sc = catalog.scenario("강남-b")!!
        val r = Rig(sc, 1)
        r.guidance.start()
        r.driveToEnd()
        val done = r.texts().last { it.startsWith("구간 완료") }
        val m = Regex("""이어서 (\d+)미터 앞 (.+)""").find(done)
        if (m != null) {
            val (n, phrase) = m.destructured
            r.drive(0.0, 200.0)
            assertTrue("'${n}미터 앞 $phrase' 반복: ${r.texts()}", r.texts().none { it.startsWith("${n}미터 앞 $phrase") })
        }
    }

    /* ── 3. 안내 시작·종료 ── */

    @Test
    fun `마지막 구간 완료 — 도착을 알리고 안내를 끝낸다`() {
        val sc = catalog.scenario("강남-a")!!
        val r = Rig(sc, sc.legs.size - 1)
        r.guidance.start()
        r.driveToEnd()
        assertTrue(r.texts().last().startsWith("목적지에 도착했습니다"))
        assertTrue("마지막 구간은 목적지라고 한다", r.texts().any { it.endsWith("목적지입니다") })
        assertFalse(r.guidance.active)
        assertNull(r.guidance.view)
    }

    @Test
    fun `종료하면 음성을 멈추고, 다시 시작해도 이미 한 안내를 반복하지 않는다`() {
        val r = rigFor("GN-L-BASE-03")
        r.guidance.start()
        val target = r.guidance.turnGuide!!.steps.first { !it.isDestination && it.spec.voiced && it.atM > 600 }
        r.drive(0.0, target.atM - 150)
        r.guidance.stop(Guidance.StopReason.USER)
        assertNull(r.said.last())
        r.drive(target.atM - 139, target.atM - 120)
        assertNull("종료 중 회전 표시 없음", r.guidance.view)
        r.guidance.start()
        r.drive(target.atM - 109, target.atM + 20)
        val forTarget = r.texts().filter { VoiceGuide.phrase(target) in it }
        assertEquals(forTarget, forTarget.toSet().toList())
        assertEquals(1, forTarget.count { it.startsWith("200미터") })
    }

    @Test
    fun `앱 재시작·차량 재연결 — 말한 기록을 되살리면 같은 안내를 다시 하지 않는다`() {
        val r = rigFor("GN-L-BASE-03")
        r.guidance.start()
        val target = r.guidance.turnGuide!!.steps.first { !it.isDestination && it.spec.voiced && it.atM > 600 }
        r.drive(0.0, target.atM - 80)
        val saved = r.guidance.voice.announced.toSet()
        val progress = r.drive.tracker!!.progressM
        // 새 프로세스: 저장된 진행 위치·말한 기록으로 되살린다
        val (sc, lr) = legOf("GN-L-BASE-03")
        val said2 = mutableListOf<String?>()
        val d2 = DriveController()
        val g2 = Guidance(d2) { said2 += it.text }
        d2.start(sc, sc.legs.indexOf(lr), ProgressHint(progress, progress))
        g2.voice.announced += saved
        g2.resume()
        var now = 5_000_000L
        var m = progress
        while (m < target.atM - 55) {
            now += 1000; d2.onFix(Fix(d2.tracker!!.route.pointAt(m), 5.0, now, 11.0, course(d2.tracker!!.route, m)), now); g2.afterUpdate(); m += 11
        }
        assertTrue("시작 안내 없음, 100m 안내 반복 없음: $said2", said2.none { it == "안내를 시작합니다" || (it != null && it.startsWith("100미터")) })
    }
}
