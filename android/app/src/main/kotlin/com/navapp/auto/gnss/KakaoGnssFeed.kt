package com.navapp.auto.gnss

import android.location.Location
import android.util.Log

/**
 * 정밀 GNSS 위치를 카카오 내비 SDK 에 직접 넣는다.
 *
 * 왜 모의 위치(MockLocation)만으로는 안 되나:
 *   카카오 SDK(KNGPSManager.onLocationChanged)는 위치마다 Location.isMock() 을 보고, 시험(sandbox) 서버가 아니면
 *   모의 위치를 버린다 (2026-12-23 knsdk_ui 1.12.7 바이트코드·태블릿 시험으로 확인 — 화면에 'GPS 신호가 약하거나 수신되지 않습니다').
 * 그래서 SDK 의 공개 메서드 KNSDK.sharedGpsManager().onLocationChanged(Location) 에 우리가 만든 위치(모의 표시 없음)를 넣는다.
 * 모의 위치는 계속 켜 둔다 — 태블릿 진짜 GPS 가 카카오에 섞여 들어오는 것을 막는 역할(카카오는 모의 위치를 버린다).
 *
 * 카카오 SDK 는 디버그 빌드에만 있다 — 릴리스에는 클래스가 없어 아무것도 하지 않는다 (리플렉션).
 */
class KakaoGnssFeed {
    private var target: Any? = null
    private var method: java.lang.reflect.Method? = null
    private var missing = false
    @Volatile var fed = 0L
        private set
    @Volatile var lastError: String? = null
        private set

    /** 넣었으면 true. 카카오 SDK 가 없거나 아직 초기화 전이면 false */
    fun push(loc: Location): Boolean {
        if (missing) return false
        return try {
            val m = method ?: bind() ?: return false
            m.invoke(target, Location(loc).apply { provider = android.location.LocationManager.GPS_PROVIDER })
            fed++
            lastError = null
            true
        } catch (e: ClassNotFoundException) {
            missing = true; false
        } catch (e: Throwable) {
            // SDK 가 다시 초기화되면 관리자가 바뀔 수 있다 — 다음에 다시 찾는다
            method = null; target = null
            if (lastError == null) Log.w(TAG, "카카오 SDK 에 정밀 GNSS 넣기 실패", e)
            lastError = e.toString()
            false
        }
    }

    private fun bind(): java.lang.reflect.Method? {
        val sdk = Class.forName("com.kakaomobility.knsdk.KNSDK")
        val instance = sdk.getField("INSTANCE").get(null)
        val manager = sdk.getMethod("sharedGpsManager").invoke(instance) ?: return null   // 초기화(인증) 전
        target = manager
        return manager.javaClass.getMethod("onLocationChanged", Location::class.java).also { method = it }
    }

    companion object { private const val TAG = "KakaoGnssFeed" }
}
