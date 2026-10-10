package com.navapp.auto.nav

import com.navapp.auto.data.Geo
import com.navapp.auto.nav.NavThresholds as T
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 진행률 판정 상태 — 차량 화면 문구와 완료 판정에 쓴다 */
enum class TrackStatus(val label: String) {
    NO_FIX("GPS 수신 대기"),
    STALE("GPS 끊김 — 마지막 진행 위치 유지"),
    INACCURATE("GPS 정확도 낮음 — 진행 위치 유지"),
    JUMP("GPS 위치 튐 — 무시"),
    ACQUIRING("경로 위치 확인 중"),
    ON_ROUTE("경로 주행 중"),
    CHECKING("경로 이탈 확인 중"),
    OFF_ROUTE("경로 이탈"),
}

/** 앱을 다시 열었을 때 이어 가기 위한 저장값 */
data class ProgressHint(val progressM: Double, val traveledM: Double)

/**
 * 한 구간(고정경로)의 진행률 추적.
 *
 * 판정 원칙
 *  · 오래되거나(>FIX_MAX_AGE_MS) 부정확한(>FIX_MAX_ACC_M) 측위, 설명할 수 없는 위치 튐은 진행률을 움직이지 않는다.
 *  · 이전 진행 위치 주변(뒤 SEARCH_BACK_M, 앞은 마지막 대응 이후 경과시간에 비례)에서만 경로에 대응시킨다.
 *    → 교차로·왕복·순환 경로에서 멀리 떨어진 같은 자리로 진행률이 점프하지 않는다.
 *  · 진행 방향은 믿을 수 있을 때(속도 ≥ HEADING_MIN_SPEED_MS, 방향값 있음)만 조건으로 쓴다.
 *    정차 중이거나 방향을 모르면 방향 조건 없이, 예상 위치에 가장 가까운 후보를 고른다.
 *  · 경로에서 OFF_ROUTE_LATERAL_M 넘게 떨어진 측위가 OFF_ROUTE_CONSEC 번 이어지면 이탈. 이탈 중에는 진행률을 멈춘다.
 */
class ProgressTracker(val route: RouteGeometry, hint: ProgressHint? = null) {

    var progressM: Double = hint?.progressM?.coerceIn(0.0, route.totalM) ?: 0.0
        private set
    /** 이 구간에서 경로를 따라 실제로 앞으로 나아간 거리 (뒤로 흔들린 만큼은 빼지 않는다) */
    var traveledM: Double = hint?.traveledM ?: 0.0
        private set
    var lateralM: Double? = null
        private set
    var status: TrackStatus = TrackStatus.NO_FIX
        private set
    var offRoute = false
        private set
    /** 경로 위 위치를 한 번이라도 확정했는가 */
    var locked = false
        private set

    val remainingM: Double get() = max(0.0, route.totalM - progressM)
    val ratio: Double get() = if (route.totalM > 0) progressM / route.totalM else 0.0

    private val restoring = hint != null
    private var lastAccepted: Fix? = null      // 튐 판정 기준이 되는 마지막 유효 측위
    private var lastMatchTimeMs: Long? = null  // 마지막으로 경로에 대응시킨 측위 시각
    private var jumpRun = 0
    private var jumpAnchor: Fix? = null
    private var acquireRun = 0
    private var offRun = 0
    private var rejoinRun = 0

    /** 이번 측위로 판정한 결과. completionEligible 은 이 측위가 구간 완료 판정에 쓸 만큼 믿을 만한가 */
    data class Update(val status: TrackStatus, val completionEligible: Boolean)

    fun update(fix: Fix?, nowMs: Long): Update {
        if (fix == null) return done(TrackStatus.NO_FIX)
        if (nowMs - fix.timeMs > T.FIX_MAX_AGE_MS) return done(TrackStatus.STALE)
        if (!(fix.accuracyM <= T.FIX_MAX_ACC_M)) return done(TrackStatus.INACCURATE)

        val prev = lastAccepted
        if (prev != null) {
            val dt = (fix.timeMs - prev.timeMs) / 1000.0
            if (dt <= 0) return Update(status, false)   // 같은 측위가 다시 들어왔다
            if (isJump(prev, fix, dt)) {
                // 튄 측위끼리 서로 맞게 이어지면(터널 출구 등 실제로 위치가 바뀐 경우) 새 기준으로 받아들인다
                val anchor = jumpAnchor
                jumpRun = if (anchor != null && !isJump(anchor, fix, (fix.timeMs - anchor.timeMs) / 1000.0)) jumpRun + 1 else 1
                jumpAnchor = fix
                if (jumpRun < T.JUMP_RESET_COUNT) return done(TrackStatus.JUMP)
            }
        }
        jumpRun = 0; jumpAnchor = null
        lastAccepted = fix

        val headingOk = fix.bearingDeg != null && (fix.speedMs ?: 0.0) >= T.HEADING_MIN_SPEED_MS
        val (from, to) = window(fix)
        var cands = route.candidates(fix.pos, from, to)
        if (headingOk) {
            cands = cands.filter { c ->
                val b = route.segBearing[c.segment]
                b.isNaN() || RouteGeometry.bearingDiff(b, fix.bearingDeg!!) <= T.HEADING_TOLERANCE_DEG
            }
        }
        val pick = choose(cands, fix)
        lateralM = pick?.lateralM

        if (pick == null || pick.lateralM > T.OFF_ROUTE_LATERAL_M) {
            acquireRun = 0; rejoinRun = 0
            offRun++
            if (locked && offRun >= T.OFF_ROUTE_CONSEC) offRoute = true
            return done(when {
                !locked -> TrackStatus.ACQUIRING
                offRoute -> TrackStatus.OFF_ROUTE
                else -> TrackStatus.CHECKING
            })
        }
        offRun = 0

        if (!locked) {
            if (pick.lateralM > T.ACQUIRE_LATERAL_M) { acquireRun = 0; return done(TrackStatus.ACQUIRING) }
            if (++acquireRun < T.ACQUIRE_CONSEC) return done(TrackStatus.ACQUIRING)
            locked = true
            progressM = pick.alongM   // 처음 잡은 위치까지는 '주행 거리'에 넣지 않는다
            lastMatchTimeMs = fix.timeMs
            return done(TrackStatus.ON_ROUTE, eligible = true)
        }

        if (offRoute) {
            rejoinRun = if (pick.lateralM <= T.REJOIN_LATERAL_M) rejoinRun + 1 else 0
            if (rejoinRun < T.REJOIN_CONSEC) return done(TrackStatus.OFF_ROUTE)
            offRoute = false; rejoinRun = 0
        }

        if (pick.alongM > progressM) traveledM += pick.alongM - progressM
        progressM = pick.alongM
        lastMatchTimeMs = fix.timeMs
        return done(TrackStatus.ON_ROUTE, eligible = true)
    }

    /** 찾을 범위 [from, to] (경로상 m) */
    private fun window(fix: Fix): Pair<Double, Double> {
        if (!locked) {
            // 처음: 저장된 진행 위치가 있으면 그 주변, 없으면 경로 전체 (후보 중 가장 앞쪽을 고른다)
            return if (restoring) (progressM - T.RESTORE_WINDOW_M) to (progressM + T.RESTORE_WINDOW_M)
            else 0.0 to route.totalM
        }
        val gapS = ((fix.timeMs - (lastMatchTimeMs ?: fix.timeMs)) / 1000.0).coerceIn(0.0, T.SEARCH_FORWARD_MAX_GAP_S)
        return (progressM - T.SEARCH_BACK_M) to (progressM + T.SEARCH_FORWARD_MIN_M + T.SEARCH_FORWARD_SPEED_MS * gapS)
    }

    /**
     * 가장 가까운 후보와 거의 같은 거리(AMBIGUITY_M 이내)의 후보들 가운데 하나를 고른다.
     *  · 처음 잡을 때: 가장 앞쪽 (순환 경로에서 출발점이 끝점으로 잡히지 않게)
     *  · 그 뒤: 예상 위치(이전 진행 위치 + 속도 × 경과시간)에 가장 가까운 것
     */
    private fun choose(cands: List<RouteGeometry.Projection>, fix: Fix): RouteGeometry.Projection? {
        if (cands.isEmpty()) return null
        val best = cands.minOf { it.lateralM }
        val near = cands.filter { it.lateralM <= best + T.AMBIGUITY_M }
        if (!locked) {
            return if (restoring) near.minBy { abs(it.alongM - progressM) } else near.minBy { it.alongM }
        }
        val gapS = (fix.timeMs - (lastMatchTimeMs ?: fix.timeMs)) / 1000.0
        val expected = progressM + (fix.speedMs ?: 0.0) * max(0.0, gapS)
        return near.minBy { abs(it.alongM - min(expected, route.totalM)) }
    }

    private fun isJump(a: Fix, b: Fix, dtS: Double): Boolean {
        val d = Geo.distanceM(a.pos, b.pos)
        return d - (a.accuracyM + b.accuracyM) > T.MAX_PLAUSIBLE_SPEED_MS * max(dtS, 0.0) + T.JUMP_SLACK_M
    }

    private fun done(s: TrackStatus, eligible: Boolean = false): Update {
        status = s
        return Update(s, eligible && !offRoute)
    }
}
