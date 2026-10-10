package com.navapp.auto.car

import android.os.SystemClock
import android.util.Log
import androidx.car.app.CarContext
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.navapp.auto.AppState
import com.navapp.auto.nav.Guidance

/**
 * 차량 세션 하나의 NavigationManager 연결 (공식 API).
 *
 *  · 안내 상태의 주인은 AppState.guidance 다. 이 클래스는 그 상태를 호스트에 알린다
 *    (안내 중이면 navigationStarted, 아니면 navigationEnded).
 *  · 호스트의 중지 요청(onStopNavigation — 다른 내비가 안내를 시작하는 등)은 안내 종료로 처리한다.
 *  · 단, 차량 연결이 끊겨 세션이 끝날 때도 라이브러리가 내부적으로 onStopNavigation 을 부른다
 *    (NavigationManager 가 세션 ON_DESTROY 에서 호출). 이 경우는 '연결 해제'로 보고 안내 상태를 그대로 둔다
 *    — 다시 연결되면 새 세션이 navigationStarted 를 다시 알리고, 이미 한 음성은 반복하지 않는다.
 *  · onAutoDriveEnabled(테스트용 자동 주행)는 고른 경로를 따라 측위를 만들어 주행을 흉내 낸다.
 */
class CarNavigation(private val carContext: CarContext, private val lifecycle: Lifecycle) : DefaultLifecycleObserver {

    private val nav = carContext.getCarService(NavigationManager::class.java)
    private var navigating = false
    private var disconnecting = false
    private var lastTripAt = 0L
    private val listener: () -> Unit = { sync() }

    init {
        nav.setNavigationManagerCallback(ContextCompat.getMainExecutor(carContext), object : NavigationManagerCallback {
            override fun onStopNavigation() {
                navigating = false
                if (disconnecting || lifecycle.currentState == Lifecycle.State.DESTROYED) {
                    Log.i(TAG, "차량 연결 해제 — 안내 상태 유지")
                    return
                }
                Log.i(TAG, "호스트가 안내 중지를 요청")
                AppState.stopGuidance(Guidance.StopReason.HOST)
            }

            override fun onAutoDriveEnabled() {
                Log.i(TAG, "자동 주행(테스트) 요청")
                AppState.onAutoDriveEnabled()
            }
        })
        lifecycle.addObserver(this)
        AppState.addListener(listener)
        sync()
    }

    /** 앱 안내 상태 → 호스트 */
    private fun sync() {
        if (disconnecting) return
        val active = AppState.guidance.active
        if (active && !navigating) {
            nav.navigationStarted()
            navigating = true
            Log.i(TAG, "navigationStarted")
        } else if (!active && navigating) {
            nav.navigationEnded()
            navigating = false
            Log.i(TAG, "navigationEnded")
        }
        if (navigating) updateTrip()
    }

    /** 계기판·HUD 정보 — 위치가 확실할 때만, 2초에 한 번 */
    private fun updateTrip() {
        val v = AppState.guidance.view ?: return
        val t = AppState.drive.tracker ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - lastTripAt < 2000) return
        lastTripAt = now
        try {
            nav.updateTrip(GuidanceUi.trip(carContext, v, t.remainingM))
        } catch (e: Exception) {
            Log.w(TAG, "updateTrip 실패", e)
        }
    }

    override fun onDestroy(owner: LifecycleOwner) {
        // 이 관찰자가 NavigationManager 의 것보다 나중에 등록돼, 종료 시에는 먼저 불린다
        disconnecting = true
        AppState.removeListener(listener)
    }

    private companion object { const val TAG = "CarNavigation" }
}
