package com.navapp.auto.nav

import com.navapp.auto.data.LegRoute
import com.navapp.auto.data.Scenario

/**
 * 한 시나리오의 구간 진행 — 진행률 추적, 완료 판정, 다음 구간 전환을 묶는다.
 * Android 클래스를 쓰지 않아 GPS 재생 단위 테스트로 확인한다.
 *
 * 구간 전환 규칙
 *  · 완료는 LegCompletion 이 한 구간에 한 번만 확정한다.
 *  · 완료되면 다음 구간 경로를 준비(LegPreparer)하고, 준비되면 그 구간으로 넘어간다.
 *    새 구간은 진행 거리 0 에서 다시 시작하므로, 짧은 구간이라도 연달아 건너뛰지 않는다.
 *  · 준비가 실패하면 넘어가지 않는다 — 현재 구간(완료 상태)을 그대로 두고 실패를 표시한다.
 *  · 준비 결과는 요청 번호로 확인한다. 그 사이 사용자가 다른 구간을 골랐거나 새 요청이 나갔으면
 *    늦게 온 결과는 버린다.
 *  · 마지막 구간이 완료되면 FINISHED.
 */
class DriveController(
    private val preparer: LegPreparer = FixedRoutePreparer,
    /** 다음 구간으로 자동으로 넘어갔을 때 (선택 저장·지도 유지용) */
    private val onAutoAdvance: (Scenario, Int) -> Unit = { _, _ -> },
) {
    enum class Phase { IDLE, DRIVING, PREPARING_NEXT, NEXT_FAILED, FINISHED }

    var scenario: Scenario? = null
        private set
    var legIndex: Int = -1
        private set
    var tracker: ProgressTracker? = null
        private set
    var completion: LegCompletion? = null
        private set
    var phase: Phase = Phase.IDLE
        private set
    var failure: String? = null
        private set
    /** 이번 시나리오에서 완료한 구간 ID (같은 구간 중복 완료 확인용) */
    val completedLegIds = LinkedHashSet<String>()

    private var requestSeq = 0
    private var lastFix: Fix? = null

    val leg: LegRoute? get() = scenario?.legs?.getOrNull(legIndex)

    /**
     * 다음 구간 미리보기를 띄운 구간 번호 (-1 = 없음).
     * 지금 구간 경로를 따라 남은 거리가 NEXT_PREVIEW_REMAIN_M(200m) 이하가 된 측위에서 정해지고,
     * 그 구간이 끝날 때까지 바뀌지 않는다 — 200m 부근에서 GPS 가 흔들려도 다음 구간 선이 깜빡이지 않는다.
     */
    var previewFor: Int = -1
        private set

    /**
     * 차량 지도에 지금 구간과 함께 그릴 다음 구간 (없으면 null).
     *  · 같은 시나리오의 바로 다음 구간만 — 다른 시나리오를 임의로 고르지 않는다. 마지막 구간이면 없다.
     *  · 고정경로가 없는 구간(실제 도로 경로 없음)은 직선으로 잇지 않고 그리지 않는다.
     *  · 완료 판정 뒤 다음 구간 준비 중이거나 준비에 실패해도 지금 구간은 그대로 둔다 (이 값만 함께 남는다).
     */
    val previewLeg: LegRoute?
        get() {
            val sc = scenario ?: return null
            if (legIndex < 0 || previewFor != legIndex) return null
            return sc.legs.getOrNull(legIndex + 1)?.takeIf { it.selectable }
        }

    /** 이번 측위에서 다음 구간 미리보기를 띄울 때인가 — 경로 위(위치 확실)에서 경로를 따라 남은 거리로만 판단한다 */
    private fun checkPreview(t: ProgressTracker) {
        if (previewFor == legIndex) return
        if (!t.locked || t.offRoute || t.status != TrackStatus.ON_ROUTE) return
        if (t.remainingM > NavThresholds.NEXT_PREVIEW_REMAIN_M) return
        val sc = scenario ?: return
        if (sc.legs.getOrNull(legIndex + 1)?.selectable != true) return
        previewFor = legIndex
    }

    /**
     * 구간 시작 — 사용자가 고르거나, 저장된 상태를 되살릴 때.
     * 진행 중이던 다음 구간 요청은 이 시점에 무효가 된다.
     */
    fun start(scenario: Scenario, legIndex: Int, hint: ProgressHint? = null, alreadyCompleted: Boolean = false) {
        val lr = scenario.legs.getOrNull(legIndex)
        require(lr != null && lr.selectable && !scenario.isSector) { "고정경로 구간만 진행률을 계산합니다" }
        requestSeq++
        if (this.scenario?.key != scenario.key) completedLegIds.clear()
        this.scenario = scenario
        this.legIndex = legIndex
        tracker = ProgressTracker(RouteGeometry(lr.route!!.coords), hint)
        completion = LegCompletion(lr.route.lengthM)
        failure = null
        previewFor = -1
        phase = Phase.DRIVING
        if (alreadyCompleted) {
            // 완료한 구간에서 앱이 다시 열린 경우 — 다시 완료하지 않고, 마지막이 아니면 다음 구간 준비부터 다시 한다
            completion!!.markCompleted()
            onLegCompleted()
        }
    }

    fun stop() {
        requestSeq++
        scenario = null; legIndex = -1; tracker = null; completion = null
        phase = Phase.IDLE; failure = null; previewFor = -1
    }

    /** 측위 하나 처리. 상태가 바뀌었으면 true */
    fun onFix(fix: Fix, nowMs: Long): Boolean {
        lastFix = fix
        val t = tracker ?: return false
        val c = completion ?: return false
        val u = t.update(fix, nowMs)
        if (phase == Phase.DRIVING) checkPreview(t)
        if (phase == Phase.DRIVING && c.step(t, u)) {
            onLegCompleted()
        }
        return true
    }

    /** 시간만 흘렀을 때(측위가 끊겼을 때) 상태 갱신 */
    fun onTick(nowMs: Long) {
        val t = tracker ?: return
        val f = lastFix
        if (f == null || nowMs - f.timeMs > NavThresholds.FIX_MAX_AGE_MS) {
            val u = t.update(f, nowMs)
            completion?.step(t, u)   // 끊긴 동안은 연속 횟수를 끊는다
        }
    }

    private fun onLegCompleted() {
        val sc = scenario ?: return
        val lr = leg ?: return
        completedLegIds += lr.leg.id
        if (legIndex >= sc.legs.size - 1) {
            phase = Phase.FINISHED
            return
        }
        phase = Phase.PREPARING_NEXT
        val seq = ++requestSeq
        val nextIndex = legIndex + 1
        val f = lastFix
        val headingOk = f?.bearingDeg != null && (f.speedMs ?: 0.0) >= NavThresholds.HEADING_MIN_SPEED_MS
        val hint = StartHint.from(
            prevRoute = lr.route?.coords,
            nextStart = sc.legs[nextIndex].leg.sLL,
            offRoute = tracker?.offRoute == true,
            carHeading = if (headingOk) f!!.bearingDeg else null,
            speedMs = f?.speedMs,
        )
        preparer.prepare(NextLegRequest(sc, nextIndex, hint)) { result ->
            // 늦게 온 응답: 그 사이 다른 구간을 골랐거나 다른 요청이 나갔다 — 버린다
            if (seq != requestSeq || scenario !== sc || legIndex != nextIndex - 1) return@prepare
            when (result) {
                is PrepareResult.Ready -> {
                    legIndex = nextIndex
                    tracker = ProgressTracker(RouteGeometry(result.route.coords))
                    completion = LegCompletion(result.route.lengthM)
                    phase = Phase.DRIVING
                    failure = null
                    previewFor = -1   // 미리보던 구간이 이제 활성 구간 — 그 다음 구간은 다시 200m 전부터
                    onAutoAdvance(sc, nextIndex)
                }
                is PrepareResult.Failed -> {
                    phase = Phase.NEXT_FAILED
                    failure = "다음 구간(${nextIndex + 1}. ${sc.legs[nextIndex].leg.start} → ${sc.legs[nextIndex].leg.end}) " +
                        "준비 실패: ${result.reason}"
                }
            }
        }
    }
}
