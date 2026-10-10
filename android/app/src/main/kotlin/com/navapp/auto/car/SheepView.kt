package com.navapp.auto.car

import android.content.Context
import android.graphics.Canvas
import android.os.SystemClock
import android.view.View

/** 입장 대기 화면을 브이월드 지도 위에 덮는 View — 그림은 SheepScene, 보일 때마다 처음부터 */
class SheepView(context: Context) : View(context) {

    private var startAt = SystemClock.uptimeMillis()

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && changedView === this) {
            startAt = SystemClock.uptimeMillis()
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val elapsed = SystemClock.uptimeMillis() - startAt
        SheepScene.draw(canvas, width, height, resources.displayMetrics.density, elapsed)
        if (elapsed < SheepScene.DONE_MS) postInvalidateDelayed(30)   // 문장이 완성되면 멈춘다
    }
}
