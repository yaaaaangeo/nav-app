package com.navapp.auto.event

import com.navapp.auto.event.DoubleTapDetector.Action.CANCEL
import com.navapp.auto.event.DoubleTapDetector.Action.DOWN
import com.navapp.auto.event.DoubleTapDetector.Action.MOVE
import com.navapp.auto.event.DoubleTapDetector.Action.POINTER_DOWN
import com.navapp.auto.event.DoubleTapDetector.Action.UP
import com.navapp.auto.event.DoubleTapDetector.Decision.CONSUME
import com.navapp.auto.event.DoubleTapDetector.Decision.PASS
import com.navapp.auto.event.DoubleTapDetector.Decision.TRIGGER
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DoubleTapDetectorTest {
    private fun d() = DoubleTapDetector(slopPx = 30f)

    @Test fun `빠르게 두 번 톡톡 — 두 번째 누르는 순간 기록, 나머지는 화면에 안 보낸다`() {
        val t = d()
        assertEquals(PASS, t.onTouch(DOWN, 0, 100f, 100f))
        assertEquals(PASS, t.onTouch(UP, 80, 102f, 101f))
        assertEquals(TRIGGER, t.onTouch(DOWN, 250, 140f, 120f))   // 조금 떨어진 곳이어도 된다
        assertEquals(CONSUME, t.onTouch(MOVE, 260, 141f, 121f))
        assertEquals(CONSUME, t.onTouch(UP, 320, 141f, 121f))
        assertEquals(PASS, t.onTouch(DOWN, 400, 100f, 100f))       // 끝났으면 다음은 새로 시작
    }

    @Test fun `세 번 연타는 한 번만 기록`() {
        val t = d()
        t.onTouch(DOWN, 0, 0f, 0f); t.onTouch(UP, 50, 0f, 0f)
        assertEquals(TRIGGER, t.onTouch(DOWN, 150, 0f, 0f)); t.onTouch(UP, 200, 0f, 0f)
        assertEquals(PASS, t.onTouch(DOWN, 300, 0f, 0f))
    }

    @Test fun `두 탭 사이가 0점35초 넘으면 아님`() {
        val t = d()
        t.onTouch(DOWN, 0, 0f, 0f); t.onTouch(UP, 50, 0f, 0f)
        assertEquals(PASS, t.onTouch(DOWN, 450, 0f, 0f))
    }

    @Test fun `두 손가락 핀치 확대·축소는 탭이 아니다`() {
        val t = d()
        t.onTouch(DOWN, 0, 0f, 0f); t.onTouch(POINTER_DOWN, 20, 50f, 50f); t.onTouch(UP, 100, 0f, 0f)
        assertEquals(PASS, t.onTouch(DOWN, 200, 0f, 0f))
    }

    @Test fun `드래그(지도 이동)·길게 누르기는 탭이 아니다`() {
        val t = d()
        t.onTouch(DOWN, 0, 0f, 0f); t.onTouch(MOVE, 30, 80f, 0f); t.onTouch(UP, 60, 80f, 0f)
        assertEquals(PASS, t.onTouch(DOWN, 150, 80f, 0f))
        t.onTouch(UP, 200, 80f, 0f)
        val t2 = d()
        t2.onTouch(DOWN, 0, 0f, 0f); t2.onTouch(UP, 600, 0f, 0f)   // 0.6초 누름
        assertEquals(PASS, t2.onTouch(DOWN, 700, 0f, 0f))
    }

    @Test fun `취소된 터치 뒤에는 이어지지 않는다`() {
        val t = d()
        t.onTouch(DOWN, 0, 0f, 0f); t.onTouch(UP, 50, 0f, 0f); t.onTouch(CANCEL, 60, 0f, 0f)
        assertEquals(PASS, t.onTouch(DOWN, 150, 0f, 0f))
    }

    @Test fun `차량 화면 클릭 두 번(0점5초 안)`() {
        assertFalse(DoubleTapDetector.carClick(10_000))
        assertTrue(DoubleTapDetector.carClick(10_300))
        assertFalse(DoubleTapDetector.carClick(10_500))   // 세 번째는 새 시작
        assertFalse(DoubleTapDetector.carClick(11_200))
    }
}
