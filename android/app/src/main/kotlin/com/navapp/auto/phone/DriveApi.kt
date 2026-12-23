package com.navapp.auto.phone

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * 구글 드라이브 REST v3 — 주행기록을 Torres/<n>호차/2. 주행 기록/ (아이오닉은 Ioniq/…) 에 올리고, 다시 읽어 확인한다.
 * 차량 폴더 아래 정해 둔 하위 폴더: 1. 추천 시나리오 · 2. 주행 기록 · 3. SSD 용량 사진 · 4. 전기차 충전 · 5. 이슈 상황.
 * 하위 폴더는 띄어쓰기·점이 조금 달라도 찾는다 ('2.주행기록'). 없으면 정해 둔 이름으로 만든다 (올릴 때만).
 * (차종은 맨 위 폴더로 나뉜다 — 드라이브에 만들어 둔 폴더 이름 그대로. 파일 이름에는 차종이 들어간다: 토레스1호차_…xlsx)
 * Android 에 기대지 않는다 (가짜 드라이브 서버로 단위 시험을 한다: DriveApiTest).
 *
 *  · drive 권한 — 사람이 드라이브에 만들어 둔 Torres·Ioniq/<n>호차 폴더를 그대로 쓴다 (없으면 만든다).
 *  · 추천 경로: <차종 폴더>/<n>호차/1. 추천 시나리오/ 와 <차종 폴더>/nav-app-plans/ (Route Viewer 가 올리던 곳) 의
 *    collectionplan_*.json · route_*.json 을 찾아 받는다 (listRoutes · downloadText). 폴더는 만들지 않는다.
 *  · 절대 덮어쓰지 않는다 — 같은 이름이 있으면 "이름 (2).xlsx" … 새 파일로 올린다.
 *  · 올린 뒤 다시 읽어 그 폴더에 있는지, 크기·MD5 가 같은지 확인한다. 하나라도 다르면 예외 (= 실패).
 */
class DriveApi(private val token: String, private val base: String = "https://www.googleapis.com") {

    data class Saved(val id: String, val path: String, val size: Int)
    data class RemoteFile(val id: String, val name: String, val folder: String, val modifiedTime: String, val size: Long)

    /** 이 차량이 받을 수 있는 추천 경로 파일 — 최신 순 */
    fun listRoutes(vehicle: String): List<RemoteFile> {
        val rootName = rootFolder(vehicle)
        val root = findFolder(rootName, null) ?: return emptyList()
        val carName = vehicleFolder(vehicle)
        val car = findFolder(carName, root)
        val folders = listOfNotNull(
            car?.let { c -> findSubfolder(c, PLAN_FOLDER)?.let { (id, n) -> "$rootName/$carName/$n" to id } },
            findFolder(PLANS_FOLDER, root)?.let { "$rootName/$PLANS_FOLDER" to it })
        return folders.flatMap { (path, id) ->
            val q = "'$id' in parents and trashed = false and mimeType != '$FOLDER_MIME'"
            val url = "$base/drive/v3/files?spaces=drive&pageSize=200&orderBy=modifiedTime%20desc" +
                "&fields=files(id,name,modifiedTime,size)&q=" + URLEncoder.encode(q, "UTF-8")
            val files = JSONObject(http("GET", url, null, null)).optJSONArray("files") ?: JSONArray()
            (0 until files.length()).map { files.getJSONObject(it) }
                .filter { ROUTE_FILE.matches(it.optString("name")) }
                .map { RemoteFile(it.getString("id"), it.getString("name"), path, it.optString("modifiedTime"), it.optString("size").toLongOrNull() ?: -1) }
        }.sortedByDescending { it.modifiedTime }
    }

    /**
     * 수집 계획 요약 — 목록에서 계획 날짜·버전을 보여 주려고 파일 내용에서 읽는다 (파일 이름·수정 시각으로는 오늘 계획인지 알 수 없다).
     * 수집 계획이 아니거나 못 읽으면 null.
     */
    fun planSummary(id: String): JSONObject? = try {
        val p = JSONObject(downloadText(id, PLAN_SUMMARY_MAX_BYTES))
        if (p.optString("format") != "nav-app-collection-plan") null
        else JSONObject().put("planId", p.optString("planId")).put("planVersion", p.optInt("planVersion"))
            .put("planDate", p.optString("planDate")).put("region", p.optString("region"))
            .put("policyName", p.optJSONObject("policy")?.optString("policyName") ?: "")
            .put("items", p.optJSONArray("items")?.length() ?: 0)
    } catch (e: Exception) { null }

    /** 파일 내용 (UTF-8) — maxBytes 를 넘으면 받지 않는다 */
    fun downloadText(id: String, maxBytes: Int): String {
        val meta = JSONObject(http("GET", "$base/drive/v3/files/${URLEncoder.encode(id, "UTF-8")}?fields=id,name,size,trashed", null, null))
        check(!meta.optBoolean("trashed")) { "휴지통에 있는 파일입니다" }
        val size = meta.optString("size").toLongOrNull() ?: -1
        check(size <= maxBytes) { "파일이 너무 큽니다 (${size}B)" }
        val text = http("GET", "$base/drive/v3/files/${URLEncoder.encode(id, "UTF-8")}?alt=media", null, null)
        check(text.toByteArray().size <= maxBytes) { "파일이 너무 큽니다" }
        return text
    }

    private fun findFolder(name: String, parent: String?): String? =
        find("name = '${esc(name)}' and mimeType = '$FOLDER_MIME' and trashed = false and '${parent ?: "root"}' in parents")

    /** sub: 차량 폴더 아래 하위 폴더 — 주행기록은 2. 주행 기록, 관리자 알림(적용 기록)은 1. 추천 시나리오 */
    fun upload(vehicle: String, name: String, mime: String, bytes: ByteArray, sub: String = LOG_FOLDER): Saved {
        val rootName = rootFolder(vehicle)
        val root = findOrCreateFolder(rootName, null)
        val folderName = vehicleFolder(vehicle)
        val car = findOrCreateFolder(folderName, root)
        val (folder, logName) = findSubfolder(car, sub) ?: (createFolder(sub, car) to sub)
        val (id, finalName) = putFile(folder, name, mime, bytes)
        verify(id, folder, bytes)
        return Saved(id, "$rootName/$folderName/$logName/$finalName", bytes.size)
    }

    /** 차량 폴더 아래 하위 폴더 — 띄어쓰기·점을 빼고 비교한다 ('2. 주행 기록' = '2.주행기록'). (id, 실제 이름) */
    private fun findSubfolder(parent: String, wanted: String): Pair<String, String>? {
        val q = "'$parent' in parents and mimeType = '$FOLDER_MIME' and trashed = false"
        val url = "$base/drive/v3/files?spaces=drive&pageSize=200&fields=files(id,name)&q=" + URLEncoder.encode(q, "UTF-8")
        val files = JSONObject(http("GET", url, null, null)).optJSONArray("files") ?: JSONArray()
        val all = (0 until files.length()).map { files.getJSONObject(it) }.map { it.getString("id") to it.getString("name") }
        val key = squash(wanted)
        return all.firstOrNull { squash(it.second) == key }
    }

    private fun findOrCreateFolder(name: String, parent: String?): String =
        findFolder(name, parent) ?: createFolder(name, parent)

    private fun createFolder(name: String, parent: String?): String {
        val meta = JSONObject().put("name", name).put("mimeType", FOLDER_MIME)
        if (parent != null) meta.put("parents", JSONArray().put(parent))
        val res = http("POST", "$base/drive/v3/files?fields=id", "application/json; charset=UTF-8", meta.toString().toByteArray())
        return JSONObject(res).getString("id")
    }

    private fun find(q: String): String? {
        val url = "$base/drive/v3/files?spaces=drive&fields=files(id)&q=" + URLEncoder.encode(q, "UTF-8")
        val files = JSONObject(http("GET", url, null, null)).optJSONArray("files")
        return if (files != null && files.length() > 0) files.getJSONObject(0).getString("id") else null
    }

    /** 새 파일로 올린다 — (id, 실제 이름) */
    private fun putFile(folder: String, name0: String, mime: String, bytes: ByteArray): Pair<String, String> {
        var name = name0
        var n = 2
        while (find("name = '${esc(name)}' and '$folder' in parents and trashed = false") != null) {
            val dot = name0.lastIndexOf('.').takeIf { it > 0 } ?: name0.length
            name = name0.substring(0, dot) + " ($n)" + name0.substring(dot)
            n++
        }
        val boundary = "navapp" + System.nanoTime()
        val meta = JSONObject().put("name", name).put("parents", JSONArray().put(folder)).toString()
        val body = java.io.ByteArrayOutputStream().apply {
            write("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n".toByteArray())
            write("--$boundary\r\nContent-Type: $mime\r\n\r\n".toByteArray())
            write(bytes)
            write("\r\n--$boundary--\r\n".toByteArray())
        }.toByteArray()
        val res = http("POST", "$base/upload/drive/v3/files?uploadType=multipart&fields=id",
            "multipart/related; boundary=$boundary", body)
        return JSONObject(res).getString("id") to name
    }

    /** 드라이브에서 다시 읽어 확인 — 그 폴더에 있고, 휴지통이 아니고, 크기·MD5 가 같아야 한다 */
    private fun verify(id: String, folder: String, bytes: ByteArray) {
        val f = JSONObject(http("GET", "$base/drive/v3/files/$id?fields=id,size,md5Checksum,parents,trashed", null, null))
        val parents = f.optJSONArray("parents")
        val inFolder = parents != null && (0 until parents.length()).any { parents.getString(it) == folder }
        check(!f.optBoolean("trashed") && inFolder) { "올린 파일이 폴더에 없습니다" }
        check(f.optString("size") == bytes.size.toString()) { "크기가 다릅니다 (${f.optString("size")} ≠ ${bytes.size})" }
        check(f.optString("md5Checksum").equals(md5(bytes), ignoreCase = true)) { "내용이 다릅니다 (MD5)" }
    }

    private fun http(method: String, url: String, contentType: String?, body: ByteArray?): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.setRequestProperty("Authorization", "Bearer $token")
            c.connectTimeout = 15_000; c.readTimeout = 30_000
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", contentType)
                c.outputStream.use { it.write(body) }
            }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) error("HTTP $code ${text.take(200)}")
            return text
        } finally {
            c.disconnect()
        }
    }

    companion object {
        /** 차종 → 드라이브 맨 위 폴더 */
        private val ROOT_FOLDERS = mapOf("토레스" to "Torres", "아이오닉" to "Ioniq")
        const val FOLDER_MIME = "application/vnd.google-apps.folder"
        /** Route Viewer 가 수집 계획을 올리는 폴더 (route-viewer electron/plan-outbox.js) */
        const val PLANS_FOLDER = "nav-app-plans"
        /** 차량 폴더 아래 하위 폴더 (사람이 만들어 둔 이름) */
        const val PLAN_FOLDER = "1. 추천 시나리오"
        const val LOG_FOLDER = "2. 주행 기록"
        /** 📍 운전자 이벤트 원본 음성(WAV) — 주행기록 폴더와 나눠 Route Viewer 자동 가져오기가 읽지 않게 */
        const val EVENT_AUDIO_FOLDER = "3. 이벤트 음성"
        private fun squash(s: String) = s.replace(Regex("""[\s.·_\-]+"""), "")
        const val PLAN_SUMMARY_MAX_BYTES = 4_000_000
        private val ROUTE_FILE = Regex("""^(collectionplan|route)_.+\.json$""", RegexOption.IGNORE_CASE)

        private fun parse(vehicle: String): Pair<String, String>? =
            Regex("""^(.*?)(\d+)호차""").find(vehicle.replace(Regex("""\s+"""), ""))
                ?.let { (it.groupValues[1].ifEmpty { "토레스" }) to it.groupValues[2] }   // 차종 없는 예전 값은 토레스

        /** "토레스 2호차" → "2호차", "아이오닉 1호차" → "1호차" — 차종은 맨 위 폴더(Torres·Ioniq)가 가른다 (차량을 모르면 업로드하지 않는다 — WebActivity 가 막는다) */
        fun vehicleFolder(vehicle: String): String {
            val p = parse(vehicle)
            return if (p != null) "${p.second}호차" else vehicle.trim().ifEmpty { error("차량을 알 수 없습니다") }
        }

        /** "토레스 2호차" → "Torres", "아이오닉 1호차" → "Ioniq" — 모르는 차종은 올리지 않는다 (엉뚱한 폴더에 섞이지 않게) */
        fun rootFolder(vehicle: String): String {
            val model = parse(vehicle)?.first ?: error("차량을 알 수 없습니다")
            return ROOT_FOLDERS[model] ?: error("드라이브 폴더가 정해지지 않은 차종입니다: $model")
        }

        fun md5(bytes: ByteArray): String = MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

        private fun esc(s: String) = s.replace("\\", "\\\\").replace("'", "\\'")
    }
}
