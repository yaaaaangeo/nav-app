package com.navapp.auto.event

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class VoiceEndDetectorTest {

    private val rnd = Random(7)
    /** 20ms 한 조각 — amp: 소리 크기 (소음은 무작위, 말은 200Hz 사인 + 소음) */
    private fun frame(amp: Double, voice: Boolean, noise: Double = 150.0) = ShortArray(320) { i ->
        val n = (rnd.nextDouble() * 2 - 1) * noise
        val v = if (voice) amp * sin(2 * PI * 200 * i / 16000.0) else 0.0
        (n + v).toInt().coerceIn(-32768, 32767).toShort()
    }

    /** ms 동안 같은 소리를 넣는다. 끝나면 그 결과, 아니면 CONTINUE */
    private fun VoiceEndDetector.run(ms: Int, amp: Double, voice: Boolean, noise: Double = 150.0): VoiceEndDetector.Result {
        repeat(ms / 20) { val r = feed(frame(amp, voice, noise)); if (r != VoiceEndDetector.Result.CONTINUE) return r }
        return VoiceEndDetector.Result.CONTINUE
    }

    @Test fun `말하고 2초 조용하면 끝`() {
        val d = VoiceEndDetector()
        assertEquals(VoiceEndDetector.Result.CONTINUE, d.run(600, 0.0, false))
        assertEquals(VoiceEndDetector.Result.CONTINUE, d.run(2000, 4000.0, true))
        assertEquals(VoiceEndDetector.Result.SPEECH_ENDED, d.run(3000, 0.0, false))
        assertTrue(d.speechStarted)
        assertTrue(d.elapsedMs in 4500..4700)
    }

    /** 2026-12-23 태블릿 실측 녹음(100ms 단위 RMS) — 계속 말하는 중이었다. 끝까지 끊지 않아야 한다 */
    private val TABLET_SPEECH = intArrayOf(361, 442, 162, 305, 518, 418, 400, 662, 604, 135, 580, 233, 312, 263, 775, 414, 481, 415, 297, 206,
        433, 272, 725, 410, 587, 340, 422, 478, 530, 444, 173, 62, 446, 388, 484, 365, 149, 233, 435, 352, 329, 165, 402, 459, 362, 429, 335,
        265, 94, 114, 89, 159, 407, 487, 463, 401, 270, 593, 342, 168, 165, 97, 240, 338, 364, 235, 123, 263, 246, 173, 275, 379, 426, 495,
        457, 430, 327, 340, 270, 148, 69, 128, 266, 492, 251, 389, 410, 230, 113, 257, 463, 136, 64, 191, 468, 315, 248, 184, 260, 458)

    @Test fun `태블릿 실측 — 작은 목소리로 계속 말하는 동안 끊지 않는다`() {
        val d = VoiceEndDetector()
        // 녹음 시작 직후 조용한 0.5초 (실측 조용할 때 30~60)
        repeat(25) { d.feed(ShortArray(320) { i -> (45 * 1.414 * sin(2 * PI * 300 * i / 16000.0)).toInt().toShort() }) }
        var r = VoiceEndDetector.Result.CONTINUE
        for (rms in TABLET_SPEECH) repeat(5) {
            if (r == VoiceEndDetector.Result.CONTINUE)
                r = d.feed(ShortArray(320) { i -> (rms * 1.414 * sin(2 * PI * 200 * i / 16000.0)).toInt().toShort() })
        }
        assertEquals(VoiceEndDetector.Result.CONTINUE, r)
        assertTrue(d.speechStarted)
    }

    @Test fun `말 중간의 짧은 쉼(0점5초)에서는 끝내지 않는다`() {
        val d = VoiceEndDetector()
        d.run(600, 0.0, false); d.run(1000, 4000.0, true)
        assertEquals(VoiceEndDetector.Result.CONTINUE, d.run(500, 0.0, false))
        assertEquals(VoiceEndDetector.Result.CONTINUE, d.run(1000, 4000.0, true))
    }

    @Test fun `6초 동안 말이 없으면 말 없음`() {
        val d = VoiceEndDetector()
        assertEquals(VoiceEndDetector.Result.NO_SPEECH, d.run(8000, 0.0, false))
        assertEquals(6000, d.elapsedMs)
    }

    @Test fun `시끄러운 차 안 소음은 말로 보지 않는다 — 소음의 3배를 넘어야 말`() {
        val d = VoiceEndDetector()
        assertEquals(VoiceEndDetector.Result.NO_SPEECH, d.run(6000, 0.0, false, noise = 2500.0))
    }

    @Test fun `계속 말하면 최대 15초`() {
        val d = VoiceEndDetector()
        d.run(600, 0.0, false)
        assertEquals(VoiceEndDetector.Result.MAX_LENGTH, d.run(20000, 4000.0, true))
        assertEquals(15000, d.elapsedMs)
    }

    @Test fun `WAV 머리글 — 16kHz 모노 16비트, 길이`() {
        val pcm = WavWriter.pcmBytes(shortArrayOf(1, -2, 3))
        val w = WavWriter.wav(pcm)
        assertEquals(44 + 6, w.size)
        val b = ByteBuffer.wrap(w).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(w, 0, 4, Charsets.US_ASCII))
        assertEquals(36 + 6, b.getInt(4))
        assertEquals(16000, b.getInt(24))
        assertEquals(1, b.getShort(22).toInt())
        assertEquals(16, b.getShort(34).toInt())
        assertEquals(6, b.getInt(40))
        assertEquals(-2, b.getShort(46).toInt())
    }
}
