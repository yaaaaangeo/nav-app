package com.navapp.auto.phone

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.content.res.Configuration
import android.view.View
import android.view.MotionEvent
import android.widget.FrameLayout
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.location.Location
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import com.navapp.auto.AppState
import com.navapp.auto.event.EventRecorder
import com.navapp.auto.location.LocationService
import com.navapp.auto.nav.Guidance
import org.json.JSONObject

/**
 * 휴대폰 화면 — 배포된 웹앱을 그대로 띄운다 (지역·시나리오·구간 선택, 설정, 로그인, 기록, 엑셀, GNSS, 경로 수정).
 *
 * 웹앱은 이 앱 안에서 열리면(window.NavApp 이 있으면) '앱 연결 모드'로 돈다:
 *   · 휴대폰 GPS 는 Android 가 받아 웹에 넘긴다 (GPS 하나만 쓴다)
 *   · 자동 구간 전환·회전 음성·차량 화면은 Android 가 맡고, 웹 화면이 따라간다
 *   · 엑셀·설정 파일은 Android 가 다운로드 폴더에 저장한다
 * 연결 규약은 index.html 의 'Android 앱 연결' 주석에 있다.
 *
 * 띄우는 주소: 디버그 빌드는 테스트 저장소, 배포 빌드는 실사용 주소.
 * (디버그 빌드는 `adb shell am start -n com.navapp.auto/.phone.WebActivity --es webUrl <주소>` 로 바꿀 수 있다)
 */
class WebActivity : WebActivityBase() {

    private lateinit var web: WebView
    private lateinit var root: FrameLayout
    private var kakaoMap: View? = null
    private var kakaoMoveTo: java.lang.reflect.Method? = null
    private var kakaoGuiding = false
    @Volatile private var kakaoSheets: String? = null
    private var kakaoDark = false   // 웹 화면 테마 — 카카오 지도를 나중에 만들어도 같은 테마로
    private var forwardingMapGesture = false
    /** 웹의 창(팝업·설정 메뉴)이 지도 위에 떠 있다 — 그동안은 지도 칸 터치를 카카오 지도로 넘기지 않는다 */
    @Volatile private var mapTouchBlocked = false
    private var lastFixSent: Location? = null
    private var lastLegKey: String? = null
    private var lastGuidance: Boolean? = null
    private var lastVoice: Boolean? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var lastUploadSeq = AppState.uploadRequestSeq
    private var lastEventsSeq = AppState.eventsSeq
    /** 지금 만드는 엑셀이 차량 화면 버튼에서 요청된 것인가 (그러면 공유 창을 띄우지 않는다) */
    private var uploadFromCar = false
    /** 디버그: 입장하면 드라이브 시험 업로드 한 번 (`--ez driveTest true`) — 이름 앞에 '시험_', 기록은 지우지 않는다 */
    private var driveTestPending = false
    private var driveTest = false
    /** 디버그: 입장하면 고른 구간을 따라 주행 재생 (`--ez replay true`) — 실제 GPS 처럼 1초마다 웹에 측위가 들어간다 */
    private var replayPending = false
    private val stateListener: () -> Unit = { pushToWeb() }
    /** 웹앱에 입장(ready)했는가 — 받은 경로 파일은 입장한 뒤에 웹으로 넘긴다 */
    private var webReady = false
    /** 다른 앱에서 연 확정 경로 파일 {text, name} — 입장 전이면 여기서 기다린다 */
    private var pendingRouteFile: JSONObject? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppState.init(this)
        // 📍 이벤트 — 버튼 모양(녹음 중 등)과 알림 문구를 웹 화면에 보낸다
        EventRecorder.onState = { st -> if (::web.isInitialized) call("onEventState", JSONObject().put("state", st)) }
        EventRecorder.onPhoneMessage = { t -> if (::web.isInitialized) call("onNote", JSONObject().put("text", t).put("ms", 4000)) }
        // 글자로 못 바꾼 📍 기록은 앱을 열 때 남긴 음성으로 다시 바꿔 본다 (화면이 뜬 뒤 조금 있다가)
        android.os.Handler(mainLooper).postDelayed({ EventRecorder.retryPendingTranscriptions() }, 5000)
        // 웹앱은 열 때마다 입장(차량·이름)을 다시 한다 — 입장 전까지 차량 화면은 입장 대기 화면
        AppState.setSession(null)
        // 웹앱의 '화면 꺼짐 방지'를 앱이 맡는다
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val url = webUrl()

        web = WebView(this)
        root = FrameLayout(this)
        root.addView(web, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(root)
        if (debuggable()) web.setBackgroundColor(Color.TRANSPARENT)
        // 휴대폰 화면이 꺼져도(차량 주행 중 보통 그렇다) 웹앱이 멈추지 않게 —
        // 기본값이면 화면이 꺼질 때 웹 렌더러가 얼어 1초 기록·차량 버튼(엑셀 → 드라이브)이 멈춘다
        web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        if (debuggable()) WebView.setWebContentsDebuggingEnabled(true)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true          // localStorage·IndexedDB (로그인·기록·경로 수정)
            cacheMode = WebSettings.LOAD_DEFAULT
            setGeolocationEnabled(false)      // GPS 는 Android 가 넘긴다
            mediaPlaybackRequiresUserGesture = true
            userAgentString = "$userAgentString NavAppAndroid/${packageManager.getPackageInfo(packageName, 0).versionName}"
        }
        web.addJavascriptInterface(Bridge(), "NavApp")
        val base = Uri.parse(url)
        // 디버그 빌드: 배포 전 웹앱(앱에 넣은 저장소 index.html)을 배포 주소 그대로 보여 준다.
        // 주소(github.io)가 같아 TMAP 키가 그대로 동작하고, WebView 저장 공간은 휴대폰 브라우저와 분리돼 실사용에 영향이 없다.
        // `--ez remoteWeb true` 로 실행하면 배포된 웹앱을 그대로 연다.
        driveTestPending = debuggable() && intent?.getBooleanExtra("driveTest", false) == true
        replayPending = debuggable() && intent?.getBooleanExtra("replay", false) == true
        val localWeb = debuggable() && intent?.getBooleanExtra("remoteWeb", false) != true
        // 웹 화면과 Android 가 반드시 같은 routes.json 을 쓴다 — 다르면 웹에서 고른 구간을 Android 가 찾지 못한다
        if (localWeb) AppState.useBundledRoutes()      // 앱에 넣은 웹앱 = 앱에 넣은 routes.json
        else AppState.refreshRoutesFromWeb(url)        // 배포된 웹앱 = 같은 주소의 routes.json
        var workerCleanupAttempted = false
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, pageUrl: String?) {
                super.onPageFinished(view, pageUrl)
                if (!localWeb || workerCleanupAttempted || pageUrl == null || Uri.parse(pageUrl).host != base.host) return
                workerCleanupAttempted = true
                view.evaluateJavascript("""(function(){ if (!navigator.serviceWorker) return; navigator.serviceWorker.getRegistrations().then(function(rs){ if (!rs.length) return; return Promise.all(rs.map(function(r){return r.unregister()})).then(function(){location.reload()}); }).catch(function(){}); })();""", null)
            }
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (!localWeb) return null
                val u = request.url
                val path = u.path ?: return null
                val root = base.path ?: "/"
                if (u.host != base.host || !path.startsWith(root)) return null
                return when (val rel = path.removePrefix(root)) {
                    "", "index.html" -> asset("index.html", "text/html")
                    "routes.json", "gnss_zones.json", "hd_roads.json" -> asset(rel, "application/json")
                    // 서비스워커가 배포된 옛 index.html 을 캐시해 바꿔치기하지 못하게 등록을 막는다
                    "sw.js" -> WebResourceResponse("text/javascript", "utf-8", 404, "Not Found", emptyMap(),
                        java.io.ByteArrayInputStream(ByteArray(0)))
                    else -> null
                }
            }

            // 같은 웹앱 안의 이동만 여기서 열고, 다른 사이트는 브라우저로
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val target = request.url
                if (target.host == Uri.parse(url).host) return false
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, target)) }
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            // <input type="file"> — 설정 가져오기·GNSS 구역 가져오기
            override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = cb
                return try {
                    @Suppress("DEPRECATION") startActivityForResult(params.createIntent(), REQ_FILE)
                    true
                } catch (e: Exception) {
                    fileCallback = null
                    false
                }
            }
        }
        web.loadUrl(url)

        AppState.webAlive = true
        AppState.addListener(stateListener)
        ensureLocation()
        takeRouteFile(intent)   // 카카오톡 등에서 경로 파일을 열어 앱이 처음 켜진 경우
        if (Build.VERSION.SDK_INT >= 33) {
            // 제스처 뒤로 가기(Android 13+) — 앱을 닫지 않고 뒤로 보낸다
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
                moveTaskToBack(true)
            }
        }
    }

    /** 앱이 켜져 있을 때 다른 앱에서 경로 파일을 열었다 (singleTask) */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takeRouteFile(intent)
    }

    /**
     * 받은 파일을 읽어 웹앱으로 넘긴다 → 웹앱이 검사·미리보기를 띄우고, 운전자가 확인하면 적용한다.
     * 읽기는 백그라운드에서 (큰 파일·느린 저장소), 크기 제한(RoutePackage.MAX_BYTES)을 넘으면 거부.
     */
    private fun takeRouteFile(i: Intent?) {
        val uri = IncomingFile.uriOf(i) ?: return
        val name = runCatching {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: "경로 파일"
        Thread {
            val r = runCatching {
                contentResolver.openInputStream(uri)?.use { IncomingFile.readText(it, com.navapp.auto.data.RoutePackage.MAX_BYTES) }
                    ?: error("파일을 열 수 없습니다")
            }
            runOnUiThread {
                r.onSuccess { text ->
                    Log.i(TAG, "경로 파일 받음: $name (${text.length}자)")
                    pendingRouteFile = JSONObject().put("text", text).put("name", name)
                    deliverRouteFile()
                }.onFailure {
                    Log.w(TAG, "경로 파일을 읽지 못함: $name", it)
                    Toast.makeText(this, "경로 파일을 읽지 못했습니다: ${it.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun deliverRouteFile() {
        val f = pendingRouteFile ?: return
        if (!webReady) {
            Toast.makeText(this, "차량·이름을 고르고 입장하면 받은 경로를 보여 드립니다", Toast.LENGTH_LONG).show()
            return
        }
        pendingRouteFile = null
        call("onRoutePackageFile", f)
    }

    override fun onDestroy() {
        EventRecorder.onState = null
        EventRecorder.onPhoneMessage = null
        AppState.webAlive = false
        AppState.removeListener(stateListener)
        LocationService.stop(this, holder = "phone")
        web.destroy()
        super.onDestroy()
    }

    /** 뒤로 가기는 앱을 닫지 않고 뒤로 보낸다 — 기록·안내가 이어진다 (Android 12 이하) */
    @SuppressLint("GestureBackNavigation")   // Android 13+ 는 onCreate 에서 OnBackInvokedCallback 으로 처리한다
    @Deprecated("Activity 기본 API")
    override fun onBackPressed() {
        moveTaskToBack(true)
    }

    /* ── 앱 → 웹 ── */

    /** 상태가 바뀔 때마다 웹에 필요한 것만 보낸다 */
    private fun pushToWeb() {
        val loc = AppState.location
        if (loc != null && loc !== lastFixSent) {
            lastFixSent = loc
            // 카카오 지도(디버그)는 웹의 3초 동기화를 기다리지 않고 GPS 를 받자마자 옮긴다
            kakaoMap?.let { map -> runCatching {
                (kakaoMoveTo ?: map.javaClass.getMethod("moveTo", Double::class.javaPrimitiveType, Double::class.javaPrimitiveType)
                    .also { kakaoMoveTo = it }).invoke(map, loc.latitude, loc.longitude)
            } }
            call("onFix", JSONObject().apply {
                put("lat", loc.latitude); put("lng", loc.longitude); put("acc", loc.accuracy.toDouble())
                if (loc.hasSpeed()) put("speed", loc.speed.toDouble())
                if (loc.hasBearing() && loc.hasSpeed() && loc.speed > 0.5f) put("heading", loc.bearing.toDouble())
                // 위치 출처 — 웹 기록 행의 '위치 출처'·'정밀 GNSS 품질' (태블릿 GPS 면 정밀 아님이 남는다)
                if (AppState.locationFromGnss) {
                    put("src", "gnss")
                    AppState.gnssFix?.let { f -> put("gq", f.qualityLabel); f.satellites?.let { put("sats", it) } }
                } else put("src", "phone")
            })
        }
        val sel = AppState.selection
        val legKey = sel?.let { it.scenario.key + "#" + it.scenario.legs.indexOf(it.leg) }
        if (legKey != lastLegKey) {
            // 앱이 스스로 다음 구간으로 넘어갔을 때만 웹 화면을 옮긴다 (웹이 고른 것은 웹이 이미 보여 주고 있다)
            if (sel != null && AppState.lastChangeAutomatic) {
                call("onLegAdvanced", JSONObject().put("key", sel.scenario.key).put("legIndex", sel.scenario.legs.indexOf(sel.leg)))
            }
            lastLegKey = legKey
        }
        val g = AppState.guidance.active
        if (g != lastGuidance) {
            if (lastGuidance != null) call("onGuidance", JSONObject().put("active", g)
                .put("finished", !g && AppState.guidance.lastStopReason == Guidance.StopReason.FINISHED))
            lastGuidance = g
        }
        val v = AppState.guidance.voiceOn
        if (v != lastVoice) {
            if (lastVoice != null) call("onVoice", JSONObject().put("on", v))
            lastVoice = v
        }
        if (AppState.eventsSeq != lastEventsSeq) {
            // 📍 이벤트가 늘었다 — 📥 주행기록지 버튼의 보낼 기록 수를 다시 센다
            lastEventsSeq = AppState.eventsSeq
            web.evaluateJavascript("typeof renderLogCount === 'function' && renderLogCount()", null)
        }
        if (AppState.uploadRequestSeq != lastUploadSeq) {
            // 차량 화면의 '엑셀 → 드라이브' 버튼 — 웹앱이 오늘 엑셀을 만들어 save 로 넘겨준다
            lastUploadSeq = AppState.uploadRequestSeq
            uploadFromCar = true
            web.evaluateJavascript("typeof downloadTodayLog === 'function' && downloadTodayLog()", null)
        }
    }

    private fun call(fn: String, data: JSONObject) {
        val arg = JSONObject.quote(data.toString())
        web.evaluateJavascript("window.NavAppBridge && window.NavAppBridge.$fn($arg)", null)
    }

    private fun note(text: String) = call("onNote", JSONObject().put("text", text))

    /* ── 웹 → 앱 ── */

    private inner class Bridge {
        /** 웹이 보내는 모든 요청 — 메인 스레드에서 처리한다 */
        @JavascriptInterface
        fun post(type: String, json: String) {
            web.post { handle(type, runCatching { JSONObject(json) }.getOrElse { JSONObject() }) }
        }

        // 주행기록 저장소 (TripLogStore) — 웹앱 IndexedDB 대신. 화면이 꺼져 있어도 바로 저장되고 바로 읽힌다.
        // JavaBridge 스레드에서 동기로 불린다 (웹 쪽은 값을 바로 받는다).
        @JavascriptInterface fun logAppend(json: String): Boolean = runCatching { AppState.tripLog.append(json) }.getOrDefault(false)
        @JavascriptInterface fun logAll(): String = runCatching { AppState.tripLog.allJson() }.getOrDefault("[]")
        @JavascriptInterface fun logCount(): Int = runCatching { AppState.tripLog.count() }.getOrDefault(0)
        /** 아직 엑셀로 보내지 않은 카카오 안내 기록 수 */
        @JavascriptInterface fun kakaoTripPending(): Int = runCatching { KakaoTripRecorder.pendingCount(this@WebActivity) }.getOrDefault(0)
        // 차량별 — 주행기록은 태블릿 하나에 쌓이지만 차량마다 따로 세고 따로 올린다 (다른 차량 기록이 섞여 올라가지 않게)
        @JavascriptInterface fun logCountFor(vehicle: String): Int = runCatching { AppState.tripLog.countFor(vehicle) }.getOrDefault(0)
        @JavascriptInterface fun logAllFor(vehicle: String): String = runCatching { AppState.tripLog.allJsonFor(vehicle) }.getOrDefault("[]")
        /** 태블릿 화면 📍 버튼 — 차량 화면 📍 와 같다 (휴대폰 마이크). 마이크 권한이 없으면 시각·위치만 남기고 권한을 묻는다 */
        @JavascriptInterface fun eventMark() {
            web.post {
                EventRecorder.onButton(null)
                if (!EventRecorder.hasMicPermission()) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_PERM)
            }
        }
        @JavascriptInterface fun eventState(): String = EventRecorder.state
        // 📡 정밀 GNSS (로깅 PC) — 관리자 메뉴
        @JavascriptInterface fun gnssConfig(): String = AppState.gnss?.config ?: "off"
        /** 연결 방식 저장 — 성공이면 "", 형식이 틀리면 이유 */
        @JavascriptInterface fun gnssSetConfig(text: String): String = runCatching {
            AppState.gnss?.setConfig(text); ""
        }.getOrElse { it.message ?: "형식이 틀렸어요" }
        @JavascriptInterface fun gnssStatus(): String = runCatching {
            val link = AppState.gnss
            JSONObject().apply {
                put("config", link?.config ?: "off")
                put("link", link?.status ?: "없음")
                put("lines", link?.lines ?: 0)
                put("source", AppState.positionSource.kind.label)
                AppState.gnssFix?.let { f ->
                    put("quality", f.qualityLabel); put("acc", f.accuracyM)
                    f.satellites?.let { put("sats", it) }
                }
                // null: 아직 안 넣어 봄 · false: 모의 위치 앱으로 지정 안 됨 (카카오는 태블릿 GPS 를 씀)
                // 카카오 SDK 에 직접 넣은 횟수 · 태블릿 GPS 막기(모의 위치 앱 지정) 여부
                put("kakaoFed", AppState.kakaoFeed.fed)
                put("kakao", when (AppState.gnssToKakao) { true -> "ok"; false -> "denied"; null -> "unknown" })
            }.toString()
        }.getOrDefault("{}")
        // 📍 운전자 이벤트 (EventRecorder) — 주행기록 엑셀의 '이벤트' 시트. 안 올린 것만
        @JavascriptInterface fun eventPendingFor(vehicle: String): Int = runCatching { EventRecorder.store.pendingCount(vehicle) }.getOrDefault(0)
        /** {name, ids, cols, rows} — 없으면 "" */
        @JavascriptInterface fun eventSheetFor(vehicle: String): String = runCatching { EventRecorder.store.sheetFor(vehicle)?.toString() }.getOrNull() ?: ""
        @JavascriptInterface fun kakaoTripPendingFor(vehicle: String): Int = runCatching { KakaoTripRecorder.pendingCount(this@WebActivity, vehicle) }.getOrDefault(0)
        /** 차량별로 남은(안 올린) 기록 — {"토레스 1호차": {"log": 120, "kakao": 1}} */
        @JavascriptInterface fun pendingByVehicle(): String = runCatching {
            val out = JSONObject()
            AppState.tripLog.pendingByVehicle().forEach { (v, n) -> out.put(v, (out.optJSONObject(v) ?: JSONObject()).put("log", n)) }
            KakaoTripRecorder.pendingByVehicle(this@WebActivity).forEach { (v, n) -> out.put(v, (out.optJSONObject(v) ?: JSONObject()).put("kakao", n)) }
            EventRecorder.store.pendingByVehicle().forEach { (v, n) -> out.put(v, (out.optJSONObject(v) ?: JSONObject()).put("event", n)) }
            out.toString()
        }.getOrDefault("{}")
        @JavascriptInterface fun logDeleteUpTo(upTo: String): Int = runCatching { AppState.tripLog.deleteUpTo(upTo) }.getOrDefault(0)
        @JavascriptInterface fun logDeleteIds(json: String): Int = runCatching {
            val arr = org.json.JSONArray(json)
            AppState.tripLog.deleteIds((0 until arr.length()).map { arr.getString(it) }.toSet())
        }.getOrDefault(-1)
        @JavascriptInterface fun logClear() { runCatching { AppState.tripLog.clear() } }

        // 이 앱은 save 의 tripLog 표시로 주행기록을 알아본다 — 웹이 이걸 보고 '3호차_20261027_삼성동.xlsx' 같은 새 이름을 쓴다.
        // 없는 예전 APK 에는 웹이 예전 이름('주행기록_…')을 보낸다 (이름으로만 드라이브 업로드를 정했으므로).
        @JavascriptInterface fun namedTripLog(): Boolean = true
        @JavascriptInterface fun kakaoAvailable(): Boolean = debuggable()
        /** 구간 이어 달리기(kakaoPrepareNext·kakaoAdvance)를 아는 앱인지 — 웹은 이게 있을 때만 다음 구간을 미리 준비한다 */
        @JavascriptInterface fun kakaoHandoff(): Boolean = debuggable()
        /** 태블릿의 다크 모드 설정 — 웹 화면 테마 '자동'이 따른다 */
        @JavascriptInterface fun systemDark(): Boolean = isSystemDark()
        /**
         * 카카오 안내 기록을 엑셀 시트로 — 주행기록 엑셀에 시트로 덧붙인다.
         * 기록이 길면 몇 초 걸려 화면이 멈추지 않게 따로 만든다: Start → (다 되면 웹에 onKakaoTripSheets) → Take 로 받는다.
         */
        @JavascriptInterface fun kakaoTripSheetsStart(): Boolean = kakaoTripSheetsStartFor("")
        /** vehicle: 이 차량의 안내 기록만 시트로 ("" 이면 전부 — 예전 웹) */
        @JavascriptInterface fun kakaoTripSheetsStartFor(vehicle: String): Boolean {
            val guiding = kakaoGuiding
            Thread {
                val text = try {
                    val sessions = KakaoTripRecorder.exportable(this@WebActivity, guiding, vehicle.ifBlank { null })
                    if (sessions.isEmpty()) "" else KakaoTripSheets.build(sessions).toString()
                } catch (e: Throwable) { Log.w(TAG, "카카오 기록 시트 만들기 실패", e); "" }
                kakaoSheets = text
                web.post { call("onKakaoTripSheets", JSONObject()) }
            }.start()
            return true
        }
        @JavascriptInterface fun kakaoTripSheetsTake(): String = (kakaoSheets ?: "").also { kakaoSheets = null }

        /**
         * 📣 관리자 알림 — 계획·확정 경로를 적용했다는 기록(JSON)을 드라이브 <n>호차/1. 추천 시나리오 에 올린다.
         * 관리자 PC 의 Route Viewer 가 이 파일(routeapplied_*.json)을 보고 윈도우 알림을 띄운다. 결과 → onRouteAppliedNotice({noticeId, ok})
         */
        @JavascriptInterface fun routeAppliedNotice(json: String): Boolean {
            val d = runCatching { JSONObject(json) }.getOrNull() ?: return false
            val noticeId = d.optString("noticeId")
            if (d.optString("format") != "nav-app-route-applied" || !Regex("^[A-Za-z0-9._-]{4,80}$").matches(noticeId)) return false
            val vehicle = d.optString("vehicle").ifBlank { AppState.session?.first.orEmpty() }
            if (vehicle.isBlank()) return false
            d.put("vehicle", vehicle)
            val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
                .apply { timeZone = java.util.TimeZone.getTimeZone("Asia/Seoul") }.format(java.util.Date())
            val name = "routeapplied_${vehicle.replace(Regex("\\s+"), "")}_${stamp}_$noticeId.json"
            val bytes = d.toString(2).toByteArray(Charsets.UTF_8)
            runOnUiThread {
                DriveUploader.upload(this@WebActivity, name, "application/json", bytes, vehicle, DriveApi.PLAN_FOLDER) { ok, msg ->
                    Log.i(TAG, "관리자 알림 $name: $ok $msg")
                    call("onRouteAppliedNotice", JSONObject().put("noticeId", noticeId).put("ok", ok).put("message", msg))
                }
            }
            return true
        }

        /** 드라이브의 추천 경로 목록 → onDriveRoutes({ok, files | message}) */
        @JavascriptInterface fun driveRoutesList(vehicle0: String): Boolean {
            val vehicle = vehicle0.ifBlank { AppState.session?.first.orEmpty() }
            if (vehicle.isBlank()) return false
            runOnUiThread {
                DriveUploader.listRoutes(this@WebActivity, vehicle) { ok, out ->
                    val d = JSONObject().put("ok", ok)
                    if (ok) d.put("files", org.json.JSONArray(out)) else d.put("message", out)
                    call("onDriveRoutes", d)
                }
            }
            return true
        }

        /** 추천 경로 파일 하나를 받아 파일로 연 것과 같은 길(onRoutePackageFile)로 넘긴다 — 실패하면 onDriveRoutes({ok:false}) */
        @JavascriptInterface fun driveRouteFetch(id: String, name: String): Boolean {
            if (id.isBlank()) return false
            runOnUiThread {
                DriveUploader.fetchRoute(this@WebActivity, id, com.navapp.auto.data.RoutePackage.MAX_BYTES) { ok, out ->
                    if (ok) {
                        Log.i(TAG, "드라이브 추천 경로 받음: $name (${out.length}자)")
                        pendingRouteFile = JSONObject().put("text", out).put("name", name)
                        deliverRouteFile()
                    } else call("onDriveRoutes", JSONObject().put("ok", false).put("message", out))
                }
            }
            return true
        }
    }

    private fun handle(type: String, d: JSONObject) {
        when (type) {
            "ready" -> {
                AppState.setSession(d.optString("vehicle") to d.optString("user"))
                ensureLocation()
                // 휴대폰 화면이 주인 — 재생·음성 상태를 웹에 맞춘다 (예전 상태가 남아 있어도 어긋나지 않게)
                if (d.has("voice") && d.optBoolean("voice") != AppState.guidance.voiceOn) AppState.setVoice(d.optBoolean("voice"))
                if (d.has("playing")) {
                    val playing = d.optBoolean("playing")
                    if (playing && !AppState.guidance.active) AppState.resumeGuidance()
                    if (!playing && AppState.guidance.active) AppState.stopGuidance(Guidance.StopReason.USER)
                }
                // 웹 화면과 앱의 처음 상태를 맞춘다
                lastGuidance = null; lastVoice = null
                pushToWeb()
                if (replayPending) {
                    replayPending = false
                    // 웹이 고른 구간(select)이 먼저 처리되도록 한 박자 늦춘다
                    web.postDelayed({ if (AppState.selection != null) AppState.replay.start(40.0) }, 2000)
                }
                if (driveTestPending) {
                    driveTestPending = false
                    driveTest = true; uploadFromCar = true
                    web.evaluateJavascript("downloadTodayLog()", null)
                }
                webReady = true
                deliverRouteFile()   // 입장 전에 받아 둔 경로 파일
            }
            "select" -> AppState.selectFromWeb(
                key = d.optString("key"),
                legId = d.optString("legId").takeIf { it.isNotEmpty() && it != "null" },
                legIndex = d.optInt("legIndex", 0),
                sector = d.optBoolean("sector"),
            ).also { AppState.note?.let { note(it) } }
            "play" -> {
                if (d.optBoolean("playing")) {
                    if (!AppState.startGuidance() && AppState.note == null) note("차량 안내를 시작할 수 없습니다")
                } else {
                    AppState.stopGuidance(Guidance.StopReason.USER)
                }
            }
            "voice" -> AppState.setVoice(d.optBoolean("on", true))
            "speak" -> AppState.speakInfo(d.optString("text"))
            "save" -> onSave(d)
            // 확정 경로 — Android 가 다시 검증해 저장하고 안내·차량 화면에 쓴다. 실패하면 웹 화면에 이유를 알린다
            "routePackage" -> runCatching { AppState.setRoutePackage(d.optString("text")) }
                .onSuccess { note(it) }
                .onFailure { note("Android 가 확정 경로를 받지 않았습니다: ${it.message}") }
            "routePackageClear" -> AppState.clearRoutePackage()
            "kakaoMapBounds" -> updateKakaoMap(d)
            "kakaoMapTouch" -> { mapTouchBlocked = d.optBoolean("blocked"); if (mapTouchBlocked) forwardingMapGesture = false }
            "kakaoClearPreview" -> kakaoMap?.let { map -> runCatching { map.javaClass.getMethod("clearPreview").invoke(map) } }
            "kakaoRoute" -> {
                val map = kakaoMap
                if (map == null) call("onKakaoRoute", JSONObject().put("requestId", d.optString("requestId")).put("ok", false).put("reason", "no_map"))
                else runCatching { map.javaClass.getMethod("requestRoute", String::class.java).invoke(map, d.toString()) }
                    .onFailure { call("onKakaoRoute", JSONObject().put("requestId", d.optString("requestId")).put("ok", false).put("reason", "request_failed")) }
            }
            "kakaoPreview" -> kakaoMap?.let { map -> runCatching { map.javaClass.getMethod("requestPreview", String::class.java).invoke(map, d.toString()) } }
            "theme" -> {
                kakaoDark = d.optBoolean("dark", false)
                applySystemBarIcons(light = !kakaoDark)
                kakaoMap?.let { map -> runCatching { map.javaClass.getMethod("setDark", Boolean::class.javaPrimitiveType).invoke(map, kakaoDark) } }
            }
            "kakaoGuideStop" -> kakaoMap?.let { map -> runCatching { map.javaClass.getMethod("stopGuide").invoke(map) } }
            // 구간 이어 달리기 — 끝 200m 전 다음 구간 경로 준비 · 끝점 도착 시 안내를 끊지 않고 전환
            "kakaoPrepareNext" -> kakaoMap?.let { map -> runCatching {
                val payload = JSONObject(d.toString()).put("vehicle", AppState.session?.first ?: "")
                map.javaClass.getMethod("prepareNextLeg", String::class.java).invoke(map, payload.toString()) } }
            "kakaoAdvance" -> kakaoMap?.let { map -> runCatching { map.javaClass.getMethod("advanceLeg", String::class.java).invoke(map, d.toString()) } }
            "kakaoMapFollow" -> kakaoMap?.let { map -> runCatching { map.javaClass.getMethod("resumeFollow").invoke(map) } }
            "kakaoGuide" -> {
                val latitude = d.optDouble("latitude", Double.NaN)
                val longitude = d.optDouble("longitude", Double.NaN)
                if (!debuggable() || latitude !in 33.0..39.5 || longitude !in 124.0..132.0 || AppState.session == null) {
                    note("\uce74\uce74\uc624 \uc548\ub0b4\ub97c \uc2dc\uc791\ud560 \uc218 \uc5c6\uc2b5\ub2c8\ub2e4")
                } else if (kakaoMap != null && runCatching {
                        // 메인 화면 지도 칸에서 바로 안내한다 — 별도 화면으로 넘어가지 않는다
                        val payload = JSONObject(d.toString()).put("vehicle", AppState.session?.first ?: "")
                        kakaoMap!!.javaClass.getMethod("startGuide", String::class.java).invoke(kakaoMap, payload.toString())
                    }.isSuccess) {
                    // 시작 요청 완료 — 진행 상태는 onKakaoGuide 로 웹에 알린다
                } else {
                    val intent = Intent().setClassName(this, "$packageName.phone.KakaoSdkTestActivity")
                        .putExtra("navappIntegrated", true)
                        .putExtra("latitude", latitude).putExtra("longitude", longitude)
                        .putExtra("startLatitude", d.optDouble("startLatitude", Double.NaN)).putExtra("startLongitude", d.optDouble("startLongitude", Double.NaN))
                        .putExtra("vehicle", AppState.session?.first ?: "")
                        .putExtra("scenario", d.optString("scenario").take(200))
                        .putExtra("legId", d.optString("legId").take(200))
                        .putExtra("destination", d.optString("destination").take(200))
                        .putExtra("waypoints", (d.optJSONArray("waypoints") ?: org.json.JSONArray()).toString())
                    runCatching { startActivity(intent) }.onFailure { note("\uce74\uce74\uc624 \uc548\ub0b4 \ud654\uba74\uc744 \uc5f4 \uc218 \uc5c6\uc2b5\ub2c8\ub2e4") }
                }
            }
            "status" -> startActivity(Intent(this, MainActivity::class.java))
            "logout" -> { AppState.setSession(null); webReady = false }
            else -> Log.w(TAG, "알 수 없는 요청: $type")
        }
    }

    /**
     * 웹앱이 만든 파일 저장 — 다운로드 폴더에 두고,
     * 주행기록 엑셀은 구글 드라이브 Torres/<n호차>/ 에도 올린다.
     * 휴대폰에서 누른 저장은 공유 창도 띄우고, 차량 버튼으로 만든 것은 결과를 차량 화면에 알린다.
     */
    /** 화면 어디든 손가락 하나로 빠르게 두 번 톡톡 → 📍 기록 (DoubleTapDetector) */
    private val doubleTap by lazy { com.navapp.auto.event.DoubleTapDetector(slopPx = 24f * resources.displayMetrics.density) }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        // 📍 두 번 탭 — 입장한 뒤, 웹의 창(설정 메뉴·팝업)이 떠 있지 않을 때만 (글자 입력·창 안 조작을 방해하지 않게)
        if (AppState.session != null && !mapTouchBlocked) {
            val a = when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> com.navapp.auto.event.DoubleTapDetector.Action.DOWN
                MotionEvent.ACTION_POINTER_DOWN -> com.navapp.auto.event.DoubleTapDetector.Action.POINTER_DOWN
                MotionEvent.ACTION_MOVE -> com.navapp.auto.event.DoubleTapDetector.Action.MOVE
                MotionEvent.ACTION_UP -> com.navapp.auto.event.DoubleTapDetector.Action.UP
                MotionEvent.ACTION_CANCEL -> com.navapp.auto.event.DoubleTapDetector.Action.CANCEL
                else -> null
            }
            if (a != null) when (doubleTap.onTouch(a, event.eventTime, event.rawX, event.rawY)) {
                com.navapp.auto.event.DoubleTapDetector.Decision.TRIGGER -> {
                    Log.i(TAG, "두 번 탭 → 📍")
                    root.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    EventRecorder.onButton(null)
                    if (!EventRecorder.hasMicPermission()) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_PERM)
                    return true
                }
                com.navapp.auto.event.DoubleTapDetector.Decision.CONSUME -> return true
                com.navapp.auto.event.DoubleTapDetector.Decision.PASS -> Unit
            }
        } else doubleTap.reset()
        val map = kakaoMap
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val location = IntArray(2)
            root.getLocationInWindow(location)
            val x = event.x - location[0]
            val y = event.y - location[1]
            // 안내 중에는 웹 지도 도구 버튼을 숨기므로 지도 칸 전체를 카카오 안내 화면이 받는다
            val toolbarWidth = if (kakaoGuiding) 0f else 64f * resources.displayMetrics.density
            forwardingMapGesture = !mapTouchBlocked && map != null && map.visibility == View.VISIBLE &&
                x >= map.left && x < map.right - toolbarWidth && y >= map.top && y < map.bottom
        }
        if (forwardingMapGesture && map != null) {
            val location = IntArray(2)
            root.getLocationInWindow(location)
            val copy = MotionEvent.obtain(event)
            copy.offsetLocation(-location[0].toFloat() - map.left, -location[1].toFloat() - map.top)
            val handled = map.dispatchTouchEvent(copy)
            copy.recycle()
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) forwardingMapGesture = false
            if (handled) return true
        }
        return super.dispatchTouchEvent(event)
    }

    fun onKakaoPreview(data: JSONObject) = call("onKakaoPreview", data)
    fun onKakaoRoute(data: JSONObject) = call("onKakaoRoute", data)

    /** 라이트 테마면 상태 표시줄·내비게이션 바 아이콘을 어둡게 (밝은 화면 위 흰 아이콘은 안 보인다) */
    @Suppress("DEPRECATION")
    private fun applySystemBarIcons(light: Boolean) {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (light) mask else 0, mask)
        } else {
            val flags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            val v = window.decorView
            v.systemUiVisibility = if (light) v.systemUiVisibility or flags else v.systemUiVisibility and flags.inv()
        }
    }

    private fun isSystemDark(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    /** 태블릿 다크 모드를 바꿨다 (uiMode 는 configChanges 라 화면을 다시 만들지 않는다) — 웹 '자동' 테마가 따라간다 */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::web.isInitialized) call("onSystemTheme", JSONObject().put("dark", isSystemDark()))
    }

    /** 지도 칸 카카오 안내 상태(waiting_gps·searching·started·failed·ended)를 웹에 알린다 */
    fun onKakaoGuide(data: JSONObject) {
        // 구간 전환 알림(next_ready·next_failed·advanced)은 안내 중 상태를 바꾸지 않는다
        val state = data.optString("state")
        if (state !in setOf("next_ready", "next_failed", "advanced")) kakaoGuiding = state == "started"
        call("onKakaoGuide", data)
    }

    private fun updateKakaoMap(d: JSONObject) {
        if (!debuggable()) return
        val viewport = d.optDouble("viewport", 0.0)
        val w = d.optDouble("width", 0.0)
        val h = d.optDouble("height", 0.0)
        if (viewport <= 0 || w <= 0 || h <= 0 || web.width <= 0) { kakaoMap?.visibility = View.GONE; return }
        val ratio = web.width / viewport
        val left = (d.optDouble("left", 0.0) * ratio).toInt()
        val top = (d.optDouble("top", 0.0) * ratio).toInt()
        val width = (w * ratio).toInt().coerceAtMost(web.width)
        val height = (h * ratio).toInt().coerceAtMost(web.height)
        if (width <= 0 || height <= 0 || left < 0 || top < 0 || left + width > web.width + 2 || top + height > web.height + 2) return
        val map = kakaoMap ?: try {
            val c = Class.forName("$packageName.phone.KakaoEmbeddedMap")
            (c.getConstructor(Activity::class.java).newInstance(this) as View).also {
                kakaoMap = it
                root.addView(it, 0)
                runCatching { c.getMethod("setDark", Boolean::class.javaPrimitiveType).invoke(it, kakaoDark) }
            }
        } catch (error: Exception) { Log.w(TAG, "Kakao map initialization failed", error); return }
        val previous = map.layoutParams as? FrameLayout.LayoutParams
        if (previous == null || previous.width != width || previous.height != height || previous.leftMargin != left || previous.topMargin != top) {
            map.layoutParams = FrameLayout.LayoutParams(width, height).apply { leftMargin = left; topMargin = top }
        }
        map.visibility = View.VISIBLE
        val lat = d.optDouble("latitude", Double.NaN)
        val lon = d.optDouble("longitude", Double.NaN)
        if (lat in 33.0..39.5 && lon in 124.0..132.0) runCatching {
            // 웹이 넘기는 위치(구간 출발지 등)는 현재 위치를 아직 모를 때만 쓴다 — 처음 지도는 현재 위치
            map.javaClass.getMethod("moveToHint", Double::class.javaPrimitiveType, Double::class.javaPrimitiveType).invoke(map, lat, lon)
        }
    }

    private fun onSave(d: JSONObject) {
        // 추천 수집 주행 결과(driveresult_*.json)·TMAP 탐색 결과(routecheck_*.json) — 주행기록 엑셀처럼 드라이브 Torres/<n호차>/ 에 올린다.
        // 엑셀 업로드 순서(차량 버튼·기록 초기화)와 섞이지 않게 따로 처리한다 — 기록을 지우지 않고, 공유 창도 띄우지 않는다.
        if (d.optString("name").let { it.startsWith("driveresult_") || it.startsWith("routecheck_") }) { saveDriveResult(d); return }
        val fromCar = uploadFromCar
        val test = driveTest
        uploadFromCar = false; driveTest = false
        val name = (if (test) "시험_" else "") + d.optString("name", "파일")
        if (d.optBoolean("empty")) {
            // 업로드 실패로 오해하지 않게 — 올릴 기록 자체가 없다는 것과 그 이유(GPS)를 같이 알린다
            val msg = if (AppState.location == null) "주행기록 0건 — GPS가 아직 안 잡혀 올릴 파일이 없습니다 (실외에서 1초마다 기록)"
                      else "주행기록 0건 — 올릴 파일이 없습니다 (입장 후 1초마다 기록)"
            Log.i(TAG, "저장 요청: 기록 없음 (GPS ${if (AppState.location == null) "없음" else "있음"})")
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            if (fromCar) AppState.carMessage(msg)
            return
        }
        val mime = d.optString("mime", "application/octet-stream")
        val bytes = android.util.Base64.decode(d.optString("base64"), android.util.Base64.DEFAULT)
        // 주행기록: 웹이 tripLog 로 알려 준다 (새 이름). '주행기록_' 이름은 예전 웹앱과 맞추려고 남긴다
        val drive = d.optBoolean("tripLog") || name.startsWith("주행기록_") || test
        val r = FileSaver.save(this, name, mime, bytes, unique = drive)
        Log.i(TAG, "저장: $name ${bytes.size}B → ${r ?: "실패"} (차량 버튼=$fromCar)")
        if (r == null) Toast.makeText(this, "파일을 저장하지 못했습니다", Toast.LENGTH_LONG).show()
        else {
            Toast.makeText(this, "다운로드 폴더에 저장했습니다: $name", Toast.LENGTH_LONG).show()
            val confirmExportId = d.optString("confirmExportId")
            if (drive && confirmExportId.isNotEmpty()) call("onTripLogSaved", JSONObject().put("exportId", confirmExportId))
            // 엑셀에 넣은 카카오 안내 기록은 내보낸 것으로 옮긴다 (원본은 exported/ 에 보관) — 주행기록처럼 다음 엑셀에 다시 들어가지 않게
            val kakao = d.optJSONArray("kakaoSessions")
            if (drive && !test && confirmExportId.isNotEmpty() && kakao != null) runCatching {
                KakaoTripRecorder.archive(this, (0 until kakao.length()).mapNotNull { kakao.optJSONObject(it) }
                    .associate { it.optString("id") to it.optLong("bytes") })
            }.onFailure { Log.w(TAG, "카카오 기록 보관 실패", it) }
            // 주행기록은 드라이브로 올라가므로 공유 창을 띄우지 않는다 (공유 창이 덮고 있으면 구글 허용 결과도 늦게 온다)
            if (!fromCar && !drive) FileSaver.share(this, r, mime, name)
        }
        if (drive) {
            // 드라이브에 올라간 뒤에만 기록을 초기화한다 — 실패하면 기록이 그대로 남아 다시 올릴 수 있다
            val resetUpTo = d.optString("resetUpTo").takeIf { it.isNotEmpty() && !test }
            // 폴더는 입장할 때 고른 차량 — 엑셀을 만든 웹앱의 값을 먼저 쓴다. 모르면 올리지 않는다 (엉뚱한 폴더 방지)
            val vehicle = d.optString("vehicle").ifBlank { AppState.session?.first.orEmpty() }
            if (vehicle.isBlank()) {
                val msg = "차량을 알 수 없어 드라이브에 올리지 않았습니다 — 다시 입장해 주세요 (기록은 그대로 있습니다)"
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                AppState.carMessage(msg)
                return
            }
            val eventIds = d.optJSONArray("eventIds")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
            DriveUploader.upload(this, name, mime, bytes, vehicle) { ok, msg ->
                // 📍 이벤트: 엑셀이 드라이브에 올라간 뒤에만 '올림'으로 표시하고, 음성 파일을 따로 올린다
                if (ok && !test) {
                    if (eventIds.isNotEmpty()) EventRecorder.store.markExported(eventIds)
                    // 이틀 넘은, 다 올린 📍 기록은 휴대폰에서 정리한다
                    EventRecorder.store.pruneDone(java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul")).minusDays(2).toString())
                    uploadEventAudio(vehicle)
                    AppState.notifyEventsChanged()
                }
                if (ok && resetUpTo != null) {
                    // 리셋은 Android 가 직접 한다 — 웹이 가려져 있어도 바로 지워진다. 웹에는 화면 갱신만 알린다
                    val n = runCatching { AppState.tripLog.deleteUpTo(resetUpTo) }.getOrDefault(0)
                    Log.i(TAG, "기록 리셋: ${n}건 (~$resetUpTo)")
                    call("onUploaded", JSONObject().put("upTo", resetUpTo))
                }
                val text = if (ok && resetUpTo != null) "$msg — 기록을 초기화했습니다" else msg
                Toast.makeText(this, text, Toast.LENGTH_LONG).show()
                AppState.carMessage(text)
            }
        }
    }

    /**
     * 📍 이벤트 음성(WAV)을 드라이브 Torres/<n호차>/3. 이벤트 음성/ 에 올린다 — 하나씩, 확인된 것만 '올림'으로.
     * 실패한 것은 다음 주행기록 업로드 때 다시 올린다. 휴대폰의 파일은 지우지 않는다.
     */
    private fun uploadEventAudio(vehicle: String) {
        val list = EventRecorder.store.audioPending(vehicle)
        if (list.isEmpty()) return
        Log.i(TAG, "이벤트 음성 ${list.size}개 업로드")
        list.forEach { ev ->
            val f = java.io.File(EventRecorder.audioDir, ev.audio)
            if (!f.isFile) { EventRecorder.store.update(ev.id) { it.copy(audioUploaded = true) }; return@forEach }   // 파일이 없어졌으면 더 올릴 것이 없다
            DriveUploader.upload(this, ev.audio, "audio/wav", f.readBytes(), vehicle, DriveApi.EVENT_AUDIO_FOLDER) { ok, msg ->
                if (ok) {
                    EventRecorder.store.update(ev.id) { it.copy(audioUploaded = true) }
                    // 드라이브에 올라간 음성은 휴대폰에서 지운다 (개인정보 처리방침: 업로드가 끝나면 휴대폰 기록은 지운다)
                    if (!f.delete()) Log.w(TAG, "이벤트 음성 지우기 실패 ${ev.audio}")
                } else Log.w(TAG, "이벤트 음성 업로드 실패 ${ev.audio}: $msg")
            }
        }
    }

    /**
     * 주행 결과 저장 — 다운로드 폴더에 두고 드라이브에도 올린다 (Route Viewer 가 동기화 폴더에서 자동으로 가져간다).
     * 드라이브에 못 올리면(로그인·네트워크) 다운로드 폴더 파일을 카카오톡 등으로 보내면 된다.
     */
    private fun saveDriveResult(d: JSONObject) {
        val name = d.optString("name")
        val mime = d.optString("mime", "application/json")
        val bytes = android.util.Base64.decode(d.optString("base64"), android.util.Base64.DEFAULT)
        val r = FileSaver.save(this, name, mime, bytes)
        Log.i(TAG, "주행 결과 저장: $name ${bytes.size}B → ${r ?: "실패"}")
        val vehicle = AppState.session?.first.orEmpty()
        if (vehicle.isBlank()) {
            Toast.makeText(this, "주행 결과를 다운로드 폴더에 저장했습니다 (차량을 몰라 드라이브에는 올리지 않음)", Toast.LENGTH_LONG).show()
            return
        }
        DriveUploader.upload(this, name, mime, bytes, vehicle) { ok, msg ->
            val text = if (ok) "주행 결과를 드라이브에 올렸습니다" else "주행 결과 업로드 실패 — 다운로드 폴더에 있습니다 ($msg)"
            Toast.makeText(this, text, Toast.LENGTH_LONG).show()
            AppState.carMessage(text)
        }
    }

    /* ── 권한·위치 ── */

    private fun ensureLocation() {
        val hasLocation = LocationService.hasLocationPermission(this)
        if (hasLocation) LocationService.start(this, holder = "phone")
        val perms = mutableListOf<String>()
        if (!hasLocation) {
            perms += listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
        }
        // 📍 이벤트 녹음 — 한 번만 묻는다 (거절해도 📍 는 시각·위치만 남기며 동작한다)
        val askedMic = getSharedPreferences("perm", MODE_PRIVATE).getBoolean("askedMic", false)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED && !askedMic) {
            perms += Manifest.permission.RECORD_AUDIO
            getSharedPreferences("perm", MODE_PRIVATE).edit().putBoolean("askedMic", true).apply()
        }
        if (perms.isNotEmpty()) requestPermissions(perms.toTypedArray(), REQ_PERM)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERM) {
            if (LocationService.hasLocationPermission(this)) LocationService.start(this, holder = "phone")
            else if (permissions.any { it == Manifest.permission.ACCESS_FINE_LOCATION || it == Manifest.permission.ACCESS_COARSE_LOCATION })
                Toast.makeText(this, "위치 권한이 없으면 GPS 기록과 안내를 할 수 없습니다", Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Activity 기본 API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        Log.i(TAG, "onActivityResult req=$requestCode result=$resultCode")
        if (requestCode == REQ_FILE) {
            fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data))
            fileCallback = null
        }
        if (requestCode == DriveUploader.REQ_AUTH) DriveUploader.onAuthResult(this, data)
    }

    /* ── 띄울 주소 ── */

    /**
     * 디버그 빌드의 주소 바꾸기(--es webUrl)는 그 실행 한 번만 쓰고 저장하지 않는다
     * — 시험용 주소(localhost 등)가 남아 다음에 열 때 지도가 안 뜨는 일이 없게.
     */
    private fun webUrl(): String {
        getSharedPreferences("dev", MODE_PRIVATE).edit().clear().apply()   // 예전 버전이 저장해 둔 값 정리
        if (debuggable()) return intent?.getStringExtra("webUrl") ?: TEST_URL
        return PROD_URL
    }

    private fun debuggable() = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    private fun asset(name: String, mime: String): WebResourceResponse? = try {
        WebResourceResponse(mime, "utf-8", assets.open(name)).apply {
            responseHeaders = mapOf("Cache-Control" to "no-store")
        }
    } catch (e: Exception) {
        Log.w(TAG, "앱에 넣은 $name 없음 — 배포본을 쓴다", e)
        null
    }

    private companion object {
        const val TAG = "WebActivity"
        const val REQ_PERM = 11
        const val REQ_FILE = 12
        /** 기사들이 쓰는 실사용 배포 주소 (GitHub Pages, Version3) */
        const val PROD_URL = "https://yaaaaangeo.github.io/nav-app/"
        /** 시험용 저장소 (실사용과 저장 공간을 나눠 쓴다) */
        const val TEST_URL = "https://yaaaaangeo.github.io/nav-app-tmapv3-test/"
    }
}
