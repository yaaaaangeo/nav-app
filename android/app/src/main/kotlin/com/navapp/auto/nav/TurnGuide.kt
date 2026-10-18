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

    /**
     * 음성 안내용 다음 회전 — 지난 회전 이후 처음 나오는 '음성 안내 지점'과 그 다음 음성 지점.
     * 화면 카드(update)는 바로 앞 지점을 보여 주지만, 그 지점이 뜻을 모르는 코드(음성 없음)이면
     * 바로 뒤 실제 회전의 500·200·100m 음성이 그 지점을 지날 때까지 막혔다 — 그래서 음성은 이것을 본다.
     * update 를 먼저 불러 지난 회전 수를 맞춘 뒤 부른다.
     */
    fun voiceView(progressM: Double): View? {
        val i = (passed until steps.size).firstOrNull { steps[it].spec.voiced } ?: return null
        val j = (i + 1 until steps.size).firstOrNull { steps[it].spec.voiced }
        val cur = steps[i]
        val nxt = j?.let { steps[it] }
        return View(
            step = cur,
            distanceM = (cur.atM - progressM).coerceAtLeast(0.0),
            next = nxt,
            nextDistanceM = nxt?.let { (it.atM - progressM).coerceAtLeast(0.0) },
        )
    }
}
