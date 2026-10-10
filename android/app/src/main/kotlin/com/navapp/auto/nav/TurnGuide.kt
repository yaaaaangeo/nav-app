package com.navapp.auto.nav

import com.navapp.auto.nav.NavThresholds as T

/**
 * 한 구간의 다음 회전 선택.
 *  · 지난 회전 수(passed)는 늘기만 한다 — GPS 가 뒤로 흔들려도 지난 회전이 다시 나타나지 않는다.
 *  · 회전을 지난 것으로 보는 것은 경로 위 진행이 확실할 때(ON_ROUTE)뿐이다.
 *  · 진행 위치가 불확실하면(경로 위치 미확정·이탈·GPS 끊김·튐) 회전 안내를 내지 않는다(view = null).
 *  · 목적지 지점은 마지막까지 남는다. 거리는 경로 끝까지 남은 거리.
 */
class TurnGuide(val steps: List<TurnStep>, startProgressM: Double = 0.0) {

    /** 지난 회전 수 — 저장된 진행 위치에서 다시 열면 그 위치 기준으로 센다 */
    var passed: Int = steps.indexOfFirst { it.isDestination || it.atM + T.STEP_PASS_M > startProgressM }
        .let { if (it < 0) steps.size else it }
        private set

    data class View(
        val step: TurnStep,
        val distanceM: Double,
        /** 그 다음 회전 (있으면) */
        val next: TurnStep?,
        val nextDistanceM: Double?,
    )

    /** 이번 측위 뒤의 다음 회전. 진행이 불확실하거나 회전 데이터가 없으면 null */
    fun update(tracker: ProgressTracker): View? {
        if (steps.isEmpty()) return null
        val sure = tracker.locked && tracker.status == TrackStatus.ON_ROUTE
        if (sure) {
            while (passed < steps.size && !steps[passed].isDestination &&
                   tracker.progressM >= steps[passed].atM + T.STEP_PASS_M) passed++
        }
        if (!sure) return null
        val cur = steps.getOrNull(passed) ?: return null
        val nxt = steps.getOrNull(passed + 1)
        return View(
            step = cur,
            distanceM = (cur.atM - tracker.progressM).coerceAtLeast(0.0),
            next = nxt,
            nextDistanceM = nxt?.let { (it.atM - tracker.progressM).coerceAtLeast(0.0) },
        )
    }
}
