package com.navapp.auto.data

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant

/**
 * 확정 경로 패키지 (Route Package) — 웹앱 index.html 의 buildRoutePackage / validateRoutePackage 와 같은 규격.
 *
 * 휴대폰 웹앱이 경로를 확정하거나 파일에서 불러오면 NavApp 'routePackage' 로 내용을 넘긴다.
 * Android 는 웹을 믿지 않고 같은 규칙으로 다시 검증(형식·좌표·만료·SHA-256)한 뒤 저장하고,
 * 경로 목록에 덮어 쓴다(RouteCatalog.withPackage) — 안내 엔진·음성·차량 화면이 웹과 같은 경로를 쓴다.
 *
 * 무결성 규칙 nav-app-c14n-v1 (RouteC14n): integrity 를 뺀 객체를 키 정렬·공백 없이 직렬화,
 * 숫자는 round(x × 10⁶) 정수, 문자열은 JSON.stringify 와 같은 이스케이프 → UTF-8 SHA-256.
 */
data class RoutePackage(
    val packageId: String,
    val routeVersion: Int,
    val region: String,
    val title: String,
    val lockedAt: String,
    val expiresAtMs: Long,
    val sha256: String,
    val legs: List<PackageLeg>,
) {
    /** 두 기기에서 맞춰 보는 검증 코드 "AB12-CD34" (웹앱 routePackageCode) */
    val code: String get() = sha256.take(4).uppercase() + "-" + sha256.substring(4, 8).uppercase()

    /** 확정한 순서대로 달리는 가상 시나리오 키 (웹앱 "<지역>-P") */
    val scenarioKey: String get() = "$region-$LOCKED_KEY"

    companion object {
        const val FORMAT = "nav-app-route-package"
        const val SCHEMA = 1
        const val LOCKED_KEY = "P"
        const val MAX_BYTES = 5 * 1024 * 1024
        const val MAX_LEGS = 200
        const val MAX_COORDS = 20_000
        const val MAX_STEPS = 2_000
        const val MAX_STR = 300
        /** TMAP 경로 보관 기한 — 탐색 시각부터 (웹앱 TMAP_ROUTE_RETENTION_MS) */
        const val TMAP_RETENTION_MS = 24 * 60 * 60 * 1000L
        const val CLOCK_SKEW_MS = 10 * 60 * 1000L
        private val SECRET_KEY = Regex("(app_?key|api_?key|token|secret|passw|authoriz|cookie)", RegexOption.IGNORE_CASE)
        private val ID = Regex("^[A-Za-z0-9._-]{1,80}$")

        /** 검증해서 읽는다. 문제가 있으면 IllegalArgumentException(사람이 읽을 이유) */
        fun parse(text: String, nowMs: Long): RoutePackage {
            require(text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "파일이 너무 큽니다" }
            val o = try { JSONObject(text) } catch (e: Exception) { throw IllegalArgumentException("JSON 형식이 아닙니다") }
            require(o.optString("format") == FORMAT) { "nav-app 경로 패키지가 아닙니다" }
            require(o.opt("schemaVersion") is Number && o.getInt("schemaVersion") == SCHEMA) { "지원하지 않는 패키지 버전입니다" }
            findSecret(o, "")?.let { throw IllegalArgumentException("비밀정보로 보이는 항목이 있습니다: $it") }
            val packageId = o.optString("packageId")
            require(packageId.length >= 4 && ID.matches(packageId)) { "packageId 형식이 틀렸습니다" }
            val version = o.optInt("routeVersion", -1)
            require(version in 1..10000) { "routeVersion 이 틀렸습니다" }
            val region = o.optString("region")
            require(region.isNotBlank() && region.length <= 20) { "region 이 없습니다" }
            require(o.optString("coordOrder") == "lat,lng") { "좌표 순서가 lat,lng 가 아닙니다" }
            val created = time(o, "createdAt"); time(o, "lockedAt"); val expires = time(o, "expiresAt")
            val arr = o.optJSONArray("legs")
            require(arr != null && arr.length() in 1..MAX_LEGS) { "구간 목록이 비었거나 너무 많습니다" }

            val ids = HashSet<String>()
            val tmapTimes = ArrayList<Long>()
            val legs = (0 until arr.length()).map { i ->
                val at = "구간 ${i + 1}"
                val l = arr.optJSONObject(i) ?: throw IllegalArgumentException("$at: 형식이 틀렸습니다")
                require(l.opt("sequence") is Number && l.getInt("sequence") == i) { "$at: 순서 번호가 맞지 않습니다" }
                val legId = l.optString("legId")
                require(legId.length in 1..64 && ID.matches(legId)) { "$at: legId 형식이 틀렸습니다" }
                require(ids.add(legId)) { "$at: 같은 구간($legId)이 두 번 들어 있습니다" }
                val scKey = l.optString("scenarioKey")
                require(scKey.isNotBlank() && scKey.length <= 40) { "$at: scenarioKey 가 없습니다" }
                val start = point(l.optJSONObject("start"), "$at: 출발")
                val end = point(l.optJSONObject("end"), "$at: 도착")
                val source = l.optString("source")
                // kakao: 추천 수집 계획을 카카오로 탐색한 구간 — TMAP 처럼 탐색 시각이 있고 24시간 안에 만료된다
                require(source == "tmap" || source == "kakao" || source == "fixed") { "$at: source 가 틀렸습니다" }
                if (source == "tmap" || source == "kakao") tmapTimes += time(l, "fetchedAt")
                val r = l.optJSONObject("route") ?: throw IllegalArgumentException("$at: 경로 좌표가 없습니다")
                val ca = r.optJSONArray("coords")
                require(ca != null && ca.length() in 2..MAX_COORDS) { "$at: 경로 좌표가 없거나 너무 많습니다" }
                val coords = (0 until ca.length()).map { j ->
                    val p = ca.optJSONArray(j)
                    require(p != null && p.length() == 2) { "$at: ${j + 1}번째 좌표가 틀렸습니다" }
                    val ll = LatLng(num(p.opt(0)), num(p.opt(1)))
                    require(inKorea(ll)) { "$at: ${j + 1}번째 좌표가 틀렸습니다 ([위도, 경도] 순서·대한민국 범위)" }
                    ll
                }
                val sa = r.optJSONArray("steps")
                require(sa != null && sa.length() <= MAX_STEPS) { "$at: 안내 지점 목록이 틀렸습니다" }
                val steps = (0 until sa.length()).map { j ->
                    val s = sa.optJSONObject(j) ?: throw IllegalArgumentException("$at: ${j + 1}번째 안내 지점이 틀렸습니다")
                    val tt = s.opt("turnType")
                    val atM = num(s.opt("atMeters"))
                    val pos = LatLng(num(s.opt("lat")), num(s.opt("lng")))
                    require(tt is Number && tt.toDouble() == Math.floor(tt.toDouble()) && tt.toInt() in 0..999 &&
                            atM >= 0 && inKorea(pos)) { "$at: ${j + 1}번째 안내 지점이 틀렸습니다" }
                    val road = s.optString("road", ""); val desc = s.optString("desc", "")
                    require(road.length <= MAX_STR && desc.length <= MAX_STR) { "$at: 안내 문구가 너무 깁니다" }
                    RawStep(tt.toInt(), pos, atM, road.trim(), "", desc.trim())
                }
                val totalM = num(r.opt("totalM")); val totalSec = num(r.opt("totalSec"))
                require(totalM in 0.0..1e6 && totalSec in 0.0..1e6) { "$at: 거리·시간이 틀렸습니다" }
                PackageLeg(
                    sequence = i, scenarioKey = scKey, scenarioName = l.optString("scenarioName", ""), legId = legId,
                    startName = l.optJSONObject("start")?.optString("name", "").orEmpty(),
                    endName = l.optJSONObject("end")?.optString("name", "").orEmpty(),
                    start = start, end = end, source = source,
                    route = FixedRoute(coords, totalM.takeIf { it > 0 }, totalSec.takeIf { it > 0 }, steps),
                )
            }

            // 무결성
            val ig = o.optJSONObject("integrity") ?: throw IllegalArgumentException("무결성 정보(SHA-256)가 없습니다")
            require(ig.optString("algorithm") == "SHA-256") { "무결성 알고리즘이 SHA-256 이 아닙니다" }
            val hash = RouteC14n.packageHash(o)
            require(ig.optString("sha256").lowercase() == hash) { "SHA-256 검증 실패 — 파일이 바뀌었거나 손상됐습니다" }

            // 기한
            require(created <= nowMs + CLOCK_SKEW_MS) { "만든 시각이 미래입니다 — 기기 시계를 확인하세요" }
            if (tmapTimes.isNotEmpty()) {
                require(expires <= tmapTimes.min() + TMAP_RETENTION_MS + 60_000) { "TMAP 경로 보관 기한(탐색 후 24시간)을 넘는 만료 시각입니다" }
            }
            require(nowMs < expires) { "만료된 경로입니다 — 다시 탐색해 확정하세요" }

            return RoutePackage(packageId, version, region, o.optString("title", ""), o.optString("lockedAt"), expires, hash, legs)
        }

        private fun time(o: JSONObject, key: String): Long = try {
            Instant.parse(o.getString(key)).toEpochMilli()
        } catch (e: Exception) { throw IllegalArgumentException("$key 시각이 틀렸습니다") }

        private fun num(v: Any?): Double = (v as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: Double.NaN

        private fun point(o: JSONObject?, what: String): LatLng {
            val ll = LatLng(num(o?.opt("lat")), num(o?.opt("lng")))
            require(inKorea(ll)) { "$what 좌표가 틀렸습니다" }
            return ll
        }

        /** 대한민국 범위 — [위도, 경도] 순서가 뒤바뀐 좌표도 여기서 걸린다 (웹앱 ROUTE_PKG_BOUNDS) */
        fun inKorea(p: LatLng) = p.lat in 33.0..39.5 && p.lng in 124.0..132.0

        private fun findSecret(v: Any?, path: String): String? = when (v) {
            is JSONObject -> v.keys().asSequence().firstNotNullOfOrNull { k ->
                if (SECRET_KEY.containsMatchIn(k)) "$path.$k".trimStart('.') else findSecret(v.opt(k), "$path.$k")
            }
            is JSONArray -> (0 until v.length()).firstNotNullOfOrNull { findSecret(v.opt(it), path) }
            else -> null
        }
    }
}

data class PackageLeg(
    val sequence: Int,
    val scenarioKey: String,
    val scenarioName: String,
    val legId: String,
    val startName: String,
    val endName: String,
    val start: LatLng,
    val end: LatLng,
    /** "tmap" | "kakao" | "fixed" */
    val source: String,
    val route: FixedRoute,
) {
    /** 경로 목록에 넣을 구간 — 패키지의 출발·도착·경로를 그대로 쓴다 (고정경로 끝점 검사 대상이 아니다) */
    fun toLegRoute(): LegRoute = LegRoute(
        Leg(legId, startName, endName, start, end, (route.totalM ?: route.lengthM) / 1000.0, 0),
        LegStatus.FIXED, route, null,
    )
}

/**
 * 확정 경로를 경로 목록에 덮어 쓴다.
 *  · 패키지에 든 구간은 원래 시나리오에서도 패키지 경로를 쓴다 (웹앱 routeFor 와 같은 우선순위)
 *  · 확정한 순서 그대로의 가상 시나리오 "<지역>-P" 를 더한다 — 시나리오가 섞여 있어도 이어서 달린다
 */
fun RouteCatalog.withPackage(pkg: RoutePackage?): RouteCatalog {
    if (pkg == null) return this
    val byId = pkg.legs.associateBy { it.legId }
    val replaced = scenarios.filter { it.key != pkg.scenarioKey }.map { sc ->
        if (sc.legs.none { it.leg.id in byId }) sc
        else sc.copy(legs = sc.legs.map { lr -> byId[lr.leg.id]?.toLegRoute() ?: lr })
    }
    val locked = Scenario(
        key = pkg.scenarioKey, region = pkg.region, name = "📌 확정 v${pkg.routeVersion}", colorHex = "#a855f7",
        isSector = false, legs = pkg.legs.map { it.toLegRoute() },
    )
    return RouteCatalog(replaced + locked, exportedAt, note)
}

/** nav-app-c14n-v1 정규 직렬화 · SHA-256 (웹앱 c14n · sha256Hex 와 같은 결과) */
object RouteC14n {

    fun canonical(v: Any?): String = StringBuilder().also { write(v, it) }.toString()

    /** integrity 를 뺀 패키지의 SHA-256 (16진수 소문자) */
    fun packageHash(pkg: JSONObject): String {
        val body = JSONObject()
        pkg.keys().forEach { k -> if (k != "integrity") body.put(k, pkg.get(k)) }
        return sha256Hex(canonical(body))
    }

    fun sha256Hex(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun write(v: Any?, sb: StringBuilder) {
        when (v) {
            null, JSONObject.NULL -> sb.append("null")
            is Boolean -> sb.append(if (v) "true" else "false")
            is Number -> {
                val d = v.toDouble()
                require(d.isFinite()) { "숫자가 아닌 값" }
                sb.append(Math.round(d * 1e6).toString())
            }
            is String -> quote(v, sb)
            is JSONArray -> {
                sb.append('[')
                for (i in 0 until v.length()) { if (i > 0) sb.append(','); write(v.get(i), sb) }
                sb.append(']')
            }
            is JSONObject -> {
                sb.append('{')
                v.keys().asSequence().toList().sorted().forEachIndexed { i, k ->
                    if (i > 0) sb.append(',')
                    quote(k, sb); sb.append(':'); write(v.get(k), sb)
                }
                sb.append('}')
            }
            else -> throw IllegalArgumentException("직렬화할 수 없는 값")
        }
    }

    /** JSON.stringify 와 같은 이스케이프 (짝 없는 서로게이트는 \\uXXXX) */
    private fun quote(s: String, sb: StringBuilder) {
        sb.append('"')
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\b' -> sb.append("\\b")
                c == '\u000C' -> sb.append("\\f")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c < ' ' -> sb.append("\\u%04x".format(c.code))
                c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate() -> { sb.append(c).append(s[i + 1]); i++ }
                c.isSurrogate() -> sb.append("\\u%04x".format(c.code))
                else -> sb.append(c)
            }
            i++
        }
        sb.append('"')
    }
}
