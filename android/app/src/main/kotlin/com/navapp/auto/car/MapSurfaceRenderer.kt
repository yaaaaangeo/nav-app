package com.navapp.auto.car

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.location.Location
import android.os.SystemClock
import android.util.Log
import androidx.car.app.CarContext
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.navapp.auto.AppState
import com.navapp.auto.data.LatLng
import com.navapp.auto.nav.DriveController
import com.navapp.auto.nav.TrackStatus
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 차량 화면의 지도 — Android Auto 가 넘겨주는 Surface 에 Canvas 로 직접 그린다.
 *
 * 외부 지도 SDK·타일은 쓰지 않는다. 배경은 저장소의 hd_roads.json(표준노드링크) 도로선이고,
 * 그 위에 고정경로(routes.json fixedRoutes 좌표 그대로)와 휴대폰 GPS 현재 위치를 그린다.
 * 지도 방향은 북쪽이 위다. 경로 탐색·회전 안내는 하지 않는다.
 */
class MapSurfaceRenderer(
    private val carContext: CarContext,
    lifecycle: Lifecycle,
) : CarMap, DefaultLifecycleObserver {

    private var container: SurfaceContainer? = null
    private var visibleArea: Rect? = null
    private var stableArea: Rect? = null
    private val viewport = MapViewport()

    /** 현재 위치를 따라간다. 지도를 끌거나 경로 전체를 보면 꺼진다 */
    var following = false
        private set
    private var fitPending = true
    private var lastSelectionKey: String? = null

    private val stateListener: () -> Unit = { onStateChanged() }

    init { lifecycle.addObserver(this) }

    override fun onCreate(owner: LifecycleOwner) {
        AppState.addListener(stateListener)
        // 생성 시점의 선택을 기억해 둔다 — 선택이 바뀔 때만 경로 전체 보기로 돌아간다
        lastSelectionKey = selectionKey()
        following = AppState.selection == null
    }

    override fun onDestroy(owner: LifecycleOwner) {
        handler.removeCallbacks(sheepTick)
        AppState.removeListener(stateListener)
    }

    /* ── SurfaceCallback ── */

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        container = surfaceContainer
        viewport.width = surfaceContainer.width
        viewport.height = surfaceContainer.height
        render()
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        container = null
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        this.visibleArea = visibleArea
        render()
    }

    override fun onStableAreaChanged(stableArea: Rect) {
        this.stableArea = stableArea
        render()
    }

    /** 차량 화면 지도를 빠르게 두 번 탭 → 📍 기록 (Car API 5 이상 호스트만 클릭을 넘겨준다 — 실차 확인 필요) */
    override fun onClick(x: Float, y: Float) {
        if (com.navapp.auto.event.DoubleTapDetector.carClick(android.os.SystemClock.uptimeMillis()))
            com.navapp.auto.event.EventRecorder.onButton(carContext)
    }

    override fun onScroll(distanceX: Float, distanceY: Float) {
        following = false
        viewport.scrollBy(distanceX.toDouble(), distanceY.toDouble())
        render()
    }

    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
        // 포커스가 -1 이면 호스트가 지점 없이 확대·축소를 보낸 것 — 화면 기준점에서 확대한다
        val fx = if (focusX < 0) viewport.anchorX else focusX.toDouble()
        val fy = if (focusY < 0) viewport.anchorY else focusY.toDouble()
        viewport.zoomAt(scaleFactor.toDouble(), fx, fy)
        render()
    }

    /* ── 화면 조작 (지도 버튼) ── */

    override fun zoomIn() { viewport.zoomAt(1.6, viewport.anchorX, viewport.anchorY); render() }
    override fun zoomOut() { viewport.zoomAt(1 / 1.6, viewport.anchorX, viewport.anchorY); render() }

    override fun followLocation() {
        following = true
        if (viewport.metersPerPx > FOLLOW_M_PER_PX) viewport.setScale(FOLLOW_M_PER_PX)
        render()
    }

    override fun showWholeRoute() {
        following = false
        fitPending = true
        render()
    }

    private var lastGuidance: Boolean? = null

    /** 보기 방식은 자동 — 안내 중이면 현재 위치를 따라가고, 아니면 휴대폰에서 고른 구간 전체 */
    private fun onStateChanged() {
        val key = selectionKey()
        val guiding = AppState.guidance.active
        if (key != lastSelectionKey || guiding != lastGuidance) {
            // 주행 중 자동 구간 전환이면 보던 방식·배율을 그대로 둔다 — 전환 순간 화면이 경로 전체로 튀지 않게
            val autoAdvance = key != lastSelectionKey && guiding == lastGuidance && AppState.lastChangeAutomatic
            lastSelectionKey = key
            lastGuidance = guiding
            if (!autoAdvance) {
                following = guiding || key == null
                if (!following) fitPending = true
            }
        }
        render()
    }

    private fun selectionKey() = AppState.selection?.let { it.scenario.key + "/" + it.leg.leg.id }

    /* ── 그리기 ── */

    override fun render() {
        val c = container ?: return
        val surface = c.surface ?: return
        if (!surface.isValid) return
        val canvas = try {
            surface.lockHardwareCanvas()
        } catch (e: Exception) {
            Log.w(TAG, "lockHardwareCanvas 실패", e)
            return
        }
        try {
            draw(canvas, c.dpi)
        } finally {
            surface.unlockCanvasAndPost(canvas)
        }
    }

    private fun area(): Rect = visibleArea ?: stableArea ?: Rect(0, 0, viewport.width, viewport.height)

    /* ── 입장 대기 화면 (🐑 안전 운전 하세요!) — 휴대폰에서 입장하기 전 ── */
    private var sheepStartAt: Long? = null
    private val sheepTick = Runnable { render() }
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    private fun drawSheep(canvas: Canvas, dp: Float) {
        val start = sheepStartAt ?: SystemClock.uptimeMillis().also { sheepStartAt = it }
        val elapsed = SystemClock.uptimeMillis() - start
        SheepScene.draw(canvas, viewport.width, viewport.height, dp, elapsed)
        handler.removeCallbacks(sheepTick)
        if (elapsed < SheepScene.DONE_MS) handler.postDelayed(sheepTick, 30)   // 문장이 완성되면 멈춘다
    }

    private fun draw(canvas: Canvas, dpi: Int) {
        val dp = dpi / 160f
        if (AppState.session == null) { drawSheep(canvas, dp); return }
        sheepStartAt = null   // 다음에 입장 대기 화면이 나오면 처음부터
        handler.removeCallbacks(sheepTick)
        val dark = carContext.isDarkMode
        val pal = if (dark) DARK else LIGHT
        val area = area()
        val selection = AppState.selection
        val location = AppState.location
        val fresh = location != null && ageSec(location) <= STALE_SEC

        // 보는 위치 정하기
        when {
            following && location != null -> {
                viewport.anchorX = area.exactCenterX().toDouble()
                viewport.anchorY = area.top + area.height() * 0.62
                viewport.centerOn(LatLng(location.latitude, location.longitude))
            }
            fitPending && selection != null -> {
                val fitArea = stableArea ?: area
                viewport.fit(selection.leg.route!!.bounds, fitArea.left, fitArea.top, fitArea.right, fitArea.bottom,
                    (32 * dp).roundToInt())
                fitPending = false
            }
            fitPending && location != null -> {
                following = true
                fitPending = false
                return draw(canvas, dpi)
            }
        }

        canvas.drawColor(pal.background)
        drawRoads(canvas, pal, dp)
        if (selection != null) drawSelection(canvas, pal, dp, selection)
        if (location != null) drawLocation(canvas, pal, dp, location, fresh)
        drawOverlay(canvas, pal, dp, selection, location, fresh)
    }

    private val roadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFakeBoldText = true }
    private val path = Path()

    private fun drawRoads(canvas: Canvas, pal: Palette, dp: Float) {
        // 너무 축소하면 도로선이 뭉쳐 경로를 가린다 — 배경 도로는 그리지 않는다
        if (viewport.metersPerPx > ROADS_MAX_M_PER_PX) return
        roadPaint.color = pal.road
        val view = viewport.visibleBounds()
        for (road in AppState.roads.visible(view)) {
            roadPaint.strokeWidth = (1.2f + 0.6f * road.lanes.coerceIn(1, 5)) * dp
            tracePath(road.coords)
            canvas.drawPath(path, roadPaint)
        }
    }

    private fun drawSelection(canvas: Canvas, pal: Palette, dp: Float, sel: AppState.Selection) {
        val next = AppState.drive.previewLeg
        // 같은 시나리오의 다른 구간은 옅게 — 전체 수집 경로 안에서 지금 구간의 위치를 보여 준다.
        // 안내 중에는 지금 구간과 다음 구간 미리보기(200m 전부터)만 보여 준다.
        if (!AppState.guidance.active) {
            linePaint.color = pal.otherLeg
            linePaint.strokeWidth = 3 * dp
            for (other in sel.scenario.legs) {
                val r = other.route ?: continue
                if (other === sel.leg || other === next) continue
                tracePath(r.coords)
                canvas.drawPath(path, linePaint)
            }
        }
        // 다음 구간 미리보기 — 지금 구간 아래에 보라로 (웹앱과 같은 색)
        next?.route?.coords?.let { nc ->
            linePaint.color = pal.routeCasing
            linePaint.strokeWidth = 8.5f * dp
            tracePath(nc)
            canvas.drawPath(path, linePaint)
            linePaint.color = pal.next
            linePaint.strokeWidth = 5.5f * dp
            tracePath(nc)
            canvas.drawPath(path, linePaint)
        }
        val coords = sel.leg.route!!.coords
        // 지나온 길(회색)과 남은 길(파랑)을 진행 위치에서 나눈다 — 웹앱과 같은 표시
        val t = AppState.drive.tracker
        val (passed, remaining) = if (t != null && t.locked && t.route.coords == coords) {
            val i = t.route.segmentAt(t.progressM)
            val cut = t.route.pointAt(t.progressM)
            (coords.subList(0, i + 1) + cut) to (listOf(cut) + coords.subList(i + 1, coords.size))
        } else emptyList<LatLng>() to coords
        linePaint.strokeWidth = 10 * dp
        linePaint.color = pal.routeCasing
        tracePath(coords)
        canvas.drawPath(path, linePaint)
        if (passed.size >= 2) {
            linePaint.color = pal.passed
            linePaint.strokeWidth = 6.5f * dp
            tracePath(passed)
            canvas.drawPath(path, linePaint)
        }
        linePaint.color = pal.route
        linePaint.strokeWidth = 6.5f * dp
        tracePath(remaining)
        canvas.drawPath(path, linePaint)
        drawChevrons(canvas, pal, dp, remaining)
        drawPin(canvas, pal, dp, coords.first(), pal.start, "출발")
        drawPin(canvas, pal, dp, coords.last(), pal.end, "도착")
    }

    /** 경로 진행 방향 표시 — 화면 길이로 일정한 간격마다 작은 꺾쇠 */
    private fun drawChevrons(canvas: Canvas, pal: Palette, dp: Float, coords: List<LatLng>) {
        val gap = 90 * dp
        val size = 4.5f * dp
        linePaint.color = pal.chevron
        linePaint.strokeWidth = 2 * dp
        var carry = gap / 2
        for (i in 1 until coords.size) {
            val x0 = viewport.x(coords[i - 1]); val y0 = viewport.y(coords[i - 1])
            val x1 = viewport.x(coords[i]); val y1 = viewport.y(coords[i])
            val len = hypot(x1 - x0, y1 - y0)
            if (len <= 0f) continue
            val ux = (x1 - x0) / len; val uy = (y1 - y0) / len
            var t = carry
            while (t < len) {
                val cx = x0 + ux * t; val cy = y0 + uy * t
                if (cx in 0f..viewport.width.toFloat() && cy in 0f..viewport.height.toFloat()) {
                    canvas.drawLine(cx - ux * size - uy * size, cy - uy * size + ux * size, cx, cy, linePaint)
                    canvas.drawLine(cx - ux * size + uy * size, cy - uy * size - ux * size, cx, cy, linePaint)
                }
                t += gap
            }
            carry = t - len
        }
    }

    private fun drawPin(canvas: Canvas, pal: Palette, dp: Float, p: LatLng, color: Int, label: String) {
        val x = viewport.x(p); val y = viewport.y(p)
        fillPaint.color = pal.routeCasing
        canvas.drawCircle(x, y, 9 * dp, fillPaint)
        fillPaint.color = color
        canvas.drawCircle(x, y, 7 * dp, fillPaint)
        textPaint.textSize = 13 * dp
        textPaint.color = pal.text
        textPaint.setShadowLayer(3 * dp, 0f, 0f, pal.background)
        canvas.drawText(label, x + 11 * dp, y - 8 * dp, textPaint)
        textPaint.clearShadowLayer()
    }

    private fun drawLocation(canvas: Canvas, pal: Palette, dp: Float, loc: Location, fresh: Boolean) {
        val p = LatLng(loc.latitude, loc.longitude)
        val x = viewport.x(p); val y = viewport.y(p)
        val color = if (fresh) pal.me else pal.stale
        if (fresh && loc.hasAccuracy()) {
            fillPaint.color = Color.argb(40, Color.red(color), Color.green(color), Color.blue(color))
            canvas.drawCircle(x, y, (loc.accuracy / viewport.metersPerPx).toFloat().coerceAtMost(4000f), fillPaint)
        }
        val moving = fresh && loc.hasBearing() && loc.hasSpeed() && loc.speed >= HEADING_MIN_SPEED_MS
        if (moving) {
            // 진행 방향 화살표 (북쪽이 위인 지도라 bearing 만큼 돌린다)
            canvas.save()
            canvas.rotate(loc.bearing, x, y)
            path.reset()
            path.moveTo(x, y - 14 * dp)
            path.lineTo(x + 10 * dp, y + 10 * dp)
            path.lineTo(x, y + 5 * dp)
            path.lineTo(x - 10 * dp, y + 10 * dp)
            path.close()
            linePaint.color = pal.routeCasing
            linePaint.strokeWidth = 3 * dp
            canvas.drawPath(path, linePaint)
            fillPaint.color = color
            canvas.drawPath(path, fillPaint)
            canvas.restore()
        } else {
            fillPaint.color = pal.routeCasing
            canvas.drawCircle(x, y, 10 * dp, fillPaint)
            fillPaint.color = color
            canvas.drawCircle(x, y, 7.5f * dp, fillPaint)
        }
    }

    private fun drawOverlay(
        canvas: Canvas, pal: Palette, dp: Float, sel: AppState.Selection?, loc: Location?, fresh: Boolean,
    ) {
        val a = stableArea ?: area()
        textPaint.color = pal.subText
        textPaint.textSize = 11 * dp

        // 축척 막대 (보이는 영역 왼쪽 아래)
        val targetPx = 90 * dp
        val meters = niceMeters(targetPx * viewport.metersPerPx)
        val barPx = (meters / viewport.metersPerPx).toFloat()
        val bx = a.left + 16 * dp
        val by = a.bottom - 16 * dp
        linePaint.color = pal.subText
        linePaint.strokeWidth = 2 * dp
        canvas.drawLine(bx, by, bx + barPx, by, linePaint)
        canvas.drawLine(bx, by - 5 * dp, bx, by, linePaint)
        canvas.drawLine(bx + barPx, by - 5 * dp, bx + barPx, by, linePaint)
        canvas.drawText(if (meters >= 1000) "${(meters / 1000).toInt()} km" else "${meters.toInt()} m",
            bx, by - 8 * dp, textPaint)
        canvas.drawText("N↑ 북쪽 위 · 배경 도로: 표준노드링크(HD맵)", bx, by + 13 * dp, textPaint)

        // 상태 문구는 차량 화면에 띄우지 않는다 — 휴대폰 화면에서 본다
    }

    private fun tracePath(coords: List<LatLng>) {
        path.reset()
        coords.forEachIndexed { i, p ->
            val x = viewport.x(p); val y = viewport.y(p)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
    }

    private fun ageSec(loc: Location) =
        (SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos) / 1e9

    private class Palette(
        val background: Int, val road: Int, val route: Int, val routeCasing: Int, val otherLeg: Int, val next: Int, val passed: Int,
        val chevron: Int, val start: Int, val end: Int, val me: Int, val stale: Int,
        val text: Int, val subText: Int, val banner: Int,
    )

    companion object {
        private const val TAG = "MapSurfaceRenderer"
        const val STALE_SEC = 10.0
        private const val HEADING_MIN_SPEED_MS = 1.5f
        private const val FOLLOW_M_PER_PX = 1.5
        private const val ROADS_MAX_M_PER_PX = 30.0

        // 기본은 밝은 색, 차량이 어두운 테마를 요청하면 어두운 색 (Android for Cars 지도 그리기 요구 사항)
        private val LIGHT = Palette(
            background = Color.rgb(238, 240, 243), road = Color.rgb(204, 210, 219),
            route = Color.rgb(37, 99, 235), routeCasing = Color.WHITE, otherLeg = Color.argb(110, 59, 130, 246),
            next = Color.rgb(167, 139, 250),
            passed = Color.rgb(156, 163, 175),
            chevron = Color.WHITE, start = Color.rgb(22, 163, 74), end = Color.rgb(220, 38, 38),
            me = Color.rgb(234, 88, 12), stale = Color.rgb(148, 163, 184),
            text = Color.rgb(17, 24, 39), subText = Color.rgb(75, 85, 99), banner = Color.argb(230, 255, 255, 255),
        )
        private val DARK = Palette(
            background = Color.rgb(18, 21, 28), road = Color.rgb(48, 55, 68),
            route = Color.rgb(96, 165, 250), routeCasing = Color.rgb(11, 14, 20), otherLeg = Color.argb(110, 96, 165, 250),
            next = Color.rgb(196, 181, 253),
            passed = Color.rgb(75, 85, 99),
            chevron = Color.rgb(11, 14, 20), start = Color.rgb(74, 222, 128), end = Color.rgb(248, 113, 113),
            me = Color.rgb(251, 146, 60), stale = Color.rgb(100, 116, 139),
            text = Color.rgb(243, 244, 246), subText = Color.rgb(156, 163, 175), banner = Color.argb(230, 30, 34, 44),
        )

        /** 1·2·5 × 10^n 중 m 이하에서 가장 큰 값 */
        fun niceMeters(m: Double): Double {
            if (m <= 0) return 1.0
            val p = 10.0.pow(kotlin.math.floor(kotlin.math.log10(m)))
            return listOf(5.0, 2.0, 1.0).map { it * p }.first { it <= m }.let { max(it, 1.0) }
        }
    }
}
