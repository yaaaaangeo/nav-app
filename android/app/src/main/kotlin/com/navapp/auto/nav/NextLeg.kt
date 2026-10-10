package com.navapp.auto.nav

import com.navapp.auto.data.FixedRoute
import com.navapp.auto.data.LatLng
import com.navapp.auto.data.Scenario
import com.navapp.auto.nav.NavThresholds as T

/**
 * 다음 구간 경로 준비.
 *
 * 지금 차량 화면에 표시할 수 있는 구간은 모두 routes.json 의 고정경로가 있는 구간이고,
 * 이 앱은 TMAP 경로를 요청하지 않는다 (1단계 결정 — 기존 고정 수집 경로를 바꾸지 않는다).
 * 그래서 기본 준비기(FixedRoutePreparer)는 고정경로를 꺼내기만 하고, 없으면 실패를 돌려준다.
 * 직선 연결이나 경유점 연결을 대신 쓰지 않는다.
 *
 * 나중에 TMAP 연결 구간 요청을 붙이더라도 같은 인터페이스를 쓴다.
 *  · 요청에는 웹앱 legTransitionStart 와 같은 규칙으로 만든 출발 방향(StartHint)이 실린다.
 *  · 결과는 비동기로 와도 되며, DriveController 가 요청 번호로 늦게 온 응답을 버린다.
 */
data class NextLegRequest(
    val scenario: Scenario,
    val legIndex: Int,
    val start: StartHint,
)

sealed class PrepareResult {
    data class Ready(val route: FixedRoute) : PrepareResult()
    data class Failed(val reason: String) : PrepareResult()
}

fun interface LegPreparer {
    fun prepare(request: NextLegRequest, onResult: (PrepareResult) -> Unit)
}

/** routes.json 의 고정경로만 쓴다 (동기) */
object FixedRoutePreparer : LegPreparer {
    override fun prepare(request: NextLegRequest, onResult: (PrepareResult) -> Unit) {
        val lr = request.scenario.legs.getOrNull(request.legIndex)
        onResult(when {
            lr == null -> PrepareResult.Failed("다음 구간이 없습니다")
            lr.selectable -> PrepareResult.Ready(lr.route!!)
            else -> PrepareResult.Failed(
                (lr.problem ?: "고정경로 없음") + " — 이 앱은 경로를 새로 탐색하지 않습니다")
        })
    }
}

/**
 * 다음 구간 경로 요청에 실을 출발 정보 (TMAP angle·speed). 고정경로 준비에는 쓰지 않는다.
 * 웹앱 legTransitionStart / routeArrivalBearing / routeEndKinked 와 같은 규칙:
 *  · 이전 경로가 다음 구간 출발점과 START_HEADING_JOIN_M 안에서 이어질 때만 그 끝 방향을 쓴다
 *  · 마지막 선이 앞 도로와 START_HEADING_KINK_DEG 넘게 꺾이면(핀 연결선) 방향을 모른다고 본다
 *  · 경로 이탈이 확정됐거나, 믿을 만한 차 진행 방향과 START_HEADING_CONFLICT_DEG 넘게 어긋나면 뺀다
 */
data class StartHint(val angleDeg: Int?, val speedKmh: Int?) {
    companion object {
        fun from(prevRoute: List<LatLng>?, nextStart: LatLng?, offRoute: Boolean, carHeading: Double?, speedMs: Double?): StartHint {
            val kmh = speedMs?.takeIf { it >= 0 }?.let { Math.round(it * 3.6).toInt() }
            if (prevRoute == null || prevRoute.size < 2 || nextStart == null || offRoute) return StartHint(null, kmh)
            val end = prevRoute.last()
            if (com.navapp.auto.data.Geo.distanceM(end, nextStart) > T.START_HEADING_JOIN_M) return StartHint(null, kmh)
            if (endKinked(prevRoute)) return StartHint(null, kmh)
            val angle = arrivalBearing(prevRoute) ?: return StartHint(null, kmh)
            if (carHeading != null && RouteGeometry.bearingDiff(carHeading, angle) > T.START_HEADING_CONFLICT_DEG) {
                return StartHint(null, kmh)
            }
            return StartHint(((Math.round(angle).toInt() % 360) + 360) % 360, kmh)
        }

        /** 끝점에서 약 START_HEADING_TAIL_M 거슬러 올라간 점 → 끝점 방향 (웹앱 routeArrivalBearing) */
        fun arrivalBearing(coords: List<LatLng>): Double? {
            if (coords.size < 2) return null
            val end = coords.last()
            var from: LatLng? = null
            for (i in coords.size - 2 downTo 0) {
                val d = com.navapp.auto.data.Geo.distanceM(coords[i], end)
                if (d < T.START_HEADING_DISTINCT_M) continue
                from = coords[i]
                if (d >= T.START_HEADING_TAIL_M) break
            }
            return from?.let { RouteGeometry.bearing(it, end) }
        }

        /** 마지막 선이 앞 도로 방향과 크게 꺾였나 (웹앱 routeEndKinked) */
        fun endKinked(coords: List<LatLng>): Boolean {
            val end = coords.last()
            var j = coords.size - 2
            while (j >= 0 && com.navapp.auto.data.Geo.distanceM(coords[j], end) < T.START_HEADING_DISTINCT_M) j--
            if (j < 1) return false
            val before = arrivalBearing(coords.subList(0, j + 1)) ?: return false
            val last = RouteGeometry.bearing(coords[j], end)
            return RouteGeometry.bearingDiff(before, last) > T.START_HEADING_KINK_DEG
        }
    }
}
