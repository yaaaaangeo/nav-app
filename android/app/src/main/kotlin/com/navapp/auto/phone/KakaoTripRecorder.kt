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
