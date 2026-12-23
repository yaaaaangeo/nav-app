package com.navapp.auto.event

import kotlin.math.hypot

/**
 * 화면 어디든 손가락 하나로 빠르게 두 번 톡톡 → 📍 기록 (다급할 때 작은 버튼을 찾지 않게).
 *
 *  · 첫 번째 탭: 손가락 하나, 짧게(0.3초 안) 누르고 거의 안 움직인 것. 이 탭은 평소처럼 화면에 전달한다(버튼이면 눌린다).
 *  · 두 번째 탭: 첫 탭을 뗀 뒤 0.35초 안에 다시 누르면 — 누르는 순간 기록하고, 손을 뗄 때까지 화면에 전달하지 않는다
 *    (지도의 '두 번 탭 확대'가 같이 일어나지 않게).
 *  · 두 손가락(핀치 확대·축소)·드래그(지도 이동)·길게 누르기는 탭이 아니다 — 그대로 둔다.
 *  · 위치는 보지 않는다 (두 탭이 조금 떨어져도 된다 — 다급할 때 정확히 같은 곳을 못 친다).
 *
 * 화면 좌표는 px, 시간은 ms. slopPx: 이만큼 넘게 움직이면 탭이 아니다.
 */
class DoubleTapDetector(
    private val slopPx: Float,
    private val maxTapMs: Long = 300,
    private val maxGapMs: Long = 350,
) {
    enum class Action { DOWN, POINTER_DOWN, MOVE, UP, CANCEL }
    enum class Decision {
        /** 평소처럼 화면에 전달 */
        PASS,
        /** 두 번째 탭이 눌렸다 — 지금 기록하고 이 이벤트는 전달하지 않는다 */
        TRIGGER,
        /** 두 번째 탭의 나머지(움직임·뗌) — 전달하지 않는다 */
        CONSUME,
    }

    private var downAt = 0L
    private var downX = 0f
    private var downY = 0f
    private var tapCandidate = false
    /** 마지막 '탭'을 뗀 시각 (없으면 -1) */
    private var lastTapUpAt = -1L
    private var swallowing = false

    fun onTouch(action: Action, timeMs: Long, x: Float, y: Float): Decision {
        if (swallowing) {
            if (action == Action.UP || action == Action.CANCEL) swallowing = false
            return Decision.CONSUME
        }
        when (action) {
            Action.DOWN -> {
                if (lastTapUpAt >= 0 && timeMs - lastTapUpAt <= maxGapMs) {
                    lastTapUpAt = -1
                    swallowing = true
                    return Decision.TRIGGER
                }
                downAt = timeMs; downX = x; downY = y
                tapCandidate = true
            }
            Action.POINTER_DOWN -> { tapCandidate = false; lastTapUpAt = -1 }   // 두 손가락 — 핀치
            Action.MOVE -> if (tapCandidate && hypot(x - downX, y - downY) > slopPx) tapCandidate = false
            Action.UP -> {
                lastTapUpAt = if (tapCandidate && timeMs - downAt <= maxTapMs && hypot(x - downX, y - downY) <= slopPx) timeMs else -1
                tapCandidate = false
            }
            Action.CANCEL -> { tapCandidate = false; lastTapUpAt = -1 }
        }
        return Decision.PASS
    }

    /** 화면이 바뀌는 등 — 반쯤 된 두 번 탭을 잊는다 */
    fun reset() { tapCandidate = false; lastTapUpAt = -1; swallowing = false }

    companion object {
        /** 차량 화면(Android Auto) 지도 클릭 — 호스트가 탭마다 onClick 하나만 준다. 두 클릭이 0.5초 안이면 두 번 탭 */
        private var lastCarClickAt = -1L
        fun carClick(nowMs: Long, maxGapMs: Long = 500): Boolean {
            val hit = lastCarClickAt >= 0 && nowMs - lastCarClickAt <= maxGapMs
            lastCarClickAt = if (hit) -1 else nowMs
            return hit
        }
    }
}
