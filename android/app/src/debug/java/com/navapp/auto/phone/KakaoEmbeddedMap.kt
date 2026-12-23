package com.navapp.auto.phone

import android.app.Activity
import android.content.Context
import android.location.Location
import android.location.LocationManager
import com.navapp.auto.AppState
import com.kakaomobility.knsdk.guidance.knguidance.KNGuidance
import com.kakaomobility.knsdk.guidance.knguidance.KNGuideState
import com.kakaomobility.knsdk.guidance.knguidance.KNGuidance_CitsGuideDelegate
import com.kakaomobility.knsdk.guidance.knguidance.KNGuidance_GuideStateDelegate
import com.kakaomobility.knsdk.guidance.knguidance.KNGuidance_LocationGuideDelegate
import com.kakaomobility.knsdk.guidance.knguidance.KNGuidance_RouteGuideDelegate
import com.kakaomobility.knsdk.guidance.knguidance.KNGuidance_SafetyGuideDelegate
import com.kakaomobility.knsdk.guidance.knguidance.KNGuidance_VoiceGuideDelegate
import com.kakaomobility.knsdk.guidance.knguidance.routeguide.KNGuide_Route
import com.kakaomobility.knsdk.trip.kntrip.KNTrip
import com.kakaomobility.knsdk.ui.view.KNNaviView
import com.kakaomobility.knsdk.ui.view.KNNaviView_GuideStateDelegate
import android.graphics.Color
import android.view.MotionEvent
import android.os.SystemClock
import android.opengl.GLSurfaceView
import kotlin.math.abs
import android.widget.FrameLayout
import android.widget.Toast
import com.kakaomobility.knsdk.KNSDK
import com.kakaomobility.knsdk.KNRoutePriority
import com.kakaomobility.knsdk.common.objects.KNPOI
import com.kakaomobility.knsdk.trip.kntrip.knroute.KNRoute
import org.json.JSONObject
import org.json.JSONArray
import com.kakaomobility.knsdk.common.util.FloatPoint
import com.kakaomobility.knsdk.map.knmapview.KNMapView
import com.kakaomobility.knsdk.map.knmaprenderer.objects.KNMapCameraUpdate
import com.kakaomobility.knsdk.map.uicustomsupport.renewal.theme.base.KNMapTheme

/** Debug build: native Kakao map placed beneath the transparent map area of the web UI. */
class KakaoEmbeddedMap(private val activity: Activity) : FrameLayout(activity) {
    private companion object {
        const val PREV_OVERLAY_MS = 20_000L         // 구간 전환 뒤 끝난 구간 선을 남겨 두는 기본 시간
        const val PREV_OVERLAY_EXTEND_MS = 15_000L  // 그 사이 경로 이탈·재탐색이 있으면 더 둔다
        const val PREV_OVERLAY_MAX_MS = 60_000L     // 아무리 길어도 이만큼 뒤에는 지운다
        const val HANDOFF_GRACE_MS = 5_000L         // 목적지를 바꾼 직후 늦게 오는 '안내 종료'는 무시한다
    }
    private var map: KNMapView? = null
    private var ready = false
    private var lat = 37.5665
    private var lon = 126.9780
    private var displayedLat = Double.NaN
    private var displayedLon = Double.NaN
    private var follow = true
    private var lastInteractionAt = 0L
    private var pendingPreview: String? = null
    private var previewGeneration = 0L
    private val renderTick = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            if (guiding) { postDelayed(this, 1000L); return }   // 안내 중에는 일반 지도를 그리지 않는다 (안내 화면이 따로 그린다)
            map?.requestRender()
            val active = SystemClock.uptimeMillis() - lastInteractionAt < 2000L
            postDelayed(this, if (active) 16L else 200L)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        removeCallbacks(renderTick)
        post(renderTick)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(renderTick)
        // 화면이 사라지면 안내만 멈춘다 — 주행 기록은 열어 두어 같은 구간을 다시 시작하면 이어진다
        guideGeneration++
        if (guiding) endGuide("guide_view_detached", stopRecording = false, notifyWeb = false)
        super.onDetachedFromWindow()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (guiding) return super.dispatchTouchEvent(event)
        lastInteractionAt = SystemClock.uptimeMillis()
        map?.requestRender()
        if (event.actionMasked == MotionEvent.ACTION_MOVE || event.pointerCount > 1) follow = false
        return super.dispatchTouchEvent(event)
    }

    /** 웹 화면 테마(🌓)를 따라 지도·길안내를 낮/밤으로 */
    private var dark = false
    fun setDark(on: Boolean) {
        dark = on
        map?.let { view ->
            runCatching { view.mapTheme = if (on) KNMapTheme.driveNight() else KNMapTheme.driveDay() }
            view.requestRender()
        }
        naviView?.let { nv -> runCatching { nv.useDarkMode = on } }
    }

    fun resumeFollow() {
        follow = true
        displayedLat = Double.NaN
        moveTo(lat, lon)
    }

    init {
        setBackgroundColor(Color.rgb(15, 19, 30))
        post { seedHere() }   // 생성이 끝난 뒤 — 아래에 선언된 ownFix·quickFix 초기값이 덮어쓰지 않게
        val key = activity.getSharedPreferences("kakao_sdk_auth", Activity.MODE_PRIVATE).getString("native_key", null)
        if (key.isNullOrBlank()) {
            Toast.makeText(activity, "\uce74\uce74\uc624 \uc548\ub0b4\uc5d0\uc11c \uba3c\uc800 SDK \uc778\uc99d\ud558\uc138\uc694.", Toast.LENGTH_LONG).show()
        } else {
            val onInitialized: (com.kakaomobility.knsdk.common.objects.KNError?) -> Unit = { error ->
                    activity.runOnUiThread {
                        if (error != null) {
                            Toast.makeText(activity, "\uce74\uce74\uc624 \uc778\uc99d \uc2e4\ud328: ${error.code}", Toast.LENGTH_LONG).show()
                        } else {
                            KakaoSdkSession.initializedKey = key
                            try {
                                val view = KNMapView(activity)
                                map = view
                                KNSDK.bindingMapView(view, if (dark) KNMapTheme.driveNight() else KNMapTheme.driveDay()) { mapError ->
                                    activity.runOnUiThread {
                                        if (mapError != null) {
                                            Toast.makeText(activity, "\uc9c0\ub3c4 \ucd08\uae30\ud654 \uc2e4\ud328: ${mapError.code}", Toast.LENGTH_LONG).show()
                                        } else { ready = true; moveTo(lat, lon); pendingPreview?.let { requestPreview(it) } }
                                    }
                                }
                                view.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                                addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                            } catch (error: Exception) {
                                Toast.makeText(activity, "\uc9c0\ub3c4 \uc0dd\uc131 \uc2e4\ud328", Toast.LENGTH_LONG).show()
                            }
                        }
                    }
            }
            try {
                if (KakaoSdkSession.isReady(key)) onInitialized(null)
                else {
                    KNSDK.install(activity.application, "${activity.filesDir}/kakao-sdk")
                    KNSDK.initializeWithAppKey(key, "1.0.0", "nav-app-test") { error -> onInitialized(error) }
                }
            } catch (error: Exception) {
                Toast.makeText(activity, "\uce74\uce74\uc624 SDK \ucd08\uae30\ud654 \uc2e4\ud328", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun clearPreview() {
        pendingPreview = null
        previewGeneration++
        runCatching { map?.javaClass?.getMethod("removeRoutesAll")?.invoke(map); map?.requestRender() }
    }

    /**
     * 추천 수집 계획의 방문 경로 — 카카오로 경로만 계산해 좌표를 돌려준다 (지도에 그리지 않는다, 미리보기와 따로).
     * json: {requestId, start:[lat,lon], end:[lat,lon], waypoints:[[lat,lon]…≤5], priority:"distance"|"recommend"}
     * 결과 → WebActivity.onKakaoRoute({requestId, ok, coordinates, distanceM, durationSec | reason, message})
     */
    fun requestRoute(json: String) {
        val data = try { JSONObject(json) } catch (_: Exception) { return }
        val requestId = data.optString("requestId")
        fun result(value: JSONObject) {
            value.put("requestId", requestId)
            activity.runOnUiThread { (activity as? WebActivity)?.onKakaoRoute(value) }
        }
        if (!ready) { result(JSONObject().put("ok", false).put("reason", "not_ready")); return }
        fun parsePoint(array: JSONArray?): KNPOI? {
            val lat = array?.optDouble(0, Double.NaN) ?: Double.NaN
            val lon = array?.optDouble(1, Double.NaN) ?: Double.NaN
            if (lat !in 33.0..39.5 || lon !in 124.0..132.0) return null
            val p = KNSDK.convertWGS84ToKATEC(lon, lat)
            return KNPOI("", p.x.toInt(), p.y.toInt(), "")
        }
        val start = parsePoint(data.optJSONArray("start"))
        val goal = parsePoint(data.optJSONArray("end"))
        val raw = data.optJSONArray("waypoints") ?: JSONArray()
        if (start == null || goal == null || raw.length() > 5) { result(JSONObject().put("ok", false).put("reason", "invalid_points")); return }
        val vias = mutableListOf<KNPOI>()
        for (i in 0 until raw.length()) {
            val p = parsePoint(raw.optJSONArray(i)) ?: run { result(JSONObject().put("ok", false).put("reason", "invalid_points")); return }
            vias.add(p)
        }
        // 과금 막이 — 경로 만들기·탐색 2건. 한도면 보내지 않는다
        if (!KakaoQuota.tryUse(activity, 2)) {
            result(JSONObject().put("ok", false).put("reason", "quota").put("message", KakaoQuota.BLOCKED_MESSAGE)); return
        }
        val priority = if (data.optString("priority") == "distance") KNRoutePriority.KNRoutePriority_Distance else KNRoutePriority.KNRoutePriority_Recommand
        try {
            KNSDK.makeTripWithStart(start, goal, vias.takeIf { it.isNotEmpty() }) { error, trip ->
                if (error != null || trip == null) { result(JSONObject().put("ok", false).put("reason", "trip_failed")); return@makeTripWithStart }
                trip.routeWithPriority(priority, 0) { routeError, routes ->
                    val route = routes?.firstOrNull()
                    if (routeError != null || route == null) { result(JSONObject().put("ok", false).put("reason", "route_failed")); return@routeWithPriority }
                    try {
                        val coordinates = JSONArray()
                        for (point in route.routePolylineWGS84() ?: emptyList()) {
                            val lon = point["x"]?.toDouble() ?: continue
                            val lat = point["y"]?.toDouble() ?: continue
                            if (lat in 33.0..39.5 && lon in 124.0..132.0) coordinates.put(JSONArray().put(lat).put(lon))
                        }
                        if (coordinates.length() < 2) { result(JSONObject().put("ok", false).put("reason", "empty_route")); return@routeWithPriority }
                        result(JSONObject().put("ok", true).put("coordinates", coordinates)
                            .put("distanceM", route.totalDist).put("durationSec", route.totalTime))
                    } catch (e: Throwable) { result(JSONObject().put("ok", false).put("reason", "read_failed")) }
                }
            }
        } catch (e: Throwable) { result(JSONObject().put("ok", false).put("reason", "request_failed")) }
    }

    fun requestPreview(json: String) {
        pendingPreview = json
        val generation = ++previewGeneration
        if (!ready || guiding) return   // 안내 중이면 끝난 뒤 다시 요청한다
        val data = try { JSONObject(json) } catch (_: Exception) { return }
        val requestId = data.optString("requestId")
        fun result(value: JSONObject) {
            if (generation != previewGeneration) return
            value.put("requestId", requestId)
            (activity as? WebActivity)?.onKakaoPreview(value)
        }
        fun parsePoint(array: JSONArray?): KNPOI? {
            val lat = array?.optDouble(0, Double.NaN) ?: Double.NaN
            val lon = array?.optDouble(1, Double.NaN) ?: Double.NaN
            if (lat !in 33.0..39.5 || lon !in 124.0..132.0) return null
            val p = KNSDK.convertWGS84ToKATEC(lon, lat)
            return KNPOI("", p.x.toInt(), p.y.toInt(), "")
        }
        val start = parsePoint(data.optJSONArray("start"))
        val goal = parsePoint(data.optJSONArray("end"))
        val raw = data.optJSONArray("waypoints") ?: JSONArray()
        if (start == null || goal == null || raw.length() > 5) {
            result(JSONObject().put("ok", false).put("reason", "invalid_points")); return
        }
        val vias = mutableListOf<KNPOI>()
        for (i in 0 until raw.length()) {
            val p = parsePoint(raw.optJSONArray(i))
            if (p == null) { result(JSONObject().put("ok", false).put("reason", "invalid_points")); return }
            vias.add(p)
        }
        // 과금 막이 — 경로 만들기·탐색 2건. 한도면 보내지 않는다
        if (!KakaoQuota.tryUse(activity, 2)) {
            result(JSONObject().put("ok", false).put("reason", "quota").put("message", KakaoQuota.BLOCKED_MESSAGE)); return
        }
        runCatching { map?.javaClass?.getMethod("removeRoutesAll")?.invoke(map); map?.requestRender() }
        result(JSONObject().put("pending", true))
        try {
            KNSDK.makeTripWithStart(start, goal, vias.takeIf { it.isNotEmpty() }) { error, trip ->
                activity.runOnUiThread outer@ {
                    if (generation != previewGeneration) return@outer
                    if (error != null || trip == null) {
                        result(JSONObject().put("ok", false).put("reason", "trip_failed")); return@outer
                    }
                    trip.routeWithPriority(KNRoutePriority.KNRoutePriority_Recommand, 0) { routeError, routes ->
                        activity.runOnUiThread route@ {
                            if (generation != previewGeneration) return@route
                            val route = routes?.firstOrNull()
                            if (routeError != null || route == null) {
                                result(JSONObject().put("ok", false).put("reason", "route_failed")); return@route
                            }
                            try {
                                val line = route.routePolylineWGS84() ?: emptyList()
                                val coordinates = JSONArray()
                                for (point in line) {
                                    val lon = point["x"]?.toDouble() ?: continue
                                    val lat = point["y"]?.toDouble() ?: continue
                                    if (lat in 33.0..39.5 && lon in 124.0..132.0) coordinates.put(JSONArray().put(lat).put(lon))
                                }
                                if (coordinates.length() < 2) {
                                    result(JSONObject().put("ok", false).put("reason", "empty_route")); return@route
                                }
                                map?.javaClass?.getMethod("setRoute", KNRoute::class.java)?.invoke(map, route)
                                map?.requestRender()
                                result(JSONObject().put("ok", true).put("coordinates", coordinates)
                                    .put("distanceM", route.totalDist).put("durationSec", route.totalTime))
                            } catch (error: Throwable) {
                                result(JSONObject().put("ok", false).put("reason", "display_failed"))
                            }
                        }
                    }
                }
            }
        } catch (error: Throwable) { result(JSONObject().put("ok", false).put("reason", "request_failed")) }
    }

    /**
     * 처음 지도는 현재 위치에서 연다. ownFix 는 실제 위치(GPS·와이파이·기지국)를 한 번이라도 받았는지 —
     * 받은 뒤에는 웹이 넘기는 구간 출발지 같은 대신 위치(moveToHint)로 지도를 옮기지 않는다.
     */
    private var ownFix = false

    /** 웹이 넘기는 위치 — 아직 현재 위치를 모를 때만 쓴다 */
    fun moveToHint(latitude: Double, longitude: Double) {
        if (!ownFix) moveTo(latitude, longitude, own = false)
    }

    /** 실내라 위성 GPS 가 없어도 저장된 와이파이·기지국 위치로 먼저 열고, 새 위치를 한 번 받아 옮긴다 */
    private fun seedHere() {
        val lm = activity.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        fun last(provider: String) = try { lm.getLastKnownLocation(provider) } catch (_: Exception) { null }
        val maxAge = 30 * 60 * 1_000_000_000L   // 30분 안의 위치 — 처음 화면용이라 대략이면 된다
        listOf(AppState.location, last(LocationManager.GPS_PROVIDER), last("fused"), last(LocationManager.NETWORK_PROVIDER))
            .filterNotNull()
            .filter { SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos <= maxAge }
            .maxByOrNull { it.elapsedRealtimeNanos }
            ?.let { moveTo(it.latitude, it.longitude) }
        if (android.os.Build.VERSION.SDK_INT < 30) return
        for (provider in listOf("fused", LocationManager.NETWORK_PROVIDER)) {
            if (!runCatching { lm.isProviderEnabled(provider) }.getOrDefault(false)) continue
            try {
                lm.getCurrentLocation(provider, null, activity.mainExecutor) { l ->
                    if (l == null) return@getCurrentLocation
                    quickFix = l
                    // 위성 GPS 가 이미 들어왔으면 그게 더 정확하다
                    if (AppState.location == null) moveTo(l.latitude, l.longitude)
                }
            } catch (_: Exception) {}
        }
    }

    fun moveTo(latitude: Double, longitude: Double) = moveTo(latitude, longitude, own = true)

    private fun moveTo(latitude: Double, longitude: Double, own: Boolean) {
        if (latitude !in 33.0..39.5 || longitude !in 124.0..132.0) return
        if (own) ownFix = true
        lat = latitude; lon = longitude
        if (ready && follow && !guiding && (displayedLat.isNaN() || abs(latitude - displayedLat) > 0.00003 || abs(longitude - displayedLon) > 0.00003)) {
            val point = KNSDK.convertWGS84ToKATEC(lon, lat)
            runCatching {
                val view = map ?: return@runCatching
                val coordinate = FloatPoint(point.x.toFloat(), point.y.toFloat())
                val update = if (displayedLat.isNaN()) KNMapCameraUpdate.zoomTo(5f).targetTo(coordinate)
                             else KNMapCameraUpdate.targetTo(coordinate)
                view.javaClass.getMethod("moveCamera", KNMapCameraUpdate::class.java, Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
                    .invoke(view, update, false, false)
                displayedLat = latitude; displayedLon = longitude
                // 이동 직후 새 타일이 들어오는 동안 빠르게 다시 그린다 (200ms 유휴 틱이면 늦게 보인다)
                if (SystemClock.uptimeMillis() - lastInteractionAt >= 2000L) {
                    lastInteractionAt = SystemClock.uptimeMillis() - 1000L
                    removeCallbacks(renderTick); post(renderTick)
                }
                view.requestRender()
            }
        }
    }

    /* ══ 메인 화면 지도 칸에서 바로 하는 카카오 실제 길 안내 ══
     * 웹 ▶ 시작 → kakaoGuide → startGuide. 별도 화면(KakaoSdkTestActivity)으로 넘어가지 않는다.
     * 기록은 시험 화면과 같은 KakaoTripRecorder 형식으로 남긴다 (위치는 LocationService 가 기록). */
    private var guiding = false
    private var lastLocLogAt = 0L
    private var guideGeneration = 0L
    private var naviView: KNNaviView? = null
    private val observed = linkedMapOf<String, Int>()
    private val observedNull = linkedMapOf<String, Int>()
    private val observedKinds = listOf("sdk_location_detail", "route_guide_detail", "safety_guide", "nearby_safety", "cits", "voice_start", "voice_end", "initial_route_detail")

    fun isGuiding(): Boolean = guiding

    private fun report(state: String, message: String) {
        (activity as? WebActivity)?.onKakaoGuide(JSONObject().put("state", state).put("message", message))
    }

    fun startGuide(json: String) {
        val d = try { JSONObject(json) } catch (_: Exception) { return }
        if (guiding) { report("started", "카카오 안내 중"); return }
        if (!ready) { report("failed", "카카오 지도가 아직 준비되지 않았습니다. 잠시 후 다시 시작하세요."); return }
        tryStartGuide(d, ++guideGeneration, 0)
    }

    /** 웹의 ■ 안내 종료 — GPS 대기·경로 탐색 중이면 취소, 안내 중이면 끝내고 기록을 닫는다 */
    fun stopGuide() {
        guideGeneration++
        if (guiding) endGuide("guide_stopped_by_user", stopRecording = true, notifyWeb = true)
        else report("ended", "")
    }

    private fun wgs(latitude: Double, longitude: Double): Pair<Double, Double>? =
        if (latitude in 33.0..39.5 && longitude in 124.0..132.0) latitude to longitude else null

    private fun poi(name: String, p: Pair<Double, Double>): KNPOI {
        val k = KNSDK.convertWGS84ToKATEC(p.second, p.first)
        return KNPOI(name, k.x.toInt(), k.y.toInt(), "")
    }

    /**
     * 출발 위치 — 위성 GPS 가 없으면(실내 등) 날씨 앱처럼 와이파이·기지국 위치(fused·network)도 쓴다.
     * GPS 는 30초·100m, 와이파이·기지국은 2분·200m 안의 값만 받는다. 안내 중 위치는 카카오 SDK 가 따로 받는다.
     */
    private fun freshGps(): Location? {
        val lm = activity.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        fun last(provider: String) = try { lm.getLastKnownLocation(provider) } catch (_: Exception) { null }
        fun fresh(l: Location?, maxAgeSec: Long, maxAccM: Float) = l != null && l.hasAccuracy() && l.accuracy <= maxAccM &&
            SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos <= maxAgeSec * 1_000_000_000L
        listOf(AppState.location, last(LocationManager.GPS_PROVIDER)).firstOrNull { fresh(it, 30, 100f) }?.let { return it }
        return listOf(last("fused"), last(LocationManager.NETWORK_PROVIDER), quickFix)
            .filter { fresh(it, 120, 200f) }.minByOrNull { it!!.accuracy }
    }

    /** 저장된 와이파이·기지국 위치가 없거나 오래됐으면 한 번 새로 받아 둔다 (Android 11+) */
    private var quickFix: Location? = null
    private fun requestQuickFix() {
        if (android.os.Build.VERSION.SDK_INT < 30) return
        val lm = activity.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        for (provider in listOf("fused", LocationManager.NETWORK_PROVIDER)) {
            if (!runCatching { lm.isProviderEnabled(provider) }.getOrDefault(false)) continue
            try { lm.getCurrentLocation(provider, null, activity.mainExecutor) { l -> if (l != null) quickFix = l } }
            catch (_: Exception) {}
        }
    }

    private fun tryStartGuide(d: JSONObject, generation: Long, waited: Int) {
        if (generation != guideGeneration || guiding || !isAttachedToWindow) return
        val goal = wgs(d.optDouble("latitude", Double.NaN), d.optDouble("longitude", Double.NaN))
            ?: return report("failed", "목적지 위치를 확인할 수 없습니다.")
        val here = freshGps()
        if (here == null) {
            if (waited % 15 == 0) requestQuickFix()
            // 실패로 멈추지 않고 위치가 잡힐 때까지 1초마다 다시 본다 (웹의 ■ 취소로 멈춘다)
            report("waiting_gps", "현재 위치 확인 중… (${waited}초) 위치 설정과 와이파이를 확인해 주세요.")
            postDelayed({ tryStartGuide(d, generation, waited + 1) }, 1000L)
            return
        }
        val raw = d.optJSONArray("waypoints") ?: JSONArray()
        if (raw.length() > 5) return report("failed", "경유점이 5개를 넘어 안내를 시작할 수 없습니다.")
        val required = mutableListOf<Pair<Double, Double>>()
        for (i in 0 until raw.length()) {
            val pair = raw.optJSONArray(i)
            required.add(wgs(pair?.optDouble(0, Double.NaN) ?: Double.NaN, pair?.optDouble(1, Double.NaN) ?: Double.NaN)
                ?: return report("failed", "경유점 위치가 올바르지 않습니다."))
        }
        // 구간 출발지에서 100m 넘게 떨어져 있으면 출발지까지 먼저 안내한 뒤 확정 경유점·목적지로 간다
        val legStart = wgs(d.optDouble("startLatitude", Double.NaN), d.optDouble("startLongitude", Double.NaN))
        if (legStart != null) {
            val gap = FloatArray(1)
            Location.distanceBetween(here.latitude, here.longitude, legStart.first, legStart.second, gap)
            if (gap[0] > 100f) {
                if (required.size < 5) required.add(0, legStart)
                else Toast.makeText(activity, "경유점이 5개라 출발지를 경유지로 넣지 못했습니다", Toast.LENGTH_LONG).show()
            }
        }
        val vias: MutableList<KNPOI> = required.mapIndexedTo(mutableListOf()) { i, p -> poi(if (legStart != null && p == legStart && i == 0) "출발지" else "경유점 ${i + 1}", p) }
        // 과금 막이 — 경로 만들기·탐색·안내 시작 3건. 한도면 보내지 않는다
        if (!KakaoQuota.tryUse(activity, 3)) return report("failed", KakaoQuota.BLOCKED_MESSAGE)
        report("searching", "카카오 경로 탐색 중…")
        try {
            KNSDK.makeTripWithStart(poi("현재 위치", here.latitude to here.longitude), poi("목적지", goal), vias.takeIf { it.isNotEmpty() }) { error, trip ->
                activity.runOnUiThread outer@ {
                    if (generation != guideGeneration) return@outer
                    if (error != null || trip == null) { report("failed", "경로 요청 실패: ${error?.code ?: ""}"); return@outer }
                    trip.routeWithPriority(KNRoutePriority.KNRoutePriority_Recommand, 0) { routeError, routes ->
                        activity.runOnUiThread route@ {
                            if (generation != guideGeneration) return@route
                            val route = routes?.firstOrNull()
                            if (routeError != null || route == null) { report("failed", "경로 탐색 실패: ${routeError?.code ?: "경로 없음"}"); return@route }
                            if (!KakaoRouteChecks.passesInOrder(KakaoSdkData.routePoints(route), required)) {
                                report("failed", "카카오 경로가 필수 경유점을 순서대로 지나지 않아 안내를 시작하지 않았습니다."); return@route
                            }
                            beginGuide(trip, route, d, goal)
                        }
                    }
                }
            }
        } catch (error: Throwable) { report("failed", "카카오 경로 요청을 보내지 못했습니다.") }
    }

    /* ══ 구간 이어 달리기 ══
     * 웹이 구간 끝 200m 전에 kakaoPrepareNext 로 다음 구간을 넘기면 경로를 미리 받아 안내 지도에 함께 그린다.
     * 끝점에 닿거나 지나쳐 kakaoAdvance 가 오면(또는 카카오가 스스로 도착 처리하면) 안내 화면을 닫지 않고
     * guideNewDestinations 로 다음 구간 안내로 바로 넘긴다. 방금 끝난 구간 선은 잠깐 흐리게 남겼다가 안정되면 지운다. */
    private class NextLeg(val trip: KNTrip, val route: KNRoute, val d: JSONObject, val goal: Pair<Double, Double>, val points: List<Pair<Double, Double>>)
    private var nextLeg: NextLeg? = null
    private var nextLegId = ""
    private var nextInFlight = false
    private var advanceWanted = false
    private var nextOverlay: Any? = null
    private var prevOverlay: Any? = null
    private var handoffAt = 0L
    private var prevOverlayUntil = 0L
    private var currentRoutePoints: List<Pair<Double, Double>> = emptyList()

    private fun reportLeg(state: String, legId: String, message: String) {
        (activity as? WebActivity)?.onKakaoGuide(JSONObject().put("state", state).put("legId", legId).put("message", message))
    }

    /** 안내 화면(KNNaviView) 속 지도 — SDK 가 공개한 이름이 난독화돼 있어 타입으로 찾는다 */
    private fun naviMap(nv: KNNaviView): Any? = runCatching {
        val field = nv.javaClass.fields.firstOrNull { it.type.simpleName == "KNComponentMapView" } ?: return@runCatching null
        val component = field.get(nv) ?: return@runCatching null
        component.javaClass.getMethod("getMapView").invoke(component)
    }.getOrNull()

    private fun addOverlay(nv: KNNaviView, points: List<Pair<Double, Double>>, color: Int, width: Float, dashed: Boolean): Any? = runCatching {
        val view = naviMap(nv) ?: return@runCatching null
        if (points.size < 2) return@runCatching null
        val katec = points.map { (la, lo) -> KNSDK.convertWGS84ToKATEC(lo, la).let { FloatPoint(it.x.toFloat(), it.y.toFloat()) } }
        val dash = if (dashed) com.kakaomobility.knsdk.map.knmapview.constants.KNLineDashType.KNLineDashType_Dashed
                   else com.kakaomobility.knsdk.map.knmapview.constants.KNLineDashType.KNLineDashType_Solid
        val line = com.kakaomobility.knsdk.map.uicustomsupport.renewal.KNMapPolyline(katec, color, width, dash, 0)
        view.javaClass.getMethod("addPolyline", line.javaClass).invoke(view, line)
        line
    }.onFailure { KakaoTripRecorder.reportFailure(it) }.getOrNull()

    private fun removeOverlay(nv: KNNaviView?, line: Any?) {
        if (nv == null || line == null) return
        runCatching { val view = naviMap(nv) ?: return; view.javaClass.getMethod("removePolyline", line.javaClass).invoke(view, line) }
    }

    private fun clearHandoff() {
        val nv = naviView
        removeOverlay(nv, nextOverlay); removeOverlay(nv, prevOverlay)
        nextOverlay = null; prevOverlay = null
        nextLeg = null; nextLegId = ""; nextInFlight = false; advanceWanted = false
    }

    /** 웹: 구간 끝 200m 전 — 다음 구간 경로를 미리 받아 함께 보여 준다 */
    fun prepareNextLeg(json: String) {
        val d = try { JSONObject(json) } catch (_: Exception) { return }
        val legId = d.optString("legId")
        if (!guiding || naviView == null) return
        if (legId == nextLegId && (nextInFlight || nextLeg != null)) return
        clearHandoff()
        nextLegId = legId
        val fail = { msg: String -> nextInFlight = false; reportLeg("next_failed", legId, msg); if (advanceWanted && legId == nextLegId) arriveWithoutNext() }
        val goal = wgs(d.optDouble("latitude", Double.NaN), d.optDouble("longitude", Double.NaN)) ?: return fail("다음 구간 목적지를 확인할 수 없습니다.")
        val start = wgs(d.optDouble("startLatitude", Double.NaN), d.optDouble("startLongitude", Double.NaN)) ?: return fail("다음 구간 출발지를 확인할 수 없습니다.")
        val raw = d.optJSONArray("waypoints") ?: JSONArray()
        if (raw.length() > 5) return fail("다음 구간 경유점이 5개를 넘습니다.")
        val required = mutableListOf<Pair<Double, Double>>()
        for (i in 0 until raw.length()) {
            val pair = raw.optJSONArray(i)
            required.add(wgs(pair?.optDouble(0, Double.NaN) ?: Double.NaN, pair?.optDouble(1, Double.NaN) ?: Double.NaN) ?: return fail("다음 구간 경유점 위치가 올바르지 않습니다."))
        }
        // 과금 막이 — 경로 만들기·탐색 2건 (전환 때 안내 시작 1건은 guidanceDidUpdateRoutes 에서 센다)
        if (!KakaoQuota.tryUse(activity, 2)) return fail(KakaoQuota.BLOCKED_MESSAGE)
        nextInFlight = true
        val generation = guideGeneration
        val vias: MutableList<KNPOI> = required.mapIndexedTo(mutableListOf()) { i, p -> poi("경유점 ${i + 1}", p) }
        try {
            KNSDK.makeTripWithStart(poi("출발지", start), poi("목적지", goal), vias.takeIf { it.isNotEmpty() }) { error, trip ->
                activity.runOnUiThread outer@ {
                    if (generation != guideGeneration || legId != nextLegId) return@outer
                    if (error != null || trip == null) return@outer fail("다음 구간 경로 요청 실패: ${error?.code ?: ""}")
                    trip.routeWithPriority(KNRoutePriority.KNRoutePriority_Recommand, 0) { routeError, routes ->
                        activity.runOnUiThread route@ {
                            if (generation != guideGeneration || legId != nextLegId) return@route
                            val route = routes?.firstOrNull()
                            if (routeError != null || route == null) return@route fail("다음 구간 경로 탐색 실패: ${routeError?.code ?: "경로 없음"}")
                            val points = KakaoSdkData.routePoints(route)
                            if (!KakaoRouteChecks.passesInOrder(points, required)) return@route fail("다음 구간 카카오 경로가 필수 경유점을 순서대로 지나지 않습니다. 끝나면 ▶ 시작으로 이어 가세요.")
                            nextInFlight = false
                            nextLeg = NextLeg(trip, route, d, goal, points)
                            naviView?.let { nv -> nextOverlay = addOverlay(nv, points, Color.argb(230, 0, 168, 150), 14f, false) }
                            runCatching { KakaoTripRecorder.recordEvent(activity, "next_leg_ready:$legId") }
                            reportLeg("next_ready", legId, "다음 구간 경로를 함께 표시합니다 (${"%.1f".format(route.totalDist / 1000.0)}km)")
                            if (advanceWanted) handoff("arrived_before_ready")
                        }
                    }
                }
            }
        } catch (error: Throwable) { fail("다음 구간 경로 요청을 보내지 못했습니다.") }
    }

    /** 웹: 구간 끝점에 닿았거나 지나쳤다 — 다음 구간으로 넘긴다 */
    fun advanceLeg(json: String) {
        val d = try { JSONObject(json) } catch (_: Exception) { JSONObject() }
        if (!guiding) return
        val legId = d.optString("legId")
        if (nextLeg != null && (legId.isEmpty() || legId == nextLegId)) { handoff(d.optString("reason", "arrived")); return }
        if (nextInFlight && legId == nextLegId) { advanceWanted = true; return }   // 경로가 오면 바로 넘긴다
        arriveWithoutNext()
    }

    /** 다음 구간을 준비하지 못한 채 도착 — 이번 구간만 끝내고 웹이 구간을 넘긴다 (▶ 시작으로 이어 간다) */
    private fun arriveWithoutNext() {
        if (!guiding) return
        val legId = nextLegId   // endGuide 가 지우기 전에
        guideGeneration++
        endGuide("leg_arrived", stopRecording = true, notifyWeb = false)
        reportLeg("arrived", legId, "이번 구간 도착. 다음 구간 경로를 준비하지 못했습니다. ▶ 시작을 눌러 이어 가세요.")
    }

    private fun handoff(reason: String) {
        val nx = nextLeg ?: return
        val nv = naviView ?: return
        val legId = nextLegId
        nextLeg = null; advanceWanted = false
        handoffAt = SystemClock.uptimeMillis()
        // 기록: 이번 구간을 닫고 다음 구간 기록을 연다 — 엑셀에서 구간(CP-…)이 나뉜다
        try {
            if (KakaoTripRecorder.activeSession(activity) != null) {
                KakaoTripRecorder.recordEvent(activity, "leg_arrived:$reason")
                KakaoTripRecorder.recordSdkData(activity, "coverage_summary", coverage())
                KakaoTripRecorder.stop(activity)
            }
            val meta = JSONObject().put("vehicle", nx.d.optString("vehicle")).put("scenario", nx.d.optString("scenario"))
                .put("legId", legId).put("destination", nx.d.optString("destination"))
                .put("waypoints", nx.d.optJSONArray("waypoints") ?: JSONArray()).put("entry", "main_screen_handoff")
            KakaoTripRecorder.start(activity, nx.goal.first, nx.goal.second, meta)
            KakaoTripRecorder.recordRoute(activity, nx.points)
        } catch (error: Exception) { KakaoTripRecorder.reportFailure(error) }
        observed.clear(); observedNull.clear()
        recordSdk("initial_route_detail", nx.route)
        // 지도: 다음 구간 선은 이제 안내 경로가 되므로 지우고, 끝난 구간 선을 흐리게 남긴다
        removeOverlay(nv, nextOverlay); nextOverlay = null
        removeOverlay(nv, prevOverlay)
        prevOverlay = addOverlay(nv, currentRoutePoints, Color.argb(150, 120, 120, 130), 10f, true)
        currentRoutePoints = nx.points
        prevOverlayUntil = handoffAt + PREV_OVERLAY_MS
        scheduleStabilityCheck()
        val switched = runCatching { nv.guideNewDestinations(nx.trip, KNRoutePriority.KNRoutePriority_Recommand, 0) }
        if (switched.isFailure) {
            // 안내 화면에서 목적지만 바꾸지 못하면 화면을 새로 띄운다 (기록은 위에서 이미 다음 구간으로 열었다)
            KakaoTripRecorder.reportFailure(switched.exceptionOrNull()!!)
            guideGeneration++
            endGuide("handoff_restart", stopRecording = false, notifyWeb = false)
            beginGuide(nx.trip, nx.route, nx.d, nx.goal)
        }
        reportLeg("advanced", legId, "다음 구간 안내: ${nx.d.optString("destination")}")
    }

    /** 끝난 구간 선은 전환 뒤 일정 시간 경로 이탈이 없으면 지운다 — 이탈·재탐색이 있으면 조금 더 둔다 */
    private fun scheduleStabilityCheck() {
        val nv = naviView
        postDelayed({
            if (naviView !== nv || prevOverlay == null) return@postDelayed
            val now = SystemClock.uptimeMillis()
            if (now >= prevOverlayUntil || now - handoffAt >= PREV_OVERLAY_MAX_MS) { removeOverlay(nv, prevOverlay); prevOverlay = null }
            else scheduleStabilityCheck()
        }, 1000L)
    }

    private fun noteRouteUnstable() {
        if (prevOverlay == null) return
        val now = SystemClock.uptimeMillis()
        prevOverlayUntil = maxOf(prevOverlayUntil, now + PREV_OVERLAY_EXTEND_MS).coerceAtMost(handoffAt + PREV_OVERLAY_MAX_MS)
    }

    private fun recordSdk(type: String, data: Any?) {
        try {
            if (KakaoTripRecorder.activeSession(activity) == null) return
            observed[type] = (observed[type] ?: 0) + 1
            if (data == null) observedNull[type] = (observedNull[type] ?: 0) + 1
            val payload = KakaoSdkData.toJson(data)
            KakaoTripRecorder.recordSdkData(activity, type, if (payload is JSONObject) payload else JSONObject().put("value", payload))
        } catch (error: Exception) { KakaoTripRecorder.reportFailure(error) }
    }

    private fun recordRouteUpdate(route: KNRoute?, source: String, reason: String?) {
        try {
            val points = KakaoSdkData.routePoints(route)
            if (points.isEmpty()) KakaoTripRecorder.recordEvent(activity, "route_geometry_unavailable:$source")
            else { currentRoutePoints = points; KakaoTripRecorder.recordRoute(activity, points, source, reason) }
        } catch (error: Exception) { KakaoTripRecorder.reportFailure(error) }
    }

    private fun coverage(): JSONObject {
        val result = JSONObject().put("scope", "main_screen_guide")
        observedKinds.forEach { kind -> result.put(kind, JSONObject().put("callbacks", observed[kind] ?: 0)
            .put("nullCallbacks", observedNull[kind] ?: 0).put("status", if ((observed[kind] ?: 0) > 0) "received" else "not_received")) }
        return result
    }

    /** SDK 안내 콜백을 안내 화면(KNNaviView)에 그대로 넘기는 프록시 — 안내가 끝난 뒤의 콜백은 버린다 */
    private inline fun <reified T> forwarding(nv: KNNaviView, onUi: Boolean, crossinline extra: (String, Array<out Any?>) -> Unit): T =
        java.lang.reflect.Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { proxy, method, args ->
            val all: Array<out Any?> = args ?: emptyArray()
            when (method.name) {
                "hashCode" -> if (all.isEmpty()) return@newProxyInstance System.identityHashCode(proxy)
                "equals" -> if (all.size == 1) return@newProxyInstance proxy === all[0]
                "toString" -> if (all.isEmpty()) return@newProxyInstance "KakaoGuideProxy"
            }
            val isBoolean = method.returnType == java.lang.Boolean.TYPE
            if (naviView !== nv) return@newProxyInstance if (isBoolean) true else null
            val target = nv.javaClass.methods.firstOrNull { it.name == method.name && it.parameterCount == all.size }
            var result: Any? = null
            if (target != null) {
                if (onUi) activity.runOnUiThread { runCatching { target.invoke(nv, *all) } }
                else result = runCatching { target.invoke(nv, *all) }.getOrNull()
            }
            extra(method.name, all)
            if (isBoolean) (result as? Boolean ?: true) else null
        } as T

    private fun beginGuide(trip: KNTrip, route: KNRoute, d: JSONObject, goal: Pair<Double, Double>) {
        // 시험용(디버그): 카카오 경로 좌표를 파일로 — tools/gnss-relay.py --route 가 이 길을 따라 가짜 GNSS 를 보낸다
        runCatching {
            val pts = JSONArray(); KakaoSdkData.routePoints(route).forEach { pts.put(JSONArray().put(it.first).put(it.second)) }
            java.io.File(activity.filesDir, "kakao_route_debug.json").writeText(pts.toString())
            android.util.Log.i("KakaoLocTest", "경로 ${pts.length()}점 저장")
        }
        val guidance = KNSDK.sharedGuidance() ?: return report("failed", "카카오 안내를 시작할 수 없습니다.")
        // 주행 기록: 같은 차량·시나리오·구간의 열린 기록이면 이어 쓰고, 다른 구간이면 닫고 새로 연다
        val meta = JSONObject().put("vehicle", d.optString("vehicle")).put("scenario", d.optString("scenario"))
            .put("legId", d.optString("legId")).put("destination", d.optString("destination"))
            .put("waypoints", d.optJSONArray("waypoints") ?: JSONArray()).put("entry", "main_screen")
        try {
            if (KakaoTripRecorder.activeSession(activity) != null) {
                val prev = KakaoTripRecorder.activeMetadata(activity)
                val same = meta.optString("legId").isNotEmpty() && prev != null &&
                    listOf("vehicle", "scenario", "legId").all { prev.optString(it) == meta.optString(it) }
                if (same) KakaoTripRecorder.recordEvent(activity, "navigation_resumed")
                else { KakaoTripRecorder.recordEvent(activity, "superseded_by_new_guide"); KakaoTripRecorder.stop(activity) }
            }
            if (KakaoTripRecorder.activeSession(activity) == null) KakaoTripRecorder.start(activity, goal.first, goal.second, meta)
            val points = KakaoSdkData.routePoints(route)
            check(points.isNotEmpty()) { "Kakao route geometry is empty" }
            KakaoTripRecorder.recordRoute(activity, points)
            currentRoutePoints = points
        } catch (error: Exception) {
            KakaoTripRecorder.reportFailure(error)
            return report("failed", "기록 파일을 만들 수 없어 안내를 시작하지 않았습니다.")
        }
        observed.clear(); observedNull.clear()
        val nv = KNNaviView(activity)
        runCatching { nv.useDarkMode = dark }
        naviView = nv
        guiding = true
        guidance.safetyGuideDelegate = forwarding<KNGuidance_SafetyGuideDelegate>(nv, false) { name, all ->
            when (name) {
                "guidanceDidUpdateSafetyGuide" -> recordSdk("safety_guide", all.getOrNull(1))
                "guidanceDidUpdateAroundSafeties" -> recordSdk("nearby_safety", all.getOrNull(1))
            }
        }
        guidance.citsGuideDelegate = forwarding<KNGuidance_CitsGuideDelegate>(nv, false) { name, all ->
            if (name == "didUpdateCitsGuide") recordSdk("cits", all.getOrNull(1))
        }
        guidance.voiceGuideDelegate = forwarding<KNGuidance_VoiceGuideDelegate>(nv, false) { name, all ->
            if (name == "willPlayVoiceGuide" || name == "didFinishPlayVoiceGuide") recordSdk(if (name == "willPlayVoiceGuide") "voice_start" else "voice_end", all.getOrNull(1))
            // 카카오가 "목적지 도착" 안내를 하면 다음 구간이 준비돼 있을 때 바로 넘긴다
            if (name == "willPlayVoiceGuide") {
                val code = runCatching { all.getOrNull(1)?.let { v -> v.javaClass.getMethod("getVoiceCode").invoke(v)?.toString() } }.getOrNull()
                if (code == "KNVoiceCode_EndGuide") activity.runOnUiThread { if (naviView === nv && nextLeg != null) handoff("end_guide_voice") }
            }
        }
        guidance.guideStateDelegate = forwarding<KNGuidance_GuideStateDelegate>(nv, true) { name, all ->
            when (name) {
                "guidanceRouteChanged" -> recordRouteUpdate(all.getOrNull(3) as? KNRoute, "route_changed", all.getOrNull(5)?.toString())
                    .also { countSdkRequest() }
                "guidanceDidUpdateRoutes" -> recordRouteUpdate((all.getOrNull(1) as? List<*>)?.firstOrNull() as? KNRoute, "routes_updated", null)
                    .also { countSdkRequest() }
                "guidanceCheckingRouteChange", "guidanceOutOfRoute", "guidanceRouteUnchanged", "guidanceRouteUnchangedWithError" -> {
                    runCatching { KakaoTripRecorder.recordEvent(activity, name + (all.getOrNull(1)?.let { ":$it" } ?: "")) }.onFailure { KakaoTripRecorder.reportFailure(it) }
                    if (name == "guidanceOutOfRoute" || name == "guidanceCheckingRouteChange") activity.runOnUiThread { noteRouteUnstable() }
                    // 재탐색 확인은 서버에 물을 수 있어 1건으로 센다 (과금 막이 — 넉넉하게)
                    if (name == "guidanceCheckingRouteChange") countSdkRequest()
                }
            }
        }
        guidance.locationGuideDelegate = forwarding<KNGuidance_LocationGuideDelegate>(nv, true) { name, all ->
            if (name == "guidanceDidUpdateLocation") recordSdk("sdk_location_detail", all.getOrNull(1))
            // 시험용(디버그): 카카오가 안내에 쓰는 위치 — 정밀 GNSS(모의 위치)를 받아들였는지 logcat 으로 본다
            if (name == "guidanceDidUpdateLocation" && SystemClock.elapsedRealtime() - lastLocLogAt >= 1000) {
                lastLocLogAt = SystemClock.elapsedRealtime()
                runCatching {
                    val j = KakaoSdkData.toJson(all.getOrNull(1)) as JSONObject
                    fun wgs(k: String): String {
                        val g = j.optJSONObject(k) ?: return "$k=없음"
                        val pos = g.optJSONObject("pos") ?: return "$k=위치없음"
                        val w = KNSDK.convertKATECToWGS84(pos.optDouble("x").toInt(), pos.optDouble("y").toInt())
                        val app = AppState.location
                        val gap = FloatArray(1)
                        if (app != null) Location.distanceBetween(w.y, w.x, app.latitude, app.longitude, gap)
                        return "$k=%.6f,%.6f valid=%s 속도=%s 앱과 %.1fm".format(w.y, w.x, g.optBoolean("valid"), g.opt("speed"), gap[0])
                    }
                    android.util.Log.i("KakaoLocTest", wgs("gpsOrigin") + " | " + wgs("gpsMatched") + " | 출처=" +
                        (if (AppState.locationFromGnss) "정밀GNSS" else "태블릿GPS") + " 카카오에넣음=" + AppState.kakaoFeed.fed)
                }.onFailure { android.util.Log.w("KakaoLocTest", "로그 실패", it) }
            }
        }
        guidance.routeGuideDelegate = object : KNGuidance_RouteGuideDelegate {
            override fun guidanceDidUpdateRouteGuide(guidance: KNGuidance, routeGuide: KNGuide_Route) {
                if (naviView !== nv) return
                activity.runOnUiThread { if (naviView === nv) nv.guidanceDidUpdateRouteGuide(guidance, routeGuide) }
                recordSdk("route_guide_detail", routeGuide)
                val lanes = routeGuide.lane?.laneInfos?.mapIndexed { i, lane -> "${i + 1}차선: 추천=${lane.suggest}, 방향코드=${lane.turnType}" } ?: emptyList()
                runCatching { KakaoTripRecorder.recordGuide(activity, routeGuide.curDirection?.nodeName, routeGuide.curDirection?.rgCode?.toString(), lanes) }
                    .onFailure { KakaoTripRecorder.reportFailure(it) }
            }
        }
        // 도착하거나 안내 화면에서 종료하면 일반 지도로 돌아온다
        nv.guideStateDelegate = object : KNNaviView_GuideStateDelegate {
            override fun naviViewGuideState(state: KNGuideState) {}
            override fun naviViewGuideEnded() {
                activity.runOnUiThread {
                    if (naviView !== nv) return@runOnUiThread
                    // 목적지만 바꾸는 중에 이전 안내의 종료가 늦게 올 수 있다 — 무시한다
                    if (SystemClock.uptimeMillis() - handoffAt < HANDOFF_GRACE_MS) return@runOnUiThread
                    if (nextLeg != null) { handoff("sdk_guide_ended"); return@runOnUiThread }   // 도착 — 다음 구간으로 이어 간다
                    guideGeneration++; endGuide("guide_ended", stopRecording = true, notifyWeb = true)
                }
            }
        }
        map?.visibility = GONE
        addView(nv, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        recordSdk("initial_route_detail", route)
        try {
            nv.initWithGuidance(guidance, trip, KNRoutePriority.KNRoutePriority_Recommand, 0)
        } catch (error: Throwable) {
            KakaoTripRecorder.reportFailure(error)
            endGuide("guide_start_failed", stopRecording = false, notifyWeb = false)
            return report("failed", "카카오 안내 화면을 시작하지 못했습니다.")
        }
        report("started", "카카오 안내 중")
    }

    /** 안내 중 카카오가 스스로 한 재탐색·경로 갱신도 센다 — 한도를 넘으면 안내를 멈춘다 (과금 막이) */
    private fun countSdkRequest() {
        if (KakaoQuota.note(activity)) return
        activity.runOnUiThread {
            if (!guiding) return@runOnUiThread
            guideGeneration++
            endGuide("quota_limit", stopRecording = true, notifyWeb = false)
            report("failed", KakaoQuota.BLOCKED_MESSAGE)
        }
    }

    private fun endGuide(reason: String, stopRecording: Boolean, notifyWeb: Boolean) {
        val keepNext = reason == "handoff_restart"
        if (!keepNext) clearHandoff() else { removeOverlay(naviView, nextOverlay); removeOverlay(naviView, prevOverlay); nextOverlay = null; prevOverlay = null }
        val nv = naviView
        guiding = false
        naviView = null
        runCatching { KNSDK.sharedGuidance()?.stop() }
        try {
            if (KakaoTripRecorder.activeSession(activity) != null) {
                KakaoTripRecorder.recordEvent(activity, reason)
                if (stopRecording) {
                    KakaoTripRecorder.recordSdkData(activity, "coverage_summary", coverage())
                    KakaoTripRecorder.stop(activity)
                }
            }
        } catch (error: Exception) { KakaoTripRecorder.reportFailure(error) }
        if (nv != null) runCatching { removeView(nv) }
        map?.visibility = VISIBLE
        displayedLat = Double.NaN
        follow = true
        moveTo(lat, lon)
        if (notifyWeb) report("ended", "카카오 안내를 마쳤습니다.")
        pendingPreview?.let { p -> post { requestPreview(p) } }
    }
}
