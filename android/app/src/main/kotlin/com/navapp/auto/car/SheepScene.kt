package com.navapp.auto.car

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.min
import kotlin.math.sin

/**
 * 입장 대기 화면 (이스터에그) — 휴대폰에서 입장하기 전까지 차량 화면에 띄운다.
 * 검은 화면에 🐑 가 한 마리씩 나타나며 말풍선으로 한 글자씩 말한다: 안 전 · 운 전 · 하 세 요 !
 * 문장이 완성되면 더 움직이지 않고 그대로 기다린다.
 * SheepView(브이월드 지도)와 MapSurfaceRenderer(대체 지도)가 같이 쓴다.
 */
object SheepScene {
    private val CHARS = listOf("안", "전", "운", "전", "하", "세", "요", "!")
    /** 이 글자 뒤에서 낱말이 끝난다 — 조금 더 띄운다 ("안전 운전 하세요!") */
    private val WORD_END = setOf(1, 3)
    private const val START_MS = 500L
    private const val STEP_MS = 650L
    private const val POP_MS = 320L

    /** 모든 양이 다 나와 움직임이 끝나는 시각 (그 뒤로는 다시 그릴 필요가 없다) */
    val DONE_MS: Long = START_MS + STEP_MS * (CHARS.size - 1) + POP_MS

    private val sheepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; color = Color.rgb(17, 24, 39); isFakeBoldText = true
    }

    fun draw(canvas: Canvas, width: Int, height: Int, density: Float, elapsedMs: Long) {
        canvas.drawColor(Color.BLACK)
        if (width <= 0 || height <= 0) return
        val gaps = WORD_END.size * 0.6f                       // 낱말 사이 여백 (양 한 칸의 60%)
        val slot = width * 0.86f / (CHARS.size + gaps)
        val size = min(slot * 0.9f, height * 0.26f)
        var x = width * 0.07f + slot / 2
        val baseY = height * 0.66f
        CHARS.forEachIndexed { i, ch ->
            val t = ((elapsedMs - START_MS - i * STEP_MS) / POP_MS.toFloat()).coerceIn(0f, 1f)
            if (t > 0f) {
                // 톡 튀어나오듯 (살짝 커졌다가 제자리)
                val pop = if (t < 1f) (t + 0.18f * sin(t * Math.PI).toFloat()) else 1f
                sheepPaint.textSize = size * pop
                sheepPaint.alpha = (255 * t).toInt()
                canvas.drawText("🐑", x, baseY, sheepPaint)

                // 말풍선 + 글자
                val bw = size * 0.78f
                val bh = size * 0.62f
                val by = baseY - size * 1.02f - bh
                bubblePaint.alpha = (255 * t).toInt()
                val r = RectF(x - bw / 2, by, x + bw / 2, by + bh)
                canvas.drawRoundRect(r, bh * 0.35f, bh * 0.35f, bubblePaint)
                val tail = android.graphics.Path().apply {
                    moveTo(x - bw * 0.12f, by + bh - 1); lineTo(x + bw * 0.12f, by + bh - 1); lineTo(x, by + bh + bh * 0.28f); close()
                }
                canvas.drawPath(tail, bubblePaint)
                textPaint.textSize = bh * 0.62f
                textPaint.alpha = (255 * t).toInt()
                canvas.drawText(ch, x, by + bh * 0.72f, textPaint)
            }
            x += slot + (if (i in WORD_END) slot * 0.6f else 0f)
        }
    }
}
