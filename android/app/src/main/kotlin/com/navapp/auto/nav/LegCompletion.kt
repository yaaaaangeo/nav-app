package com.navapp.auto.nav

import com.navapp.auto.nav.NavThresholds as T
import kotlin.math.max
import kotlin.math.min

/**
 * 고정경로 구간의 완료 판정. 도착점에 가까워졌다는 것만으로 완료하지 않는다.
 * 아래를 모두 만족하는 유효 측위가 COMPLETE_CONSEC 번 연달아 나와야 한 번만 완료한다.
 *   1. 경로 대응이 된 유효 측위 (오래되지 않고, 정확하고, 튀지 않음)
 *   2. 경로 이탈 아님
 *   3. 경로를 따라 남은 거리 ≤ COMPLETE_REMAIN_M
 *   4. 경로와의 거리 ≤ COMPLETE_MAX_LATERAL_M
 *   5. 이 구간에서 실제로 진행한 거리 ≥ max(COMPLETE_MIN_TRAVEL_M, 구간 길이 × COMPLETE_MIN_TRAVEL_RATIO)
 *      (출발 직후·도착점 근처에서 앱을 켠 경우에 바로 완료되지 않게)
 * 자유주행 구역(섹터)에는 쓰지 않는다 — 고정경로가 없으므로 완료 개념이 다르다.
 */
class LegCompletion(private val totalM: Double) {

    var completed = false
        private set
    private var run = 0

    /** 이번 측위의 판정 근거 — 화면·로그에서 왜 완료가 안 되는지 보여 줄 때 쓴다 */
    var lastReason: String = "측위 대기"
        private set

    val minTravelM: Double
        get() = min(max(T.COMPLETE_MIN_TRAVEL_M, totalM * T.COMPLETE_MIN_TRAVEL_RATIO),
                    max(0.0, totalM - T.COMPLETE_REMAIN_M))

    /** 저장된 상태에서 되살릴 때 — 이미 완료한 구간 */
    fun markCompleted() {
        completed = true
        lastReason = "완료"
    }

    /** 완료가 이번 측위에서 확정되면 true (한 구간에 한 번만) */
    fun step(tracker: ProgressTracker, u: ProgressTracker.Update): Boolean {
        if (completed) return false
        val reason = when {
            !u.completionEligible -> "유효 측위 아님 (${u.status.label})"
            tracker.offRoute -> "경로 이탈"
            tracker.remainingM > T.COMPLETE_REMAIN_M -> "남은 거리 ${tracker.remainingM.toInt()}m"
            (tracker.lateralM ?: Double.MAX_VALUE) > T.COMPLETE_MAX_LATERAL_M -> "경로와 ${tracker.lateralM?.toInt()}m 떨어짐"
            tracker.traveledM < minTravelM -> "진행 거리 부족 (${tracker.traveledM.toInt()}/${minTravelM.toInt()}m)"
            else -> null
        }
        if (reason != null) {
            // 유효하지 않은 측위(끊김 등)는 연속 횟수를 끊는다 — 끊긴 사이의 위치로 완료하지 않는다
            run = 0
            lastReason = reason
            return false
        }
        run++
        lastReason = "완료 조건 충족 $run/${T.COMPLETE_CONSEC}"
        if (run < T.COMPLETE_CONSEC) return false
        completed = true
        lastReason = "완료"
        return true
    }
}
