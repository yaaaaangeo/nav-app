package com.navapp.auto.car

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.navapp.auto.AppState
import com.navapp.auto.R

/**
 * 차량 화면 — NavigationTemplate (지도는 MapSurfaceRenderer 가 Surface 에 그린다).
 *
 * 고른 수집 경로·현재 위치·진행률을 보여 주고, 구간이 끝나면 다음 구간으로 자동으로 넘어간다.
 * 회전·음성 안내와 재탐색은 하지 않으므로 상단에는 RoutingInfo 대신
 * 구간 이름·남은 거리·상태를 MessageInfo 로 보여 준다.
 */
class RouteMapScreen(
    carContext: CarContext,
    /** 차량 지도 (브이월드 지도가 실패하면 세션이 대체 지도로 바꿔 끼운다) */
    var renderer: CarMap,
) : Screen(carContext), DefaultLifecycleObserver {

    private var lastMessage: String? = null
    private var lastInvalidateMs = 0L
    private val handler = Handler(Looper.getMainLooper())
    private val deferred = Runnable { refreshTemplate() }
    private val stateListener: () -> Unit = { refreshTemplate() }
    private val messageListener: (String) -> Unit = { CarToast.makeText(carContext, it, CarToast.LENGTH_LONG).show() }

    init { lifecycle.addObserver(this) }

    override fun onCreate(owner: LifecycleOwner) {
        AppState.addListener(stateListener)
        AppState.addCarMessageListener(messageListener)
    }
    override fun onDestroy(owner: LifecycleOwner) {
        AppState.removeListener(stateListener)
        AppState.removeCarMessageListener(messageListener)
        handler.removeCallbacks(deferred)
    }

    /**
     * 지도는 Surface 로 따로 매 측위마다 다시 그린다. 템플릿(상단 문구)은 문구가 바뀔 때만,
     * 그것도 MIN_TEMPLATE_INTERVAL_MS 간격으로만 새로 만든다 — 호스트의 템플릿 갱신 제한을 피한다.
     */
    private fun refreshTemplate() {
        if (signature() == lastMessage) return
        val wait = lastInvalidateMs + MIN_TEMPLATE_INTERVAL_MS - SystemClock.elapsedRealtime()
        handler.removeCallbacks(deferred)
        if (wait > 0) { handler.postDelayed(deferred, wait); return }
        lastInvalidateMs = SystemClock.elapsedRealtime()
        invalidate()
    }

    /** 템플릿을 다시 만들 필요가 있는지 판단하는 값 — 회전 카드에 보이는 내용이 바뀔 때만 바뀐다 */
    private fun signature(): String {
        val v = turnView()
        return if (v != null) "${v.step.index}/${fmtDist(v.distanceM)}/${v.next?.index}" else "none"
    }

    /**
     * 차량 화면은 지도만 보여 준다 — 조작은 모두 휴대폰에서 한다.
     *  · 상태 카드·도착 예정 패널·지도 버튼(+, −, 이동, 내 위치)을 두지 않는다.
     *  · 안내 중이고 위치가 확실할 때만 회전 카드(다음 회전·거리)를 띄운다.
     *  · NavigationTemplate 은 상단 버튼이 최소 1개 있어야 만들어진다(라이브러리 규칙) — 아이콘 하나만 두며,
     *    차량 화면을 만지지 않으면 호스트가 몇 초 뒤 숨긴다. 누르면 '경로 전체 ↔ 내 위치 따라가기'를 바꾼다.
     *  · 예외로 오른쪽 아래에 📍 이벤트 기록 버튼과 '주행기록 → 구글 드라이브' 버튼 (차량 화면을 만지면 다시 보인다).
     */
    override fun onGetTemplate(): Template {
        lastMessage = signature()
        val builder = NavigationTemplate.Builder()
            .setActionStrip(ActionStrip.Builder()
                .addAction(iconAction(R.drawable.ic_my_location) { toggleView() })
                .build())
            // 오른쪽 아래 — 📍 운전자 이벤트 기록(시각·위치 + 음성), 오늘 주행기록 엑셀을 구글 드라이브(Torres/<n호차>)에 올린다
            .setMapActionStrip(ActionStrip.Builder()
                .addAction(iconAction(R.drawable.ic_event_mark) { com.navapp.auto.event.EventRecorder.onButton(carContext) })
                .addAction(iconAction(R.drawable.ic_upload) { AppState.requestExcelUpload() })
                .build())
        turnView()?.let { builder.setNavigationInfo(GuidanceUi.routingInfo(carContext, it)) }
        return builder.build()
    }

    /**
     * 왼쪽 위 회전 안내 — 휴대폰에서 입장했고, 고른 구간의 경로 위에 있을 때 (▶ 시작 전에도 보여 준다).
     * 위치가 불확실하면(이탈·GPS 불량) 띄우지 않는다. 음성은 ▶ 시작(안내 중)일 때만 나온다.
     */
    private fun turnView(): com.navapp.auto.nav.TurnGuide.View? {
        if (AppState.session == null || AppState.drive.tracker == null) return null
        val g = AppState.guidance
        return g.view ?: g.preview
    }

    private var overview = false
    private fun toggleView() {
        overview = !overview
        if (overview) renderer.showWholeRoute() else renderer.followLocation()
    }

    /** 1km 이상은 0.1km, 미만은 50m 단위 — 문구가 1초마다 바뀌지 않게 (템플릿 갱신 절약) */
    private fun fmtDist(m: Double): String =
        if (m >= 1000) "%.1fkm".format(m / 1000) else "${(Math.round(m / 50) * 50)}m"

    private companion object {
        const val MIN_TEMPLATE_INTERVAL_MS = 2000L
    }

    private fun iconAction(res: Int, onClick: () -> Unit) = Action.Builder()
        .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, res)).build())
        .setOnClickListener(onClick)
        .build()

}
