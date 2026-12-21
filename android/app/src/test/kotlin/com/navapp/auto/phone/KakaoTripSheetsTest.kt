package com.navapp.auto.phone

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class KakaoTripSheetsTest {
    private val id = "beec378b-2f79-4112-adcb-264a429b4251"
    private fun row(type: String, at: String, extra: String = "") =
        """{"type":"$type"$extra,"sessionId":"$id","recordedAt":"$at","schemaVersion":1}"""
    private val pos = """{"sdkType":"DoublePoint","coordinateSystem":"KATEC","x":287228,"y":530135}"""
    private val loc = """{"sdkType":"KNLocation","pos":$pos,"roadName":"서해안로","trafficSpd":36,"trafficSt":"KNTrafficState_Yellow"}"""

    private val lines = listOf(
        row("start", "2026-12-18T02:45:02.870593Z", ""","destinationLatitude":37.5,"destinationLongitude":127.0,"context":{"vehicle":"토레스 1호차","legId":"GN-L-BASE-01","destination":"구산아파트","waypoints":[]}"""),
        row("route", "2026-12-18T02:48:47Z", ""","coordinateSystem":"WGS84","source":"initial_route","reason":null,"points":[[37.3663,126.7246],[37.367,126.725]]"""),
        row("route", "2026-12-18T02:48:50Z", ""","coordinateSystem":"WGS84","source":"routes_updated","reason":null,"points":[[37.3663,126.7246],[37.367,126.725]]"""),
        row("guide", "2026-12-18T03:24:55.9Z", ""","direction":null,"directionCode":"KNRGCode_RightTurn","lanes":["1차선: 추천=0","2차선: 추천=1"]"""),
        row("guide", "2026-12-18T03:30:55Z", ""","direction":null,"directionCode":"KNRGCode_RightTurn","lanes":["1차선: 추천=0","2차선: 추천=1"]"""),
        row("sdk_location_detail", "2026-12-18T03:25:00Z", ""","data":{"gpsMatched":{"pos":$pos,"speed":12.5,"timestamp":"t1"},"gpsOrigin":{"pos":$pos,"speed":12.5,"timestamp":"t1"},"location":$loc,"locationForPrimaryRoute":$loc,"locationForIndoorRoute":null,"futureField":{"brandNew":7}}"""),
        row("safety_guide", "2026-12-18T03:25:02Z", ""","data":{"safetiesOnGuide":[{"code":"KNSafetyCode_SpeedViolationCamera","speedLimit":60,"location":{"pos":$pos}}]}"""),
        row("mystery_type", "2026-12-18T03:25:03Z", ""","data":{"a":1}"""),
        "not json",
        row("stop", "2026-12-18T03:30:00Z"),
    )

    private val sheet by lazy {
        val out = KakaoTripSheets.build(listOf(KakaoTripSheets.Session(id, lines.asSequence(), 1234)))
        assertEquals(1234L, out.getJSONArray("sessions").getJSONObject(0).getLong("bytes"))
        val sheets = out.getJSONArray("sheets")
        assertEquals("시트는 하나", 1, sheets.length())
        assertEquals("카카오_주행기록", sheets.getJSONObject(0).getString("name"))
        sheets.getJSONObject(0).getJSONArray("rows")
    }
    private val header by lazy { sheet.getJSONArray(0).let { h -> (0 until h.length()).map { h.getString(it) } } }
    private fun rowsOf(kind: String) = (1 until sheet.length()).map { sheet.getJSONArray(it) }.filter { it.optString(1) == kind }
    private fun JSONArray.at(col: String): Any? { val i = header.indexOf(col); assertTrue("열 없음: $col / $header", i >= 0); return if (isNull(i)) null else get(i) }

    @Test fun katecConvertsToTheSameStartPointKakaoGave() {
        val (lat, lon) = KakaoTripSheets.katecToWgs84(287228.0, 530135.0)
        assertTrue("lat $lat", abs(lat - 37.366354) * 111_000 < 3)
        assertTrue("lon $lon", abs(lon - 126.724638) * 88_000 < 3)
    }

    @Test fun everyRecordIsOneRowInOrderWithFullTimeAndSession() {
        assertEquals(listOf("시각", "구분", "세션", "구간", "같은 내용"), header.take(5))
        val start = rowsOf("안내 시작").single()
        assertEquals("2026-12-18 11:45:02.870593", start.getString(0))
        assertEquals(id, start.getString(2))
        assertEquals("GN-L-BASE-01", start.getString(3))
        assertEquals("구산아파트", start.at("안내 정보 · 목적지"))
        assertEquals(37.5, (start.at("목적지 위도") as Number).toDouble(), 1e-9)
        assertEquals(1, (start.at("기록 형식 버전") as Number).toInt())
        assertEquals(1, rowsOf("기록 종료").size)
    }

    @Test fun routePointsBecomeRowsAndRepeatedGeometryIsNotRepeated() {
        val routes = rowsOf("경로")
        assertEquals(2, routes.size)
        assertEquals("initial_route", routes[0].at("경로 구분"))
        assertEquals(1, (routes[0].at("경로 번호") as Number).toInt())
        assertEquals("routes_updated", routes[1].at("경로 구분"))   // 좌표가 같아도 다른 값은 남긴다
        assertTrue(routes[1].at("같은 내용").toString().contains("경로 번호 1"))
        val pts = rowsOf("경로 좌표")
        assertEquals("같은 좌표는 한 번만", 2, pts.size)
        assertEquals(37.367, (pts[1].at("위도") as Number).toDouble(), 1e-9)
        assertEquals(2, (pts[1].at("순번") as Number).toInt())
    }

    @Test fun identicalRepeatKeepsTimeButNotContent() {
        val g = rowsOf("회전·차선 안내")
        assertEquals(2, g.size)
        assertEquals("KNRGCode_RightTurn", g[0].at("안내 코드"))
        assertTrue(g[0].at("차선").toString().contains("2차선: 추천=1"))
        assertEquals(null, g[1].at("안내 코드"))
        assertTrue(g[1].at("같은 내용").toString().contains("12:24:55"))
        assertEquals("2026-12-18 12:30:55.000000", g[1].getString(0))
    }

    @Test fun sameGroupsInsideOneRecordAreNotRepeatedButNamed() {
        val r = rowsOf("카카오 위치").single()
        val note = r.at("같은 내용").toString()
        // 앞에 나온 쪽을 적고 뒤의 똑같은 묶음은 '같은 내용'에 이름만 남긴다 (기기의 org.json 은 기록 순서 그대로)
        val primaryFirst = note.contains("위치 = 주 경로 위치")
        assertTrue(note, primaryFirst || note.contains("주 경로 위치 = 위치"))
        assertTrue(note, note.contains("GPS = "))
        val kept = if (primaryFirst) "주 경로 위치" else "위치"
        assertEquals("서해안로", r.at("$kept · 도로명"))
        assertNotNull(r.at("$kept · 좌표 위도"))
        assertEquals("DoublePoint KATEC 287228,530135", r.at("$kept · 좌표 (원래 좌표)"))
        assertEquals("KNTrafficState_Yellow", r.at("$kept · 교통 상태"))
        assertTrue(header.none { it.startsWith(if (primaryFirst) "위치 ·" else "주 경로 위치") })
        assertEquals(7, (r.at("futureField · brandNew") as Number).toInt())   // 모르는 새 항목도 빠지지 않는다
    }

    @Test fun listsKeepOriginalAndAddLatLon() {
        val s = rowsOf("안전운행 안내").single().at("안전정보").toString()
        assertTrue(s, s.contains("KNSafetyCode_SpeedViolationCamera") && s.contains("\"speedLimit\":60") && s.contains("위도") && s.contains("287228"))
    }

    @Test fun unknownTypesAndBrokenLinesAreKept() {
        assertEquals(1, (rowsOf("mystery_type").single().at("a") as Number).toInt())
        assertEquals("not json", rowsOf("읽을 수 없는 줄").single().at("raw"))
    }

    @Test fun veryLongValuesAreSplitNotCut() {
        val long = "x".repeat(70_000)
        val out = KakaoTripSheets.build(listOf(KakaoTripSheets.Session(id,
            sequenceOf(row("event", "2026-12-18T03:00:00Z", ""","event":"$long"""")), 1)))
        val rows = out.getJSONArray("sheets").getJSONObject(0).getJSONArray("rows")
        val h = rows.getJSONArray(0); val v = rows.getJSONArray(1)
        val text = (0 until h.length()).filter { h.getString(it).startsWith("이벤트") }.joinToString("") { v.getString(it) }
        assertEquals(long, text)
    }
}
