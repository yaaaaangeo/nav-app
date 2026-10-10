package com.navapp.auto.car

import androidx.car.app.SurfaceCallback

/**
 * 차량 화면 지도 — Android Auto 가 넘겨주는 Surface 에 지도·경로·현재 위치를 그린다.
 *  · VWorldCarMap  : MapLibre + 브이월드 배경지도 (인증키가 있을 때)
 *  · MapSurfaceRenderer : 저장소 도로선(hd_roads.json)을 Canvas 로 그리는 대체 지도 (키가 없거나 지도 엔진이 실패할 때)
 */
interface CarMap : SurfaceCallback {
    fun zoomIn()
    fun zoomOut()
    fun followLocation()
    fun showWholeRoute()
    /** 테마(낮·밤) 변경 등으로 다시 그린다 */
    fun render()
}
