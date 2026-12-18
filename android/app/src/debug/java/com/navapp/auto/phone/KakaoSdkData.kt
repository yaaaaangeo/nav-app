package com.navapp.auto.phone

import org.json.JSONObject
import java.time.Instant

/** 카카오 SDK 콜백 객체를 기록용 JSON 으로 바꾼다 — 시험 화면(KakaoSdkTestActivity)과 메인 화면 안내(KakaoEmbeddedMap)가 같이 쓴다. */
object KakaoSdkData {
    // Public SDK data only. Avoid binary images, audio buffers, SDK objects with side effects and internal methods.
    private val sdkFields = setOf("safetiesOnGuide", "location", "code", "safetyId", "passed", "speedLimit", "variableSpeedLimit", "onViolation", "sectionAvrSpeed", "remainTimeToCutline", "sectionType", "limit", "pos", "x", "y", "distFromS", "linkIdx", "polyIdx", "roadName", "roadType", "facilityType", "trafficSt", "trafficSpd", "locationType", "curDirection", "nextDirection", "rgCode", "nodeName", "directionNames", "dirNameType", "directionAng", "laneColor", "lane", "laneInfos", "turnType", "pocketType", "busType", "highlightType", "suggest", "colorType", "safetyZones", "safetyZoneType", "fromLocation", "toLocation", "roadEvents", "title", "desc", "type", "startTime", "endTime", "busLane", "usable", "timeInfos", "hwInfo", "nearRgs", "nearSas", "nearestJc", "voiceCode", "voiceDist", "duration", "guideObj", "citsList", "hashKey", "state", "gpsOrigin", "gpsMatched", "valid", "speed", "angle", "altitude", "hdop", "vdop", "timestamp", "posTrust", "speedTrust", "angleTrust", "simulationJump", "eventId", "text", "updateTime", "spats", "remainTime", "hipassInfo", "gateInfo", "imgDirection", "multiRouteInfo", "priority", "avoidOptions", "totalDist", "totalTime", "totalCost", "destinationOnLeftSide", "hasTheOtherSideRoute", "containsFerryRoute", "routeSource", "networkVersion", "direction", "fromLocationForSecondaryRoute", "toLocationForSecondaryRoute", "distGap", "timeGap", "costGap", "gasBrand", "lpgBrand", "repairExist", "atmExist", "foodExist", "elecChargerExist", "freightCarRestExist", "gasStIds", "lpgStIds", "hydrogenStIds", "elecChargerStIds", "tollFare", "voiceMan", "voiceWoman", "locationForPrimaryRoute", "locationForSecondaryRoute", "locationForIndoorRoute")

    fun toJson(value: Any?, depth: Int = 0): Any {
        if (value == null) return JSONObject.NULL
        if (value is String || value is Boolean) return value
        if (value is Number) return if (value.toDouble().isFinite()) value else JSONObject.NULL
        if (value is Enum<*>) return value.name
        if (value is java.util.Calendar) return Instant.ofEpochMilli(value.timeInMillis).toString()
        if (value is Map<*, *>) {
            val out = JSONObject(); value.entries.forEach { (k, v) -> if (k is String) out.put(k, toJson(v, depth + 1)) }; return out
        }
        if (value is Iterable<*>) {
            val out = org.json.JSONArray(); value.forEach { out.put(toJson(it, depth + 1)) }; return out
        }
        if (depth >= 8) return JSONObject().put("captureStatus", "depth_limit").put("sdkType", value.javaClass.simpleName)
        if (!value.javaClass.name.startsWith("com.kakaomobility.knsdk.")) return JSONObject().put("captureStatus", "unsupported_type").put("type", value.javaClass.name)
        val out = JSONObject().put("sdkType", value.javaClass.simpleName)
        if (value.javaClass.simpleName == "DoublePoint" || value.javaClass.simpleName == "IntPoint") out.put("coordinateSystem", "KATEC")
        value.javaClass.methods.filter { it.parameterCount == 0 && !it.name.contains('$') }.forEach { method ->
            val rawName = when { method.name.startsWith("get") && method.name.length > 3 -> method.name.substring(3)
                method.name.startsWith("is") && method.name.length > 2 -> method.name.substring(2)
                else -> "" }
            val name = rawName.replaceFirstChar { it.lowercase() }
            if (name in sdkFields) try { out.put(name, toJson(method.invoke(value), depth + 1)) }
            catch (error: Exception) { out.put(name, JSONObject().put("captureStatus", "field_error").put("errorType", error.javaClass.simpleName)) }
        }
        return out
    }

    /** 경로 선을 (위도, 경도) 목록으로 */
    fun routePoints(route: com.kakaomobility.knsdk.trip.kntrip.knroute.KNRoute?): List<Pair<Double, Double>> =
        route?.routePolylineWGS84()?.mapNotNull { point ->
            val lat = point["y"]?.toDouble(); val lon = point["x"]?.toDouble()
            if (lat == null || lon == null || !lat.isFinite() || !lon.isFinite()) null else lat to lon
        } ?: emptyList()
}
