package com.navapp.auto.gnss

import kotlin.math.sqrt

/**
 * 정밀 GNSS(NovAtel · Septentrio 등) 수신기가 내보내는 NMEA 문장을 위치로 바꾼다.
 *
 *  · 장비 회사와 상관없이 표준 문장만 쓴다 — GGA(위치·품질·위성 수·HDOP·고도), RMC(속도·방향), GST(위치 오차, 있으면)
 *    말머리(GP·GN·GL·GA·GB)는 가리지 않는다. 체크섬이 틀린 문장은 버린다.
 *  · GGA 가 들어올 때 위치 하나를 만든다. 속도·방향은 같은 시각(또는 1초 안)의 RMC, 오차는 같은 시각의 GST.
 *  · 품질 0(측위 안 됨)이면 위치를 만들지 않는다 — 그러면 앱은 잠시 뒤 태블릿 GPS 로 돌아간다.
 */
class NmeaReader {

    data class Fix(
        val lat: Double,
        val lng: Double,
        /** GGA 품질: 1 단독 · 2 DGPS/SBAS · 4 RTK 고정 · 5 RTK 플로트 · 6 추측항법(INS) */
        val quality: Int,
        val satellites: Int?,
        val hdop: Double?,
        val altitudeM: Double?,
        val speedMs: Double?,
        val courseDeg: Double?,
        /** 위치 오차 추정(m) — GST 가 있으면 그 값, 없으면 품질·HDOP 로 어림 */
        val accuracyM: Double,
        /** UTC 시각 hhmmss.ss (문장에 적힌 그대로) */
        val utc: String,
    ) {
        val qualityLabel: String get() = qualityLabel(quality)
    }

    private data class Rmc(val utc: String, val speedMs: Double?, val courseDeg: Double?, val seconds: Double?)
    private var lastRmc: Rmc? = null
    private var lastGst: Pair<String, Double>? = null
    private val buffer = StringBuilder()

    /** 받은 글자를 넣는다(줄이 잘려 와도 된다). 완성된 위치들 */
    fun feed(chunk: String): List<Fix> {
        val out = ArrayList<Fix>()
        for (c in chunk) {
            if (c == '\n' || c == '\r') {
                if (buffer.isNotEmpty()) { line(buffer.toString())?.let(out::add); buffer.setLength(0) }
            } else if (buffer.length < 512) buffer.append(c) else buffer.setLength(0)   // 줄바꿈 없이 너무 길면 버린다
        }
        return out
    }

    /** 한 줄. 위치가 만들어지면 그것 */
    fun line(raw: String): Fix? {
        val s = raw.trim()
        val start = s.indexOf('$')
        if (start < 0) return null
        val body = checked(s.substring(start + 1)) ?: return null
        val f = body.split(',')
        if (f[0].length < 5) return null
        return when (f[0].substring(f[0].length - 3)) {
            "RMC" -> { rmc(f); null }
            "GST" -> { gst(f); null }
            "GGA" -> gga(f)
            else -> null
        }
    }

    private fun rmc(f: List<String>) {
        if (f.size < 9 || f[2] != "A") { lastRmc = null; return }   // V = 무효
        lastRmc = Rmc(f[1], f[7].toDoubleOrNull()?.let { it * KNOT_MS }, f[8].toDoubleOrNull(), seconds(f[1]))
    }

    private fun gst(f: List<String>) {
        // $xxGST,utc,rms,smaj,smin,orient,latErr,lonErr,altErr
        if (f.size < 8) return
        val la = f[6].toDoubleOrNull() ?: return
        val lo = f[7].toDoubleOrNull() ?: return
        lastGst = f[1] to sqrt(la * la + lo * lo)
    }

    private fun gga(f: List<String>): Fix? {
        if (f.size < 10) return null
        val quality = f[6].toIntOrNull() ?: return null
        if (quality == 0) return null
        val lat = coord(f[2], f[3], 2) ?: return null
        val lng = coord(f[4], f[5], 3) ?: return null
        val utc = f[1]
        val hdop = f[8].toDoubleOrNull()
        // 같은 시각 RMC — 없으면 1초 안의 것
        val rmc = lastRmc?.takeIf { it.utc == utc || near(it.seconds, seconds(utc)) }
        val gstAcc = lastGst?.takeIf { it.first == utc }?.second
        return Fix(
            lat = lat, lng = lng, quality = quality,
            satellites = f[7].toIntOrNull(), hdop = hdop,
            altitudeM = f[9].toDoubleOrNull(),
            speedMs = rmc?.speedMs, courseDeg = rmc?.courseDeg,
            accuracyM = gstAcc ?: estimateAccuracy(quality, hdop),
            utc = utc,
        )
    }

    companion object {
        private const val KNOT_MS = 0.514444

        fun qualityLabel(q: Int): String = when (q) {
            1 -> "단독"; 2 -> "DGPS"; 3 -> "PPS"; 4 -> "RTK 고정"; 5 -> "RTK 플로트"; 6 -> "추측항법"; 7 -> "수동"; 8 -> "시뮬레이션"
            else -> "품질 $q"
        }

        /** GST 가 없을 때 품질·HDOP 로 어림한 오차(m) — 표시·카카오 SDK 정확도용, 측량값이 아니다 */
        fun estimateAccuracy(q: Int, hdop: Double?): Double {
            val h = hdop ?: 1.0
            return when (q) {
                4 -> 0.05
                5 -> 0.5
                2, 3 -> maxOf(0.8, h * 1.0)
                6 -> 3.0
                else -> maxOf(2.5, h * 2.5)
            }
        }

        /** '*' 뒤 체크섬이 맞으면 '*' 앞 본문. 체크섬이 없으면 그대로 받는다(일부 장비·중계기) */
        fun checked(s: String): String? {
            val star = s.indexOf('*')
            if (star < 0) return s
            val want = s.substring(star + 1).take(2).toIntOrNull(16) ?: return null
            var x = 0
            for (i in 0 until star) x = x xor s[i].code
            return if (x == want) s.substring(0, star) else null
        }

        /** ddmm.mmmm(위도 2자리·경도 3자리 도) + 반구 → 도 */
        fun coord(v: String, hemi: String, degDigits: Int): Double? {
            if (v.length <= degDigits) return null
            val d = v.substring(0, degDigits).toIntOrNull() ?: return null
            val m = v.substring(degDigits).toDoubleOrNull() ?: return null
            val x = d + m / 60.0
            return when (hemi) { "S", "W" -> -x; "N", "E" -> x; else -> null }
        }

        private fun seconds(utc: String): Double? {
            if (utc.length < 6) return null
            val h = utc.substring(0, 2).toIntOrNull() ?: return null
            val m = utc.substring(2, 4).toIntOrNull() ?: return null
            val s = utc.substring(4).toDoubleOrNull() ?: return null
            return h * 3600 + m * 60 + s
        }
        private fun near(a: Double?, b: Double?) = a != null && b != null && kotlin.math.abs(a - b) <= 1.0
    }
}
