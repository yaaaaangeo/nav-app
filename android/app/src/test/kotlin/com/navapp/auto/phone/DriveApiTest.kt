package com.navapp.auto.phone

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.net.URLDecoder
import kotlin.random.Random

/**
 * DriveApi 를 가짜 구글 드라이브 서버(REST v3 의 쓰는 부분만)에 붙여 시험한다.
 * 폴더 만들기·재사용, 덮어쓰지 않기, 바이너리 그대로 올라가는지, 확인(크기·MD5) 실패를 잡는지.
 */
class DriveApiTest {

    private class Item(val id: String, val name: String, val mime: String, val parents: List<String>, var bytes: ByteArray = ByteArray(0), val modified: String = "")

    private lateinit var server: HttpServer
    private lateinit var base: String
    private val items = mutableListOf<Item>()
    private var nextId = 1
    /** 서버가 받은 파일 내용을 망가뜨린다 (전송 중 손상 흉내) */
    private var corrupt = false
    private var status = 200

    @Before fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex -> try { handle(ex) } catch (e: Exception) { reply(ex, 500, e.toString()) } }
        server.start()
        base = "http://127.0.0.1:${server.address.port}"
    }

    @After fun stop() = server.stop(0)

    private fun handle(ex: HttpExchange) {
        assertEquals("Bearer TOKEN", ex.requestHeaders.getFirst("Authorization"))
        if (status != 200) return reply(ex, status, """{"error":{"code":$status}}""")
        val path = ex.requestURI.path
        val query = ex.requestURI.rawQuery.orEmpty().split('&').filter { it.contains('=') }
            .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        val body = ex.requestBody.readBytes()
        when {
            ex.requestMethod == "GET" && path == "/drive/v3/files" -> {
                val q = query.getValue("q")
                if (!q.contains("name = ")) {   // 폴더 안 목록 — 하위 폴더(mimeType =) 또는 파일(mimeType !=)
                    val parent = Regex("""'([^']+)' in parents""").find(q)!!.groupValues[1]
                    val wantFolders = q.contains("mimeType = '${DriveApi.FOLDER_MIME}'")
                    val hits = items.filter { parent in it.parents && (it.mime == DriveApi.FOLDER_MIME) == wantFolders }
                    return reply(ex, 200, JSONObject().put("files", JSONArray(hits.map {
                        JSONObject().put("id", it.id).put("name", it.name).put("modifiedTime", it.modified).put("size", it.bytes.size.toString())
                    })).toString())
                }
                val name = Regex("""name = '((?:\\.|[^'])*)'""").find(q)!!.groupValues[1].replace("\\'", "'")
                val parent = Regex("""'([^']+)' in parents""").find(q)!!.groupValues[1]
                val mime = Regex("""mimeType = '([^']+)'""").find(q)?.groupValues?.get(1)
                val hits = items.filter { it.name == name && parent in it.parents && (mime == null || it.mime == mime) }
                reply(ex, 200, JSONObject().put("files", JSONArray(hits.map { JSONObject().put("id", it.id) })).toString())
            }
            ex.requestMethod == "POST" && path == "/drive/v3/files" -> {
                val m = JSONObject(String(body))
                val item = Item("id${nextId++}", m.getString("name"), m.getString("mimeType"), parents(m))
                items += item
                reply(ex, 200, JSONObject().put("id", item.id).toString())
            }
            ex.requestMethod == "POST" && path == "/upload/drive/v3/files" -> {
                assertEquals("multipart", query["uploadType"])
                val boundary = ex.requestHeaders.getFirst("Content-Type").substringAfter("boundary=")
                val (meta, content) = multipart(body, boundary)
                val m = JSONObject(meta)
                val stored = if (corrupt) content.copyOf().also { it[0] = (it[0] + 1).toByte() } else content
                val item = Item("id${nextId++}", m.getString("name"), "file", parents(m), stored)
                items += item
                reply(ex, 200, JSONObject().put("id", item.id).toString())
            }
            ex.requestMethod == "GET" && path.startsWith("/drive/v3/files/") -> {
                val item = items.first { it.id == path.removePrefix("/drive/v3/files/") }
                if (query["alt"] == "media") return reply(ex, 200, String(item.bytes))
                reply(ex, 200, JSONObject().put("id", item.id).put("size", item.bytes.size.toString())
                    .put("md5Checksum", DriveApi.md5(item.bytes)).put("parents", JSONArray(item.parents)).put("trashed", false).toString())
            }
            else -> reply(ex, 404, "{}")
        }
    }

    private fun parents(m: JSONObject): List<String> =
        m.optJSONArray("parents")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: listOf("root")

    /** multipart/related 두 부분(메타 JSON, 파일 내용)을 바이트 그대로 꺼낸다 */
    private fun multipart(body: ByteArray, boundary: String): Pair<String, ByteArray> {
        val s = String(body, Charsets.ISO_8859_1)          // 1바이트 = 1글자 — 바이너리가 깨지지 않게
        val parts = s.split("--$boundary").drop(1).dropLast(1)
        assertEquals(2, parts.size)
        assertTrue(s.endsWith("--$boundary--\r\n"))
        fun content(p: String) = p.substringAfter("\r\n\r\n").removeSuffix("\r\n")
        return String(content(parts[0]).toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8) to
            content(parts[1]).toByteArray(Charsets.ISO_8859_1)
    }

    private fun reply(ex: HttpExchange, code: Int, text: String) {
        val b = text.toByteArray()
        ex.sendResponseHeaders(code, b.size.toLong())
        ex.responseBody.use { it.write(b) }
    }

    private fun api() = DriveApi("TOKEN", base)
    private fun folders(name: String) = items.filter { it.name == name && it.mime == DriveApi.FOLDER_MIME }
    private val xlsx = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"

    @Test fun `처음 올리면 Torres·2호차·2 주행 기록 폴더를 만들고 그 안에 넣는다, 내용이 바이트 그대로`() {
        val bytes = Random(1).nextBytes(20_813)
        val saved = api().upload("토레스 2호차", "주행기록_2026-10-10_1420.xlsx", xlsx, bytes)
        assertEquals("Torres/2호차/2. 주행 기록/주행기록_2026-10-10_1420.xlsx", saved.path)
        val torres = folders("Torres").single()
        assertEquals(listOf("root"), torres.parents)
        val car2 = folders("2호차").single()
        assertEquals(listOf(torres.id), car2.parents)
        val logs = folders(DriveApi.LOG_FOLDER).single()
        assertEquals(listOf(car2.id), logs.parents)
        val file = items.single { it.id == saved.id }
        assertEquals(listOf(logs.id), file.parents)
        assertArrayEquals(bytes, file.bytes)
    }

    @Test fun `다른 차량은 같은 Torres 아래 자기 폴더 — 1·4호차도 자동으로 만든다`() {
        for (v in listOf("토레스 2호차", "토레스 3호차", "토레스 1호차", "토레스 4호차", "토레스 2호차"))
            api().upload(v, "주행기록_$v.xlsx", xlsx, byteArrayOf(1, 2, 3))
        val torres = folders("Torres").single()                     // Torres 는 하나만
        for (n in 1..4) assertEquals(listOf(torres.id), folders("${n}호차").single().parents)
    }

    @Test fun `같은 이름이 있어도 덮어쓰지 않는다 — 앞 파일은 그대로, 새 파일은 (2)`() {
        val first = byteArrayOf(1, 1, 1)
        val second = byteArrayOf(2, 2, 2, 2)
        api().upload("토레스 2호차", "주행기록_2026-10-10_1420.xlsx", xlsx, first)
        val s2 = api().upload("토레스 2호차", "주행기록_2026-10-10_1420.xlsx", xlsx, second)
        val s3 = api().upload("토레스 2호차", "주행기록_2026-10-10_1420.xlsx", xlsx, second)
        assertEquals("Torres/2호차/2. 주행 기록/주행기록_2026-10-10_1420 (2).xlsx", s2.path)
        assertEquals("Torres/2호차/2. 주행 기록/주행기록_2026-10-10_1420 (3).xlsx", s3.path)
        assertArrayEquals(first, items.single { it.name == "주행기록_2026-10-10_1420.xlsx" }.bytes)
    }

    @Test fun `큰 엑셀(3MB, 모든 바이트값)도 그대로 올라간다`() {
        val bytes = ByteArray(3 * 1024 * 1024) { it.toByte() }
        val saved = api().upload("토레스 2호차", "주행기록_big.xlsx", xlsx, bytes)
        assertArrayEquals(bytes, items.single { it.id == saved.id }.bytes)
    }

    @Test fun `드라이브에 저장된 내용이 다르면 실패로 본다 (기록 초기화 안 함)`() {
        corrupt = true
        try {
            api().upload("토레스 2호차", "주행기록_x.xlsx", xlsx, byteArrayOf(1, 2, 3))
            fail("손상을 잡지 못했다")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("MD5"))
        }
    }

    @Test fun `권한 만료(401) 같은 서버 오류는 실패로 본다`() {
        status = 401
        try {
            api().upload("토레스 2호차", "주행기록_x.xlsx", xlsx, byteArrayOf(1))
            fail("오류를 잡지 못했다")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.startsWith("HTTP 401"))
        }
    }

    @Test fun `차량 폴더 이름`() {
        assertEquals("2호차", DriveApi.vehicleFolder("토레스 2호차"))
        assertEquals("4호차", DriveApi.vehicleFolder("토레스 4 호차"))
        assertEquals("1호차", DriveApi.vehicleFolder("아이오닉 1호차"))
        assertEquals("3호차", DriveApi.vehicleFolder("3호차"))            // 차종 없는 예전 값은 토레스
        try { DriveApi.vehicleFolder(" "); fail("빈 차량을 막지 못했다") } catch (_: IllegalStateException) {}
    }

    @Test fun `차종별 맨 위 폴더 — 토레스는 Torres, 아이오닉은 Ioniq, 모르는 차종은 올리지 않는다`() {
        assertEquals("Torres", DriveApi.rootFolder("토레스 5호차"))
        assertEquals("Ioniq", DriveApi.rootFolder("아이오닉 3호차"))
        try { DriveApi.rootFolder("카니발 1호차"); fail("모르는 차종을 막지 못했다") } catch (_: IllegalStateException) {}
    }

    @Test fun `아이오닉은 Ioniq·1호차 폴더에 — 같은 번호 토레스와 섞이지 않는다`() {
        val ioniq = api().upload("아이오닉 1호차", "아이오닉1호차_20261218_삼성동.xlsx", xlsx, byteArrayOf(1))
        val torres = api().upload("토레스 1호차", "토레스1호차_20261218_삼성동.xlsx", xlsx, byteArrayOf(2))
        assertEquals("Ioniq/1호차/2. 주행 기록/아이오닉1호차_20261218_삼성동.xlsx", ioniq.path)
        assertEquals("Torres/1호차/2. 주행 기록/토레스1호차_20261218_삼성동.xlsx", torres.path)
        assertEquals(setOf(listOf(folders("Ioniq").single().id), listOf(folders("Torres").single().id)), folders("1호차").map { it.parents }.toSet())
    }

    private fun seed(name: String, parent: String, mime: String = DriveApi.FOLDER_MIME, text: String = "", modified: String = "") =
        Item("id${nextId++}", name, mime, listOf(parent), text.toByteArray(), modified).also { items += it }.id

    @Test fun `사람이 만든 Torres·1호차·2 주행 기록 폴더를 그대로 쓴다 — 같은 이름 폴더를 또 만들지 않는다`() {
        val torres = seed("Torres", "root")
        val one = seed("1호차", torres)
        seed("1. 추천 시나리오", one)
        val logs = seed("2.주행기록", one)            // 띄어쓰기가 달라도 같은 폴더
        seed("3. SSD 용량 사진", one)
        val saved = api().upload("토레스 1호차", "토레스1호차_20261218_삼성동.xlsx", xlsx, byteArrayOf(9))
        assertEquals("Torres/1호차/2.주행기록/토레스1호차_20261218_삼성동.xlsx", saved.path)
        assertEquals(1, folders("Torres").size); assertEquals(1, folders("1호차").size)
        assertEquals(0, folders(DriveApi.LOG_FOLDER).size)
        assertEquals(listOf(logs), items.single { it.name.endsWith(".xlsx") }.parents)
    }

    @Test fun `추천 경로 — 1 추천 시나리오 와 nav-app-plans 의 계획·경로 JSON 만, 최신 순`() {
        val torres = seed("Torres", "root")
        val plans = seed(DriveApi.PLANS_FOLDER, torres)
        val car1 = seed("1호차", torres)
        val one = seed(DriveApi.PLAN_FOLDER, car1)
        val logs1 = seed(DriveApi.LOG_FOLDER, car1)
        seed("route_in_logs.json", logs1, "file", "{}", "2026-12-18T07:00:00Z")      // 주행 기록 폴더 — 추천 경로가 아니다
        val two = seed(DriveApi.PLAN_FOLDER, seed("2호차", torres))
        val ioniq = seed("Ioniq", "root")
        seed("collectionplan_a_v1_x.json", plans, "file", "{\"p\":1}", "2026-12-18T01:00:00Z")
        seed("route_b.json", one, "file", "{}", "2026-12-18T03:00:00Z")
        seed("토레스1호차_20261218.xlsx", one, "file", "x", "2026-12-18T04:00:00Z")   // 주행기록 — 빼야 한다
        seed("route_other.json", two, "file", "{}", "2026-12-18T05:00:00Z")          // 다른 차량
        seed("collectionplan_ioniq.json", seed(DriveApi.PLANS_FOLDER, ioniq), "file", "{}", "2026-12-18T06:00:00Z")   // 다른 차종
        val list = api().listRoutes("토레스 1호차")
        assertEquals(listOf("route_b.json", "collectionplan_a_v1_x.json"), list.map { it.name })
        assertEquals(listOf("Torres/1호차/1. 추천 시나리오", "Torres/nav-app-plans"), list.map { it.folder })
        assertEquals("{\"p\":1}", api().downloadText(list[1].id, 1000))
        assertEquals(listOf("collectionplan_ioniq.json"), api().listRoutes("아이오닉 3호차").map { it.name })
        assertEquals(emptyList<DriveApi.RemoteFile>(), api().listRoutes("토레스 3호차").filter { it.folder.endsWith("3호차") })
        assertEquals(9, items.count { it.mime == DriveApi.FOLDER_MIME })   // 찾기만 하고 만들지 않는다
    }

    @Test fun `수집 계획 요약 — 날짜·버전·지역을 파일 내용에서 읽는다 · 계획이 아니면 null`() {
        val one = seed(DriveApi.PLAN_FOLDER, seed("1호차", seed("Torres", "root")))
        val plan = seed("collectionplan_x_v3_h.json", one, "file",
            "{\"format\":\"nav-app-collection-plan\",\"planId\":\"cp-x\",\"planVersion\":3,\"planDate\":\"2026-12-21\",\"region\":\"강남\",\"policy\":{\"policyName\":\"예시\"},\"items\":[{},{}]}")
        val s = api().planSummary(plan)!!
        assertEquals("2026-12-21", s.getString("planDate")); assertEquals(3, s.getInt("planVersion"))
        assertEquals("강남", s.getString("region")); assertEquals("예시", s.getString("policyName")); assertEquals(2, s.getInt("items"))
        assertEquals(null, api().planSummary(seed("route_b.json", one, "file", "{}")))
        assertEquals(null, api().planSummary(seed("collectionplan_bad.json", one, "file", "not json")))
    }

    @Test fun `너무 큰 추천 경로 파일은 받지 않는다`() {
        val id = seed("route_big.json", seed(DriveApi.PLAN_FOLDER, seed("1호차", seed("Torres", "root"))), "file", "x".repeat(50))
        try { api().downloadText(id, 10); fail("큰 파일을 받았다") } catch (e: IllegalStateException) { assertTrue(e.message!!.contains("너무 큽니다")) }
    }

    @Test fun `관리자 알림은 1 추천 시나리오 에 — 추천 경로 목록에는 나오지 않는다`() {
        val car = seed("1호차", seed("Torres", "root"))
        val plans = seed("1. 추천 시나리오", car)
        val saved = api().upload("토레스 1호차", "routeapplied_토레스1호차_20261218_180000_ra-x1.json", "application/json", "{}".toByteArray(), DriveApi.PLAN_FOLDER)
        assertEquals("Torres/1호차/1. 추천 시나리오/routeapplied_토레스1호차_20261218_180000_ra-x1.json", saved.path)
        assertEquals(listOf(plans), items.single { it.id == saved.id }.parents)
        assertEquals(emptyList<String>(), api().listRoutes("토레스 1호차").map { it.name })
    }
}
