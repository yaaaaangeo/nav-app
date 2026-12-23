package com.navapp.auto.event

import kotlin.math.max
import kotlin.math.sqrt

/**
 * 녹음을 언제 끝낼지 — 말이 멈추면 끝낸다 (16kHz 모노 PCM16, 20ms 단위로 넣는다).
 *
 *  · 처음 0.5초의 가장 조용한 구간을 차 안 소음 수준으로 잡고, 그보다 충분히 큰 소리를 말로 본다.
 *    (차종·창문·에어컨마다 소음이 달라 고정값 하나로는 맞지 않는다)
 *  · 말이 0.15초 넘게 이어지면 '말 시작'. 그 뒤 2초 조용하면 끝 (SPEECH_ENDED).
 *  · 6초가 지나도 말이 없으면 끝 (NO_SPEECH) · 최대 15초 (MAX_LENGTH).
 *
 * 2026-12-23 태블릿(TB305FU) 실측: 말소리 RMS 300~800, 음절 사이 100~170, 조용할 때 30~60.
 *   처음 기준(최소 400, 끝 1.5초)은 말하는 도중을 조용하다고 봐서 끊었다 → 최소 120, 끝 2초로 낮췄다.
 */
class VoiceEndDetector(
    private val maxMs: Int = 15_000,
    private val noSpeechMs: Int = 6_000,
    private val trailingSilenceMs: Int = 2_000,
    private val minSpeechMs: Int = 150,
    private val calibrationMs: Int = 500,
) {
    enum class Result { CONTINUE, SPEECH_ENDED, NO_SPEECH, MAX_LENGTH }

    var elapsedMs = 0; private set
    var speechStarted = false; private set
    /** 말로 판단한 소리의 총 길이 */
    var speechMs = 0; private set

    private var floor = Double.MAX_VALUE
    private var speechRun = 0
    private var silenceRun = 0

    /** samples: 이번에 읽은 소리 (count 개). 끝낼 때가 되면 CONTINUE 가 아닌 값 */
    fun feed(samples: ShortArray, count: Int = samples.size): Result {
        if (count <= 0) return Result.CONTINUE
        val ms = count * 1000 / SAMPLE_RATE
        elapsedMs += ms
        val level = rms(samples, count)
        if (elapsedMs <= calibrationMs) floor = minOf(floor, level)
        val loud = level >= threshold()

        if (loud) { speechRun += ms; silenceRun = 0; speechMs += ms } else { silenceRun += ms; speechRun = 0 }
        if (!speechStarted && speechRun >= minSpeechMs) speechStarted = true

        return when {
            speechStarted && silenceRun >= trailingSilenceMs -> Result.SPEECH_ENDED
            elapsedMs >= maxMs -> if (speechStarted) Result.MAX_LENGTH else Result.NO_SPEECH
            !speechStarted && elapsedMs >= noSpeechMs -> Result.NO_SPEECH
            else -> Result.CONTINUE
        }
    }

    /** 말로 보는 소리 크기 — 소음의 3배, 그리고 아주 조용한 차에서도 숨소리를 말로 보지 않게 최소값 */
    private fun threshold(): Double = max((if (floor == Double.MAX_VALUE) 0.0 else floor) * 3.0, MIN_SPEECH_RMS)

    companion object {
        const val SAMPLE_RATE = 16_000
        /** 16비트 PCM 기준 (최대 32767) */
        const val MIN_SPEECH_RMS = 120.0

        fun rms(s: ShortArray, count: Int): Double {
            var sum = 0.0
            for (i in 0 until count) { val v = s[i].toDouble(); sum += v * v }
            return sqrt(sum / count)
        }
    }
}
