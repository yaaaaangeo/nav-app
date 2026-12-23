package com.navapp.auto

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.navapp.auto.data.LegRoute
import com.navapp.auto.data.RoadNetwork
import com.navapp.auto.data.RouteRepository
import com.navapp.auto.data.Scenario
import com.navapp.auto.data.withPackage
import com.navapp.auto.nav.DriveController
import com.navapp.auto.nav.Guidance
import com.navapp.auto.nav.Utterance
import com.navapp.auto.voice.SpeechOutput
import com.navapp.auto.nav.Fix
import com.navapp.auto.nav.NavThresholds
import com.navapp.auto.nav.ProgressHint
import com.navapp.auto.data.LatLng
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.abs

/**
 * 휴대폰 화면(MainActivity)과 차량 화면(CarAppService 세션)이 함께 보는 상태.
 *
 * 둘은 같은 앱 프로세스에서 돌기 때문에, 휴대폰에서 구간을 고르면 차량 화면이 바로 바뀐다.
 * 진행 상태(DriveController)도 여기 있어 Android Auto 연결이 끊겼다 다시 붙거나
 * 휴대폰 화면을 오가도 그대로 이어진다. 앱 프로세스가 종료돼도 이어 가도록 진행 위치를 저장한다.
 */
@SuppressLint("StaticFieldLeak")   // applicationContext 만 들고 있다 — Activity 를 잡지 않는다
object AppState {

    data class Selection(val scenario: Scenario, val leg: LegRoute)

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    lateinit var repository: RouteRepository
        private set
    var loaded: RouteRepository.Loaded? = null
        private set
    var roads: RoadNetwork = RoadNetwork.EMPTY
        private set
    var location: Location? = null
        private set
    /** 위치를 받고 있는가 (서비스가 돌고 있는가) */
    var locationActive: Boolean = false
        private set

    /** 구간 진행 — 진행률, 완료, 다음 구간 전환 */
    val drive = DriveController(onAutoAdvance = { sc, idx -> onAutoAdvance(sc, idx) })

    /** 차량 길 안내 — 안내 시작·종료, 다음 회전, 음성 (진행률은 안내를 시작하지 않아도 계속된다) */
    val guidance = Guidance(drive) { u -> output(u) }

    /** 한국어 음성 출력 (TTS) */
    var speech: SpeechOutput? = null
        private set
    /** 마지막으로 말한 안내 (휴대폰 화면 확인용) */
    var lastSpoken: String? = null
        private set
    /** 선택이 없을 때 차량 화면에 보여 줄 이유 (예: 휴대폰에서 자유주행 구역을 골랐다) */
    var note: String? = null
        private set
    /** 휴대폰 웹앱에 입장한 차량·이름. 입장 전(null)에는 차량 화면에 입장 대기 화면(🐑)을 보여 준다 */
    var session: Pair<String, String>? = null
        private set
    /** 확정 경로 패키지 (웹앱이 넘긴 것을 다시 검증한 것). 있으면 경로 목록에 덮어 쓴다 — RoutePackage.kt */
    var routePackage: com.navapp.auto.data.RoutePackage? = null
        private set

    /** 휴대폰에서 고른 시나리오 — 차량 지도는 이 시나리오 전체를 보여 준다 (자유주행 구역 포함) */
    var viewScenario: Scenario? = null
        private set

    fun setSession(s: Pair<String, String>?) {
        if (session == s) return
        session = s
        if (s == null) {
            // 로그아웃·앱 다시 시작 — 안내를 끝내고 입장 대기 화면으로
            stopGuidance(Guidance.StopReason.USER)
            viewScenario = null
        }
        notifyChanged()
    }

    /** 휴대폰 웹앱 화면이 살아 있는가 — 엑셀은 웹앱이 만들기 때문에 차량 버튼은 이때만 동작한다 */
    var webAlive = false
    /** 차량 화면에서 '엑셀 → 드라이브' 버튼을 누른 횟수 — 휴대폰 화면이 바뀌는 것을 보고 처리한다 */
    var uploadRequestSeq = 0
        private set
    private val carMessages = CopyOnWriteArraySet<(String) -> Unit>()
    fun addCarMessageListener(l: (String) -> Unit) { carMessages += l }
    fun removeCarMessageListener(l: (String) -> Unit) { carMessages -= l }
    /** 차량 화면에 잠깐 띄울 문구 (CarToast) */
    fun carMessage(text: String) = main.post { carMessages.forEach { it(text) } }

    /** 차량 화면 버튼 — 오늘 주행기록 엑셀을 만들어 구글 드라이브에 올린다 (휴대폰이 처리) */
    fun requestExcelUpload() {
        android.util.Log.i("AppState", "차량 버튼: 엑셀 → 드라이브 (입장=${session != null}, 휴대폰 앱=$webAlive)")
        when {
            session == null -> carMessage("휴대폰에서 먼저 입장해 주세요")
            !webAlive -> carMessage("휴대폰에서 앱을 열어 주세요")
            else -> {
                uploadRequestSeq++
                carMessage("주행기록을 드라이브에 올리는 중…")
                notifyChanged()
            }
        }
    }
    /** 호스트가 테스트용 자동 주행을 요청했다 (NavigationManagerCallback.onAutoDriveEnabled) */
    var autoDrive = false
        private set

    val selection: Selection?
        get() {
            val sc = drive.scenario ?: return null
            val leg = drive.leg ?: return null
            return Selection(sc, leg)
        }

    /** 마지막 선택 변경이 자동 구간 전환이었나 — 차량 지도는 이때 따라가기를 유지한다 */
    var lastChangeAutomatic = false
        private set

    private lateinit var appContext: Context

    /** 앱 안 웹앱의 주행기록 (웹 IndexedDB 대신 — TripLogStore 참고) */
    val tripLog by lazy { com.navapp.auto.phone.TripLogStore(java.io.File(appContext.filesDir, "trip_log.jsonl")) }
    private var initialized = false

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        appContext = context.applicationContext
        repository = RouteRepository(appContext)
        roads = repository.loadRoads()
        speech = SpeechOutput(appContext) { notifyChanged() }
        com.navapp.auto.event.EventRecorder.init(appContext)
        // 정밀 GNSS — 남아 있을 수 있는 모의 위치를 먼저 걷고(비정상 종료 대비) 받기 시작한다
        mock = com.navapp.auto.gnss.MockLocation(appContext).also { it.cleanup() }
        gnss = com.navapp.auto.gnss.GnssLink(appContext, onFix = { onGnssFix(it) }, onStatus = { notifyChanged() }).also { it.start() }
        guidance.voiceOn = prefs().getBoolean(KEY_VOICE, true)
        reload()
        main.post(ticker)
    }

    /**
     * routes.json 을 다시 읽고, 저장해 둔 선택·진행 위치를 되살린다.
     * 가져온 파일에 그 구간이 없거나 고정경로가 없으면 선택을 해제한다.
     */
    fun reload() {
        val base = repository.load()
        routePackage = loadStoredPackage()
        // 확정 경로가 있으면 그 구간은 패키지 경로를 쓰고, 확정 순서의 "<지역>-P" 시나리오가 생긴다
        val l = base.copy(catalog = base.catalog.withPackage(routePackage))
        loaded = l
        viewScenario = viewScenario?.let { l.catalog.scenario(it.key) }
        val p = prefs()
        val found = l.catalog.find(p.getString(KEY_SC, null), p.getString(KEY_LEG, null))
        if (found != null && found.second.selectable && !found.first.isSector) {
            val (sc, leg) = found
            val fresh = System.currentTimeMillis() - p.getLong(KEY_SAVED_AT, 0) <= NavThresholds.PROGRESS_RESTORE_MAX_AGE_MS
            val hint = if (fresh && p.contains(KEY_PROGRESS))
                ProgressHint(p.getFloat(KEY_PROGRESS, 0f).toDouble(), p.getFloat(KEY_TRAVELED, 0f).toDouble()) else null
            drive.start(sc, sc.legs.indexOf(leg), hint, alreadyCompleted = fresh && p.getBoolean(KEY_COMPLETED, false))
            guidance.onLegSelected()
            // 이 구간에서 이미 한 음성 안내 — 다시 열어도 반복하지 않는다
            val prefix = leg.leg.id + "#"
            guidance.voice.announced.clear()
            guidance.voice.announced += (p.getStringSet(KEY_ANNOUNCED, emptySet()) ?: emptySet()).filter { it.startsWith(prefix) }
            // 안내 중이던 상태 — 말 없이 되살린다 (차량에 다시 연결되면 안내가 이어진다)
            if (fresh && p.getBoolean(KEY_GUIDANCE, false)) guidance.resume()
        } else {
            guidance.stop(Guidance.StopReason.USER)
            drive.stop()
        }
        lastChangeAutomatic = false
        notifyChanged()
    }

    /** 휴대폰에서 구간을 골랐다 — 그 구간 처음부터 진행한다 */
    fun select(scenario: Scenario, leg: LegRoute) {
        require(leg.selectable) { "고정경로가 없는 구간은 고를 수 없습니다" }
        note = null
        drive.start(scenario, scenario.legs.indexOf(leg))
        guidance.onLegSelected()
        guidance.voice.announced.clear()   // 처음부터 다시 — 이 구간 안내를 새로 한다
        lastChangeAutomatic = false
        saveSelection(scenario.key, leg.leg.id)
        saveProgress(force = true)
        notifyChanged()
    }

    /**
     * 휴대폰 웹앱에서 지역·시나리오·구간을 골랐다 (웹이 선택의 주인이다).
     * 지금 진행 중인 구간과 같으면 아무것도 하지 않는다 — 웹 화면을 다시 열거나 앱이 넘긴 구간을 웹이
     * 반영하는 것만으로 진행 상태가 처음부터 다시 시작되지 않게.
     */
    fun selectFromWeb(key: String, legId: String?, legIndex: Int, sector: Boolean) {
        val sc = loaded?.catalog?.scenario(key)
        if (viewScenario?.key != key || viewScenario !== sc) { viewScenario = sc; notifyChanged() }
        val sel = selection
        if (!sector && sel != null && sel.scenario.key == key && sel.leg.leg.id == legId) return
        val leg = sc?.legs?.let { legs -> legs.firstOrNull { it.leg.id == legId } ?: legs.getOrNull(legIndex) }
        note = when {
            sector -> "자유주행 구역 — 차량 화면에는 구역 경계를 표시합니다 (구간·회전 안내 없음)"
            sc == null || leg == null -> "이 구간은 Android 경로 데이터에 없습니다 (웹앱에서 고친 구간일 수 있음)"
            !leg.selectable -> "이 구간은 고정경로가 없어 차량 화면에 표시할 수 없습니다"
            else -> null
        }
        if (note == null) select(sc!!, leg!!)
        else {
            stopGuidance(Guidance.StopReason.USER)
            drive.stop()
            notifyChanged()
        }
    }

    /** 저장된 확정 경로 — 다시 검증해서 쓰고, 만료·손상이면 지운다 */
    private fun loadStoredPackage(): com.navapp.auto.data.RoutePackage? {
        val text = repository.loadPackageText() ?: return null
        return try {
            com.navapp.auto.data.RoutePackage.parse(text, System.currentTimeMillis())
        } catch (e: Exception) {
            android.util.Log.w("AppState", "저장된 확정 경로를 지움: ${e.message}")
            repository.clearPackage()
            null
        }
    }

    /**
     * 웹앱이 확정 경로를 넘겼다 (확정·불러오기·앱 다시 열기). 웹을 믿지 않고 다시 검증한다 — 실패하면 예외(이유).
     * 지금 쓰는 것과 해시가 같으면 아무것도 바꾸지 않는다 (앱을 열 때마다 진행 상태가 처음부터 되지 않게).
     */
    fun setRoutePackage(text: String): String {
        val pkg = com.navapp.auto.data.RoutePackage.parse(text, System.currentTimeMillis())
        if (routePackage?.sha256 == pkg.sha256) return "확정 경로 v${pkg.routeVersion} (${pkg.code}) 사용 중"
        repository.savePackage(text)
        reload()
        return "차량 화면·안내에 확정 경로 v${pkg.routeVersion} 적용 — 검증 코드 ${pkg.code}"
    }

    /** 확정 경로 해제 (웹앱에서 해제했거나 만료) */
    fun clearRoutePackage() {
        val had = repository.clearPackage() || routePackage != null
        if (had) reload()
    }

    /** 길 안내가 아닌 알림 음성 (웹앱의 GNSS 예상 구역·자유주행 구역 안내) */
    fun speakInfo(text: String) {
        if (guidance.voiceOn) output(Utterance(text))
    }

    /** 앱에 넣은 routes.json 을 쓴다 (예전에 받아 둔 배포본을 지운다) */
    fun useBundledRoutes() {
        if (repository.clearWeb()) reload()
    }

    /** 배포 주소에서 routes.json 을 새로 받아, 바뀌었으면 다시 읽는다 */
    fun refreshRoutesFromWeb(baseUrl: String) {
        Thread {
            com.navapp.auto.event.EventWords.refreshFromWeb(appContext, baseUrl)   // 📍 이벤트 단어 목록도 같은 주소에서
            val changed = try { repository.downloadFromWeb(baseUrl) } catch (e: Exception) {
                android.util.Log.w("AppState", "routes.json 받기 실패 — 기존 데이터 사용", e); false
            }
            if (changed) main.post { reload() }
        }.start()
    }

    fun clearSelection() {
        stopGuidance(Guidance.StopReason.USER)
        drive.stop()
        lastChangeAutomatic = false
        // 음성 설정(KEY_VOICE)은 남기고 선택·진행·안내 상태만 지운다
        prefs().edit().apply {
            listOf(KEY_SC, KEY_LEG, KEY_PROGRESS, KEY_TRAVELED, KEY_COMPLETED, KEY_SAVED_AT, KEY_GUIDANCE, KEY_ANNOUNCED)
                .forEach { remove(it) }
        }.apply()
        notifyChanged()
    }

    private fun onAutoAdvance(sc: Scenario, idx: Int) {
        lastChangeAutomatic = true
        guidance.onAutoAdvance()
        saveSelection(sc.key, sc.legs[idx].leg.id)
        saveProgress(force = true)
    }

    /* ── 위치 출처: 정밀 GNSS(로깅 PC) 우선 → 끊기면 태블릿 GPS → 다시 들어오면 GNSS ── */

    /** 정밀 GNSS 받기 (GnssLink) · 카카오 SDK 로 넣기 (MockLocation) — init 에서 만든다 */
    var gnss: com.navapp.auto.gnss.GnssLink? = null
        private set
    private var mock: com.navapp.auto.gnss.MockLocation? = null
    /** 카카오 SDK 에 직접 넣기 — 카카오는 모의 위치를 버리므로 (KakaoGnssFeed 설명) */
    val kakaoFeed = com.navapp.auto.gnss.KakaoGnssFeed()
    private var lastKakaoFeedAt = 0L
    val positionSource = com.navapp.auto.gnss.PositionSource()
    /** 지금 위치가 어디서 왔나 — 웹 기록 행의 '위치 출처' */
    val locationFromGnss: Boolean get() = positionSource.kind == com.navapp.auto.gnss.PositionSource.Kind.GNSS
    /** 마지막 정밀 GNSS 위치 (품질·위성 수) */
    var gnssFix: com.navapp.auto.gnss.NmeaReader.Fix? = null
        private set
    /** 카카오 SDK 에 정밀 GNSS 를 넣고 있는가 (모의 위치 앱으로 지정돼 있어야 한다) */
    val gnssToKakao: Boolean? get() = mock?.available
    private var lastGnssUsedAt = 0L

    /** 정밀 GNSS 위치 하나 (메인 스레드) */
    private fun onGnssFix(f: com.navapp.auto.gnss.NmeaReader.Fix) {
        val now = SystemClock.elapsedRealtime()
        gnssFix = f
        val change = positionSource.onGnss(now)
        val loc = Location(android.location.LocationManager.GPS_PROVIDER).apply {
            latitude = f.lat; longitude = f.lng
            accuracy = f.accuracyM.toFloat()
            time = System.currentTimeMillis()
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
            f.altitudeM?.let { altitude = it }
            f.speedMs?.let { speed = it.toFloat() }
            f.courseDeg?.let { bearing = it.toFloat() }
        }
        mock?.push(loc)   // 태블릿 진짜 GPS 를 막는다 (카카오는 이 모의 위치를 버린다)
        // 카카오 안내 위치 — 휴대폰 GPS 와 같은 1초 주기로 넣는다 (카카오 맵매칭·속도 검사가 1Hz 를 전제로 한다)
        if (change != null || now - lastKakaoFeedAt >= 1000) {
            lastKakaoFeedAt = now
            kakaoFeed.push(loc)
        }
        if (change == com.navapp.auto.gnss.PositionSource.Change.TO_GNSS) {
            android.util.Log.i("AppState", "위치 출처 → 정밀 GNSS (${f.qualityLabel})")
            carMessage("📡 정밀 GNSS 연결 — ${f.qualityLabel}")
            com.navapp.auto.event.EventRecorder.onPhoneMessage?.invoke("📡 정밀 GNSS 로 기록합니다 (${f.qualityLabel})")
        }
        // 우리 진행 판정·웹 기록은 0.2초에 한 번이면 충분하다 (웹 화면이 10Hz 를 따라가느라 무거워지지 않게)
        if (change != null || now - lastGnssUsedAt >= 200) {
            lastGnssUsedAt = now
            useLocation(loc)
        }
    }

    /** 태블릿 GPS 측위 (LocationService) — 정밀 GNSS 가 살아 있으면 버린다 (모의 위치로 되돌아온 같은 값도) */
    fun onLocation(loc: Location, fromReplay: Boolean = false) {
        if (!fromReplay && !positionSource.acceptPhone(SystemClock.elapsedRealtime())) return
        useLocation(loc, fromReplay)
    }

    private fun useLocation(loc: Location, fromReplay: Boolean = false) {
        if (replay.active && !fromReplay) return   // 재생 중에는 실제 GPS 를 진행 판정에 쓰지 않는다
        location = loc
        drive.onFix(loc.toFix(), SystemClock.elapsedRealtime())
        afterGuidance()
        saveProgress(force = false)
        notifyChanged()
    }

    fun setLocationActive(active: Boolean) {
        locationActive = active
        notifyChanged()
    }

    /* ── 측위가 끊겼을 때도 상태(GPS 끊김)를 갱신하는 1초 타이머 ── */
    private var lastSignature = ""
    private val ticker = object : Runnable {
        override fun run() {
            // 정밀 GNSS 가 2초 넘게 끊겼으면 태블릿 GPS 로 — 모의 위치를 걷어 카카오 SDK 도 태블릿 GPS 를 받게 한다
            if (positionSource.tick(SystemClock.elapsedRealtime()) == com.navapp.auto.gnss.PositionSource.Change.TO_PHONE) {
                android.util.Log.i("AppState", "위치 출처 → 태블릿 GPS (정밀 GNSS 끊김)")
                mock?.disable()
                com.navapp.auto.location.LocationService.refresh(appContext)
                carMessage("⚠️ 정밀 GNSS 끊김 — 태블릿 GPS 로 기록 (정밀 아님)")
                com.navapp.auto.event.EventRecorder.onPhoneMessage?.invoke("⚠️ 정밀 GNSS 끊김 — 태블릿 GPS 로 기록합니다 (정밀 아님)")
                notifyChanged()
            }
            drive.onTick(SystemClock.elapsedRealtime())
            afterGuidance()
            // 확정 경로 만료 (TMAP 보관 24시간) — 안내 중이 아닐 때 해제한다 (달리는 도중 경로를 빼앗지 않는다)
            routePackage?.let { if (System.currentTimeMillis() >= it.expiresAtMs && !guidance.active) clearRoutePackage() }
            val sig = "${drive.phase}/${drive.tracker?.status}/${guidance.active}"
            if (sig != lastSignature) {
                lastSignature = sig
                saveProgress(force = true)
                notifyChanged()
            }
            main.postDelayed(this, 1000)
        }
    }

    /* ── 안내 시작·종료 ── */

    /** 휴대폰·차량의 "안내 시작" */
    fun startGuidance(): Boolean {
        val ok = guidance.start()
        if (ok && autoDrive && !replay.active) replay.start(AUTO_DRIVE_KMH)
        saveGuidance()
        notifyChanged()
        return ok
    }

    /** 휴대폰 화면이 '주행 중'으로 다시 열렸다 — 말 없이 안내를 이어 간다 */
    fun resumeGuidance() {
        guidance.resume()
        saveGuidance()
        notifyChanged()
    }

    /** 사용자 종료·호스트 중지 요청 — 대기 중인 음성도 멈춘다 */
    fun stopGuidance(reason: Guidance.StopReason) {
        guidance.stop(reason)
        if (autoDrive && replay.active) replay.stop()
        saveGuidance()
        notifyChanged()
    }

    fun setVoice(on: Boolean) {
        guidance.voiceOn = on
        if (!on) speech?.stop()
        prefs().edit().putBoolean(KEY_VOICE, on).apply()
        notifyChanged()
    }

    /** 호스트의 테스트용 자동 주행 — 안내 중이면 고른 경로를 따라 측위를 만든다 (onAutoDriveEnabled) */
    fun onAutoDriveEnabled() {
        autoDrive = true
        if (guidance.active && !replay.active) replay.start(AUTO_DRIVE_KMH)
        notifyChanged()
    }

    private var savedAnnounced = 0
    private var savedActive: Boolean? = null

    /** 측위·시간 처리 뒤 — 회전 안내·음성, 마지막 구간 완료 시 안내 종료 */
    private fun afterGuidance() {
        guidance.afterUpdate()
        if (savedActive != guidance.active || savedAnnounced != guidance.voice.announced.size) saveGuidance()
    }

    private fun output(u: Utterance) {
        val sp = speech ?: return
        if (com.navapp.auto.event.EventRecorder.recording) return   // 📍 녹음 중 — 안내 음성이 마이크에 섞이지 않게 건너뛴다
        if (u.text == null) { sp.stop(); return }
        lastSpoken = u.text
        sp.speak(u.text)
    }

    private fun saveGuidance() {
        savedActive = guidance.active
        savedAnnounced = guidance.voice.announced.size
        prefs().edit()
            .putBoolean(KEY_GUIDANCE, guidance.active)
            .putStringSet(KEY_ANNOUNCED, HashSet(guidance.voice.announced))
            .apply()
    }

    /* ── 디버그 빌드 전용: 고른 구간을 따라 측위를 만들어 넣는다 (DHU 확인용) ── */
    val replay = RouteReplay()

    class RouteReplay {
        var active = false
            private set
        private var routeKey: Any? = null
        private var m = 0.0
        private var speedMs = 11.0

        private val step = object : Runnable {
            override fun run() {
                if (!active) return
                val t = drive.tracker ?: return stop()
                val g = t.route
                if (routeKey !== g) { routeKey = g; m = 0.0 }   // 다음 구간으로 넘어가면 그 처음부터
                val p = g.pointAt(m)
                val seg = g.segBearing[g.segmentAt(m)]
                val loc = Location("replay").apply {
                    latitude = p.lat; longitude = p.lng; accuracy = 5f
                    time = System.currentTimeMillis()
                    elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                    val moving = m < g.totalM
                    speed = if (moving) speedMs.toFloat() else 0f
                    if (moving && !seg.isNaN()) bearing = seg.toFloat()
                }
                onLocation(loc, fromReplay = true)
                if (m < g.totalM) m = minOf(g.totalM, m + speedMs)
                main.postDelayed(this, 1000)
            }
        }

        fun start(speedKmh: Double = 40.0) {
            speedMs = speedKmh / 3.6
            routeKey = drive.tracker?.route
            m = drive.tracker?.progressM ?: 0.0
            active = true
            main.removeCallbacks(step)
            main.post(step)
            notifyChanged()
        }

        fun stop() {
            active = false
            main.removeCallbacks(step)
            notifyChanged()
        }
    }

    /* ── 저장 ── */
    private var lastSavedAt = 0L
    private var lastSavedProgress = -1.0

    private fun saveSelection(sc: String, leg: String) {
        prefs().edit().putString(KEY_SC, sc).putString(KEY_LEG, leg).apply()
    }

    /** 진행 위치 저장 — 10m 넘게 바뀌었거나 상태가 바뀌었을 때, 너무 자주 쓰지 않게 2초 간격 */
    private fun saveProgress(force: Boolean) {
        val t = drive.tracker ?: return
        val now = SystemClock.elapsedRealtime()
        if (!force && (now - lastSavedAt < 2000 || abs(t.progressM - lastSavedProgress) < 10)) return
        lastSavedAt = now
        lastSavedProgress = t.progressM
        prefs().edit()
            .putFloat(KEY_PROGRESS, t.progressM.toFloat())
            .putFloat(KEY_TRAVELED, t.traveledM.toFloat())
            .putBoolean(KEY_COMPLETED, drive.completion?.completed == true)
            .putLong(KEY_SAVED_AT, System.currentTimeMillis())
            .apply()
    }

    /** 📍 이벤트가 늘거나 바뀌었다 — 휴대폰 화면의 보낼 기록 수를 다시 센다 */
    var eventsSeq = 0
        private set
    fun notifyEventsChanged() { eventsSeq++; notifyChanged() }

    /** 변경 알림은 늘 메인 스레드에서 보낸다 */
    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    private fun notifyChanged() {
        if (Looper.myLooper() == Looper.getMainLooper()) listeners.forEach { it() }
        else main.post { listeners.forEach { it() } }
    }

    private fun prefs() = appContext.getSharedPreferences("selection", Context.MODE_PRIVATE)

    private fun Location.toFix() = Fix(
        pos = LatLng(latitude, longitude),
        accuracyM = if (hasAccuracy()) accuracy.toDouble() else Double.MAX_VALUE,
        timeMs = elapsedRealtimeNanos / 1_000_000,
        speedMs = if (hasSpeed()) speed.toDouble() else null,
        bearingDeg = if (hasBearing()) bearing.toDouble() else null,
    )

    private const val KEY_SC = "scenario"
    private const val KEY_LEG = "leg"
    private const val KEY_PROGRESS = "progressM"
    private const val KEY_TRAVELED = "traveledM"
    private const val KEY_COMPLETED = "completed"
    private const val KEY_SAVED_AT = "savedAt"
    private const val KEY_GUIDANCE = "guidanceActive"
    private const val KEY_ANNOUNCED = "announced"
    private const val KEY_VOICE = "voiceOn"
    private const val AUTO_DRIVE_KMH = 50.0
}
