package com.navapp.auto.phone

import android.app.Activity
import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.kakaomobility.knsdk.KNSDK
import com.kakaomobility.knsdk.KNRoutePriority
import com.kakaomobility.knsdk.common.objects.KNPOI
import com.kakaomobility.knsdk.guidance.knguidance.KNGuidance
import com.kakaomobility.knsdk.guidance.knguidance.KNGuidance_RouteGuideDelegate
import com.kakaomobility.knsdk.guidance.knguidance.KNGuidance_GuideStateDelegate
import com.kakaomobility.knsdk.guidance.knguidance.routeguide.KNGuide_Route
import org.json.JSONObject
import java.time.Instant

/** Debug-only, local key entry for checking Kakao SDK authentication. */
class KakaoSdkTestActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val status = TextView(this).apply { text = "네이티브 앱 키를 입력하고 인증하기를 누르세요."; textSize = 17f }
        val key = EditText(this).apply {
            hint = "카카오 네이티브 앱 키"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSaveEnabled = false
        }
        val button = Button(this).apply { text = "SDK 인증하기" }
        val simulate = Button(this).apply { text = "예시 경로 모의주행 시작"; isEnabled = false }
        val output = TextView(this).apply { text = "인증 후 모의주행을 시작하세요."; textSize = 14f }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(32, 32, 32, 32)
            addView(status)
            addView(key, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            addView(button)
            addView(simulate)
            addView(output)
        }
        setContentView(layout)
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 101)
        }
        button.setOnClickListener {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                status.text = "위치 권한을 허용한 뒤 다시 시도해 주세요."
                requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 101)
                return@setOnClickListener
            }
            val appKey = key.text.toString().trim()
            if (appKey.isEmpty()) { status.text = "네이티브 앱 키를 입력해 주세요."; return@setOnClickListener }
            button.isEnabled = false
            status.text = "인증 중입니다…"
            try {
                KNSDK.install(application, "$filesDir/kakao-sdk")
                KNSDK.initializeWithAppKey(appKey, "1.0.0", "nav-app-test") { error ->
                    runOnUiThread {
                        status.text = if (error == null) "카카오 SDK 인증 성공" else "카카오 SDK 인증 실패: ${error.code}"
                        simulate.isEnabled = error == null
                        button.isEnabled = true
                    }
                }
                key.text.clear()
            } catch (error: Throwable) {
                status.text = "SDK 실행 실패: ${error.javaClass.simpleName}: ${error.message}"
                button.isEnabled = true
            }
        }
        simulate.setOnClickListener {
            simulate.isEnabled = false
            output.text = "예시 경로를 요청하고 있습니다…"
            val start = KNPOI("출발지", 309840, 552483, "출발지")
            val goal = KNPOI("목적지", 321497, 532896, "목적지")
            KNSDK.makeTripWithStart(start, goal, null) { error, trip ->
                runOnUiThread {
                    if (error != null || trip == null) {
                        output.text = "경로 요청 실패: ${error?.code} ${error?.msg ?: ""}"
                        simulate.isEnabled = true
                    } else {
                        output.text = "경로 탐색 중…"
                        trip.routeWithPriority(KNRoutePriority.KNRoutePriority_Recommand, 0) { routeError, routes ->
                          runOnUiThread {
                           if (routeError != null || routes.isNullOrEmpty()) {
                               output.text = "경로 탐색 실패: ${routeError?.code} ${routeError?.msg ?: "경로 없음"}"
                               simulate.isEnabled = true
                           } else {
                        val guidance = KNSDK.sharedSimulGuidance()
                        if (guidance == null) {
                            output.text = "모의주행 기능을 시작할 수 없습니다."
                            simulate.isEnabled = true
                        } else {
                            guidance.guideStateDelegate = java.lang.reflect.Proxy.newProxyInstance(
                                KNGuidance_GuideStateDelegate::class.java.classLoader,
                                arrayOf(KNGuidance_GuideStateDelegate::class.java)
                            ) { _, method, _ ->
                                if (method.name == "guidanceGuideStarted") {
                                    output.text = "경로 준비 완료. 모의주행 위치를 이동합니다…"
                                    guidance.resumeSimul()
                                }
                                null
                            } as KNGuidance_GuideStateDelegate
                            guidance.routeGuideDelegate = object : KNGuidance_RouteGuideDelegate {
                                override fun guidanceDidUpdateRouteGuide(guidance: KNGuidance, routeGuide: KNGuide_Route) {
                                    val lanes = routeGuide.lane?.laneInfos
                                    val laneText = lanes?.mapIndexed { i, lane ->
                                        "${i + 1}차선: 추천=${lane.suggest}, 방향코드=${lane.turnType}"
                                    } ?: emptyList()
                                    val row = JSONObject().put("time", Instant.now().toString())
                                        .put("direction", routeGuide.curDirection?.nodeName ?: JSONObject.NULL)
                                        .put("directionCode", routeGuide.curDirection?.rgCode?.toString() ?: JSONObject.NULL)
                                        .put("lanes", org.json.JSONArray(laneText))
                                    openFileOutput("kakao-simulation.jsonl", MODE_APPEND).bufferedWriter().use { it.appendLine(row.toString()) }
                                    output.text = "카카오 SDK 실제 수신값\n안내: ${routeGuide.curDirection?.nodeName ?: "없음"}\n차선: ${if (laneText.isEmpty()) "현재 정보 없음" else laneText.joinToString(" / ")}\n앱 내부에 기록 중"
                                }
                            }
                            guidance.setSimulationSpeed(60)
                            guidance.startWithTrip(trip, KNRoutePriority.KNRoutePriority_Recommand, 0)
                            output.text = "모의주행 시작: 안내 데이터를 기다리는 중…"
                        }
                           }
                          }
                        }
                    }
                }
            }
        }
    }
}
