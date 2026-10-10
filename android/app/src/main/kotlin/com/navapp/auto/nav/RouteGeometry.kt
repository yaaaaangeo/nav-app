package com.navapp.auto.nav

import com.navapp.auto.data.Geo
import com.navapp.auto.data.LatLng
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** 측위 하나 — Android Location 과 무관하게 테스트할 수 있도록 필요한 값만 담는다 */
data class Fix(
    val pos: LatLng,
    val accuracyM: Double,
    /** 측위 시각 (단조 증가 시계, ms) — Location.elapsedRealtimeNanos / 1e6 */
    val timeMs: Long,
    val speedMs: Double? = null,
    val bearingDeg: Double? = null,
)

/**
 * 고정경로의 누적 거리·선분 방향과, 점을 경로에 대응시키는 계산.
 * 좌표는 routes.json 의 것을 그대로 쓴다.
 */
class RouteGeometry(val coords: List<LatLng>) {
    init { require(coords.size >= 2) { "경로는 2점 이상이어야 합니다" } }

    val cum: DoubleArray = DoubleArray(coords.size).also { c ->
        for (i in 1 until coords.size) c[i] = c[i - 1] + Geo.distanceM(coords[i - 1], coords[i])
    }
    val totalM: Double get() = cum.last()

    /** 선분 i (coords[i] → coords[i+1]) 의 방위각 (북=0, 시계 방향). 길이 0 인 선분은 NaN */
    val segBearing: DoubleArray = DoubleArray(coords.size - 1) { i ->
        if (cum[i + 1] - cum[i] < 0.01) Double.NaN else bearing(coords[i], coords[i + 1])
    }

    /** 경로를 따라 m 지점의 좌표 */
    fun pointAt(m: Double): LatLng {
        val t = m.coerceIn(0.0, totalM)
        val i = segmentAt(t)
        val len = cum[i + 1] - cum[i]
        val f = if (len > 0) (t - cum[i]) / len else 0.0
        val a = coords[i]; val b = coords[i + 1]
        return LatLng(a.lat + (b.lat - a.lat) * f, a.lng + (b.lng - a.lng) * f)
    }

    /** 경로를 따라 m 지점이 들어 있는 선분 번호 */
    fun segmentAt(m: Double): Int {
        var lo = 0; var hi = coords.size - 2
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (cum[mid] <= m) lo = mid else hi = mid - 1
        }
        return lo
    }

    data class Projection(val segment: Int, val alongM: Double, val lateralM: Double)

    /**
     * 점을 [fromM, toM] 범위의 경로에 대응시킨 후보들 — 선분마다 하나씩, 범위 밖은 범위 끝으로 자른다.
     * 짧은 거리라 점 기준 평면 근사(m)로 계산한다.
     */
    fun candidates(p: LatLng, fromM: Double, toM: Double): List<Projection> {
        val from = max(0.0, fromM); val to = min(totalM, toM)
        if (to < from) return emptyList()
        val out = ArrayList<Projection>()
        for (i in segmentAt(from)..segmentAt(to)) {
            val len = cum[i + 1] - cum[i]
            val a = xy(coords[i], p); val b = xy(coords[i + 1], p)
            val dx = b[0] - a[0]; val dy = b[1] - a[1]
            val l2 = dx * dx + dy * dy
            var t = if (l2 > 0) (-(a[0] * dx + a[1] * dy) / l2).coerceIn(0.0, 1.0) else 0.0
            // 범위 경계에 걸친 선분은 범위 안쪽만 쓴다
            if (len > 0) {
                t = t.coerceIn(((from - cum[i]) / len).coerceIn(0.0, 1.0), ((to - cum[i]) / len).coerceIn(0.0, 1.0))
            }
            out += Projection(i, cum[i] + len * t, hypot(a[0] + dx * t, a[1] + dy * t))
        }
        return out
    }

    companion object {
        private const val M_PER_DEG = 111_320.0

        private fun xy(q: LatLng, origin: LatLng) = doubleArrayOf(
            (q.lng - origin.lng) * M_PER_DEG * cos(Math.toRadians(origin.lat)),
            (q.lat - origin.lat) * M_PER_DEG,
        )

        /** 방위각(도, 북=0) — 웹앱 bearing() 과 같은 식 */
        fun bearing(a: LatLng, b: LatLng): Double {
            val r = Math.PI / 180
            val y = kotlin.math.sin((b.lng - a.lng) * r) * cos(b.lat * r)
            val x = cos(a.lat * r) * kotlin.math.sin(b.lat * r) -
                kotlin.math.sin(a.lat * r) * cos(b.lat * r) * cos((b.lng - a.lng) * r)
            return (Math.toDegrees(atan2(y, x)) + 360) % 360
        }

        /** 두 방위각의 차이 (0~180) — 웹앱 bearingDiff() */
        fun bearingDiff(a: Double, b: Double): Double {
            val d = abs(a - b) % 360
            return if (d > 180) 360 - d else d
        }
    }
}
