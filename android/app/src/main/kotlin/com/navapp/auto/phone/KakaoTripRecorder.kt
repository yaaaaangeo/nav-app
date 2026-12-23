package com.navapp.auto.phone

import android.content.Context
import android.location.Location
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.util.UUID

/** Durable, separate JSONL per real Kakao drive. Never mixes simulation with GPS. */
object KakaoTripRecorder {
    private const val PREFS = "kakao_trip_recorder"
    private const val ACTIVE = "active_session"
    private const val TAG = "KakaoTripRecorder"

    @Synchronized fun activeSession(context: Context): String? =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(ACTIVE, null)

    @Synchronized fun start(context: Context, latitude: Double, longitude: Double, metadata: JSONObject = JSONObject()): String {
        check(activeSession(context) == null) { "An unfinished recording already exists" }
        val id = UUID.randomUUID().toString()
        append(context, id, JSONObject().put("type", "start").put("destinationLatitude", latitude)
            .put("destinationLongitude", longitude).put("context", metadata))
        check(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(ACTIVE, id).commit()) { "Could not save recording state" }
        return id
    }

    @Synchronized fun recordSdkData(context: Context, type: String, data: JSONObject) {
        val id = activeSession(context) ?: return
        append(context, id, JSONObject().put("type", type).put("data", data))
    }

    @Synchronized fun recordEvent(context: Context, event: String) {
        val id = activeSession(context) ?: return
        append(context, id, JSONObject().put("type", "event").put("event", event))
    }

    @Synchronized fun activeMetadata(context: Context): JSONObject? {
        val id = activeSession(context) ?: return null
        val file = File(context.applicationContext.filesDir, "kakao-trips/$id.jsonl")
        return runCatching { JSONObject(file.bufferedReader().use { it.readLine() }).optJSONObject("context") }.getOrNull()
    }

    @Synchronized fun recordRoute(context: Context, points: List<Pair<Double, Double>>, source: String = "initial_route", reason: String? = null) {
        val id = activeSession(context) ?: return
        val geometry = JSONArray()
        points.forEach { (latitude, longitude) ->
            geometry.put(JSONArray().put(latitude).put(longitude))
        }
        append(context, id, JSONObject().put("type", "route").put("coordinateSystem", "WGS84")
            .put("coordinateOrder", "latitude,longitude").put("source", source)
            .put("reason", reason ?: JSONObject.NULL).put("points", geometry))
    }

    @Synchronized fun recordLocation(context: Context, location: Location) {
        val id = activeSession(context) ?: return
        val row = JSONObject().put("type", "location").put("latitude", location.latitude)
            .put("longitude", location.longitude).put("locationTimeMs", location.time)
            .put("elapsedRealtimeNanos", location.elapsedRealtimeNanos)
            .put("accuracyM", if (location.hasAccuracy()) location.accuracy.toDouble() else JSONObject.NULL)
            .put("speedMps", if (location.hasSpeed()) location.speed.toDouble() else JSONObject.NULL)
            .put("bearingDegrees", if (location.hasBearing()) location.bearing.toDouble() else JSONObject.NULL)
            .put("altitudeM", if (location.hasAltitude()) location.altitude else JSONObject.NULL)
            .put("provider", location.provider ?: "unknown")
            .put("isMock", location.isFromMockProvider)
        append(context, id, row)
    }

    @Synchronized fun recordGuide(context: Context, direction: String?, code: String?, lanes: List<String>) {
        val id = activeSession(context) ?: return
        append(context, id, JSONObject().put("type", "guide")
            .put("direction", direction ?: JSONObject.NULL).put("directionCode", code ?: JSONObject.NULL)
            .put("lanes", JSONArray(lanes)))
    }

    @Synchronized fun stop(context: Context): String? {
        val id = activeSession(context) ?: return null
        append(context, id, JSONObject().put("type", "stop"))
        check(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(ACTIVE).commit()) { "Could not clear recording state" }
        return id
    }

    private fun dir(context: Context) = File(context.applicationContext.filesDir, "kakao-trips")

    /**
     * 엑셀에 넣을 기록 — 아직 엑셀로 내보내지 않은 세션 전부 (시작 순).
     * 안내 중이 아닌데 열려 있는 세션(앱을 나가 안내가 끊긴 경우)은 여기서 닫는다 — 다음 주행이 새 기록으로 시작되게.
     */
    @Synchronized fun exportable(context: Context, guiding: Boolean, vehicle: String? = null): List<KakaoTripSheets.Session> {
        if (!guiding && activeSession(context) != null) { recordEvent(context, "closed_for_export"); stop(context) }
        // 차량을 주면 그 차량의 안내 기록만 (차량을 모르는 예전 기록은 넣는다) — 다른 차량 기록이 섞여 올라가지 않게
        val files = (dir(context).listFiles { f -> f.isFile && f.name.endsWith(".jsonl") }?.sortedBy { it.lastModified() } ?: return emptyList())
            .filter { f -> vehicle == null || sessionVehicle(f).let { it.isEmpty() || it == vehicle } }
        return files.map { f ->
            val bytes = f.length()
            // 읽는 동안 안내가 계속 쓰더라도 지금까지 쓴 만큼만 넣는다 (archive 가 같은 길이로 잘라 옮긴다)
            val buf = ByteArray(bytes.toInt()).also { b -> java.io.DataInputStream(f.inputStream()).use { it.readFully(b) } }
            val text = String(buf, Charsets.UTF_8)
            KakaoTripSheets.Session(f.name.removeSuffix(".jsonl"), text.lineSequence().filter { it.isNotBlank() }, bytes)
        }
    }

    /** 아직 엑셀로 보내지 않은 카카오 안내 기록 수 (세션 = 안내 한 번) — 헤더 📥 주행기록지 버튼 색에 쓴다 */
    @Synchronized fun pendingCount(context: Context, vehicle: String? = null): Int =
        pendingFiles(context).count { vehicle == null || sessionVehicle(it).let { v -> v.isEmpty() || v == vehicle } }

    /** 아직 보내지 않은 안내 기록 — 차량별 수 (차량을 아는 것만) */
    @Synchronized fun pendingByVehicle(context: Context): Map<String, Int> =
        pendingFiles(context).map { sessionVehicle(it) }.filter { it.isNotEmpty() }.groupingBy { it }.eachCount()

    private fun pendingFiles(context: Context): List<File> =
        dir(context).listFiles { f -> f.isFile && f.name.endsWith(".jsonl") && f.length() > 0 }?.toList() ?: emptyList()

    /** 안내 기록의 차량 — 첫 줄(start)의 context.vehicle. 모르면 "" */
    private fun sessionVehicle(f: File): String = try {
        val first = f.bufferedReader(Charsets.UTF_8).use { it.readLine() } ?: ""
        org.json.JSONObject(first).optJSONObject("context")?.optString("vehicle") ?: ""
    } catch (_: Exception) { "" }

    /**
     * 엑셀로 저장한 만큼을 exported/ 로 옮긴다 — 원본은 지우지 않고 보관한다.
     * 내보낸 뒤에 더 쓴 줄(안내 중)은 시작 줄과 함께 남겨 다음 엑셀에 들어가게 한다.
     */
    @Synchronized fun archive(context: Context, sessions: Map<String, Long>) {
        val out = File(dir(context), "exported").apply { mkdirs() }
        sessions.forEach { (id, bytes) ->
            val f = File(dir(context), "$id.jsonl")
            if (!f.isFile || bytes <= 0) return@forEach
            val all = f.readBytes()
            val cut = bytes.toInt().coerceAtMost(all.size)
            FileOutputStream(File(out, "$id.jsonl"), true).use { it.write(all, 0, cut); it.fd.sync() }
            if (cut >= all.size) { f.delete(); return@forEach }
            val nlAt = all.indexOf('\n'.code.toByte()).let { if (it < 0) all.size else it }
            val first = String(all, 0, nlAt, Charsets.UTF_8)
            val rest = all.copyOfRange(cut, all.size)
            val tmp = File(dir(context), "$id.jsonl.tmp")
            FileOutputStream(tmp).use { s ->
                if (first.contains("\"type\":\"start\"")) s.write((first + "\n").toByteArray(Charsets.UTF_8))
                s.write(rest); s.fd.sync()
            }
            check(tmp.renameTo(f) || run { f.delete(); tmp.renameTo(f) }) { "Could not keep the rest of $id" }
        }
    }

    private fun append(context: Context, id: String, row: JSONObject) {
        val dir = File(context.applicationContext.filesDir, "kakao-trips")
        check(dir.isDirectory || dir.mkdirs()) { "Could not create recording directory" }
        row.put("sessionId", id).put("recordedAt", Instant.now().toString()).put("schemaVersion", 1)
        FileOutputStream(File(dir, "$id.jsonl"), true).use { stream ->
            stream.write((row.toString() + "\n").toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
    }

    fun reportFailure(error: Throwable) { Log.e(TAG, "Recording failed", error) }
}
