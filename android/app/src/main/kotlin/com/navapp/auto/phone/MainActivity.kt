package com.navapp.auto.phone

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.navapp.auto.AppState
import com.navapp.auto.data.LegRoute
import com.navapp.auto.data.RouteRepository
import com.navapp.auto.data.Scenario
import com.navapp.auto.location.LocationService
import com.navapp.auto.nav.DriveController

/**
 * 휴대폰 화면 — 수집 경로(시나리오·구간)를 고르면 차량 화면에 바로 표시된다.
 * 운전 중 조작용이 아니다. 출발 전에 휴대폰에서 고른다.
 */
@SuppressLint("SetTextI18n")   // 한국어 전용 현장 도구 — 문구를 코드에서 바로 만든다
class MainActivity : Activity() {

    private lateinit var root: LinearLayout
    private val expanded = mutableSetOf<String>()
    /**
     * 측위가 들어올 때마다(1초) 화면 전체를 다시 만들면 누르던 버튼이 사라져 탭이 씹힌다.
     * 버튼 구성이 바뀔 때만 다시 만들고, 진행률·위치 같은 숫자는 그 자리의 글자만 바꾼다.
     */
    private val stateListener: () -> Unit = {
        if (structureKey() == lastStructure) updateDynamic() else render()
    }
    private var lastStructure: List<Any?>? = null
    private var progressText: TextView? = null
    private var phaseText: TextView? = null
    private var reasonText: TextView? = null
    private var locationText: TextView? = null

    private fun structureKey(): List<Any?> = listOf(
        AppState.selection?.let { it.scenario.key + "/" + it.leg.leg.id },
        AppState.drive.phase, AppState.replay.active, AppState.locationActive,
        AppState.guidance.active, AppState.guidance.voiceOn, AppState.speech?.state,
        AppState.location == null, LocationService.hasLocationPermission(this),
        AppState.loaded?.source, AppState.loaded?.catalog, expanded.toSet(),
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppState.init(this)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(32))
        }
        setContentView(ScrollView(this).apply { addView(root) })
        AppState.selection?.let { expanded += it.scenario.key }
    }

    override fun onStart() {
        super.onStart()
        AppState.addListener(stateListener)
        render()
    }

    override fun onStop() {
        AppState.removeListener(stateListener)
        super.onStop()
    }

    private fun render() {
        root.removeAllViews()
        progressText = null; phaseText = null; reasonText = null; locationText = null
        turnText = null; spokenText = null
        lastStructure = structureKey()
        val loaded = AppState.loaded ?: return
        val catalog = loaded.catalog

        title("수집 경로 → Android Auto")
        note("휴대폰에서 구간을 고르면 차량 화면에 경로·현재 위치·남은 거리가 표시되고, 구간이 끝나면 다음 구간으로 자동으로 넘어갑니다. " +
            "경로는 routes.json 의 고정경로 좌표를 그대로 쓰며, 새로 탐색하지 않습니다. 회전·음성 안내와 재탐색은 아직 없습니다.")

        // ── 현재 선택
        section("현재 선택")
        val sel = AppState.selection
        body(if (sel == null) "선택 안 됨" else
            "${sel.scenario.label}\n${legLabel(sel.scenario, sel.leg)}")
        if (sel != null) {
            progressView()
            button("선택 해제") { AppState.clearSelection() }
        }

        // ── 위치
        section("현재 위치 (휴대폰 GPS)")
        locationText = body(locationLine())
        if (!LocationService.hasLocationPermission(this)) {
            button("위치 권한 허용") { requestPermissionsCompat() }
        } else if (AppState.locationActive) {
            button("위치 갱신 중지") { LocationService.stop(this) }
        } else {
            button("위치 갱신 시작") {
                if (!LocationService.start(this)) toast("위치 갱신을 시작하지 못했습니다")
            }
        }

        // ── 경로 데이터
        section("경로 데이터 (routes.json)")
        body("${loaded.source.label} — ${loaded.detail}" +
            (catalog.exportedAt?.let { "\n내보낸 시각: $it" } ?: "") +
            "\n표시할 수 있는 구간 ${catalog.selectableLegCount}개 / 전체 ${catalog.scenarios.sumOf { it.legs.size }}개")
        note("웹앱에서 고친 경로는 이 앱에 자동으로 들어오지 않습니다. 웹앱 ⚙️ ▸ \"경로 내보내기 (routes.json)\"로 " +
            "파일을 만든 뒤 아래 버튼으로 가져오세요.")
        button("routes.json 가져오기") { pickRoutesFile() }
        if (loaded.source == RouteRepository.Source.IMPORTED) {
            button("빌드 포함본으로 되돌리기") {
                AppState.repository.clearImported()
                AppState.reload()
                toast("빌드 포함본으로 되돌렸습니다")
            }
        }

        // ── 시나리오·구간
        section("시나리오")
        for (sc in catalog.scenarios) scenarioView(sc)
    }

    private fun scenarioView(sc: Scenario) {
        val reason = sc.unavailableReason
        val open = sc.key in expanded
        val head = TextView(this).apply {
            text = (if (reason == null) (if (open) "▼ " else "▶ ") else "· ") + sc.label +
                "  (${sc.legs.count { it.selectable }}/${sc.legs.size})"
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(12), 0, dp(4))
            if (reason == null) setOnClickListener {
                if (!expanded.add(sc.key)) expanded.remove(sc.key)
                render()
            } else alpha = 0.55f
        }
        root.addView(head)
        if (reason != null) { note(reason); return }
        if (!open) return
        sc.legs.forEach { lr ->
            val selected = AppState.selection?.let { it.scenario.key == sc.key && it.leg.leg.id == lr.leg.id } == true
            val b = Button(this).apply {
                text = (if (selected) "✔ " else "") + legLabel(sc, lr)
                isAllCaps = false
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                isEnabled = lr.selectable
                setOnClickListener {
                    AppState.select(sc, lr)
                    toast("차량 화면에 표시합니다")
                }
            }
            root.addView(b)
            lr.problem?.let { note(it) }
        }
    }

    /** 진행률·완료 판정 근거·다음 구간 상태 */
    private fun progressView() {
        val drive = AppState.drive
        val t = drive.tracker ?: return
        val c = drive.completion
        val phase = phaseLine()
        progressText = body(progressLine())
        phaseText = body(phase)
        reasonText = c?.let { note("완료 판정: ${it.lastReason}") }

        // ── 길 안내 (차량 화면 회전 안내·음성)
        val g = AppState.guidance
        if (g.active) {
            turnText = body(turnLine())
            spokenText = note(spokenLine())
            button("안내 종료") { AppState.stopGuidance(com.navapp.auto.nav.Guidance.StopReason.USER) }
        } else if (drive.phase != DriveController.Phase.FINISHED) {
            button("안내 시작 (회전·음성 안내)") {
                if (!AppState.startGuidance()) toast("안내를 시작할 수 없습니다")
            }
        }
        button(if (g.voiceOn) "음성 끄기" else "음성 켜기") { AppState.setVoice(!g.voiceOn) }
        note("음성: " + (AppState.speech?.state?.label ?: "—") + (if (!g.voiceOn) " (꺼짐)" else ""))
        if (debuggable()) {
            button("입장 화면 미리보기 (디버그 — 차량 화면의 🐑)") { previewSheep() }
            if (AppState.replay.active) button("주행 재생 중지 (디버그)") { AppState.replay.stop() }
            else button("주행 재생 40km/h (디버그 — 실제 GPS 대신 경로를 따라 측위 생성)") { AppState.replay.start(40.0) }
        }
    }

    private fun progressLine(): String {
        val t = AppState.drive.tracker ?: return ""
        // 진행률의 '%' 가 format 지정자로 읽히지 않도록 숫자만 따로 format 한다
        return "진행 ${(t.ratio * 100).toInt()}% · 남은 ${"%.2f".format(t.remainingM / 1000)}km" +
            " · 진행 거리 ${"%.2f".format(t.traveledM / 1000)}km" +
            (t.lateralM?.let { " · 경로와 ${it.toInt()}m" } ?: "")
    }

    private fun phaseLine(): String {
        val drive = AppState.drive
        return when (drive.phase) {
            DriveController.Phase.FINISHED -> "모든 구간 완료"
            DriveController.Phase.NEXT_FAILED -> drive.failure ?: "다음 구간 준비 실패"
            DriveController.Phase.PREPARING_NEXT -> "구간 완료 — 다음 구간 준비 중"
            else -> drive.tracker?.status?.label ?: ""
        }
    }

    private fun locationLine(): String {
        val loc = AppState.location
        return when {
            !LocationService.hasLocationPermission(this) -> "위치 권한이 없습니다"
            loc == null && !AppState.locationActive -> "위치 갱신 꺼짐 — 차량에 연결하면 자동으로 켜집니다"
            loc == null -> "GPS 수신 대기 중"
            else -> "%.6f, %.6f · 정확도 %.0fm".format(loc.latitude, loc.longitude, loc.accuracy) +
                (if (AppState.replay.active) " (주행 재생)" else "")
        }
    }

    private var turnText: TextView? = null
    private var spokenText: TextView? = null

    private fun turnLine(): String {
        val v = AppState.guidance.view ?: return "다음 회전: 위치 확인 중 (회전 안내 멈춤)"
        val d = if (v.distanceM >= 1000) "%.1fkm".format(v.distanceM / 1000) else "${v.distanceM.toInt()}m"
        return "다음 회전: $d 앞 " + com.navapp.auto.nav.VoiceGuide.phrase(v.step, AppState.guidance.voice.finalLeg)
    }

    private fun spokenLine() = "마지막 음성: " + (AppState.lastSpoken ?: "—")

    /** 다시 만들지 않고 글자만 바꾼다 */
    private fun updateDynamic() {
        turnText?.text = turnLine()
        spokenText?.text = spokenLine()
        progressText?.text = progressLine()
        phaseText?.text = phaseLine()
        reasonText?.text = "완료 판정: ${AppState.drive.completion?.lastReason ?: ""}"
        locationText?.text = locationLine()
    }

    /** 차량 화면의 입장 대기 화면을 휴대폰에서 미리 본다 (가로 화면 비율로) */
    private fun previewSheep() {
        val d = android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val v = com.navapp.auto.car.SheepView(this)
        v.setOnClickListener { d.dismiss() }
        d.setContentView(v)
        d.show()
    }

    private fun debuggable() = applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0

    private fun legLabel(sc: Scenario, lr: LegRoute): String {
        val i = sc.legs.indexOf(lr) + 1
        val km = lr.route?.lengthM?.let { "%.1fkm".format(it / 1000) } ?: "고정경로 없음"
        return "$i. ${lr.leg.start} → ${lr.leg.end}  ($km)"
    }

    /* ── routes.json 가져오기 ── */

    private fun pickRoutesFile() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"   // .json 의 MIME 이 기기마다 달라 거르지 않는다 — 내용을 검사한다
        }
        startActivityForResult(i, REQ_PICK)
    }

    @Deprecated("Activity 기본 API 를 쓴다 (AndroidX Activity 의존을 줄이기 위해)")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode != REQ_PICK || resultCode != RESULT_OK || uri == null) return
        try {
            val catalog = AppState.repository.import(uri, displayName(uri))
            AppState.reload()
            toast("가져왔습니다 — 표시할 수 있는 구간 ${catalog.selectableLegCount}개")
        } catch (e: Exception) {
            toast("routes.json 을 읽지 못했습니다: ${e.message}")
        }
    }

    private fun displayName(uri: Uri): String? =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    /* ── 권한 ── */

    private fun requestPermissionsCompat() {
        val perms = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
        requestPermissions(perms.toTypedArray(), REQ_PERM)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERM && LocationService.hasLocationPermission(this)) LocationService.start(this)
        render()
    }

    /* ── 간단한 화면 요소 ── */

    private fun title(t: String) = root.addView(TextView(this).apply {
        text = t; textSize = 22f; setTypeface(typeface, Typeface.BOLD)
    })

    private fun section(t: String) = root.addView(TextView(this).apply {
        text = t; textSize = 13f; setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.rgb(37, 99, 235)); setPadding(0, dp(20), 0, dp(4))
    })

    private fun body(t: String) = TextView(this).apply { text = t; textSize = 15f }.also { root.addView(it) }

    private fun note(t: String) = TextView(this).apply {
        text = t; textSize = 12f; alpha = 0.7f; setPadding(0, dp(2), 0, dp(4))
    }.also { root.addView(it) }

    private fun button(t: String, onClick: () -> Unit) = root.addView(Button(this).apply {
        text = t; isAllCaps = false; setOnClickListener { onClick() }
    }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private companion object {
        const val REQ_PICK = 1
        const val REQ_PERM = 2
    }
}
