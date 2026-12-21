package com.navapp.auto.phone

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * 카카오 안내 기록(kakao-trips 폴더의 jsonl)을 주행기록 엑셀의 시트 하나(카카오_주행기록)로 바꾼다.
 *
 * 원칙 — 기록에 있는 값은 하나도 빼지 않는다. 같은 값을 두 번 적지만 않는다.
 *   · 한 줄 = 기록 한 건 (시각순). 기록의 모든 항목이 각자 열이 된다 (모르는 새 항목도 자동으로 열이 생긴다).
 *   · 좌표(KATEC)는 위도·경도로 바꿔 적고, 원래 좌표도 옆 칸에 그대로 남긴다.
 *   · 경로의 좌표 목록은 '경로 좌표' 줄로 하나씩 펼친다.
 *   · 중복: 직전 같은 종류 기록과 내용이 똑같으면 내용은 다시 적지 않고 '같은 내용' 칸에 그렇다고 적는다 (시각은 남는다).
 *     한 기록 안에서 똑같은 묶음(예: 주 경로 위치 = 위치)도 '같은 내용' 칸에 적고 다시 적지 않는다.
 *   · 목록(차선·안전정보 등)은 원문(JSON) 그대로 한 칸에 — 안의 좌표에는 위도·경도를 덧붙인다.
 *   · 엑셀 한 칸 한도(32767자)를 넘는 값은 '(이어서)' 칸으로 나눠 적는다.
 *
 * 결과: { sessions:[{id, bytes}], sheets:[{name, cols:[폭], rows:[[머리글], [값]...]}] } — 빈 칸은 null
 */
object KakaoTripSheets {
    const val SHEET = "카카오_주행기록"
    private const val CELL_MAX = 32000
    private val KST = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSSSSS").withZone(ZoneOffset.ofHours(9))
    private val SKIP = setOf("type", "sessionId", "recordedAt")

    class Session(val id: String, val lines: Sequence<String>, val bytes: Long)

    /** 기록 종류 — 이 순서대로 열을 배치한다 (모르는 종류는 뒤에) */
    private val TYPES = linkedMapOf(
        "start" to "안내 시작", "route" to "경로", "route_point" to "경로 좌표", "initial_route_detail" to "최초 경로 정보",
        "route_guide_detail" to "경로 안내 상세", "guide" to "회전·차선 안내", "sdk_location_detail" to "카카오 위치",
        "location" to "태블릿 GPS", "safety_guide" to "안전운행 안내", "nearby_safety" to "주변 안전정보", "cits" to "교통신호(C-ITS)",
        "voice_start" to "음성 안내 시작", "voice_end" to "음성 안내 끝", "event" to "이벤트", "coverage_summary" to "수신 현황",
        "stop" to "기록 종료")

    /** 항목 이름 → 한글 (모르는 이름은 그대로) */
    private val LABEL = mapOf(
        "context" to "안내 정보", "destinationLatitude" to "목적지 위도", "destinationLongitude" to "목적지 경도",
        "vehicle" to "차량", "scenario" to "시나리오", "legId" to "구간 ID", "destination" to "목적지", "waypoints" to "경유지", "entry" to "시작 화면",
        "coordinateSystem" to "좌표계", "coordinateOrder" to "좌표 순서", "source" to "경로 구분", "reason" to "사유", "event" to "이벤트",
        "schemaVersion" to "기록 형식 버전", "sdkType" to "SDK 형식",
        "avoidOptions" to "회피 옵션", "containsFerryRoute" to "페리 포함", "desc" to "설명", "hasTheOtherSideRoute" to "반대편 경로 있음",
        "networkVersion" to "도로망 버전", "priority" to "탐색 옵션", "routeSource" to "경로 출처", "totalCost" to "통행료",
        "totalDist" to "총거리(m)", "totalTime" to "소요(초)", "destinationOnLeftSide" to "목적지 왼쪽",
        "duration" to "재생 시간", "guideObj" to "안내 대상", "voiceCode" to "음성 코드", "voiceDist" to "음성 거리",
        "busLane" to "버스차로", "curDirection" to "현재 안내", "nextDirection" to "다음 안내", "dirNameType" to "방향 이름 종류",
        "directionAng" to "방향 각도", "directionNames" to "방향 이름", "laneColor" to "차선 색", "location" to "위치",
        "distFromS" to "출발점부터(m)", "facilityType" to "시설 종류", "linkIdx" to "링크 번호", "locationType" to "위치 종류",
        "polyIdx" to "좌표 번호", "pos" to "좌표", "roadName" to "도로명", "roadType" to "도로 종류", "trafficSpd" to "교통 속도",
        "trafficSt" to "교통 상태", "nodeName" to "안내 지점", "rgCode" to "안내 코드", "hipassInfo" to "하이패스", "hwInfo" to "고속도로 정보",
        "imgDirection" to "방향 이미지", "lane" to "차선", "laneInfos" to "차선 목록", "multiRouteInfo" to "다중 경로",
        "roadEvents" to "도로 이벤트", "safetyZones" to "안전 구간", "direction" to "안내 지점", "directionCode" to "안내 코드",
        "lanes" to "차선", "safetiesOnGuide" to "안전정보", "gpsMatched" to "카카오 매칭 GPS", "gpsOrigin" to "원본 GPS",
        "altitude" to "고도", "angle" to "방향", "angleTrust" to "방향 신뢰", "hdop" to "HDOP", "posTrust" to "위치 신뢰",
        "speed" to "속도", "speedTrust" to "속도 신뢰", "timestamp" to "GPS 시각", "valid" to "유효", "vdop" to "VDOP",
        "locationForIndoorRoute" to "실내 경로 위치", "locationForPrimaryRoute" to "주 경로 위치",
        "locationForSecondaryRoute" to "보조 경로 위치", "simulationJump" to "모의 점프", "citsList" to "신호 목록",
        "latitude" to "위도", "longitude" to "경도", "locationTimeMs" to "GPS 시각(ms)", "elapsedRealtimeNanos" to "기기 경과(ns)",
        "accuracyM" to "정확도(m)", "speedMps" to "속도(m/s)", "bearingDegrees" to "방향(°)", "altitudeM" to "고도(m)",
        "provider" to "위치 제공자", "isMock" to "가상 위치", "scope" to "범위",
        "routeNo" to "경로 번호", "pointCount" to "좌표 수", "seq" to "순번", "lat" to "위도", "lon" to "경도")

    private fun label(path: List<String>) = path.filter { it != "data" }.joinToString(" · ") { LABEL[it] ?: it }.ifEmpty { "값" }

    private class Row(val time: String, val type: String, val session: String, val leg: String) {
        val values = LinkedHashMap<String, Any>()   // 열 키 → 값
        val same = mutableListOf<String>()
    }

    fun build(sessions: List<Session>): JSONObject {
        val rows = mutableListOf<Row>()
        val ids = JSONArray()
        sessions.forEach { s ->
            ids.put(JSONObject().put("id", s.id).put("bytes", s.bytes))
            var leg = ""
            var routeNo = 0
            var lastPoints: String? = null
            val lastOfType = HashMap<String, Pair<String, String>>()   // 종류 → (내용, 시각)
            s.lines.forEach { line ->
                val r = runCatching { JSONObject(line) }.getOrNull()
                if (r == null) {   // 깨진 줄도 버리지 않는다
                    rows.add(Row("", "읽을 수 없는 줄", s.id, leg).apply { values["raw"] = line })
                    return@forEach
                }
                val type = r.optString("type")
                if (type == "start") r.optJSONObject("context")?.optString("legId")?.takeIf { it.isNotEmpty() }?.let { leg = it }
                val row = Row(kst(r.optString("recordedAt")), type, r.optString("sessionId", s.id), leg)
                rows.add(row)
                val payload = JSONObject().apply { r.keys().forEach { k -> if (k !in SKIP) put(k, r.get(k)) } }
                val key = payload.toString()
                val prev = lastOfType[type]
                lastOfType[type] = key to row.time
                if (prev != null && prev.first == key) {
                    row.same.add("직전 ${TYPES[type] ?: type} 기록(${prev.second.take(19).takeLast(8)})과 같음")
                    return@forEach
                }
                if (type == "route") {
                    val pts = payload.optJSONArray("points") ?: JSONArray()
                    payload.remove("points")
                    val ptsKey = pts.toString()
                    if (pts.length() > 0 && ptsKey == lastPoints) {
                        row.values["routeNo"] = routeNo; row.values["pointCount"] = pts.length()
                        row.same.add("경로 좌표 = 경로 번호 $routeNo")
                    } else if (pts.length() > 0) {
                        routeNo++; lastPoints = ptsKey
                        row.values["routeNo"] = routeNo; row.values["pointCount"] = pts.length()
                        flatten(payload, emptyList(), row)
                        for (i in 0 until pts.length()) {
                            val q = pts.optJSONArray(i) ?: continue
                            rows.add(Row(row.time, "route_point", row.session, leg).apply {
                                values["routeNo"] = routeNo; values["seq"] = i + 1
                                q.opt(0)?.let { values["lat"] = it }; q.opt(1)?.let { values["lon"] = it }
                            })
                        }
                        return@forEach
                    } else row.values["pointCount"] = 0
                }
                flatten(payload, emptyList(), row)
            }
        }
        return JSONObject().put("sessions", ids).put("sheets", JSONArray().put(table(rows)))
    }

    /** 기록 한 건을 열로 펼친다 — 같은 묶음이 이미 있으면 다시 펼치지 않고 '같은 내용'에 적는다 */
    private fun flatten(o: JSONObject, path: List<String>, row: Row) {
        val seen = LinkedHashMap<String, String>()   // 묶음 내용 → 이름
        o.keys().forEach { k ->
            val v = o.get(k)
            val p = path + k
            when {
                v == JSONObject.NULL -> {}
                v is JSONObject && isPos(v) -> {
                    val col = p.joinToString(".")
                    wgs(v)?.let { (la, lo) -> row.values["$col#위도"] = la; row.values["$col#경도"] = lo }
                    row.values["$col#원래"] = "${v.optString("sdkType")} ${v.optString("coordinateSystem")} ${v.opt("x")},${v.opt("y")}".trim()
                }
                v is JSONObject -> {
                    val text = v.toString()
                    val same = seen[text]
                    if (same != null && v.length() > 0) row.same.add("${label(p)} = $same")
                    else { seen[text] = label(p); flatten(v, p, row) }
                }
                v is JSONArray -> if (v.length() > 0) row.values[p.joinToString(".")] = withLatLon(v).toString()
                else -> row.values[p.joinToString(".")] = v
            }
        }
    }

    private fun isPos(v: JSONObject) = v.has("x") && v.has("y") && v.has("coordinateSystem")

    /** 목록 안의 좌표에 위도·경도를 덧붙인다 (원래 값은 그대로) */
    private fun withLatLon(v: Any?): Any? = when (v) {
        is JSONArray -> JSONArray().apply { for (i in 0 until v.length()) put(withLatLon(v.get(i))) }
        is JSONObject -> JSONObject().apply {
            v.keys().forEach { k -> put(k, withLatLon(v.get(k))) }
            if (isPos(v)) wgs(v)?.let { (la, lo) -> put("위도", la); put("경도", lo) }
        }
        else -> v
    }

    /** 행들을 표로 — 열은 기록 종류 순서, 같은 종류 안에서는 처음 나온 순서 */
    private fun table(rows: List<Row>): JSONObject {
        val order = TYPES.keys.toList()
        val byType = rows.groupBy { it.type }
        val typeOrder = order.filter { it in byType } + byType.keys.filter { it !in order }
        val columns = LinkedHashMap<String, Int>()   // 열 키 → 칸 수 (긴 값은 여러 칸)
        typeOrder.forEach { t -> byType.getValue(t).forEach { r -> r.values.forEach { (k, v) ->
            val parts = cellParts(v).size
            if ((columns[k] ?: 0) < parts) columns[k] = parts
        } } }
        val header = mutableListOf("시각", "구분", "세션", "구간", "같은 내용")
        val widths = mutableListOf(27, 16, 38, 14, 40)
        val used = HashSet(header)
        columns.forEach { (k, n) ->
            val base = unique(headerOf(k), used)
            for (i in 0 until n) {
                header.add(if (i == 0) base else "$base (이어서 ${i + 1})")
                widths.add(if (k.contains("#")) 12 else 14)
            }
        }
        val out = JSONArray().put(JSONArray(header))
        rows.forEach { r ->
            val a = JSONArray().put(r.time).put(TYPES[r.type] ?: r.type).put(r.session).put(r.leg)
                .put(if (r.same.isEmpty()) JSONObject.NULL else r.same.joinToString(" / "))
            columns.forEach { (k, n) ->
                val parts = r.values[k]?.let { cellParts(it) } ?: emptyList()
                for (i in 0 until n) a.put(parts.getOrNull(i) ?: JSONObject.NULL)
            }
            out.put(a)
        }
        return JSONObject().put("name", SHEET).put("cols", JSONArray(widths)).put("rows", out)
    }

    private fun headerOf(key: String): String {
        val parts = key.split("#")
        val base = label(parts[0].split("."))
        return when (val suffix = parts.getOrNull(1)) { null -> base; "원래" -> "$base (원래 좌표)"; else -> "$base $suffix" }
    }

    private fun unique(h: String, used: MutableSet<String>): String {
        var name = h; var i = 2
        while (!used.add(name)) { name = "$h ($i)"; i++ }
        return name
    }

    /** 엑셀 한 칸에 들어가게 나눈다 — 숫자·참거짓은 그대로 */
    private fun cellParts(v: Any): List<Any> {
        if (v is Double && (v.isNaN() || v.isInfinite())) return listOf(v.toString())
        if (v !is String) return listOf(v)
        if (v.length <= CELL_MAX) return listOf(v)
        return v.chunked(CELL_MAX)
    }

    private fun kst(iso: String): String = runCatching { KST.format(Instant.parse(iso)) }.getOrDefault(iso)

    private fun wgs(pos: JSONObject): Pair<Double, Double>? {
        val x = pos.optDouble("x", Double.NaN); val y = pos.optDouble("y", Double.NaN)
        if (x.isNaN() || y.isNaN()) return null
        return when (pos.optString("coordinateSystem")) {
            "KATEC" -> katecToWgs84(x, y).let { (la, lo) -> Math.round(la * 1e7) / 1e7 to Math.round(lo * 1e7) / 1e7 }
            "WGS84" -> y to x
            else -> null
        }
    }

    /**
     * KATEC(카카오 SDK 좌표) → WGS84 위도·경도.
     * 베셀 타원체 TM(원점 38°N 128°E, 축척 0.9999, 가산 400000·600000) 역변환 뒤 3변수 좌표 이동.
     * 기록된 경로 출발점(SDK 가 바꾼 WGS84)과 1m 안으로 맞는 값으로 정했다.
     */
    fun katecToWgs84(x: Double, y: Double): Pair<Double, Double> {
        val a = 6377397.155; val f = 1 / 299.1528128; val e2 = 2 * f - f * f; val k0 = 0.9999
        val lat0 = Math.toRadians(38.0); val lon0 = Math.toRadians(128.0)
        val ep2 = e2 / (1 - e2)
        fun m(phi: Double) = a * ((1 - e2 / 4 - 3 * e2 * e2 / 64 - 5 * e2.pow(3) / 256) * phi -
            (3 * e2 / 8 + 3 * e2 * e2 / 32 + 45 * e2.pow(3) / 1024) * sin(2 * phi) +
            (15 * e2 * e2 / 256 + 45 * e2.pow(3) / 1024) * sin(4 * phi) - (35 * e2.pow(3) / 3072) * sin(6 * phi))
        val mu = (m(lat0) + (y - 600000) / k0) / (a * (1 - e2 / 4 - 3 * e2 * e2 / 64 - 5 * e2.pow(3) / 256))
        val e1 = (1 - sqrt(1 - e2)) / (1 + sqrt(1 - e2))
        val phi1 = mu + (3 * e1 / 2 - 27 * e1.pow(3) / 32) * sin(2 * mu) + (21 * e1 * e1 / 16 - 55 * e1.pow(4) / 32) * sin(4 * mu) +
            (151 * e1.pow(3) / 96) * sin(6 * mu) + (1097 * e1.pow(4) / 512) * sin(8 * mu)
        val c1 = ep2 * cos(phi1).pow(2); val t1 = tan(phi1).pow(2)
        val n1 = a / sqrt(1 - e2 * sin(phi1).pow(2)); val r1 = a * (1 - e2) / (1 - e2 * sin(phi1).pow(2)).pow(1.5)
        val d = (x - 400000) / (n1 * k0)
        val lat = phi1 - (n1 * tan(phi1) / r1) * (d * d / 2 - (5 + 3 * t1 + 10 * c1 - 4 * c1 * c1 - 9 * ep2) * d.pow(4) / 24 +
            (61 + 90 * t1 + 298 * c1 + 45 * t1 * t1 - 252 * ep2 - 3 * c1 * c1) * d.pow(6) / 720)
        val lon = lon0 + (d - (1 + 2 * t1 + c1) * d.pow(3) / 6 + (5 - 2 * c1 + 28 * t1 - 3 * c1 * c1 + 8 * ep2 + 24 * t1 * t1) * d.pow(5) / 120) / cos(phi1)
        // 베셀 → WGS84
        val n = a / sqrt(1 - e2 * sin(lat).pow(2))
        val bx = n * cos(lat) * cos(lon) - 145.907
        val by = n * cos(lat) * sin(lon) + 505.034
        val bz = n * (1 - e2) * sin(lat) + 685.756
        val wa = 6378137.0; val wf = 1 / 298.257223563; val we2 = 2 * wf - wf * wf
        val p = hypot(bx, by)
        var la = atan2(bz, p * (1 - we2))
        repeat(6) { val wn = wa / sqrt(1 - we2 * sin(la).pow(2)); la = atan2(bz + we2 * wn * sin(la), p) }
        return Math.toDegrees(la) to Math.toDegrees(atan2(by, bx))
    }
}
