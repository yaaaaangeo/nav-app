package com.navapp.auto.gnss

import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import android.util.Log

/**
 * 정밀 GNSS 위치를 태블릿 위치(Android 모의 위치)로 덮는다 — 정밀 GNSS 를 쓰는 동안 태블릿 진짜 GPS 를 막는 역할.
 *
 *  · 카카오 SDK 는 모의 위치를 버린다 (isMock 검사 — KakaoGnssFeed 설명). 그래서 카카오에는 KakaoGnssFeed 가 직접 넣고,
 *    이 클래스는 태블릿 GPS(LocationManager 'gps'·'network')와 구글 위치 서비스(디버그 빌드만, 리플렉션)를 덮어
 *    진짜 GPS 가 카카오에 섞여 들어가지 않게 한다 (2026-12-23 태블릿 시험: 덮지 않으면 실내 위치가 섞였다).
 *  · 태블릿 개발자 옵션 ▸ '모의 위치 앱 선택'에 이 앱이 골라져 있어야 한다. 아니면 덮지 못하고(available=false)
 *    카카오에는 정밀 GNSS(직접)와 태블릿 GPS 가 함께 들어간다.
 *  · 끊기면 disable() — 모의 위치를 걷어 태블릿 진짜 GPS 가 다시 들어오게 한다.
 *    앱이 비정상 종료되면 모의 위치가 남아 태블릿 위치가 멈춰 보일 수 있어, 앱을 켤 때 cleanup() 으로 먼저 걷는다.
 */
class MockLocation(context: Context) {
    private val app = context.applicationContext
    private val lm = app.getSystemService(LocationManager::class.java)

    /** 넣을 수 있는가 — null: 아직 모름 · false: 모의 위치 앱이 아님 */
    @Volatile var available: Boolean? = null
        private set
    private var enabled = false
    private var fused: Any? = null
    /** 못 켰을 때 — 30초 뒤 다시 해 본다 (그사이 개발자 옵션에서 이 앱을 골랐을 수 있다) */
    private var failedAt = 0L

    /** 넣는다 (메인 스레드). 처음이면 모의 위치를 켠다 */
    fun push(loc: Location) {
        if (available == false && SystemClock.elapsedRealtime() - failedAt < RETRY_MS) return
        if (!enabled && !enable()) { failedAt = SystemClock.elapsedRealtime(); return }
        for (p in PROVIDERS) runCatching {
            lm.setTestProviderLocation(p, Location(loc).apply { provider = p; stamp() })
        }.onFailure { Log.w(TAG, "모의 위치 넣기 실패($p)", it) }
        fused?.let { f -> runCatching {
            f.javaClass.getMethod("setMockLocation", Location::class.java).invoke(f, Location(loc).apply { provider = "fused"; stamp() })
        } }
    }

    @Suppress("DEPRECATION")
    private fun enable(): Boolean {
        try {
            for (p in PROVIDERS) {
                runCatching { lm.removeTestProvider(p) }
                // requiresNetwork, requiresSatellite, requiresCell, hasMonetaryCost, supportsAltitude, supportsSpeed, supportsBearing, power, accuracy
                lm.addTestProvider(p, false, p == LocationManager.GPS_PROVIDER, false, false, true, true, true,
                    android.location.Criteria.POWER_LOW, android.location.Criteria.ACCURACY_FINE)
                lm.setTestProviderEnabled(p, true)
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "모의 위치 앱이 아님 — 태블릿 GPS 를 막지 못해 카카오에 함께 들어간다 (개발자 옵션 ▸ 모의 위치 앱 선택)")
            available = false
            return false
        } catch (e: Exception) {
            Log.w(TAG, "모의 위치 켜기 실패", e)
            available = false
            return false
        }
        fused = runCatching {
            val c = Class.forName("com.google.android.gms.location.LocationServices")
                .getMethod("getFusedLocationProviderClient", Context::class.java).invoke(null, app)!!
            c.javaClass.getMethod("setMockMode", Boolean::class.javaPrimitiveType).invoke(c, true)
            c
        }.onFailure { Log.i(TAG, "구글 위치 서비스 모의 위치 없음(배포 빌드이거나 미지원): ${it.message}") }.getOrNull()
        enabled = true
        available = true
        Log.i(TAG, "모의 위치 켬 — 태블릿 GPS 를 막는다 (구글 위치 서비스=${fused != null})")
        return true
    }

    /** 모의 위치를 걷는다 — 태블릿 진짜 GPS 로 돌아간다 */
    fun disable() {
        if (!enabled) return
        enabled = false
        cleanup()
        Log.i(TAG, "모의 위치 끔 — 태블릿 GPS")
    }

    /** 남아 있을 수 있는 모의 위치를 모두 걷는다 (앱 시작·끊김). 우리 것이 아니면 조용히 넘어간다 */
    fun cleanup() {
        for (p in PROVIDERS) runCatching { lm.removeTestProvider(p) }
        val f = fused ?: runCatching {
            Class.forName("com.google.android.gms.location.LocationServices")
                .getMethod("getFusedLocationProviderClient", Context::class.java).invoke(null, app)
        }.getOrNull()
        f?.let { c -> runCatching { c.javaClass.getMethod("setMockMode", Boolean::class.javaPrimitiveType).invoke(c, false) } }
        fused = null
        // 모의 위치 앱이 다시 지정됐을 수 있으니 다음 push 에서 다시 시도한다
        if (available == false) available = null
    }

    private fun Location.stamp() {
        time = System.currentTimeMillis()
        elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        if (!hasAccuracy()) accuracy = 1f
    }

    companion object {
        private const val TAG = "MockLocation"
        private val PROVIDERS = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        private const val RETRY_MS = 30_000L
    }
}
