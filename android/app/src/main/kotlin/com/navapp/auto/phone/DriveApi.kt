package com.navapp.auto.phone

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * 구글 드라이브 REST v3 — 주행기록을 Torres/토레스<n>호차/ · Ioniq/아이오닉<n>호차/ 에 올리고, 다시 읽어 확인한다.
 * Android 에 기대지 않는다 (가짜 드라이브 서버로 단위 시험을 한다: DriveApiTest).
 *
 *  · drive.file 권한이라 이 앱이 만든 폴더·파일만 보인다 — Torres 와 차량 폴더도 이 앱이 만든다.
 *  · 절대 덮어쓰지 않는다 — 같은 이름이 있으면 "이름 (2).xlsx" … 새 파일로 올린다.
 *  · 올린 뒤 다시 읽어 그 폴더에 있는지, 크기·MD5 가 같은지 확인한다. 하나라도 다르면 예외 (= 실패).
 */
class DriveApi(private val token: String, private val base: String = "https://www.googleapis.com") {

    data class Saved(val id: String, val path: String, val size: Int)

    fun upload(vehicle: String, name: String, mime: String, bytes: ByteArray): Saved {
        val rootName = rootFolder(vehicle)
        val root = findOrCreateFolder(rootName, null)
        val folderName = vehicleFolder(vehicle)
        val folder = findOrCreateFolder(folderName, root)
        val (id, finalName) = putFile(folder, name, mime, bytes)
        verify(id, folder, bytes)
        return Saved(id, "$rootName/$folderName/$finalName", bytes.size)
    }

    private fun findOrCreateFolder(name: String, parent: String?): String {
        val q = "name = '${esc(name)}' and mimeType = '$FOLDER_MIME' and trashed = false and '${parent ?: "root"}' in parents"
        find(q)?.let { return it }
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

        private fun parse(vehicle: String): Pair<String, String>? =
            Regex("""^(.*?)(\d+)호차""").find(vehicle.replace(Regex("""\s+"""), ""))
                ?.let { (it.groupValues[1].ifEmpty { "토레스" }) to it.groupValues[2] }   // 차종 없는 예전 값은 토레스

        /** "토레스 2호차" → "토레스2호차", "아이오닉 1호차" → "아이오닉1호차" (차량을 모르면 업로드하지 않는다 — WebActivity 가 막는다) */
        fun vehicleFolder(vehicle: String): String {
            val p = parse(vehicle)
            return if (p != null) "${p.first}${p.second}호차" else vehicle.trim().ifEmpty { error("차량을 알 수 없습니다") }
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
