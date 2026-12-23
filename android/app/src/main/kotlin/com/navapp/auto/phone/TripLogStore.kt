package com.navapp.auto.phone

import org.json.JSONObject
import java.io.File

/**
 * 앱 안 웹앱의 주행기록 저장소 — 웹앱 IndexedDB 대신 Android 파일에 1초 기록을 쌓는다.
 *
 * 왜: WebView 페이지가 5분 넘게 가려져 있으면(휴대폰 화면 꺼짐·다른 앱) IndexedDB 쓰기·읽기가 멈춘다.
 *     JS 는 계속 돌아 기록 행은 만들어지지만 저장이 메모리에만 쌓이고, 엑셀(차량 버튼)도 만들 수 없다.
 *     (2026-10-10 실측: 화면을 끈 지 5분 19초 뒤부터 저장이 멈췄고, 화면을 켜자 밀린 행이 한꺼번에 들어갔다)
 *
 *  · 한 줄에 기록 하나(JSON) — 웹앱이 만든 행을 그대로 둔다. 순서는 _id ('밀리초_난수', 문자열 순서 = 기록 순서)
 *  · 붙이기는 파일 끝에 한 줄씩 (1초마다 전체를 다시 쓰지 않는다)
 *  · 지우기는 upTo 이하 _id 를 뺀 나머지를 임시 파일에 쓰고 바꿔 끼운다 (중간에 꺼져도 둘 중 하나는 온전하다)
 *  · WebView 의 JavaBridge 스레드에서 불리므로 모든 메서드를 잠근다
 */
class TripLogStore(private val file: File) {

    /** vehicle: 기록한 차량 (웹이 행에 넣음). 예전 행은 "" — 어느 차량 것인지 모름 */
    private class Row(val id: String, val json: String, val vehicle: String = "", val gps: Boolean = true)

    private val rows = ArrayList<Row>()
    private var loaded = false
    /** 붙이기용으로 열어 둔 파일 (줄마다 flush) — 지울 때 닫고 다시 연다 */
    private var out: java.io.Writer? = null

    @Synchronized fun append(json: String): Boolean {
        val id = idOf(json) ?: return false
        load()
        // 같은 행을 두 번 받으면(재시도) 한 번만 둔다
        if (rows.isNotEmpty() && rows.last().id == id) return true
        val line = json.replace('\n', ' ')
        val w = out ?: run {
            file.parentFile?.mkdirs()
            java.io.OutputStreamWriter(java.io.FileOutputStream(file, true), Charsets.UTF_8).buffered().also { out = it }
        }
        w.write(line); w.write("\n"); w.flush()
        rows += row(id, line)
        return true
    }

    /** 모든 기록 — JSON 배열 문자열, _id 순 */
    @Synchronized fun allJson(): String {
        load()
        return rows.sortedBy { it.id }.joinToString(",", "[", "]") { it.json }
    }

    @Synchronized fun count(): Int { load(); return rows.size }

    /** 이 차량의 기록 — 차량이 적히지 않은 예전 행도 넣는다 (예전처럼 지금 차량으로 본다) */
    private fun mine(vehicle: String) = rows.filter { it.vehicle.isEmpty() || it.vehicle == vehicle }
    /** 이 차량의 GPS 기록 수 — 로그아웃·GPS 끊김 표시 줄만 남아 있으면 0 (보낼 것이 없다) */
    @Synchronized fun countFor(vehicle: String): Int { load(); return mine(vehicle).count { it.gps } }
    @Synchronized fun allJsonFor(vehicle: String): String {
        load()
        return mine(vehicle).sortedBy { it.id }.joinToString(",", "[", "]") { it.json }
    }
    /** 차량별 남은 기록 수 (차량이 적힌 행만) — {"토레스 1호차": 120} */
    @Synchronized fun pendingByVehicle(): Map<String, Int> {
        load()
        return rows.filter { it.vehicle.isNotEmpty() && it.gps }.groupingBy { it.vehicle }.eachCount()
    }

    /** _id 가 upTo 이하인 기록을 지운다. 지운 개수 */
    @Synchronized fun deleteUpTo(upTo: String): Int {
        load()
        val keep = rows.filter { it.id > upTo }
        val removed = rows.size - keep.size
        if (removed == 0) return 0
        rewrite(keep)
        return removed
    }

    /** 내보내기 순간의 행만 삭제한다. 저장 도중 추가된 행은 남긴다. */
    @Synchronized fun deleteIds(ids: Set<String>): Int {
        load()
        val keep = rows.filter { it.id !in ids }
        val removed = rows.size - keep.size
        if (removed != 0) rewrite(keep)
        return removed
    }

    @Synchronized fun clear() { load(); rewrite(emptyList()) }

    private fun rewrite(keep: List<Row>) {
        out?.close(); out = null
        val tmp = File(file.path + ".tmp")
        tmp.writeText(keep.joinToString("") { it.json + "\n" })
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        rows.clear(); rows += keep
    }

    private fun load() {
        if (loaded) return
        loaded = true
        // 바꿔 끼우다 꺼졌으면 임시 파일만 남아 있을 수 있다
        val tmp = File(file.path + ".tmp")
        if (!file.exists() && tmp.exists()) tmp.renameTo(file)
        if (!file.exists()) return
        file.forEachLine { line ->
            if (line.isNotBlank()) idOf(line)?.let { rows += row(it, line) }   // 마지막 줄이 잘렸으면 건너뛴다
        }
        // 쓰다가 꺼져 마지막 줄이 줄바꿈 없이 끝났으면 줄을 끊어 둔다 — 안 그러면 다음 행이 잘린 줄에 붙어 같이 버려진다
        val endsWithNewline = java.io.RandomAccessFile(file, "r").use { it.length() == 0L || run { it.seek(it.length() - 1); it.read() == '\n'.code } }
        if (!endsWithNewline) file.appendText("\n")
    }

    private fun row(id: String, json: String): Row = try {
        val o = JSONObject(json)
        Row(id, json, o.optString("vehicle"), o.optString("type", "gps") == "gps")
    } catch (_: Exception) { Row(id, json) }

    private fun idOf(json: String): String? = try {
        JSONObject(json).optString("_id").takeIf { it.isNotEmpty() }
    } catch (_: Exception) { null }
}
