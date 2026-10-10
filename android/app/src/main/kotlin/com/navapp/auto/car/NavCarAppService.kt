package com.navapp.auto.car

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import androidx.car.app.AppManager
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.SessionInfo
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.navapp.auto.AppState
import com.navapp.auto.R
import com.navapp.auto.location.LocationService

/**
 * Android Auto 진입점 — 매니페스트에서 androidx.car.app.category.NAVIGATION 으로 선언한다.
 */
class NavCarAppService : CarAppService() {

    override fun createHostValidator(): HostValidator =
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            // 디버그 빌드: DHU 등 모든 호스트 허용 (Android for Cars 문서 권장)
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            // 배포 빌드: Google 호스트(Android Auto 등)만 허용 — res/values/hosts_allowlist.xml
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(R.array.hosts_allowlist)
                .build()
        }

    override fun onCreateSession(sessionInfo: SessionInfo): Session = NavSession()
}

class NavSession : Session(), DefaultLifecycleObserver {

    private var renderer: CarMap? = null

    init { lifecycle.addObserver(this) }

    override fun onCreateScreen(intent: Intent): Screen {
        AppState.init(carContext)
        val appManager = carContext.getCarService(AppManager::class.java)
        lateinit var screen: RouteMapScreen
        val key = com.navapp.auto.BuildConfig.VWORLD_KEY
        // 브이월드 인증키가 있으면 실제 배경지도(MapLibre + 브이월드), 없거나 실패하면 저장소 도로선 그림
        val r: CarMap = if (key.isNotBlank()) {
            VWorldCarMap(carContext, lifecycle, key) { container ->
                val fallback = MapSurfaceRenderer(carContext, lifecycle)
                appManager.setSurfaceCallback(fallback)
                fallback.onSurfaceAvailable(container)
                renderer = fallback
                screen.renderer = fallback
            }
        } else {
            MapSurfaceRenderer(carContext, lifecycle)
        }
        renderer = r
        appManager.setSurfaceCallback(r)
        // 안내 시작·종료를 호스트에 알리고, 호스트의 중지 요청·자동 주행 콜백을 받는다
        CarNavigation(carContext, lifecycle)
        // 차량 화면이 떠 있는 동안 휴대폰 GPS 를 받는다. 권한이 없으면 화면의 "위치 권한" 버튼으로 요청한다.
        LocationService.start(carContext, holder = "car")
        // 길안내 인텐트(geo:, google.navigation:)는 이번 단계에서 처리하지 않는다 — 수집 경로는 휴대폰에서 고른다.
        screen = RouteMapScreen(carContext, r)
        return screen
    }

    override fun onCarConfigurationChanged(newConfiguration: Configuration) {
        renderer?.render()   // 밝은·어두운 테마가 바뀌면 다시 그린다
    }

    override fun onDestroy(owner: LifecycleOwner) {
        LocationService.stop(carContext, holder = "car")
    }
}
