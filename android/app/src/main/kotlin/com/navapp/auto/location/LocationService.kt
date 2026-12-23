package com.navapp.auto.location

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.navapp.auto.AppState
import com.navapp.auto.R
import com.navapp.auto.phone.WebActivity
import com.navapp.auto.phone.KakaoTripRecorder

/**
 * 휴대폰 GPS 로 현재 위치를 1초마다 받는 포그라운드 서비스 (type=location).
 *
 * 차량 화면에서 돌고 있어도 시스템은 앱을 '포그라운드'로 보지 않는다(Android for Cars 문서).
 * 그래서 휴대폰 화면이 꺼져도 위치가 끊기지 않도록 포그라운드 서비스로 받는다.
 * 경로 탐색·안내는 하지 않는다 — 위치를 AppState 에 넣을 뿐이다.
 */
class LocationService : Service(), LocationListener {

    private lateinit var lm: LocationManager

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        AppState.init(this)
        lm = getSystemService(LocationManager::class.java)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_REFRESH) {
            // 정밀 GNSS → 태블릿 GPS 로 돌아왔다 — 모의 위치를 걷은 뒤 진짜 GPS 를 다시 신청한다
            if (hasLocationPermission(this)) startUpdates()
            return START_STICKY
        }
        if (!hasLocationPermission(this)) {
            Log.w(TAG, "위치 권한 없음 — 서비스를 멈춘다")
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(NOTIFICATION_ID, notification())
            }
        } catch (e: Exception) {
            // Android 12+ 에서 백그라운드 시작이 막히거나(ForegroundServiceStartNotAllowedException)
            // Android 14+ 에서 위치 권한 조건이 맞지 않으면 여기로 온다.
            Log.w(TAG, "포그라운드 서비스 시작 실패", e)
            stopSelf()
            return START_NOT_STICKY
        }
        runCatching { KakaoTripRecorder.recordEvent(this, "location_service_started") }.onFailure { KakaoTripRecorder.reportFailure(it) }
        startUpdates()
        return START_STICKY
    }

    @Suppress("MissingPermission")   // hasLocationPermission 으로 확인했다
    private fun startUpdates() {
        try {
            lm.removeUpdates(this)
            lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { AppState.onLocation(it) }
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, UPDATE_MS, 0f, this, Looper.getMainLooper())
            AppState.setLocationActive(true)
        } catch (e: Exception) {
            Log.w(TAG, "GPS 요청 실패", e)
            AppState.setLocationActive(false)
        }
    }

    override fun onLocationChanged(location: Location) {
        AppState.onLocation(location)
        try { KakaoTripRecorder.recordLocation(this, location) }
        catch (error: Exception) {
            KakaoTripRecorder.reportFailure(error)
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(recordingError = true))
        }
    }

    @Deprecated("API 29 미만 호환")
    override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
    override fun onProviderEnabled(provider: String) { runCatching { KakaoTripRecorder.recordEvent(this, "provider_enabled:$provider") }.onFailure { KakaoTripRecorder.reportFailure(it) } }
    override fun onProviderDisabled(provider: String) { runCatching { KakaoTripRecorder.recordEvent(this, "provider_disabled:$provider") }.onFailure { KakaoTripRecorder.reportFailure(it) } }

    override fun onDestroy() {
        lm.removeUpdates(this)
        AppState.setLocationActive(false)
        super.onDestroy()
    }

    private fun notification(recordingError: Boolean = false): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "위치 갱신", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, WebActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, LocationService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_my_location)
            .setContentTitle(if (recordingError) "\uc8fc\ud589 \uae30\ub85d \uc800\uc7a5 \uc2e4\ud328" else "\uc218\uc9d1 \uacbd\ub85c \ud45c\uc2dc \uc911")
            .setContentText("휴대폰 GPS 로 차량 화면의 현재 위치를 갱신합니다")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "중지", stop).build())
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val TAG = "LocationService"
        private const val CHANNEL_ID = "location"
        private const val NOTIFICATION_ID = 1
        private const val UPDATE_MS = 1000L
        private const val ACTION_STOP = "com.navapp.auto.STOP_LOCATION"
        private const val ACTION_REFRESH = "com.navapp.auto.REFRESH_LOCATION"

        /** 돌고 있으면 GPS 신청을 다시 한다 (안 돌고 있으면 아무것도 안 한다) */
        fun refresh(c: Context) {
            if (holders.isEmpty() || !hasLocationPermission(c)) return
            runCatching { c.startService(Intent(c, LocationService::class.java).setAction(ACTION_REFRESH)) }
                .onFailure { Log.w(TAG, "GPS 다시 신청 실패", it) }
        }

        fun hasLocationPermission(c: Context) =
            c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

        /**
         * GPS 를 쓰는 쪽 — 차량 화면("car")과 휴대폰 화면("phone").
         * 둘 중 하나라도 쓰고 있으면 서비스를 유지한다 (차량 연결이 끊겨도 휴대폰 화면의 GPS·기록은 이어진다).
         */
        private val holders = mutableSetOf<String>()

        /** 시작할 수 없으면 false (권한 없음·백그라운드 시작 제한) */
        fun start(c: Context, holder: String = "phone"): Boolean {
            holders += holder
            if (!hasLocationPermission(c)) return false
            return try {
                c.startForegroundService(Intent(c, LocationService::class.java))
                true
            } catch (e: Exception) {
                Log.w(TAG, "서비스 시작 실패", e)
                false
            }
        }

        /** holder 가 더 이상 GPS 를 쓰지 않는다. 아무도 안 쓰면 서비스를 멈춘다. holder 가 null 이면 무조건 멈춘다(사용자 중지) */
        fun stop(c: Context, holder: String? = null) {
            if (holder == null) holders.clear() else holders -= holder
            if (holders.isEmpty()) c.stopService(Intent(c, LocationService::class.java))
        }
    }
}
