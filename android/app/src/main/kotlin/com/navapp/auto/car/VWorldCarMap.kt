package com.navapp.auto.car

import android.app.Presentation
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.car.app.CarContext
import androidx.car.app.SurfaceContainer
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.navapp.auto.AppState
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.layers.PropertyFactory.iconAllowOverlap
import org.maplibre.android.style.layers.PropertyFactory.iconIgnorePlacement
import org.maplibre.android.style.layers.PropertyFactory.iconImage
import org.maplibre.android.style.layers.PropertyFactory.iconRotate
import org.maplibre.android.style.layers.PropertyFactory.iconRotationAlignment
import org.maplibre.android.style.layers.PropertyFactory.lineCap
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineJoin
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.layers.PropertyFactory.visibility
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import kotlin.math.ln

/**
 * 차량 화면 지도 — MapLibre + 브이월드(국토교통부 공간정보 오픈플랫폼) 배경지도.
 *
 * 그리는 방법: Android Auto 의 Surface 위에 VirtualDisplay 를 만들고, 그 위의 Presentation 에
 * 일반 MapLibre MapView 를 띄운다 (Android for Cars 문서의 'VirtualDisplay + Presentation' 방식,
 * MapLibre 렌더링 방식 비교에서도 가장 빨랐다).
 *
 * 배경: 브이월드 WMTS 타일 — 낮은 Base, 밤(차량이 어두운 테마를 요청)은 midnight.
 * 그 위에: 같은 시나리오의 다른 구간(옅은 파랑 — 안내 중에는 숨김), 다음 구간 미리보기(보라 — 지금 구간 남은 거리 200m 이하부터),
 * 지나온 길(회색), 남은 길(파랑), 출발·도착 점, 현재 위치 화살표.
 * 경로 좌표는 routes.json 고정경로 그대로다.
 *
 * 조작: 차량 화면은 SurfaceCallback 의 끌기(onScroll)·확대/축소(onScale)만 받는다 — 회전 제스처는 라이브러리에 없다.
 * 손으로 조작한 직후 GESTURE_HOLD_MS 동안은 따라가기 카메라가 지도를 옮기지 않고, 손으로 맞춘 배율을 유지한다.
 */
class VWorldCarMap(
    private val carContext: CarContext,
    lifecycle: Lifecycle,
    private val vworldKey: String,
    /** 지도 엔진을 띄우지 못했을 때 — 받은 Surface 를 넘겨 대체 지도로 바꾼다 */
    private val onFailed: (SurfaceContainer) -> Unit,
) : CarMap, DefaultLifecycleObserver {

    private var display: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var mapView: MapView? = null
    private var sheepView: SheepView? = null
    private var map: MapLibreMap? = null
    private var style: Style? = null

    private var visibleArea: Rect? = null
    private var stableArea: Rect? = null
    private var surfaceW = 0
    private var surfaceH = 0
    private var dpi = 160

    /** 현재 위치를 따라간다. 지도를 끌거나 경로 전체를 보면 꺼진다 */
    private var following = false
    private var fitPending = true
    private var lastSelectionKey: String? = null
    private var lastDark: Boolean? = null
    private var lastCameraAt = 0L
    /** 손으로 확대·축소했다 — 따라가는 동안에도 그 배율을 유지한다 (⌖ 버튼·안내 시작 때 다시 맞춘다) */
    private var userZoomed = false
    /** 이 시각까지는 손 조작 중으로 보고 따라가기 카메라를 움직이지 않는다 */
    private var gestureHoldUntil = 0L

    private val stateListener: () -> Unit = { onStateChanged() }

    init { lifecycle.addObserver(this) }

    override fun onCreate(owner: LifecycleOwner) {
        AppState.addListener(stateListener)
        lastSelectionKey = selectionKey()
        following = AppState.selection == null
    }

    override fun onDestroy(owner: LifecycleOwner) {
        AppState.removeListener(stateListener)
        tearDown()
    }

    /* ── Surface ── */

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        val surface = surfaceContainer.surface ?: return
        tearDown()
        surfaceW = surfaceContainer.width; surfaceH = surfaceContainer.height; dpi = surfaceContainer.dpi
        try {
            MapLibre.getInstance(carContext)
            val dm = carContext.getSystemService(DisplayManager::class.java)
            val vd = dm.createVirtualDisplay("navapp-car-map", surfaceW, surfaceH, dpi, surface, 0)
            display = vd
            val p = Presentation(carContext, vd.display)
            presentation = p

            val options = MapLibreMapOptions.createFromAttributes(p.context)
                .textureMode(false)
                .attributionEnabled(false).logoEnabled(false).compassEnabled(false)
            val mv = MapView(p.context, options)
            mapView = mv
            val root = FrameLayout(p.context)
            root.addView(mv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            // 브이월드 이용 조건 — 출처 표시
            root.addView(TextView(p.context).apply {
                text = "배경지도 © 국토교통부 브이월드"; textSize = 10f
                setTextColor(Color.argb(200, 60, 60, 60)); setBackgroundColor(Color.argb(150, 255, 255, 255)); setPadding(8, 2, 8, 2)
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END).apply { bottomMargin = 6; rightMargin = 6 })
            // 입장 대기 화면 (휴대폰에서 입장하기 전까지 지도를 덮는다)
            sheepView = SheepView(p.context).also {
                root.addView(it, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
            p.setContentView(root)
            p.show()

            mv.onCreate(null)
            mv.onStart()
            mv.onResume()
            mv.getMapAsync { m ->
                map = m
                m.uiSettings.setAllGesturesEnabled(false)   // 차량 입력은 SurfaceCallback 으로 받는다
                m.setMinZoomPreference(6.0)
                m.setMaxZoomPreference(19.5)
                val c = AppState.selection?.leg?.route?.coords?.firstOrNull()
                m.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(c?.lat ?: 37.5172, c?.lng ?: 127.0473), 14.0))
                m.setStyle(Style.Builder().fromJson(styleJson())) { s ->
                    style = s
                    addOverlayLayers(s)
                    render()
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "브이월드 지도를 띄우지 못함 — 대체 지도로", e)
            tearDown()
            onFailed(surfaceContainer)
        }
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) = tearDown()

    private fun tearDown() {
        mapView?.let { runCatching { it.onPause(); it.onStop(); it.onDestroy() } }
        mapView = null; map = null; style = null; sheepView = null
        presentation?.let { runCatching { it.dismiss() } }
        presentation = null
        display?.release()
        display = null
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) { this.visibleArea = visibleArea; render() }
    override fun onStableAreaChanged(stableArea: Rect) { this.stableArea = stableArea; render() }

    /* ── 조작 ── */

    /** 차량 화면 지도를 빠르게 두 번 탭 → 📍 기록 (Car API 5 이상 호스트만 클릭을 넘겨준다 — 실차 확인 필요) */
    override fun onClick(x: Float, y: Float) {
        if (com.navapp.auto.event.DoubleTapDetector.carClick(android.os.SystemClock.uptimeMillis()))
            com.navapp.auto.event.EventRecorder.onButton(carContext)
    }

    override fun onScroll(distanceX: Float, distanceY: Float) {
        following = false
        holdForGesture()
        map?.scrollBy(-distanceX, -distanceY, 0)
    }

    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
        val m = map ?: return
        holdForGesture()
        userZoomed = true
        val delta = ln(scaleFactor.toDouble()) / ln(2.0)
        if (focusX >= 0 && focusY >= 0) m.moveCamera(CameraUpdateFactory.zoomBy(delta, android.graphics.Point(focusX.toInt(), focusY.toInt())))
        else m.moveCamera(CameraUpdateFactory.zoomBy(delta))
    }

    override fun zoomIn() { map?.animateCamera(CameraUpdateFactory.zoomIn(), 250) }
    override fun zoomOut() { map?.animateCamera(CameraUpdateFactory.zoomOut(), 250) }

    /** 손 조작 중 — 진행 중인 카메라 이동(따라가기 easeCamera)을 멈추고 잠시 따라가기를 쉰다 */
    private fun holdForGesture() {
        gestureHoldUntil = SystemClock.elapsedRealtime() + GESTURE_HOLD_MS
        runCatching { map?.cancelTransitions() }
    }

    override fun followLocation() {
        following = true
        userZoomed = false
        gestureHoldUntil = 0
        val m = map ?: return
        if (m.cameraPosition.zoom < FOLLOW_ZOOM) m.moveCamera(CameraUpdateFactory.zoomTo(FOLLOW_ZOOM))
        lastCameraAt = 0
        render()
    }

    override fun showWholeRoute() {
        following = false
        fitPending = true
        render()
    }

    private var lastGuidance: Boolean? = null

    /**
     * 차량 화면은 조작하지 않는다 — 보기 방식은 상태에 따라 자동으로 정한다.
     *  · 안내 중: 현재 위치를 따라간다 (자동 구간 전환 때도 계속)
     *  · 안내 전: 휴대폰에서 고른 구간 전체를 보여 준다 (고른 구간이 없으면 현재 위치)
     */
    private fun onStateChanged() {
        val key = selectionKey()
        val guiding = AppState.guidance.active
        if (key != lastSelectionKey || guiding != lastGuidance) {
            // 주행 중 자동 구간 전환이면 보던 방식·배율을 그대로 둔다 — 전환 순간 화면이 경로 전체로 튀지 않게
            val autoAdvance = key != lastSelectionKey && guiding == lastGuidance && AppState.lastChangeAutomatic
            lastSelectionKey = key
            lastGuidance = guiding
            if (!autoAdvance) {
                following = guiding || AppState.viewScenario == null
                if (!following) fitPending = true
                userZoomed = false
                lastCameraAt = 0
            }
        }
        render()
    }

    private fun selectionKey() = (AppState.viewScenario?.key ?: "") + "/" + (AppState.selection?.leg?.leg?.id ?: "") +
        "/" + (AppState.session != null)

    /* ── 그리기 ── */

    override fun render() {
        sheepView?.visibility = if (AppState.session == null) android.view.View.VISIBLE else android.view.View.GONE
        val m = map ?: return
        val s = style ?: return
        if (!s.isFullyLoaded) return

        // 낮·밤 배경
        val dark = carContext.isDarkMode
        if (dark != lastDark) {
            lastDark = dark
            s.getLayer(L_DAY)?.setProperties(visibility(if (dark) Property.NONE else Property.VISIBLE))
            s.getLayer(L_NIGHT)?.setProperties(visibility(if (dark) Property.VISIBLE else Property.NONE))
        }

        updateRoute(s)
        updateMe(s)
        updateCamera(m)
    }

    private fun updateRoute(s: Style) {
        val sel = AppState.selection
        val scen = AppState.viewScenario ?: sel?.scenario
        val other = ArrayList<Feature>()
        // 자유주행 구역 경계
        val sector = scen?.sector.orEmpty()
        s.getSourceAs<GeoJsonSource>(S_SECTOR)?.setGeoJson(
            if (sector.size >= 3) FeatureCollection.fromFeature(Feature.fromGeometry(org.maplibre.geojson.Polygon.fromLngLats(
                listOf((sector + sector.first()).map { Point.fromLngLat(it.lng, it.lat) }))))
            else FeatureCollection.fromFeatures(emptyList()))
        // 다음 구간 미리보기 — 지금 구간 경로를 따라 남은 거리 200m 이하부터 완료될 때까지 (DriveController.previewLeg)
        val next = if (sel != null && sel.scenario.key == scen?.key) AppState.drive.previewLeg else null
        // 고른 시나리오의 구간 전체 (지금 구간은 아래에서 따로 진하게).
        // 안내 중에는 지금 구간과 미리보기만 보여 준다 — 다음 구간은 200m 전부터 나타난다.
        val guiding = AppState.guidance.active && sel != null
        if (scen != null && !guiding) for (lr in scen.legs) {
            val r = lr.route ?: continue
            if (sel != null && lr === sel.leg) continue
            if (lr === next) continue
            other += Feature.fromGeometry(LineString.fromLngLats(r.coords.map { Point.fromLngLat(it.lng, it.lat) }))
        }
        var passed: List<Point> = emptyList()
        var remaining: List<Point> = emptyList()
        val pins = ArrayList<Feature>()
        if (sel != null && sel.scenario.key == scen?.key) {
            val coords = sel.leg.route!!.coords
            val t = AppState.drive.tracker
            if (t != null && t.locked && t.route.coords == coords) {
                val i = t.route.segmentAt(t.progressM)
                val cut = t.route.pointAt(t.progressM)
                passed = coords.subList(0, i + 1).map { Point.fromLngLat(it.lng, it.lat) } + Point.fromLngLat(cut.lng, cut.lat)
                remaining = listOf(Point.fromLngLat(cut.lng, cut.lat)) + coords.subList(i + 1, coords.size).map { Point.fromLngLat(it.lng, it.lat) }
            } else {
                remaining = coords.map { Point.fromLngLat(it.lng, it.lat) }
            }
            pins += Feature.fromGeometry(Point.fromLngLat(coords.first().lng, coords.first().lat)).also { it.addStringProperty("kind", "start") }
            pins += Feature.fromGeometry(Point.fromLngLat(coords.last().lng, coords.last().lat)).also { it.addStringProperty("kind", "end") }
        }
        s.getSourceAs<GeoJsonSource>(S_OTHER)?.setGeoJson(FeatureCollection.fromFeatures(other))
        s.getSourceAs<GeoJsonSource>(S_NEXT)?.setGeoJson(lineOrEmpty(next?.route?.coords.orEmpty().map { Point.fromLngLat(it.lng, it.lat) }))
        s.getSourceAs<GeoJsonSource>(S_PASSED)?.setGeoJson(lineOrEmpty(passed))
        s.getSourceAs<GeoJsonSource>(S_REMAINING)?.setGeoJson(lineOrEmpty(remaining))
        s.getSourceAs<GeoJsonSource>(S_PINS)?.setGeoJson(FeatureCollection.fromFeatures(pins))
    }

    private fun lineOrEmpty(pts: List<Point>): FeatureCollection =
        if (pts.size >= 2) FeatureCollection.fromFeature(Feature.fromGeometry(LineString.fromLngLats(pts)))
        else FeatureCollection.fromFeatures(emptyList())

    private fun updateMe(s: Style) {
        val loc = AppState.location
        val src = s.getSourceAs<GeoJsonSource>(S_ME) ?: return
        if (loc == null) { src.setGeoJson(FeatureCollection.fromFeatures(emptyList())); return }
        val fresh = ageSec(loc) <= STALE_SEC
        val moving = fresh && loc.hasBearing() && loc.hasSpeed() && loc.speed >= 1.5f
        val f = Feature.fromGeometry(Point.fromLngLat(loc.longitude, loc.latitude))
        f.addStringProperty("icon", if (!fresh) IMG_STALE else if (moving) IMG_ARROW else IMG_DOT)
        f.addNumberProperty("bearing", if (moving) loc.bearing else 0f)
        src.setGeoJson(f)
    }

    private fun updateCamera(m: MapLibreMap) {
        val area = stableArea ?: visibleArea ?: Rect(0, 0, surfaceW, surfaceH)
        val loc = AppState.location
        val sel = AppState.selection
        when {
            following && loc != null -> {
                val now = SystemClock.elapsedRealtime()
                if (now < gestureHoldUntil) return          // 손으로 조작하는 중 — 카메라를 빼앗지 않는다
                if (now - lastCameraAt < 800) return
                lastCameraAt = now
                // 차가 화면 아래쪽(보이는 영역의 62% 높이)에 오도록 위쪽 여백을 준다
                val topPad = (area.top + area.height() * 0.24).coerceAtLeast(0.0)
                val pos = CameraPosition.Builder()
                    .target(LatLng(loc.latitude, loc.longitude))
                    // 손으로 맞춘 배율은 그대로 (예전엔 매 측위마다 16 아래로 못 내려가게 당겨 손 축소와 싸웠다)
                    .zoom(if (userZoomed) m.cameraPosition.zoom else maxOf(m.cameraPosition.zoom, FOLLOW_ZOOM - 1))
                    .bearing(0.0)
                    .padding(area.left.toDouble(), topPad, (surfaceW - area.right).toDouble(), 0.0)
                    .build()
                m.easeCamera(CameraUpdateFactory.newCameraPosition(pos), 900)
            }
            fitPending && (AppState.viewScenario != null || sel != null) -> {
                val scen = AppState.viewScenario ?: sel!!.scenario
                val pts = scen.legs.flatMap { it.route?.coords.orEmpty() } + scen.sector
                val coords = pts.ifEmpty { sel?.leg?.route?.coords.orEmpty() }
                if (coords.size < 2) { fitPending = false; return }
                val b = LatLngBounds.Builder().apply { coords.forEach { include(LatLng(it.lat, it.lng)) } }.build()
                val pad = (32 * dpi / 160f).toInt()
                m.moveCamera(CameraUpdateFactory.newLatLngBounds(b,
                    area.left + pad, area.top + pad, surfaceW - area.right + pad, surfaceH - area.bottom + pad))
                fitPending = false
            }
            fitPending && loc != null -> { following = true; fitPending = false }
        }
    }

    /* ── 스타일 ── */

    private fun styleJson(): String {
        fun tiles(layer: String) = "\"https://api.vworld.kr/req/wmts/1.0.0/$vworldKey/$layer/{z}/{y}/{x}.png\""
        return """
        {
          "version": 8,
          "sources": {
            "$L_DAY":   { "type": "raster", "tiles": [${tiles("Base")}],     "tileSize": 256, "minzoom": 6, "maxzoom": 19 },
            "$L_NIGHT": { "type": "raster", "tiles": [${tiles("midnight")}], "tileSize": 256, "minzoom": 6, "maxzoom": 19 }
          },
          "layers": [
            { "id": "bg", "type": "background", "paint": { "background-color": "#eef0f3" } },
            { "id": "$L_DAY",   "type": "raster", "source": "$L_DAY" },
            { "id": "$L_NIGHT", "type": "raster", "source": "$L_NIGHT", "layout": { "visibility": "none" } }
          ]
        }
        """.trimIndent()
    }

    private fun addOverlayLayers(s: Style) {
        val dp = dpi / 160f
        listOf(S_SECTOR, S_OTHER, S_NEXT, S_PASSED, S_REMAINING, S_PINS, S_ME).forEach { s.addSource(GeoJsonSource(it)) }
        s.addLayer(org.maplibre.android.style.layers.FillLayer("sector-fill", S_SECTOR).withProperties(
            org.maplibre.android.style.layers.PropertyFactory.fillColor(Color.argb(40, 245, 158, 11))))
        s.addLayer(LineLayer("sector-line", S_SECTOR).withProperties(
            lineColor(Color.rgb(245, 158, 11)), lineWidth(3f), lineJoin(Property.LINE_JOIN_ROUND)))
        s.addLayer(LineLayer("other", S_OTHER).withProperties(
            lineColor(Color.argb(170, 59, 130, 246)), lineWidth(5f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)))
        // 다음 구간 — 지금 구간(파랑)과 구분되는 보라, 지금 구간 아래에 깐다 (웹앱 NEXT_ROUTE_COLOR 와 같은 색)
        s.addLayer(LineLayer("next-casing", S_NEXT).withProperties(
            lineColor(Color.WHITE), lineWidth(9f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)))
        s.addLayer(LineLayer("next", S_NEXT).withProperties(
            lineColor(Color.rgb(167, 139, 250)), lineWidth(6f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)))
        s.addLayer(LineLayer("route-casing", S_REMAINING).withProperties(
            lineColor(Color.WHITE), lineWidth(11f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)))
        s.addLayer(LineLayer("passed-casing", S_PASSED).withProperties(
            lineColor(Color.WHITE), lineWidth(11f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)))
        s.addLayer(LineLayer("passed", S_PASSED).withProperties(
            lineColor(Color.rgb(156, 163, 175)), lineWidth(7f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)))
        s.addLayer(LineLayer("remaining", S_REMAINING).withProperties(
            lineColor(Color.rgb(37, 99, 235)), lineWidth(7f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)))
        s.addLayer(CircleLayer("pins", S_PINS).withProperties(
            circleRadius(8f), circleStrokeWidth(3f), circleStrokeColor(Color.WHITE),
            circleColor(Expression.match(Expression.get("kind"), Expression.color(Color.rgb(220, 38, 38)),
                Expression.stop("start", Expression.color(Color.rgb(22, 163, 74)))))))
        s.addImage(IMG_ARROW, arrowBitmap(dp, Color.rgb(234, 88, 12)))
        s.addImage(IMG_DOT, dotBitmap(dp, Color.rgb(234, 88, 12)))
        s.addImage(IMG_STALE, dotBitmap(dp, Color.rgb(148, 163, 184)))
        s.addLayer(SymbolLayer("me", S_ME).withProperties(
            iconImage(Expression.get("icon")), iconRotate(Expression.get("bearing")),
            iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
            iconAllowOverlap(true), iconIgnorePlacement(true)))
    }

    private fun arrowBitmap(dp: Float, color: Int): Bitmap {
        val size = (36 * dp).toInt()
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val cx = size / 2f; val cy = size / 2f; val r = size * 0.42f
        val path = Path().apply {
            moveTo(cx, cy - r); lineTo(cx + r * 0.72f, cy + r * 0.75f); lineTo(cx, cy + r * 0.38f)
            lineTo(cx - r * 0.72f, cy + r * 0.75f); close()
        }
        c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4 * dp; this.color = Color.WHITE; strokeJoin = Paint.Join.ROUND })
        c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
        return b
    }

    private fun dotBitmap(dp: Float, color: Int): Bitmap {
        val size = (24 * dp).toInt()
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawCircle(size / 2f, size / 2f, size * 0.45f, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = Color.WHITE })
        c.drawCircle(size / 2f, size / 2f, size * 0.33f, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
        return b
    }

    private fun ageSec(loc: android.location.Location) =
        (SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos) / 1e9

    companion object {
        private const val TAG = "VWorldCarMap"
        private const val STALE_SEC = 10.0
        private const val FOLLOW_ZOOM = 17.0
        private const val GESTURE_HOLD_MS = 3000L
        private const val L_DAY = "vworld-base"
        private const val L_NIGHT = "vworld-midnight"
        private const val S_SECTOR = "src-sector"
        private const val S_OTHER = "src-other"
        private const val S_NEXT = "src-next"
        private const val S_PASSED = "src-passed"
        private const val S_REMAINING = "src-remaining"
        private const val S_PINS = "src-pins"
        private const val S_ME = "src-me"
        private const val IMG_ARROW = "me-arrow"
        private const val IMG_DOT = "me-dot"
        private const val IMG_STALE = "me-stale"
    }
}
