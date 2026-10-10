package com.navapp.auto.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * routes.json(웹앱 경로 원본)을 읽어 시나리오·구간·고정경로를 만든다.
 *
 * routes.json 구조 (웹앱 exportRoutesJson 과 같다)
 *   customLegs  : { "강남-a": [ {id, s, e, sLL:[lat,lng], eLL:[lat,lng], dist(km), ...}, ... ] }
 *   scMeta      : { "강남-a": {name, color, sector?:[[lat,lng]..], roads?} }
 *   fixedRoutes : { "<구간 id>": {coords:[[lat,lng]..], steps, totalM, totalSec} }
 *   waypoints   : { "<구간 id>": [[lat,lng]..] }   ← TMAP 에 넘기던 경유점. 실제 도로 경로가 아니다.
 *
 * 원칙
 *   · 차량 화면에는 fixedRoutes 의 좌표만 그대로 그린다. 경로를 새로 탐색하지 않는다.
 *   · 출발·도착 좌표(와 경유점)만 있는 구간은 "고정경로 없음"으로 표시하고 선택할 수 없게 한다.
 *     출발·도착을 직선으로 잇거나 경유점을 이어 실제 경로처럼 보이게 하지 않는다.
 *   · 고정경로의 처음·끝이 구간의 출발·도착에서 ENDPOINT_TOLERANCE_M 넘게 떨어져 있으면
 *     (예: 웹앱에서 출발·도착을 고친 뒤 내보낸 파일) 다른 구간의 경로일 수 있으므로 표시하지 않는다.
 */
class RouteCatalog(
    val scenarios: List<Scenario>,
    val exportedAt: String?,
    val note: String?,
) {
    fun scenario(key: String?): Scenario? = scenarios.firstOrNull { it.key == key }

    fun find(scenarioKey: String?, legId: String?): Pair<Scenario, LegRoute>? {
        val sc = scenario(scenarioKey) ?: return null
        val leg = sc.legs.firstOrNull { it.leg.id == legId } ?: return null
        return sc to leg
    }

    val selectableLegCount: Int get() = scenarios.sumOf { sc -> sc.legs.count { it.selectable } }

    companion object {
        /** 웹앱 parseTmapRoute 의 SNAP_JOIN_MAX_M 과 같은 값 — 핀과 도로 사이 이 정도까지는 이어 붙였다 */
        const val ENDPOINT_TOLERANCE_M = 150.0

        private val REGION_ORDER = listOf("강남", "판교", "시흥")

        fun parse(text: String): RouteCatalog {
            val root = JSONObject(text)
            val customLegs = root.optJSONObject("customLegs") ?: JSONObject()
            val scMeta = root.optJSONObject("scMeta") ?: JSONObject()
            val fixedRoutes = root.optJSONObject("fixedRoutes") ?: JSONObject()
            val waypoints = root.optJSONObject("waypoints") ?: JSONObject()

            val keys = (customLegs.keys().asSequence() + scMeta.keys().asSequence()).toSortedSet()
            val scenarios = keys.map { key ->
                val meta = scMeta.optJSONObject(key) ?: JSONObject()
                val region = key.substringBefore('-')
                val sector = parsePath(meta.optJSONArray("sector"))
                val legs = customLegs.optJSONArray(key)?.let { arr ->
                    (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i) }
                        .map { o -> legRoute(o, fixedRoutes, waypoints) }
                } ?: emptyList()
                Scenario(
                    key = key,
                    region = region,
                    name = meta.optString("name", key),
                    colorHex = meta.optString("color", "").ifBlank { null },
                    isSector = sector.size >= 3,
                    legs = legs,
                    sector = sector,
                )
            }.sortedWith(compareBy<Scenario>(
                { REGION_ORDER.indexOf(it.region).let { i -> if (i < 0) Int.MAX_VALUE else i } },
                { it.region },
                { it.key },
            ))
            return RouteCatalog(
                scenarios = scenarios,
                exportedAt = root.optString("exportedAt", "").ifBlank { null },
                note = root.optString("note", "").ifBlank { null },
            )
        }

        private fun legRoute(o: JSONObject, fixedRoutes: JSONObject, waypoints: JSONObject): LegRoute {
            val id = o.optString("id", "")
            val sLL = parsePoint(o.optJSONArray("sLL"))
            val eLL = parsePoint(o.optJSONArray("eLL"))
            val leg = Leg(
                id = id,
                start = o.optString("s", ""),
                end = o.optString("e", ""),
                sLL = sLL,
                eLL = eLL,
                distKm = o.optDouble("dist").takeIf { !it.isNaN() },
                waypointCount = waypoints.optJSONArray(id)?.length() ?: 0,
            )
            if (id.isBlank() || sLL == null || eLL == null) {
                return LegRoute(leg, LegStatus.BAD_DATA, null, "구간 ID 또는 출발·도착 좌표가 없습니다")
            }
            val fixedJson = fixedRoutes.optJSONObject(id)
                ?: return LegRoute(leg, LegStatus.NO_FIXED_ROUTE, null,
                    "고정경로 없음 — 출발·도착 좌표" +
                        (if (leg.waypointCount > 0) "와 경유점 ${leg.waypointCount}개" else "") +
                        "만 있습니다")
            val coords = parsePath(fixedJson.optJSONArray("coords"))
            if (coords.size < 2) {
                return LegRoute(leg, LegStatus.BAD_DATA, null, "고정경로 좌표가 2점 미만입니다")
            }
            val route = FixedRoute(
                coords = coords,
                totalM = fixedJson.optDouble("totalM").takeIf { !it.isNaN() && it > 0 },
                totalSec = fixedJson.optDouble("totalSec").takeIf { !it.isNaN() && it > 0 },
                steps = parseSteps(fixedJson.optJSONArray("steps")),
            )
            val gapS = Geo.distanceM(coords.first(), sLL)
            val gapE = Geo.distanceM(coords.last(), eLL)
            if (gapS > ENDPOINT_TOLERANCE_M || gapE > ENDPOINT_TOLERANCE_M) {
                return LegRoute(leg, LegStatus.ENDPOINT_MISMATCH, null,
                    "고정경로 끝점 불일치 — 출발 ${gapS.toInt()}m · 도착 ${gapE.toInt()}m 떨어짐 " +
                        "(출발·도착을 고친 구간일 수 있습니다)")
            }
            return LegRoute(leg, LegStatus.FIXED, route, null)
        }

        /**
         * 회전 안내 지점 (웹앱이 TMAP 응답에서 뽑아 고정경로와 함께 저장한 것).
         * 형식이 틀린 항목은 건너뛴다. 없으면 빈 목록 — 회전 안내를 지어내지 않는다.
         */
        private fun parseSteps(a: JSONArray?): List<RawStep> {
            if (a == null) return emptyList()
            return (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val lat = o.optDouble("lat"); val lng = o.optDouble("lng"); val at = o.optDouble("atMeters")
                if (lat.isNaN() || lng.isNaN() || at.isNaN() || !o.has("turnType")) return@mapNotNull null
                RawStep(
                    turnType = o.optInt("turnType", -1),
                    pos = LatLng(lat, lng),
                    atMeters = at,
                    road = o.optString("road", "").trim(),
                    label = o.optString("label", "").trim(),
                    desc = o.optString("desc", "").trim(),
                )
            }
        }

        private fun parsePoint(a: JSONArray?): LatLng? {
            if (a == null || a.length() < 2) return null
            val lat = a.optDouble(0)
            val lng = a.optDouble(1)
            if (lat.isNaN() || lng.isNaN() || lat !in -90.0..90.0 || lng !in -180.0..180.0) return null
            return LatLng(lat, lng)
        }

        private fun parsePath(a: JSONArray?): List<LatLng> {
            if (a == null) return emptyList()
            return (0 until a.length()).mapNotNull { i -> parsePoint(a.optJSONArray(i)) }
        }
    }
}

data class Scenario(
    val key: String,          // "강남-a"
    val region: String,       // "강남"
    val name: String,         // "ㄹ자 그리드"
    val colorHex: String?,
    val isSector: Boolean,    // 자유주행 구역 — 구간 안내는 없고, 차량 지도에 구역 경계만 그린다
    val legs: List<LegRoute>,
    /** 자유주행 구역 경계 [위도, 경도] (routes.json scMeta.sector) */
    val sector: List<LatLng> = emptyList(),
) {
    val label: String get() = "$region · $name"

    /** 선택할 수 없는 이유 (선택할 수 있는 구간이 하나라도 있으면 null) */
    val unavailableReason: String?
        get() = when {
            isSector -> "자유주행 구역 — 이번 단계에서는 차량 화면에 표시하지 않습니다"
            legs.isEmpty() -> "구간이 없습니다"
            legs.none { it.selectable } -> "고정경로가 있는 구간이 없습니다 (${legs.size}개 구간 모두 출발·도착 좌표만 있음)"
            else -> null
        }
}

data class Leg(
    val id: String,
    val start: String,
    val end: String,
    val sLL: LatLng?,
    val eLL: LatLng?,
    val distKm: Double?,
    val waypointCount: Int,
)

/** routes.json fixedRoutes[].steps 의 한 항목 그대로 */
data class RawStep(
    val turnType: Int,
    val pos: LatLng,
    /** 경로 시작부터 이 지점까지 경로를 따라 잰 거리(m) — 웹앱 저장값 */
    val atMeters: Double,
    val road: String,
    val label: String,
    val desc: String,
)

data class FixedRoute(
    val coords: List<LatLng>,
    val totalM: Double?,
    val totalSec: Double?,
    val steps: List<RawStep> = emptyList(),
) {
    val lengthM: Double by lazy { Geo.lengthM(coords) }
    val bounds: Bounds by lazy { Bounds.of(coords)!! }
}

enum class LegStatus { FIXED, NO_FIXED_ROUTE, ENDPOINT_MISMATCH, BAD_DATA }

data class LegRoute(val leg: Leg, val status: LegStatus, val route: FixedRoute?, val problem: String?) {
    val selectable: Boolean get() = status == LegStatus.FIXED && route != null
}
