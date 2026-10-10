package com.navapp.auto.car

import com.navapp.auto.data.Bounds
import com.navapp.auto.data.LatLng
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/**
 * 화면 좌표 ↔ 위경도 변환 (북쪽이 위인 평면 근사).
 * 수 km 범위의 도심 경로를 그리는 용도라 평면 근사로 충분하다 (오차는 화면상 1px 미만).
 * Android 클래스를 쓰지 않아 JVM 단위 테스트로 확인한다.
 *
 *   center   : 기준 위경도 — 화면의 anchor 점에 그려진다
 *   anchor   : center 가 놓이는 화면 위치(px). 보통 보이는 영역의 가운데, 현재 위치 따라가기일 때는 아래쪽
 *   metersPerPx : 축척. 작을수록 확대
 */
class MapViewport {
    var center = LatLng(37.5172, 127.0473)
        private set
    var metersPerPx = 4.0
        private set
    var anchorX = 0.0
    var anchorY = 0.0
    var width = 0
    var height = 0

    private val kx get() = M_PER_DEG * cos(Math.toRadians(center.lat))
    private val ky get() = M_PER_DEG

    fun x(p: LatLng): Float = (anchorX + (p.lng - center.lng) * kx / metersPerPx).toFloat()
    fun y(p: LatLng): Float = (anchorY - (p.lat - center.lat) * ky / metersPerPx).toFloat()

    fun toLatLng(px: Double, py: Double) = LatLng(
        lat = center.lat - (py - anchorY) * metersPerPx / ky,
        lng = center.lng + (px - anchorX) * metersPerPx / kx,
    )

    /** 지금 화면 전체가 덮는 위경도 범위 (그릴 도로를 추리는 데 쓴다) */
    fun visibleBounds(): Bounds {
        val a = toLatLng(0.0, 0.0)
        val b = toLatLng(width.toDouble(), height.toDouble())
        return Bounds(min(a.lat, b.lat), min(a.lng, b.lng), max(a.lat, b.lat), max(a.lng, b.lng))
    }

    fun centerOn(p: LatLng) { center = p }

    /** 범위가 화면의 [left,top,right,bottom] 안에 padding 을 두고 들어오도록 맞춘다 */
    fun fit(b: Bounds, left: Int, top: Int, right: Int, bottom: Int, padding: Int) {
        val w = max(1, right - left - 2 * padding)
        val h = max(1, bottom - top - 2 * padding)
        center = LatLng((b.south + b.north) / 2, (b.west + b.east) / 2)
        anchorX = (left + right) / 2.0
        anchorY = (top + bottom) / 2.0
        val widthM = (b.east - b.west) * kx
        val heightM = (b.north - b.south) * ky
        metersPerPx = clamp(max(widthM / w, heightM / h))
    }

    /**
     * 끌기 — SurfaceCallback.onScroll(distanceX, distanceY) 그대로.
     * distance 는 손가락이 움직인 반대 방향(GestureDetector 규약)이므로 기준점을 그만큼 옮기면 지도가 손가락을 따라간다.
     */
    fun scrollBy(distanceX: Double, distanceY: Double) {
        center = LatLng(
            lat = center.lat + distanceY * metersPerPx / ky,
            lng = center.lng + distanceX * metersPerPx / kx,
        )
    }

    /** 확대·축소 — scale > 1 이면 확대. (focusX, focusY) 아래의 지점은 화면에서 움직이지 않는다 */
    fun zoomAt(scale: Double, focusX: Double, focusY: Double) {
        if (scale <= 0 || scale.isNaN()) return
        val focus = toLatLng(focusX, focusY)
        metersPerPx = clamp(metersPerPx / scale)
        center = LatLng(
            lat = focus.lat + (focusY - anchorY) * metersPerPx / ky,
            lng = focus.lng - (focusX - anchorX) * metersPerPx / kx,
        )
    }

    fun setScale(mpp: Double) { metersPerPx = clamp(mpp) }

    companion object {
        const val M_PER_DEG = 111_320.0
        const val MIN_M_PER_PX = 0.3     // 아주 확대 (1px ≈ 30cm)
        const val MAX_M_PER_PX = 200.0   // 아주 축소 (화면 폭 ≈ 수십 km)
        fun clamp(v: Double) = v.coerceIn(MIN_M_PER_PX, MAX_M_PER_PX)
    }
}
