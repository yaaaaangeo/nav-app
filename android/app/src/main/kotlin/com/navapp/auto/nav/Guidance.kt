package com.navapp.auto.nav

import com.navapp.auto.nav.NavThresholds as T
import kotlin.math.roundToInt

/** 음성 출력 요청. text 가 null 이면 '말하던 것과 대기 중인 것을 모두 멈춤' */
data class Utterance(val text: String?) {
    companion object { val STOP = Utterance(null) }
}

/**
 * 사전 음성 안내 규칙 (웹앱 refreshGuidance 와 같은 규칙 + 보완).
 *  · 500·200·100·50m 각 단계는 회전마다 한 번만. 말한 단계와 그보다 먼 단계는 다시 말하지 않는다.
 *  · 측위가 늦어 여러 단계를 한 번에 지나쳤으면, 실제 거리에 가장 가까운(가장 작은) 단계 하나만 말한다.
 *    그때 실제 거리가 그 단계보다 GUIDE_STALE_RATIO 넘게 짧으면 단계 거리 대신 실제 거리를 말한다.
 *  · 회전 지점 GUIDE_SOON_M 안이면 "곧".
 *  · 다음 회전이 GUIDE_CHAIN_M 안에 이어지면 "이어서 …"를 붙이고, 그 회전의 먼 단계는 말한 것으로 친다.
 * 말한 기록(announced)은 "구간ID#지점번호#단계" 문자열이라 저장했다가 되살릴 수 있다 — 재연결·재시작에도 반복하지 않는다.
 */
class VoiceGuide {
    val announced = LinkedHashSet<String>()
    /** 지금 구간이 시나리오의 마지막 구간인가 — 아니면 끝 지점을 '목적지'라고 하지 않는다 */
    var finalLeg = true

    private fun key(legId: String, step: TurnStep, th: Double) = "$legId#${step.index}#${th.toInt()}"

    fun turnAnnouncement(legId: String, v: TurnGuide.View): String? {
        val step = v.step
        if (!step.spec.voiced) return null
        val rest = v.distanceM
        val th = T.GUIDE_ANNOUNCE_M.sorted().firstOrNull { rest <= it && key(legId, step, it) !in announced } ?: return null
        // 말한 단계와 그보다 먼 단계, 그리고 실제 거리 근처(GUIDE_COVER_M 안)의 더 가까운 단계까지 말한 것으로 친다
        // — 늦게 복구돼 "55미터 앞"이라고 했으면 곧이어 "50미터 앞"을 또 말하지 않는다.
        T.GUIDE_ANNOUNCE_M.filter { it >= minOf(th, rest - T.GUIDE_COVER_M) }.forEach { announced += key(legId, step, it) }

        val head = when {
            rest <= T.GUIDE_SOON_M -> "곧 "
            th - rest > th * T.GUIDE_STALE_RATIO -> "${spokenMeters(rest)}미터 앞 "
            else -> "${th.toInt()}미터 앞 "
        }
        var text = head + phrase(step, finalLeg)
        val nxt = v.next
        val gap = v.nextDistanceM?.minus(rest)
        val chainKey = "$legId#${step.index}#chain"
        if (nxt != null && nxt.spec.voiced && gap != null && gap <= T.GUIDE_CHAIN_M && th <= 100.0 && chainKey !in announced) {
            // "이어서 …"는 한 회전에 한 번만 붙인다 (100m·50m 안내마다 반복하지 않게)
            announced += chainKey
            text += ", 이어서 " + phrase(nxt, finalLeg)
            markUpTo(legId, nxt, v.nextDistanceM)
        }
        return text
    }

    /** 이 회전을 distanceM 거리에서 이미 말한 것으로 친다 (그보다 먼 단계는 다시 말하지 않음) */
    fun markUpTo(legId: String, step: TurnStep, distanceM: Double) {
        T.GUIDE_ANNOUNCE_M.filter { it >= distanceM }.forEach { announced += key(legId, step, it) }
    }

    companion object {
        /**
         * "잠원로 방면 우회전" — 웹앱 turnPhrase 와 같은 꼴.
         * 구간 끝은 마지막 구간에서만 "목적지"라고 한다. 중간 구간에서 목적지라고 하면 주행이 끝난 줄 알고
         * 다음 회전을 놓친다(웹앱 checkArrival 주석의 실제 사례) — "구간 끝"이라고 한다.
         */
        fun phrase(step: TurnStep, finalLeg: Boolean = true): String =
            if (step.isDestination) (if (finalLeg) "목적지입니다" else "구간 끝입니다")
            else (if (step.road.isNotEmpty()) step.road + " 방면 " else "") + step.spec.text

        /** 실제 거리 말하기 — 100m 이상은 50m, 그 아래는 10m 단위 */
        fun spokenMeters(m: Double): Int =
            if (m >= 100) ((m / 50).roundToInt() * 50) else maxOf(10, (m / 10).roundToInt() * 10)
    }
}

/**
 * 차량 길 안내 — 안내 시작·종료, 다음 회전, 음성.
 * DriveController(진행률·구간 전환) 위에 얹힌다. Android 클래스를 쓰지 않아 GPS 재생 테스트로 확인한다.
 *
 *  · 진행률·자동 구간 전환은 안내를 시작하지 않아도 계속된다. 회전 안내 표시·음성은 안내 중에만.
 *  · 진행 위치가 불확실하면(TurnGuide view = null) 회전 음성을 내지 않는다.
 *  · 경로 이탈이 시작되면 대기 중인 음성을 멈추고 "경로를 벗어났습니다"를 한 번 말한다.
 *  · 마지막 구간을 완료하면 도착을 알리고 안내를 끝낸다.
 */
class Guidance(
    private val drive: DriveController,
    private val out: (Utterance) -> Unit,
) {
    enum class StopReason { USER, HOST, FINISHED }

    var active = false
        private set
    var voiceOn = true
    val voice = VoiceGuide()

    var turnGuide: TurnGuide? = null
        private set
    /** 차량 화면에 보여 줄 다음 회전 — 안내 중이 아니거나 위치가 불확실하면 null */
    var view: TurnGuide.View? = null
        private set
    /** 안내를 시작하지 않았어도 경로 위에 있으면 보여 줄 다음 회전 (음성은 안내 중에만) */
    var preview: TurnGuide.View? = null
        private set

    private var guideTracker: ProgressTracker? = null
    private var wasOffRoute = false
    private var lastPhase: DriveController.Phase? = null

    /** 사용자가 안내를 시작 (휴대폰·차량 버튼) */
    fun start(): Boolean {
        if (drive.leg == null || drive.phase == DriveController.Phase.FINISHED) return false
        if (active) return true
        active = true
        syncLeg()
        say("안내를 시작합니다")
        return true
    }

    /** 앱을 다시 열었을 때 — 안내 중이던 상태를 말 없이 되살린다 */
    fun resume() {
        if (drive.leg == null) return
        active = true
        syncLeg()
    }

    /** 마지막으로 안내가 끝난 이유 — 웹 화면이 '모든 구간 완료'를 알아 추천 수집 주행 결과를 '완료'로 마감한다 */
    var lastStopReason: StopReason? = null
        private set

    fun stop(reason: StopReason) {
        if (!active) return
        active = false
        lastStopReason = reason
        view = null
        if (reason != StopReason.FINISHED) out(Utterance.STOP)
    }

    /** 휴대폰에서 다른 구간을 골랐다 — 말하지 않고 새 구간으로 */
    fun onLegSelected() {
        guideTracker = null
        syncLeg()
        wasOffRoute = false
        lastPhase = drive.phase
    }

    /** 자동으로 다음 구간에 넘어갔다 — 구간 완료와 첫 회전을 함께 말한다 */
    fun onAutoAdvance() {
        syncLeg()
        if (!active) return
        val g = turnGuide
        val legId = drive.leg?.leg?.id ?: return
        val first = g?.steps?.getOrNull(g.passed)
        val t = drive.tracker
        val dist = first?.let { (it.atM - (t?.progressM ?: 0.0)).coerceAtLeast(0.0) }
        if (first != null && !first.isDestination && first.spec.voiced && dist != null && dist <= 300) {
            // 여기서 거리를 말했으니, 그 거리 근처(GUIDE_COVER_M)의 단계도 말한 것으로 친다 — 곧이어 같은 안내를 반복하지 않게
            voice.markUpTo(legId, first, dist - T.GUIDE_COVER_M)
            say("구간 완료. 이어서 ${if (dist <= T.GUIDE_SOON_M) "곧 " else "${VoiceGuide.spokenMeters(dist)}미터 앞 "}${VoiceGuide.phrase(first)}")
        } else {
            say("구간 완료. 다음 구간, ${drive.leg?.leg?.end ?: ""}까지 안내합니다")
        }
    }

    /** 측위·시간 처리 뒤 매번 부른다 */
    fun afterUpdate() {
        syncLeg()
        val t = drive.tracker
        val g = turnGuide
        val v = if (t != null && g != null) g.update(t) else null   // 지난 회전 세기는 안내 중이 아니어도 한다
        view = if (active) v else null
        preview = v

        val phase = drive.phase
        val phaseChanged = phase != lastPhase
        lastPhase = phase
        val off = t?.offRoute == true
        val offStarted = off && !wasOffRoute
        wasOffRoute = off
        if (!active) return

        when {
            phaseChanged && phase == DriveController.Phase.FINISHED -> {
                say("목적지에 도착했습니다. 모든 구간을 완료했습니다")
                stop(StopReason.FINISHED)
                return
            }
            phaseChanged && phase == DriveController.Phase.NEXT_FAILED -> {
                say("다음 구간 경로를 준비하지 못했습니다. 휴대폰에서 구간을 선택해 주세요")
                return
            }
        }
        if (offStarted) {
            out(Utterance.STOP)
            say("경로를 벗어났습니다")
            return
        }
        val legId = drive.leg?.leg?.id ?: return
        // 위치가 확실할 때(v != null)만 말한다. 말할 대상은 음성 안내 지점 기준 (TurnGuide.voiceView)
        if (v != null && t != null) g?.voiceView(t.progressM)?.let { vv -> voice.turnAnnouncement(legId, vv)?.let { say(it) } }
    }

    /** 진행 중인 구간이 바뀌었으면 그 구간의 회전 목록으로 바꾼다 (이전 구간 회전이 남지 않게) */
    private fun syncLeg() {
        val t = drive.tracker
        if (t === guideTracker) return
        guideTracker = t
        val route = drive.leg?.route
        turnGuide = if (t != null && route != null) TurnGuide(TurnSteps.build(t.route, route.steps), t.progressM) else null
        voice.finalLeg = drive.scenario?.let { drive.legIndex >= it.legs.size - 1 } ?: true
        view = null
        wasOffRoute = t?.offRoute == true
    }

    private fun say(text: String) {
        if (voiceOn) out(Utterance(text))
    }
}
