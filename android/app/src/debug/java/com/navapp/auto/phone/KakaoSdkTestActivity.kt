package com.navapp.auto.phone

import androidx.appcompat.app.AppCompatActivity
import android.Manifest
import android.graphics.Color
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.location.LocationManager
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.navapp.auto.location.LocationService
import com.kakaomobility.knsdk.KNSDK
import com.kakaomobility.knsdk.KNRoutePriority
import com.kakaomobility.knsdk.common.objects.KNPOI
import com.kakaomobility.knsdk.guidance.knguidance.KNGuidance
import com.kakaomobility.knsdk.guidance.knguidance.KNGuidance_RouteGuideDelegate
import com.kakaomobility.knsdk.guidance.knguidance.KNGuidance_GuideStateDelegate
import com.kakaomobility.knsdk.guidance.knguidance.KNGuidance_LocationGuideDelegate
import com.kakaomobility.knsdk.guidance.knguidance.routeguide.KNGuide_Route
import com.kakaomobility.knsdk.ui.view.KNNaviView
import org.json.JSONObject
import java.time.Instant

/** Debug-only, local key entry for checking Kakao SDK authentication. */
class KakaoSdkTestActivity : AppCompatActivity() {
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101 && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            LocationService.start(this, "kakao-test")
        }
    }

    override fun onDestroy() {
        if (KakaoTripRecorder.activeSession(this) == null) LocationService.stop(this, "kakao-test")
        super.onDestroy()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == DriveUploader.REQ_AUTH) DriveUploader.onAuthResult(this, data)
    }

    private fun sdkData(value: Any?): Any = KakaoSdkData.toJson(value)

    private fun laneDirection(code: Int): String {
        val descriptions = listOf(1 to "\uc720\ud134", 2 to "\uc88c\ud68c\uc804", 4 to "\uc88c\uce21", 8 to "\uc9c1\uc9c4", 16 to "\uc6b0\uce21", 32 to "\uc6b0\ud68c\uc804")
        val directions = descriptions.filter { code and it.first != 0 }.map { it.second }
        val unknownBits = code and 63.inv()
        return (directions + if (unknownBits != 0) listOf("unknown:$unknownBits") else emptyList()).joinToString("+").ifEmpty { "\uc815\ubcf4 \uc5c6\uc74c" }
    }

    private fun logCsv(contents: String): String {
        val fields = listOf("type", "recordedAt", "simulation", "latitude", "longitude", "speedSdk", "speedKmh", "speedMps", "bearingDegrees", "direction", "directionCode", "lanes", "laneInterpretation", "details")
        fun quote(value: String): String = "\"" + value.replace("\"", "\"\"") + "\""
        val result = StringBuilder(fields.joinToString(",") + "\r\n")
        fun row(values: List<String>) { result.append(values.joinToString(",") { quote(it) }).append("\r\n") }
        contents.lineSequence().filter { it.isNotBlank() }.forEach { line ->
            val item = JSONObject(line)
            row(fields.map { key -> when (key) {
                "details" -> item.toString()
                "speedKmh" -> item.opt("speedSdk")?.takeUnless { it == JSONObject.NULL }?.toString() ?: ""
                "laneInterpretation" -> {
                    val lanes = item.optJSONArray("lanes")
                    (0 until (lanes?.length() ?: 0)).map { i ->
                        val raw = lanes?.optString(i) ?: ""
                        val turn = Regex("(?:\\uBC29\\uD5A5\\uCF54\\uB4DC|turnType)=(\\d+)").find(raw)?.groupValues?.get(1)?.toIntOrNull()
                        val suggest = Regex("(?:\\uCD94\\uCC9C|suggest)=(\\d+)").find(raw)?.groupValues?.get(1)?.toIntOrNull()
                        if (turn == null) raw else "${i + 1}: ${laneDirection(turn)} / " + when (suggest) { 0 -> "\ucd94\ucc9c \uc544\ub2d8"; 1 -> "\ucd94\ucc9c"; else -> "\ucd94\ucc9c \ubbf8\ud655\uc778" }
                    }.joinToString("; ")
                }
                else -> item.opt(key)?.takeUnless { it == JSONObject.NULL }?.toString() ?: ""
            } })
            val route = item.optJSONArray("route") ?: item.optJSONArray("points")
            if (route != null) for (i in 0 until route.length()) {
                val obj = route.optJSONObject(i)
                val pair = route.optJSONArray(i)
                val lat = obj?.opt("y") ?: pair?.opt(0)
                val lon = obj?.opt("x") ?: pair?.opt(1)
                row(fields.map { key -> when (key) {
                    "type" -> "route_point"; "recordedAt" -> item.optString("recordedAt");
                    "simulation" -> item.opt("simulation")?.toString() ?: "false"
                    "latitude" -> lat?.toString() ?: ""; "longitude" -> lon?.toString() ?: ""
                    else -> ""
                } })
            }
        }
        return result.toString()
    }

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
        val latitude = EditText(this).apply { hint = "\ubaa9\uc801\uc9c0 \uc704\ub3c4 (37.5665)"; inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED }
        val longitude = EditText(this).apply { hint = "\ubaa9\uc801\uc9c0 \uacbd\ub3c4 (126.9780)"; inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED }
        val live = Button(this).apply { text = "\uc2e4\uc81c \uae38 \uc548\ub0b4 \uc2dc\uc791"; isEnabled = false }
        val stopRecording = Button(this).apply {
            text = "\uae30\ub85d \uc885\ub8cc"
            visibility = if (KakaoTripRecorder.activeSession(this@KakaoSdkTestActivity) != null) View.VISIBLE else View.GONE
        }
        val integrated = intent.getBooleanExtra("navappIntegrated", false)
        if (integrated) {
            latitude.setText(intent.getDoubleExtra("latitude", Double.NaN).toString())
            longitude.setText(intent.getDoubleExtra("longitude", Double.NaN).toString())
            latitude.isEnabled = false
            longitude.isEnabled = false
            simulate.text = "\uac00\uc0c1 GPS \ubaa8\uc758\uc8fc\ud589 (\ud14c\uc2a4\ud2b8)"
        }
        val testFile = java.io.File(filesDir, "kakao-test-" + java.util.UUID.randomUUID() + ".jsonl")
        var testRecording = false
        val observedSdk = linkedMapOf<String, Int>()
        val observedNull = linkedMapOf<String, Int>()
        val observedKinds = listOf("sdk_location_detail", "route_guide_detail", "safety_guide", "nearby_safety", "cits", "voice_start", "voice_end", "initial_route_detail")
        fun coverage(): JSONObject {
            val result = JSONObject().put("scope", "current_activity_segment")
            observedKinds.forEach { kind -> result.put(kind, JSONObject().put("callbacks", observedSdk[kind] ?: 0)
                .put("nullCallbacks", observedNull[kind] ?: 0).put("status", if ((observedSdk[kind] ?: 0) > 0) "received" else "not_received")) }
            return result
        }
        var testGpsDropout = false
        val dropoutTest = Button(this).apply {
            text = "GPS \ub04a\uae40 \ubaa8\uc758\uc2dc\ud5d8 (8\ucd08)"
            visibility = View.GONE
        }
        fun testRow(row: JSONObject) {
            synchronized(testFile) {
                row.put("simulation", true).put("recordedAt", Instant.now().toString())
                testFile.appendText(row.toString() + "\n", Charsets.UTF_8)
            }
        }
        val retryTest = Button(this).apply {
            text = "\uc774\uc804 \ubaa8\uc758\uc8fc\ud589 Drive \uc804\uc1a1"
            visibility = if (filesDir.listFiles()?.any { it.name.startsWith("kakao-test-") && it.extension == "jsonl" } == true) View.VISIBLE else View.GONE
        }
        val downloadLog = Button(this).apply { text = "\uc8fc\ud589 \uae30\ub85d \ub2e4\uc6b4\ub85c\ub4dc" }
        var useSimulation = true
        var autoStarted = false
        var gpsWaitSeconds = 0
        val output = TextView(this).apply { text = "인증 후 모의주행을 시작하세요."; textSize = 14f }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(16, 16, 16, 16)
            setBackgroundColor(Color.rgb(15, 19, 30))
            addView(status)
            addView(key, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            addView(button)
            addView(simulate)
            addView(latitude)
            addView(longitude)
            addView(live)
            addView(stopRecording)
            addView(dropoutTest)
            addView(retryTest)
            addView(downloadLog)
            addView(output)
        }
        listOf(status, output, key, latitude, longitude, button, simulate, live, stopRecording).forEach {
            it.setTextColor(Color.WHITE)
        }
        listOf(key, latitude, longitude).forEach { it.setHintTextColor(Color.LTGRAY) }
        listOf(button, simulate, live, stopRecording, dropoutTest, retryTest, downloadLog).forEach { it.setBackgroundColor(Color.rgb(42, 54, 75)) }
        if (integrated) {
            val label = listOfNotNull(intent.getStringExtra("vehicle"), intent.getStringExtra("destination"))
                .filter { it.isNotBlank() }.joinToString("  /  ")
            output.text = if (label.isEmpty()) "\uce74\uce74\uc624 \uc548\ub0b4" else label
            // \u25b6 \uc2dc\uc791\uc73c\ub85c \ub4e4\uc5b4\uc628 \uc2e4\uc81c \uc548\ub0b4 \ud654\uba74 \u2014 \uac1c\ubc1c\uc6a9 \ud14c\uc2a4\ud2b8 \ubc84\ud2bc\uc740 \ubcf4\uc774\uc9c0 \uc54a\uac8c \ud55c\ub2e4 (\uae30\ub85d \uc885\ub8cc\ub9cc \ub0a8\uae40)
            listOf(simulate, dropoutTest, retryTest, downloadLog, latitude, longitude, live).forEach { it.visibility = View.GONE }
        }
        setContentView(layout)
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 101)
        } else {
            LocationService.start(this, "kakao-test")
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
            val onInitialized: (com.kakaomobility.knsdk.common.objects.KNError?) -> Unit = { error ->
                    runOnUiThread {
                        status.text = if (error == null) "카카오 SDK 인증 성공" else "카카오 SDK 인증 실패: ${error.code}"
                        if (error == null) {
                            KakaoSdkSession.initializedKey = appKey
                            getSharedPreferences("kakao_sdk_auth", MODE_PRIVATE).edit().putString("native_key", appKey).apply()
                            if (integrated) { key.visibility = View.GONE; button.visibility = View.GONE }
                            // 웹에서 ▶ 시작으로 들어왔으면 버튼을 다시 누르게 하지 않고 바로 실제 길 안내를 시작한다 (첫 인증 때 한 번만)
                            if (integrated && !autoStarted) {
                                autoStarted = true
                                output.text = "경로를 탐색하고 있습니다…"
                                live.post { if (live.isEnabled && !isFinishing) live.performClick() }
                            }
                        }
                        simulate.isEnabled = error == null
                        live.isEnabled = error == null
                        button.isEnabled = true
                    }
            }
            try {
                // 지도(KakaoEmbeddedMap)가 이미 같은 키로 인증했으면 다시 인증하지 않는다
                if (KakaoSdkSession.isReady(appKey)) onInitialized(null)
                else {
                    KNSDK.install(application, "$filesDir/kakao-sdk")
                    KNSDK.initializeWithAppKey(appKey, "1.0.0", "nav-app-test") { error -> onInitialized(error) }
                }
                key.text.clear()
            } catch (error: Throwable) {
                status.text = "SDK 실행 실패: ${error.javaClass.simpleName}: ${error.message}"
                button.isEnabled = true
            }
        }
        if (KakaoTripRecorder.activeSession(this) != null) {
            output.text = "\uc774\uc804 \uae30\ub85d\uc774 \ub0a8\uc544 \uc788\uc2b5\ub2c8\ub2e4. \uac19\uc740 \uad6c\uac04\uc5d0\uc11c \uc2e4\uc81c \uae38 \uc548\ub0b4\ub97c \ub2e4\uc2dc \uc2dc\uc791\ud558\uba74 \uae30\ub85d\uc774 \uc774\uc5b4\uc9d1\ub2c8\ub2e4."
        }
        dropoutTest.setOnClickListener {
            if (!testRecording || testGpsDropout) return@setOnClickListener
            testGpsDropout = true
            dropoutTest.isEnabled = false
            testRow(JSONObject().put("type", "event").put("event", "simulated_gps_interruption"))
            output.text = "\ubaa8\uc758 GPS \uc704\uce58 \uc785\ub825 \uc911\ub2e8 \uc911 (8\ucd08)"
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                if (testRecording) {
                    testRow(JSONObject().put("type", "event").put("event", "simulated_gps_restored"))
                    testGpsDropout = false
                    dropoutTest.isEnabled = true
                    output.text = "\ubaa8\uc758 GPS \uc704\uce58 \uc785\ub825 \uc7ac\uac1c"
                }
            }, 8000)
        }
        downloadLog.setOnClickListener {
            val tests = filesDir.listFiles()?.filter { it.name.startsWith("kakao-test-") && it.extension == "jsonl" } ?: emptyList()
            val real = java.io.File(filesDir, "kakao-trips").listFiles()?.filter { it.extension == "jsonl" } ?: emptyList()
            val logs = (tests + real).sortedByDescending { it.lastModified() }
            if (logs.isEmpty()) { output.text = "\uc800\uc7a5\ub41c \uc8fc\ud589 \uae30\ub85d\uc774 \uc5c6\uc2b5\ub2c8\ub2e4."; return@setOnClickListener }
            val dateFormat = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.KOREA)
            val labels = logs.map { file ->
                val kind = if (file.name.startsWith("kakao-test-")) "\ubaa8\uc758\uc8fc\ud589" else "\uc2e4\uc81c \uc8fc\ud589"
                "$kind  ${dateFormat.format(java.util.Date(file.lastModified()))}  (${file.length() / 1024 + 1} KB)"
            }.toTypedArray()
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("\ub2e4\uc6b4\ub85c\ub4dc\ud560 \uae30\ub85d \uc120\ud0dd")
                .setItems(labels) { _, index ->
                    try {
                        val file = logs[index]
                        val contents = file.readText(Charsets.UTF_8)
                        val csv = logCsv(contents)
                        val base = (if (file.name.startsWith("kakao-test-")) "simulation_" else "trip_") + file.nameWithoutExtension
                        val original = FileSaver.save(this, "$base.jsonl", "application/x-ndjson", file.readBytes(), unique = true)
                        val table = FileSaver.save(this, "$base.csv", "text/csv", ("\uFEFF" + csv).toByteArray(Charsets.UTF_8), unique = true)
                        output.text = if (original != null && table != null) "\ub2e4\uc6b4\ub85c\ub4dc/\uc218\uc9d1\uacbd\ub85c\uc5d0 CSV\uc640 \uc6d0\ubcf8 JSONL\uc744 \uc800\uc7a5\ud588\uc2b5\ub2c8\ub2e4." else "\uc77c\ubd80 \ub610\ub294 \uc804\uccb4 \uc800\uc7a5\uc5d0 \uc2e4\ud328\ud588\uc2b5\ub2c8\ub2e4."
                    } catch (error: Exception) {
                        output.text = "\uae30\ub85d \ub2e4\uc6b4\ub85c\ub4dc \uc2e4\ud328: ${error.message}"
                    }
                }.setNegativeButton("\ucde8\uc18c", null).show()
        }
        retryTest.setOnClickListener {
            val previous = filesDir.listFiles()?.filter { it.name.startsWith("kakao-test-") && it.extension == "jsonl" }?.maxByOrNull { it.lastModified() }
            if (previous == null) { output.text = "No test recording found"; return@setOnClickListener }
            retryTest.isEnabled = false
            output.text = "Uploading saved simulation to Drive..."
            DriveUploader.upload(this, "test_simulation_${previous.name}", "application/x-ndjson", previous.readBytes(), "TEST") { ok, message ->
                output.text = message
                retryTest.isEnabled = true
            }
        }
        stopRecording.setOnClickListener {
            if (testRecording) {
                testRow(JSONObject().put("type", "coverage_summary").put("data", coverage()))
                testRecording = false
                testGpsDropout = false
                dropoutTest.visibility = View.GONE
                testRow(JSONObject().put("type", "stop"))
                stopRecording.visibility = View.GONE
                retryTest.visibility = View.VISIBLE
                output.text = "\ubaa8\uc758\uc8fc\ud589 \uae30\ub85d\uc744 \uae30\uae30\uc5d0 \uc800\uc7a5\ud588\uc2b5\ub2c8\ub2e4."
                return@setOnClickListener
            }
            try {
                KakaoTripRecorder.recordSdkData(this, "coverage_summary", coverage())
                KakaoTripRecorder.stop(this)
                stopRecording.visibility = View.GONE
                output.text = "\uae30\ub85d\uc744 \uae30\uae30\uc5d0 \uc800\uc7a5\ud588\uc2b5\ub2c8\ub2e4. \uc804\uc1a1\uc740 \uc544\uc9c1 \uc5f0\uacb0\ub418\uc9c0 \uc54a\uc558\uc2b5\ub2c8\ub2e4."
            } catch (error: Exception) {
                KakaoTripRecorder.reportFailure(error)
                output.text = "\uae30\ub85d \uc885\ub8cc \uc800\uc7a5 \uc2e4\ud328. \ub2e4\uc2dc \uc2dc\ub3c4\ud558\uc138\uc694."
            }
        }
        val savedKey = getSharedPreferences("kakao_sdk_auth", MODE_PRIVATE).getString("native_key", null)
        if (!savedKey.isNullOrBlank() && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            key.setText(savedKey)
            button.performClick()
        }
        live.setOnClickListener { useSimulation = false; simulate.performClick() }
        simulate.setOnClickListener {
            if (!useSimulation && KakaoTripRecorder.activeSession(this) != null) {
                val previous = KakaoTripRecorder.activeMetadata(this)
                val requestedLeg = intent.getStringExtra("legId") ?: ""
                if (previous == null || requestedLeg.isEmpty() || previous.optString("legId") != requestedLeg || previous.optString("scenario") != (intent.getStringExtra("scenario") ?: "") || previous.optString("vehicle") != (intent.getStringExtra("vehicle") ?: "")) {
                    output.text = "\uc774\uc804 \uae30\ub85d\uacfc \uac19\uc740 \uad6c\uac04\uc744 \uc120\ud0dd\ud558\uac70\ub098 \uae30\ub85d\uc744 \uc885\ub8cc\ud558\uc138\uc694."
                    useSimulation = true
                    return@setOnClickListener
                }
            }
            val start: KNPOI
            val goal: KNPOI
            val vias = mutableListOf<KNPOI>()
            val requiredPoints = mutableListOf<Pair<Double, Double>>()
            if (useSimulation && !integrated) {
                start = KNPOI("Start", 309840, 552483, "Start")
                goal = KNPOI("Destination", 321497, 532896, "Destination")
            } else {
                val lat = latitude.text.toString().toDoubleOrNull()
                val lon = longitude.text.toString().toDoubleOrNull()
                if (lat == null || lon == null || lat !in 33.0..39.5 || lon !in 124.0..132.0) {
                    output.text = "\ubaa9\uc801\uc9c0 \uc704\ub3c4\uc640 \uacbd\ub3c4\ub97c \ud655\uc778\ud574 \uc8fc\uc138\uc694."
                    useSimulation = true
                    return@setOnClickListener
                }
                val manager = getSystemService(LOCATION_SERVICE) as LocationManager
                val location = try { manager.getLastKnownLocation(LocationManager.GPS_PROVIDER) } catch (_: SecurityException) { null }
                if (!useSimulation && (location == null || SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos > 30_000_000_000L || !location.hasAccuracy() || location.accuracy > 100f)) {
                    useSimulation = true
                    if (integrated && !isFinishing) {
                        // \u25b6 \uc2dc\uc791\uc73c\ub85c \ub4e4\uc5b4\uc654\uc73c\uba74 \uc2e4\ud328\ub85c \uba48\ucd94\uc9c0 \uc54a\uace0 GPS \uac00 \uc7a1\ud790 \ub54c\uae4c\uc9c0 1\ucd08\ub9c8\ub2e4 \ub2e4\uc2dc \uc2dc\ub3c4\ud55c\ub2e4
                        gpsWaitSeconds++
                        output.text = "GPS \uc218\uc2e0 \ub300\uae30 \uc911\u2026 (${gpsWaitSeconds}\ucd08) \uc2e4\ub0b4\ub77c\uba74 \ubc16\uc73c\ub85c \ub098\uac00 \uc8fc\uc138\uc694."
                        live.postDelayed({ if (!isFinishing && live.isEnabled) live.performClick() }, 1000)
                    } else output.text = "GPS \uc218\uc2e0 \ud6c4 \ub2e4\uc2dc \uc2dc\ub3c4\ud574 \uc8fc\uc138\uc694."
                    return@setOnClickListener
                }
                gpsWaitSeconds = 0
                val waypointArray = try { org.json.JSONArray(intent.getStringExtra("waypoints") ?: "[]") }
                    catch (_: Exception) { output.text = "\uacbd\uc720\uc810 \uc815\ubcf4 \uc624\ub958"; useSimulation = true; return@setOnClickListener }
                if (waypointArray.length() > 5) {
                    output.text = "\uacbd\uc720\uc810\uc774 5\uac1c\ub97c \ub118\uc5b4 \uc548\ub0b4\ub97c \uc2dc\uc791\ud560 \uc218 \uc5c6\uc2b5\ub2c8\ub2e4."
                    useSimulation = true; return@setOnClickListener
                }
                for (i in 0 until waypointArray.length()) {
                    val pair = waypointArray.optJSONArray(i)
                    val waypointLat = pair?.optDouble(0, Double.NaN) ?: Double.NaN
                    val waypointLon = pair?.optDouble(1, Double.NaN) ?: Double.NaN
                    if (waypointLat !in 33.0..39.5 || waypointLon !in 124.0..132.0) {
                        output.text = "\uacbd\uc720\uc810 \uc704\uce58\uac00 \uc62c\ubc14\ub974\uc9c0 \uc54a\uc2b5\ub2c8\ub2e4."
                        useSimulation = true; return@setOnClickListener
                    }
                    requiredPoints.add(waypointLat to waypointLon)
                    val coordinate = KNSDK.convertWGS84ToKATEC(waypointLon, waypointLat)
                    vias.add(KNPOI("\uacbd\uc720\uc810 ${i + 1}", coordinate.x.toInt(), coordinate.y.toInt(), ""))
                }
                // 실제 주행: 구간 출발지에서 떨어져 있으면 출발지까지 먼저 안내한 뒤 확정 경유점·목적지로 간다
                if (!useSimulation) {
                    val legStartLat = intent.getDoubleExtra("startLatitude", Double.NaN)
                    val legStartLon = intent.getDoubleExtra("startLongitude", Double.NaN)
                    if (legStartLat in 33.0..39.5 && legStartLon in 124.0..132.0) {
                        val gap = FloatArray(1)
                        android.location.Location.distanceBetween(location!!.latitude, location.longitude, legStartLat, legStartLon, gap)
                        if (gap[0] > 100f) {
                            if (vias.size < 5) {
                                val p = KNSDK.convertWGS84ToKATEC(legStartLon, legStartLat)
                                vias.add(0, KNPOI("출발지", p.x.toInt(), p.y.toInt(), ""))
                                requiredPoints.add(0, legStartLat to legStartLon)
                            } else {
                                Toast.makeText(this, "경유점이 5개라 출발지를 경유지로 넣지 못했습니다", Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
                val startLat = if (useSimulation) intent.getDoubleExtra("startLatitude", Double.NaN) else location!!.latitude
                val startLon = if (useSimulation) intent.getDoubleExtra("startLongitude", Double.NaN) else location!!.longitude
                if (startLat !in 33.0..39.5 || startLon !in 124.0..132.0) {
                    output.text = "Test start coordinates are unavailable."
                    useSimulation = true; return@setOnClickListener
                }
                val origin = KNSDK.convertWGS84ToKATEC(startLon, startLat)
                val destination = KNSDK.convertWGS84ToKATEC(lon, lat)
                start = KNPOI("\ud604\uc7ac \uc704\uce58", origin.x.toInt(), origin.y.toInt(), "")
                goal = KNPOI("\ubaa9\uc801\uc9c0", destination.x.toInt(), destination.y.toInt(), "")
            }
            // 과금 막이 — 경로 만들기·탐색·안내 시작 3건. 한도면 보내지 않는다
            if (!KakaoQuota.tryUse(this, 3)) { output.text = KakaoQuota.BLOCKED_MESSAGE; Toast.makeText(this, KakaoQuota.BLOCKED_MESSAGE, Toast.LENGTH_LONG).show(); useSimulation = true; return@setOnClickListener }
            val isSimulation = useSimulation
            useSimulation = true
            val naviView = KNNaviView(this).apply { visibility = View.GONE }
            layout.addView(naviView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            simulate.isEnabled = false
            output.text = "예시 경로를 요청하고 있습니다…"
            KNSDK.makeTripWithStart(start, goal, vias.takeIf { it.isNotEmpty() }) { error, trip ->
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
                        if (integrated) {
                            val geometry = routes.first().routePolylineWGS84()?.mapNotNull { point ->
                                val lat = point["y"]?.toDouble(); val lon = point["x"]?.toDouble()
                                if (lat == null || lon == null) null else lat to lon
                            } ?: emptyList()
                            if (!KakaoRouteChecks.passesInOrder(geometry, requiredPoints)) {
                                output.text = "\ud544\uc218 \uacbd\uc720\uc810\uc744 \uc21c\uc11c\ub300\ub85c \ud1b5\uacfc\ud558\uc9c0 \ubabb\ud574 \uc548\ub0b4\ub97c \uc2dc\uc791\ud558\uc9c0 \uc54a\uc2b5\ub2c8\ub2e4."
                                layout.removeView(naviView)
                                simulate.isEnabled = true; live.isEnabled = true
                                return@runOnUiThread
                            }
                        }
                        val simulGuidance = if (isSimulation) KNSDK.sharedSimulGuidance() else null
                        val guidance = if (isSimulation) simulGuidance else KNSDK.sharedGuidance()
                        if (guidance == null) {
                            output.text = "모의주행 기능을 시작할 수 없습니다."
                            simulate.isEnabled = true
                        } else {
                            fun recordRouteUpdate(route: com.kakaomobility.knsdk.trip.kntrip.knroute.KNRoute?, source: String, reason: String?) {
                                val points = route?.routePolylineWGS84()?.mapNotNull { point ->
                                    val lat = point["y"]?.toDouble(); val lon = point["x"]?.toDouble()
                                    if (lat == null || lon == null || !lat.isFinite() || !lon.isFinite()) null else lat to lon
                                } ?: emptyList()
                                if (points.isEmpty()) {
                                    if (isSimulation && testRecording) testRow(JSONObject().put("type", "event").put("event", "route_geometry_unavailable").put("source", source))
                                    else if (!isSimulation) KakaoTripRecorder.recordEvent(this@KakaoSdkTestActivity, "route_geometry_unavailable:$source")
                                    return
                                }
                                if (isSimulation && testRecording) {
                                    val geometry = org.json.JSONArray()
                                    points.forEach { (lat, lon) -> geometry.put(org.json.JSONArray().put(lat).put(lon)) }
                                    testRow(JSONObject().put("type", "route").put("source", source).put("reason", reason ?: JSONObject.NULL)
                                        .put("coordinateSystem", "WGS84").put("coordinateOrder", "latitude,longitude").put("points", geometry))
                                } else if (!isSimulation) KakaoTripRecorder.recordRoute(this@KakaoSdkTestActivity, points, source, reason)
                            }
                            fun recordSdk(type: String, data: Any?) {
                                try {
                                    if ((isSimulation && !testRecording) || (!isSimulation && KakaoTripRecorder.activeSession(this@KakaoSdkTestActivity) == null)) return
                                    observedSdk[type] = (observedSdk[type] ?: 0) + 1
                                    if (data == null) observedNull[type] = (observedNull[type] ?: 0) + 1
                                    val payload = sdkData(data)
                                    val wrapped = if (payload is JSONObject) payload else JSONObject().put("value", payload)
                                    if (isSimulation && testRecording) testRow(JSONObject().put("type", type).put("data", wrapped))
                                    else if (!isSimulation) KakaoTripRecorder.recordSdkData(this@KakaoSdkTestActivity, type, wrapped)
                                } catch (error: Exception) {
                                    KakaoTripRecorder.reportFailure(error)
                                    runOnUiThread { status.text = "SDK \uc815\ubcf4 \uae30\ub85d \uc2e4\ud328" }
                                }
                            }
                            guidance.safetyGuideDelegate = java.lang.reflect.Proxy.newProxyInstance(
                                com.kakaomobility.knsdk.guidance.knguidance.KNGuidance_SafetyGuideDelegate::class.java.classLoader,
                                arrayOf(com.kakaomobility.knsdk.guidance.knguidance.KNGuidance_SafetyGuideDelegate::class.java)
                            ) { _, method, args ->
                                val all = args ?: emptyArray()
                                naviView.javaClass.methods.firstOrNull { it.name == method.name && it.parameterCount == all.size }?.let { m -> runCatching { m.invoke(naviView, *all) } }
                                when (method.name) {
                                    "guidanceDidUpdateSafetyGuide" -> recordSdk("safety_guide", all.getOrNull(1))
                                    "guidanceDidUpdateAroundSafeties" -> recordSdk("nearby_safety", all.getOrNull(1))
                                }
                                null
                            } as com.kakaomobility.knsdk.guidance.knguidance.KNGuidance_SafetyGuideDelegate
                            guidance.citsGuideDelegate = java.lang.reflect.Proxy.newProxyInstance(
                                com.kakaomobility.knsdk.guidance.knguidance.KNGuidance_CitsGuideDelegate::class.java.classLoader,
                                arrayOf(com.kakaomobility.knsdk.guidance.knguidance.KNGuidance_CitsGuideDelegate::class.java)
                            ) { _, method, args ->
                                val all = args ?: emptyArray()
                                naviView.javaClass.methods.firstOrNull { it.name == method.name && it.parameterCount == all.size }?.let { m -> runCatching { m.invoke(naviView, *all) } }
                                if (method.name == "didUpdateCitsGuide") recordSdk("cits", all.getOrNull(1))
                                null
                            } as com.kakaomobility.knsdk.guidance.knguidance.KNGuidance_CitsGuideDelegate
                            guidance.voiceGuideDelegate = java.lang.reflect.Proxy.newProxyInstance(
                                com.kakaomobility.knsdk.guidance.knguidance.KNGuidance_VoiceGuideDelegate::class.java.classLoader,
                                arrayOf(com.kakaomobility.knsdk.guidance.knguidance.KNGuidance_VoiceGuideDelegate::class.java)
                            ) { _, method, args ->
                                val all = args ?: emptyArray()
                                val result = naviView.javaClass.methods.firstOrNull { it.name == method.name && it.parameterCount == all.size }?.let { m -> runCatching { m.invoke(naviView, *all) }.getOrNull() }
                                if (method.name == "willPlayVoiceGuide" || method.name == "didFinishPlayVoiceGuide") recordSdk(if (method.name == "willPlayVoiceGuide") "voice_start" else "voice_end", all.getOrNull(1))
                                if (method.returnType == java.lang.Boolean.TYPE) (result as? Boolean ?: true) else null
                            } as com.kakaomobility.knsdk.guidance.knguidance.KNGuidance_VoiceGuideDelegate
                            guidance.guideStateDelegate = java.lang.reflect.Proxy.newProxyInstance(
                                KNGuidance_GuideStateDelegate::class.java.classLoader,
                                arrayOf(KNGuidance_GuideStateDelegate::class.java)
                            ) { _, method, args ->
                                val callbackArgs = args ?: emptyArray()
                                val forward = naviView.javaClass.methods.firstOrNull { it.name == method.name && it.parameterCount == callbackArgs.size }
                                    ?: naviView.javaClass.methods.firstOrNull { it.name == method.name && it.parameterCount == 1 && callbackArgs.isNotEmpty() }
                                if (forward != null) runOnUiThread {
                                    val forwarded = if (forward.parameterCount == 1) arrayOf(callbackArgs[0]) else callbackArgs
                                    runCatching { forward.invoke(naviView, *forwarded) }
                                }
                                try {
                                    // 과금 막이 — 카카오가 스스로 한 재탐색·경로 갱신도 세고, 한도를 넘으면 안내를 멈춘다
                                    if (method.name in setOf("guidanceRouteChanged", "guidanceDidUpdateRoutes", "guidanceCheckingRouteChange") &&
                                        !KakaoQuota.note(this@KakaoSdkTestActivity)) runOnUiThread {
                                        runCatching { KNSDK.sharedGuidance()?.stop() }
                                        output.text = KakaoQuota.BLOCKED_MESSAGE
                                        Toast.makeText(this@KakaoSdkTestActivity, KakaoQuota.BLOCKED_MESSAGE, Toast.LENGTH_LONG).show()
                                    }
                                    when (method.name) {
                                        "guidanceRouteChanged" -> recordRouteUpdate(callbackArgs.getOrNull(3) as? com.kakaomobility.knsdk.trip.kntrip.knroute.KNRoute, "route_changed", callbackArgs.getOrNull(5)?.toString())
                                        "guidanceDidUpdateRoutes" -> {
                                            val primary = (callbackArgs.getOrNull(1) as? List<*>)?.firstOrNull() as? com.kakaomobility.knsdk.trip.kntrip.knroute.KNRoute
                                            recordRouteUpdate(primary, "routes_updated", null)
                                        }
                                        "guidanceCheckingRouteChange", "guidanceOutOfRoute", "guidanceRouteUnchanged", "guidanceRouteUnchangedWithError" -> {
                                            val detail = callbackArgs.getOrNull(1)?.let { ":$it" } ?: ""
                                            if (isSimulation && testRecording) testRow(JSONObject().put("type", "event").put("event", method.name).put("detail", detail))
                                            else if (!isSimulation) KakaoTripRecorder.recordEvent(this@KakaoSdkTestActivity, method.name + detail)
                                        }
                                    }
                                } catch (error: Exception) {
                                    KakaoTripRecorder.reportFailure(error)
                                    runOnUiThread { status.text = "\uacbd\ub85c \ubcc0\uacbd \uae30\ub85d \uc800\uc7a5 \uc2e4\ud328" }
                                }
                                if (method.name == "guidanceGuideStarted") {
                                    runOnUiThread { output.text = if (isSimulation) "\ubaa8\uc758\uc8fc\ud589 \uc911" else "\uc2e4\uc81c \uae38 \uc548\ub0b4 \uc911"; simulGuidance?.resumeSimul() }
                                }
                                null
                            } as KNGuidance_GuideStateDelegate
                            guidance.locationGuideDelegate = java.lang.reflect.Proxy.newProxyInstance(
                                KNGuidance_LocationGuideDelegate::class.java.classLoader,
                                arrayOf(KNGuidance_LocationGuideDelegate::class.java)
                            ) { _, method, args ->
                                val forward = naviView.javaClass.methods.firstOrNull { it.name == method.name && it.parameterCount == (args?.size ?: 0) }
                                if (forward != null) runOnUiThread { runCatching { forward.invoke(naviView, *(args ?: emptyArray())) } }
                                if (method.name == "guidanceDidUpdateLocation" && (!isSimulation || !testGpsDropout)) recordSdk("sdk_location_detail", args?.getOrNull(1))
                                if (isSimulation && testRecording && !testGpsDropout && method.name == "guidanceDidUpdateLocation") {
                                    val loc = args?.getOrNull(1) as? com.kakaomobility.knsdk.guidance.knguidance.locationguide.KNGuide_Location
                                    val gps = loc?.gpsMatched ?: loc?.gpsOrigin
                                    if (gps != null) {
                                        val wgs = KNSDK.convertKATECToWGS84(gps.pos.x.toInt(), gps.pos.y.toInt())
                                        testRow(JSONObject().put("type", "location").put("latitude", wgs.y).put("longitude", wgs.x)
                                            .put("speedSdk", gps.speed).put("bearingDegrees", gps.angle).put("source", "kakao_simulation"))
                                    }
                                }
                                null
                            } as KNGuidance_LocationGuideDelegate
                            guidance.routeGuideDelegate = object : KNGuidance_RouteGuideDelegate {
                                override fun guidanceDidUpdateRouteGuide(guidance: KNGuidance, routeGuide: KNGuide_Route) {
                                    runOnUiThread { naviView.guidanceDidUpdateRouteGuide(guidance, routeGuide) }
                                    recordSdk("route_guide_detail", routeGuide)
                                    val lanes = routeGuide.lane?.laneInfos
                                    val laneText = lanes?.mapIndexed { i, lane ->
                                        "${i + 1}차선: 추천=${lane.suggest}, 방향코드=${lane.turnType}"
                                    } ?: emptyList()
                                    val row = JSONObject().put("time", Instant.now().toString())
                                        .put("direction", routeGuide.curDirection?.nodeName ?: JSONObject.NULL)
                                        .put("directionCode", routeGuide.curDirection?.rgCode?.toString() ?: JSONObject.NULL)
                                        .put("lanes", org.json.JSONArray(laneText))
                                    if (!isSimulation) {
                                        try { KakaoTripRecorder.recordGuide(this@KakaoSdkTestActivity,
                                            routeGuide.curDirection?.nodeName, routeGuide.curDirection?.rgCode?.toString(), laneText) }
                                        catch (error: Exception) { KakaoTripRecorder.reportFailure(error); output.text = "\uc548\ub0b4 \uae30\ub85d \uc800\uc7a5 \uc2e4\ud328"; return }
                                    }
                                    if (isSimulation && testRecording) testRow(row.put("type", "guide"))
                                    output.text = if (!isSimulation && KakaoTripRecorder.activeSession(this@KakaoSdkTestActivity) == null) "\uae30\ub85d \uc885\ub8cc" else if (!isSimulation) "\uc2e4\uc81c \uc548\ub0b4 \uc911 - \uae30\ub85d \uc800\uc7a5 \uc911" else "카카오 SDK 실제 수신값\n안내: ${routeGuide.curDirection?.nodeName ?: "없음"}\n차선: ${if (laneText.isEmpty()) "현재 정보 없음" else laneText.joinToString(" / ")}\n앱 내부에 기록 중"
                                }
                            }
                            if (!isSimulation) {
                                try {
                                    if (KakaoTripRecorder.activeSession(this@KakaoSdkTestActivity) == null) KakaoTripRecorder.start(this@KakaoSdkTestActivity,
                                        latitude.text.toString().toDouble(), longitude.text.toString().toDouble(),
                                        JSONObject().put("vehicle", intent.getStringExtra("vehicle") ?: "")
                                            .put("scenario", intent.getStringExtra("scenario") ?: "")
                                            .put("legId", intent.getStringExtra("legId") ?: "")
                                            .put("destination", intent.getStringExtra("destination") ?: "")
                                            .put("waypoints", org.json.JSONArray(intent.getStringExtra("waypoints") ?: "[]")))
                                    else KakaoTripRecorder.recordEvent(this@KakaoSdkTestActivity, "navigation_resumed")
                                    val routePoints = routes.first().routePolylineWGS84()?.mapNotNull { point ->
                                        val lat = point["y"]?.toDouble(); val lon = point["x"]?.toDouble()
                                        if (lat == null || lon == null) null else lat to lon
                                    } ?: emptyList()
                                    check(routePoints.isNotEmpty()) { "Kakao route geometry is empty" }
                                    KakaoTripRecorder.recordRoute(this@KakaoSdkTestActivity, routePoints)
                                    stopRecording.visibility = View.VISIBLE
                                } catch (error: Exception) {
                                    KakaoTripRecorder.reportFailure(error)
                                    output.text = "\uae30\ub85d \ud30c\uc77c\uc744 \ub9cc\ub4e4 \uc218 \uc5c6\uc5b4 \uc8fc\ud589\uc744 \uc2dc\uc791\ud558\uc9c0 \uc54a\uc2b5\ub2c8\ub2e4."
                                    simulate.isEnabled = true
                                    return@runOnUiThread
                                }
                            }
                            if (isSimulation) {
                                testRow(JSONObject().put("type", "start").put("vehicle", intent.getStringExtra("vehicle") ?: "")
                                    .put("scenario", intent.getStringExtra("scenario") ?: "").put("legId", intent.getStringExtra("legId") ?: "")
                                    .put("waypoints", org.json.JSONArray(intent.getStringExtra("waypoints") ?: "[]"))
                                    .put("route", org.json.JSONArray(routes.first().routePolylineWGS84() ?: emptyList<Any>())))
                                testRecording = true
                                dropoutTest.visibility = View.VISIBLE
                                stopRecording.text = "\ubaa8\uc758\uc8fc\ud589 \uc885\ub8cc \ubc0f \uae30\ub85d \uc800\uc7a5"
                                stopRecording.visibility = View.VISIBLE
                                simulGuidance?.setSimulationSpeed(60)
                            }
                            recordSdk("initial_route_detail", routes.first())
                            naviView.visibility = View.VISIBLE
                            latitude.visibility = View.GONE
                            longitude.visibility = View.GONE
                            live.visibility = View.GONE
                            key.visibility = View.GONE
                            button.visibility = View.GONE
                            naviView.initWithGuidance(guidance, trip, KNRoutePriority.KNRoutePriority_Recommand, 0)
                            output.text = if (isSimulation) "\ubaa8\uc758\uc8fc\ud589 \uc2dc\uc791" else "\uc2e4\uc81c \uc548\ub0b4 \uc2dc\uc791: \uae30\ub85d \uc800\uc7a5 \uc911"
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

