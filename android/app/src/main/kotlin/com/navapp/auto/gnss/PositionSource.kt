package com.navapp.auto.gnss

/**
 * 지금 어느 위치를 쓰는가 — 정밀 GNSS(로깅 PC·수신기) 우선, 끊기면 태블릿 GPS, 다시 들어오면 GNSS.
 *
 *  · 정밀 GNSS 위치가 staleMs(2초) 안에 들어왔으면 GNSS. 그동안 태블릿 GPS 는 쓰지 않는다
 *    (카카오 SDK 에 GNSS 를 넣으면 태블릿 GPS 자리로 같은 값이 되돌아온다 — 그것도 버린다).
 *  · 2초 넘게 안 오면(선 빠짐·PC 꺼짐·품질 0) 태블릿 GPS 로 바꾼다. 기록 행에는 '태블릿 GPS (정밀 아님)'으로 남는다.
 *  · 시간은 ms (SystemClock.elapsedRealtime 같은 단조 시간)
 */
class PositionSource(private val staleMs: Long = 2_000) {
    enum class Kind(val label: String) { GNSS("정밀 GNSS"), PHONE("태블릿 GPS (정밀 아님)") }
    enum class Change { TO_GNSS, TO_PHONE }

    var kind = Kind.PHONE
        private set
    private var lastGnssAt = -1L

    /** 정밀 GNSS 위치가 들어왔다. 태블릿 GPS 에서 바뀌었으면 TO_GNSS */
    fun onGnss(now: Long): Change? {
        lastGnssAt = now
        if (kind == Kind.GNSS) return null
        kind = Kind.GNSS
        return Change.TO_GNSS
    }

    /** 태블릿 GPS 위치를 써도 되는가 — 정밀 GNSS 가 살아 있으면 false */
    fun acceptPhone(now: Long): Boolean = !gnssFresh(now)

    /** 1초마다 — GNSS 가 끊겼으면 TO_PHONE */
    fun tick(now: Long): Change? {
        if (kind == Kind.GNSS && !gnssFresh(now)) { kind = Kind.PHONE; return Change.TO_PHONE }
        return null
    }

    private fun gnssFresh(now: Long) = lastGnssAt >= 0 && now - lastGnssAt <= staleMs
}
