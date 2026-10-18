package com.navapp.auto.nav

import com.navapp.auto.data.RawStep
import com.navapp.auto.nav.NavThresholds as T

/**
 * Android Auto 회전 종류 (androidx.car.app.navigation.model.Maneuver.TYPE_* 와 같은 값).
 * 여기서는 숫자만 다뤄 JVM 단위 테스트로 확인하고, 차량 화면에서 Maneuver 로 바꾼다.
 * 각도 기준은 Maneuver 문서 그대로: 약간 10~45°, 보통 45~135°, 급 135~175°.
 */
object ManeuverType {
    const val UNKNOWN = 0
    const val KEEP_LEFT = 3
    const val KEEP_RIGHT = 4
    const val TURN_SLIGHT_LEFT = 5
    const val TURN_SLIGHT_RIGHT = 6
    const val TURN_NORMAL_LEFT = 7
    const val TURN_NORMAL_RIGHT = 8
    const val TURN_SHARP_LEFT = 9
    const val TURN_SHARP_RIGHT = 10
    const val U_TURN_LEFT = 11
    const val ON_RAMP_SLIGHT_LEFT = 13
    const val ON_RAMP_SLIGHT_RIGHT = 14
    const val OFF_RAMP_SLIGHT_LEFT = 21
    const val OFF_RAMP_SLIGHT_RIGHT = 22
    const val STRAIGHT = 36
    const val DESTINATION = 39

    /** 실제 경로 꺾임 각도(+오른쪽, −왼쪽) → 일반 회전 종류 */
    fun fromAngle(deg: Double): Int {
        val a = kotlin.math.abs(deg)
        val right = deg > 0
        return when {
            a < 10 -> STRAIGHT
            a < 45 -> if (right) TURN_SLIGHT_RIGHT else TURN_SLIGHT_LEFT
            a < 135 -> if (right) TURN_NORMAL_RIGHT else TURN_NORMAL_LEFT
            a < 175 -> if (right) TURN_SHARP_RIGHT else TURN_SHARP_LEFT
            else -> U_TURN_LEFT   // 우측 통행 — 유턴은 왼쪽으로 돈다
        }
    }
}

/** 한 안내 지점의 표시·음성 정보 */
data class TurnSpec(
    val type: Int,
    /** 차량 화면 안내 문구 겸 음성 문구 (예: "우회전", "오른쪽 방향") */
    val text: String,
    /** 음성으로 안내하는가 — 뜻을 확실히 아는 코드만 */
    val voiced: Boolean,
)

/**
 * TMAP turnType → Android Auto 회전 종류.
 *
 * 근거: TMAP 공식 문서에서 확인된 기본 코드(11 직진, 12 좌회전, 13 우회전, 14 유턴, 16~19 시계 방향 회전)와,
 * 이 저장소 routes.json 293개 안내 지점의 TMAP 안내 문구(desc)·실제 경로 꺾임 각도.
 *   · 17 "10시 방향 좌회전", 18 "2시 방향 우회전" — desc 로 확인 (웹앱 TURN_TYPE 의 18=11시 좌회전은 틀림)
 *   · 117/118 "오른쪽/왼쪽 방향" (분기점) — 직진이 아니라 차로 유지
 *   · 101·111 오른쪽 입구, 104·114 오른쪽 출구, 105 왼쪽 출구, 113 전방 입구 — desc 로 확인
 *   · 119 지하차도, 121 터널, 123 지하차도 옆, 131~142 n시 방향 — 방향 정보가 없어 실제 경로 각도로 아이콘을 정한다
 *   · 0·203 "도착지 건너편", 200 출발, 184~189 경유지, 11 단순 직진 — 회전 안내가 아니다 (웹앱 isActionable 과 같은 취지)
 *   · 122 교량, 150·151 쉼터·휴게소, 191~194 주의 구간, 211~218 횡단보도·엘리베이터, 233 직진 — 공식 코드표의 정보 표식.
 *     안내 지점으로 남기면 바로 뒤 실제 회전의 카드 자리를 차지한다 (웹앱 NOT_A_TURN 과 같은 목록).
 *   · 43·44 오른쪽·왼쪽, 120 고가도로 진입, 124 고가도로 옆길 — 공식 코드표 (저장소 데이터에는 아직 없음)
 * 위에 없는 코드는 직진으로 바꾸지 않는다 — UNKNOWN 으로 desc 문구만 보여 주고 음성은 내지 않는다.
 * 웹앱 index.html 의 TURN_TYPE·NOT_A_TURN 과 같은 표다 — 한쪽을 고치면 다른 쪽도 고친다 (tests/turn_guidance.test.js 가 비교한다).
 */
object TurnMapper {

    /** 회전 안내가 아닌 코드 (표시·음성 모두 하지 않음) */
    val NOT_A_TURN = setOf(0, 1, 2, 3, 4, 5, 6, 7, 11, 122, 150, 151, 184, 185, 186, 187, 188, 189,
        191, 192, 193, 194, 200, 203, 211, 212, 213, 214, 215, 216, 217, 218, 233)

    fun isGuidance(turnType: Int) = turnType !in NOT_A_TURN

    /** angleDeg: 그 지점의 실제 경로 꺾임 각도(+오른쪽). 경로 끝 근처라 잴 수 없으면 null */
    fun spec(turnType: Int, desc: String, angleDeg: Double?): TurnSpec? {
        if (!isGuidance(turnType)) return null
        val byAngle = angleDeg?.let { ManeuverType.fromAngle(it) }
        return when (turnType) {
            12 -> TurnSpec(ManeuverType.TURN_NORMAL_LEFT, "좌회전", true)
            13 -> TurnSpec(ManeuverType.TURN_NORMAL_RIGHT, "우회전", true)
            14 -> TurnSpec(ManeuverType.U_TURN_LEFT, "유턴", true)
            // 시계 방향 회전: 8·10시 = 120·60° 왼쪽, 2·4시 = 60·120° 오른쪽 → Maneuver 기준 '보통' 회전
            16 -> TurnSpec(ManeuverType.TURN_NORMAL_LEFT, "8시 방향 좌회전", true)
            17 -> TurnSpec(ManeuverType.TURN_NORMAL_LEFT, "10시 방향 좌회전", true)
            18 -> TurnSpec(ManeuverType.TURN_NORMAL_RIGHT, "2시 방향 우회전", true)
            19 -> TurnSpec(ManeuverType.TURN_NORMAL_RIGHT, "4시 방향 우회전", true)
            43 -> TurnSpec(ManeuverType.KEEP_RIGHT, "오른쪽 방향", true)
            44 -> TurnSpec(ManeuverType.KEEP_LEFT, "왼쪽 방향", true)
            101 -> TurnSpec(ManeuverType.ON_RAMP_SLIGHT_RIGHT, "오른쪽 고속도로 입구", true)
            102 -> TurnSpec(ManeuverType.ON_RAMP_SLIGHT_LEFT, "왼쪽 고속도로 입구", true)
            103 -> TurnSpec(rampBySide(byAngle, on = true), "전방 고속도로 입구", true)
            104 -> TurnSpec(ManeuverType.OFF_RAMP_SLIGHT_RIGHT, "오른쪽 고속도로 출구", true)
            105 -> TurnSpec(ManeuverType.OFF_RAMP_SLIGHT_LEFT, "왼쪽 고속도로 출구", true)
            106 -> TurnSpec(rampBySide(byAngle, on = false), "전방 고속도로 출구", true)
            111 -> TurnSpec(ManeuverType.ON_RAMP_SLIGHT_RIGHT, "오른쪽 도시고속도로 입구", true)
            112 -> TurnSpec(ManeuverType.ON_RAMP_SLIGHT_LEFT, "왼쪽 도시고속도로 입구", true)
            113 -> TurnSpec(rampBySide(byAngle, on = true), "전방 도시고속도로 입구", true)
            114 -> TurnSpec(ManeuverType.OFF_RAMP_SLIGHT_RIGHT, "오른쪽 도시고속도로 출구", true)
            115 -> TurnSpec(ManeuverType.OFF_RAMP_SLIGHT_LEFT, "왼쪽 도시고속도로 출구", true)
            116 -> TurnSpec(rampBySide(byAngle, on = false), "전방 도시고속도로 출구", true)
            117 -> TurnSpec(ManeuverType.KEEP_RIGHT, "오른쪽 방향", true)
            118 -> TurnSpec(ManeuverType.KEEP_LEFT, "왼쪽 방향", true)
            119 -> TurnSpec(byAngle ?: ManeuverType.UNKNOWN, "지하차도 진입", true)
            120 -> TurnSpec(byAngle ?: ManeuverType.UNKNOWN, "고가도로 진입", true)
            121 -> TurnSpec(byAngle ?: ManeuverType.UNKNOWN, "터널 진입", true)
            123 -> TurnSpec(byAngle ?: ManeuverType.UNKNOWN, "지하차도 옆길", true)
            124 -> TurnSpec(byAngle ?: ManeuverType.UNKNOWN, "고가도로 옆길", true)
            in 131..142 -> {
                // n시 방향. 회전 교차로 출구일 수도 있으나 데이터에서 확인되지 않아 일반 회전으로 표시한다.
                val h = turnType - 130
                val rel = if (h * 30 > 180) h * 30 - 360.0 else h * 30.0
                TurnSpec(ManeuverType.fromAngle(rel), "${h}시 방향", true)
            }
            201 -> TurnSpec(ManeuverType.DESTINATION, "목적지", true)
            else -> TurnSpec(ManeuverType.UNKNOWN, descAction(desc) ?: "안내 지점", false)
        }
    }

    /** '전방' 입구·출구 — 실제 꺾인 쪽으로 램프 방향을 정하고, 거의 곧으면 직진 */
    private fun rampBySide(byAngle: Int?, on: Boolean): Int = when (byAngle) {
        null, ManeuverType.STRAIGHT -> ManeuverType.STRAIGHT
        ManeuverType.TURN_SLIGHT_RIGHT, ManeuverType.TURN_NORMAL_RIGHT, ManeuverType.TURN_SHARP_RIGHT ->
            if (on) ManeuverType.ON_RAMP_SLIGHT_RIGHT else ManeuverType.OFF_RAMP_SLIGHT_RIGHT
        else -> if (on) ManeuverType.ON_RAMP_SLIGHT_LEFT else ManeuverType.OFF_RAMP_SLIGHT_LEFT
    }

    /** "강남역에서 한남대교 방면으로 좌회전 후 ..." → "좌회전" 같은 동작 부분 (알 수 없는 코드 표시용) */
    fun descAction(desc: String): String? {
        val head = desc.substringBefore(" 후 ").trim()
        if (head.isEmpty() || head == desc.trim()) return null
        return head.substringAfterLast("방면으로 ").substringAfterLast("에서 ").trim().ifEmpty { null }
    }
}

/** 경로 위 회전 안내 지점 (정리된 것) */
data class TurnStep(
    /** 구간 안 순번 (음성 중복 확인 키) */
    val index: Int,
    val turnType: Int,
    /** 경로 시작부터 경로를 따라 잰 거리(m) — ProgressTracker.progressM 과 같은 기준 */
    val atM: Double,
    val spec: TurnSpec,
    /** 도로명 ("일반도로"처럼 이름이 아닌 값은 빈 문자열) */
    val road: String,
    val desc: String,
    val angleDeg: Double?,
) {
    val isDestination: Boolean get() = turnType == 201
}

object TurnSteps {

    /**
     * routes.json steps → 경로 위 안내 지점 목록 (경로를 따라 앞에서부터).
     *
     * · 거리 기준 확인: 지점 좌표를 경로에 대응시킨 거리와 atMeters 가 같은 기준인지 확인한다
     *   (저장소 데이터 293개: 차이 최대 0.7m).
     * · 같은 곳을 두 번 지나는 경로에서 atMeters 가 앞선 지점보다 작게 저장된 경우가 있다(3건 — 첫 통과 지점으로 잘못 잡힘).
     *   앞 지점 이후에서 좌표를 다시 대응시켜 바로잡고, 그래도 안 맞으면 그 지점은 버린다 (순서가 뒤엉킨 안내를 하지 않는다).
     * · 회전 안내가 아닌 코드는 뺀다. 목적지(201)는 경로 끝 거리로 둔다.
     */
    fun build(route: RouteGeometry, raw: List<RawStep>): List<TurnStep> {
        val out = ArrayList<TurnStep>()
        var prevAt = 0.0
        raw.forEachIndexed { i, r ->
            val at = alignedDistance(route, r, prevAt) ?: return@forEachIndexed
            prevAt = at
            if (!TurnMapper.isGuidance(r.turnType)) return@forEachIndexed
            val atM = if (r.turnType == 201) route.totalM else at
            val angle = turnAngle(route, atM)
            val spec = TurnMapper.spec(r.turnType, r.desc, angle) ?: return@forEachIndexed
            out += TurnStep(i, r.turnType, atM, spec, cleanRoad(r.road), r.desc, angle)
        }
        return out
    }

    /** atMeters 가 경로 위 좌표와 맞으면 그대로, 앞 지점보다 작으면 앞 지점 이후에서 다시 대응시킨 거리. 못 찾으면 null */
    fun alignedDistance(route: RouteGeometry, r: RawStep, prevAt: Double): Double? {
        val near = route.candidates(r.pos, r.atMeters - T.STEP_ALIGN_WINDOW_M, r.atMeters + T.STEP_ALIGN_WINDOW_M)
            .minByOrNull { it.lateralM }
        if (near != null && near.lateralM <= T.STEP_ALIGN_MAX_LATERAL_M && near.alongM >= prevAt - 1) return near.alongM
        // 앞 지점 이후에서 가장 앞쪽의 일치하는 자리
        return route.candidates(r.pos, prevAt, route.totalM)
            .filter { it.lateralM <= T.STEP_ALIGN_MAX_LATERAL_M }
            .minByOrNull { it.alongM }?.alongM
    }

    /** 그 지점 앞뒤 STEP_ANGLE_ARM_M 의 경로 방향 차이 (+오른쪽). 경로 끝이라 한쪽을 잴 수 없으면 null */
    fun turnAngle(route: RouteGeometry, atM: Double): Double? {
        val arm = T.STEP_ANGLE_ARM_M
        if (atM - arm < 0 || atM + arm > route.totalM) return null
        val a = route.pointAt(atM - arm); val b = route.pointAt(atM); val c = route.pointAt(atM + arm)
        val d = RouteGeometry.bearing(b, c) - RouteGeometry.bearing(a, b)
        return ((d + 540) % 360) - 180
    }

    private fun cleanRoad(road: String) = if (road == "일반도로" || road == "-") "" else road
}
