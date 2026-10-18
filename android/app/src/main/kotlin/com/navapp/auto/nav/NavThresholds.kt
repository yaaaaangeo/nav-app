package com.navapp.auto.nav

/**
 * 경로 진행률·자동 구간 전환 임계값 — 판정 근거를 한곳에서 관리한다.
 * 웹앱(index.html) 값과 같은 것은 그 이름을 함께 적었다.
 */
object NavThresholds {

    /* ── 측위 품질 ── */
    /** 이보다 오래된 측위로는 진행률·완료를 확정하지 않는다 (웹앱 START_FIX_MAX_AGE_MS, GZ_FIX_MAX_AGE_MS) */
    const val FIX_MAX_AGE_MS = 5_000L
    /** 정확도가 이보다 나쁘면 진행률을 움직이지 않는다 (웹앱 START_HEADING_MAX_ACC_M) */
    const val FIX_MAX_ACC_M = 40.0
    /** 직전 유효 측위에서 이 속도로도 설명이 안 되는 이동은 위치 튐으로 버린다 (180km/h) */
    const val MAX_PLAUSIBLE_SPEED_MS = 50.0
    /** 위치 튐 판정 여유 — 두 측위의 정확도에 더해 이만큼은 흔들림으로 본다 */
    const val JUMP_SLACK_M = 30.0
    /** 튐으로 버린 측위가 이만큼 연달아 서로 맞게 이어지면, 실제 위치가 바뀐 것으로 보고 새 기준으로 삼는다 */
    const val JUMP_RESET_COUNT = 3

    /* ── 진행 방향 ── */
    /** 이보다 느리면 기기 진행 방향을 믿지 않는다 — 방향 조건을 걸지 않는다 (웹앱 START_HEADING_MIN_SPEED_MS) */
    const val HEADING_MIN_SPEED_MS = 2.0
    /** 진행 방향과 경로 선분 방향이 이보다 어긋나면 그 선분에 대응시키지 않는다 (반대 차로·교차 도로 제외) */
    const val HEADING_TOLERANCE_DEG = 75.0

    /* ── 경로 대응(맵 매칭) ── */
    /** 이전 진행 위치에서 뒤로 이만큼까지만 찾는다 (GPS 흔들림 허용) */
    const val SEARCH_BACK_M = 40.0
    /** 앞으로 찾는 기본 범위 */
    const val SEARCH_FORWARD_MIN_M = 60.0
    /** 마지막 대응 이후 1초마다 앞으로 찾는 범위를 이만큼 늘린다 (도심 최고 속도 ≈ 108km/h) */
    const val SEARCH_FORWARD_SPEED_MS = 30.0
    /** 마지막 대응 이후 이보다 오래 지나도 찾는 범위를 더 늘리지 않는다 */
    const val SEARCH_FORWARD_MAX_GAP_S = 300.0
    /** 처음 잡을 때(또는 저장된 진행 위치에서 다시 잡을 때) 저장 위치 앞뒤로 찾는 범위 */
    const val RESTORE_WINDOW_M = 300.0
    /** 가장 가까운 후보보다 이만큼 이내로 먼 후보는 모두 동등하게 보고, 예상 위치에 가까운 쪽을 고른다 */
    const val AMBIGUITY_M = 15.0
    /** 처음 경로를 잡으려면 경로에서 이 거리 이내 측위가 */
    const val ACQUIRE_LATERAL_M = 40.0
    /** 이만큼 연달아 나와야 한다 */
    const val ACQUIRE_CONSEC = 2

    /* ── 경로 이탈 ── */
    /** 경로에서 이보다 멀면 이탈 후보 (웹앱 OFF_ROUTE_DISTANCE_M=100 보다 엄격 — 평행 도로 구분) */
    const val OFF_ROUTE_LATERAL_M = 50.0
    /** 이탈 후보가 이만큼 연달아 나오면 이탈 확정 (웹앱 OFF_ROUTE_REQUIRED_COUNT) */
    const val OFF_ROUTE_CONSEC = 3
    /** 이탈 뒤 경로에서 이 거리 이내 측위가 */
    const val REJOIN_LATERAL_M = 30.0
    /** 이만큼 연달아 나오면 복귀 */
    const val REJOIN_CONSEC = 2

    /* ── 구간 완료 ── */
    /** 경로를 따라 남은 거리가 이 이하 (웹앱 AUTO_LEG_SWITCH_DISTANCE_M=100 — 여기서는 경로 대응이 있어 더 좁힌다) */
    const val COMPLETE_REMAIN_M = 50.0
    /** 그때 경로와의 거리가 이 이하 */
    const val COMPLETE_MAX_LATERAL_M = 30.0
    /** 이 구간에서 실제로 경로를 따라 이만큼은 진행했어야 한다 — 구간 길이 × 비율과 최소값 중 큰 값 (웹앱 AUTO_LEG_SWITCH_MIN_TRAVEL_RATIO) */
    const val COMPLETE_MIN_TRAVEL_RATIO = 0.5
    const val COMPLETE_MIN_TRAVEL_M = 100.0
    /** 위 조건을 모두 만족하는 유효 측위가 이만큼 연달아 나와야 완료 */
    const val COMPLETE_CONSEC = 3

    /* ── 다음 구간 미리보기 (웹앱 NEXT_ROUTE_PREVIEW_M) ── */
    /**
     * 지금 구간의 경로를 따라 남은 거리가 이 이하가 되면 다음 구간 경로 전체를 차량 지도에 함께 그린다.
     * 미리보기 시작일 뿐 완료 기준(COMPLETE_REMAIN_M)과는 따로다 — 완료되기 전까지 다음 구간은 활성 경로가 아니다.
     */
    const val NEXT_PREVIEW_REMAIN_M = 200.0

    /* ── 다음 구간 출발 방향 (웹앱 legTransitionStart — TMAP 경로 요청 시에만 쓴다) ── */
    const val START_HEADING_TAIL_M = 20.0
    const val START_HEADING_DISTINCT_M = 2.0
    const val START_HEADING_JOIN_M = 50.0
    const val START_HEADING_CONFLICT_DEG = 120.0
    const val START_HEADING_KINK_DEG = 45.0

    /* ── 회전 안내 ── */
    /** 회전 지점 좌표를 경로에 다시 대응시킬 때 atMeters 앞뒤로 찾는 범위 */
    const val STEP_ALIGN_WINDOW_M = 30.0
    /** 회전 지점 좌표가 경로에서 이보다 멀면 그 거리 값을 믿지 않는다 */
    const val STEP_ALIGN_MAX_LATERAL_M = 20.0
    /** 회전 아이콘을 정할 때 지점 앞뒤로 이만큼 떨어진 경로 방향을 비교한다 */
    const val STEP_ANGLE_ARM_M = 25.0
    /** 회전 지점을 이만큼 지나야 '지난 회전'으로 본다 (웹앱 refreshGuidance 의 -15m) */
    const val STEP_PASS_M = 15.0
    /** 사전 음성 안내 거리 (웹앱 GUIDE_ANNOUNCE_M) */
    val GUIDE_ANNOUNCE_M = listOf(500.0, 200.0, 100.0, 50.0)
    /** 회전 지점에 이만큼 붙어 있으면 거리 대신 "곧"이라고 한다 (웹앱 GUIDE_SOON_M) */
    const val GUIDE_SOON_M = 40.0
    /** 안내 기준보다 실제 남은 거리가 이 비율 넘게 짧으면 기준 거리 대신 실제 거리를 말한다 (늦은 측위) */
    const val GUIDE_STALE_RATIO = 0.2
    /** 말한 거리에서 이만큼 안쪽의 더 가까운 안내 단계는 이미 말한 것으로 친다 */
    const val GUIDE_COVER_M = 15.0
    /** 다음 회전이 이 거리 안에 이어지면 "이어서 …"를 함께 말한다 */
    const val GUIDE_CHAIN_M = 100.0

    /* ── 진행 상태 보존 ── */
    /** 앱이 다시 시작돼도 이 시간 안이면 저장된 진행 위치에서 이어 간다 */
    const val PROGRESS_RESTORE_MAX_AGE_MS = 12 * 60 * 60 * 1000L
}
