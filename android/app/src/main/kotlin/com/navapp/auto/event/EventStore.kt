package com.navapp.auto.event

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 운전자 이벤트(📍) 저장소 — 차량 화면 📍 버튼을 누를 때마다 한 건.
 *
 *  · 누르는 순간 시각·위치·속도를 바로 저장한다 (녹음·글자 변환이 실패해도 이 기록은 남는다).
 *    녹음·변환 결과는 나중에 update 로 채운다.
 *  · 주행기록 엑셀의 '이벤트' 시트로 나간다 (sheetFor). 드라이브에 올라간 뒤 exported 로 표시해 다음 엑셀에 다시 넣지 않는다.
 *    원본 음성은 따로 드라이브에 올리고 audioUploaded 로 표시한다 — 실패하면 다음 업로드 때 다시 올린다.
 *  · 건수가 적으므로(하루 수십 건) 바뀔 때마다 파일 전체를 임시 파일에 쓰고 바꿔 끼운다.
 *  · 시트 형식은 Route Viewer 가 그대로 읽는다 — 머리글·열 순서를 바꾸면 Route Viewer 도 같이 바꿔야 한다.
 */
class EventStore(private val file: File) {

    data class Event(
        val id: String,
        val vehicle: String,
        /** KST 'YYYY-MM-DD' · 'HH:MM:SS' */
        val date: String,
        val time: String,
        val lat: Double?,
        val lng: Double?,
        val speedKmh: Double?,
        val text: String = "",
        val status: String = STATUS_RECORDING,
        /** 음성 파일 이름 (events/audio/ 아래). 없으면 "" */
        val audio: String = "",
        val exported: Boolean = false,
        val audioUploaded: Boolean = false,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("id", id).put("vehicle", vehicle).put("date", date).put("time", time)
            .put("lat", lat ?: JSONObject.NULL).put("lng", lng ?: JSONObject.NULL)
            .put("speedKmh", speedKmh ?: JSONObject.NULL)
            .put("text", text).put("status", status).put("audio", audio)
            .put("exported", exported).put("audioUploaded", audioUploaded)

        companion object {
            fun fromJson(o: JSONObject) = Event(
                id = o.getString("id"),
                vehicle = o.optString("vehicle"),
                date = o.optString("date"),
                time = o.optString("time"),
                lat = o.optNum("lat"), lng = o.optNum("lng"), speedKmh = o.optNum("speedKmh"),
                text = o.optString("text"),
                status = o.optString("status", STATUS_RECORDING),
                audio = o.optString("audio"),
                exported = o.optBoolean("exported"),
                audioUploaded = o.optBoolean("audioUploaded"),
            )
            private fun JSONObject.optNum(k: String): Double? =
                if (isNull(k) || !has(k)) null else optDouble(k).takeIf { !it.isNaN() }
        }
    }

    private val events = ArrayList<Event>()
    private var loaded = false

    @Synchronized fun add(e: Event) { load(); events += e; save() }

    /** id 의 이벤트를 바꾼다. 없으면 null */
    @Synchronized fun update(id: String, change: (Event) -> Event): Event? {
        load()
        val i = events.indexOfFirst { it.id == id }
        if (i < 0) return null
        events[i] = change(events[i])
        save()
        return events[i]
    }

    @Synchronized fun get(id: String): Event? { load(); return events.firstOrNull { it.id == id } }
    @Synchronized fun all(): List<Event> { load(); return events.toList() }

    /** 이 차량의 아직 안 올린 이벤트 수 */
    @Synchronized fun pendingCount(vehicle: String): Int { load(); return events.count { !it.exported && it.vehicle == vehicle } }
    /** 차량별 안 올린 이벤트 수 */
    @Synchronized fun pendingByVehicle(): Map<String, Int> {
        load()
        return events.filter { !it.exported && it.vehicle.isNotEmpty() }.groupingBy { it.vehicle }.eachCount()
    }

    /** 이 차량·이 날짜의 이벤트 수 (안내 음성 "오늘 N번째") — 올린 것도 센다 */
    @Synchronized fun countOn(vehicle: String, date: String): Int { load(); return events.count { it.vehicle == vehicle && it.date == date } }

    /**
     * 엑셀 '이벤트' 시트 — {ids:[…], name:'이벤트', cols:[…], rows:[[…]…]}. 보낼 것이 없으면 null.
     * 녹음·변환 중인 이벤트도 넣는다 (시각·위치는 이미 확정이다). 변환이 끝나지 않은 건 상태로 보인다.
     */
    @Synchronized fun sheetFor(vehicle: String): JSONObject? {
        load()
        val list = events.filter { !it.exported && it.vehicle == vehicle }.sortedWith(compareBy({ it.date }, { it.time }, { it.id }))
        if (list.isEmpty()) return null
        val rows = JSONArray()
            .put(JSONArray().put("차량").put(vehicle))
            .put(JSONArray())
            .put(JSONArray(HEADERS))
        list.forEachIndexed { i, e ->
            rows.put(JSONArray()
                .put(i + 1).put(e.id).put(e.date).put(e.time)
                .put(if (e.lat != null && e.lng != null) "%.6f, %.6f".format(java.util.Locale.ROOT, e.lat, e.lng) else "—")
                .put(e.speedKmh?.let { Math.round(it) } ?: "—")
                .put(e.text)
                .put(e.audio)
                .put(e.status))
        }
        return JSONObject()
            .put("name", SHEET_NAME)
            .put("ids", JSONArray(list.map { it.id }))
            .put("cols", JSONArray(listOf(6, 26, 12, 10, 24, 14, 50, 40, 10)))
            .put("rows", rows)
    }

    /** 엑셀이 드라이브에 올라갔다 — 다음 엑셀에 다시 넣지 않는다. 표시한 개수 */
    @Synchronized fun markExported(ids: Collection<String>): Int {
        load()
        val set = ids.toSet()
        var n = 0
        for (i in events.indices) if (events[i].id in set && !events[i].exported) { events[i] = events[i].copy(exported = true); n++ }
        if (n > 0) save()
        return n
    }

    /**
     * 다 끝난 기록 정리 — 엑셀이 올라갔고 음성도 올렸거나(없거나) 한 기록 중 date 보다 이전 날짜의 것을 지운다.
     * 이 파일이 끝없이 커지지 않게 (오늘 몇 번째인지 세는 데는 오늘 기록만 있으면 된다). 지운 개수
     */
    @Synchronized fun pruneDone(beforeDate: String): Int {
        load()
        val keep = events.filterNot { it.exported && (it.audio.isEmpty() || it.audioUploaded) && it.date < beforeDate }
        val n = events.size - keep.size
        if (n > 0) { events.clear(); events += keep; save() }
        return n
    }

    /** 드라이브에 아직 안 올린 음성 파일이 있는 이벤트 (이 차량) */
    @Synchronized fun audioPending(vehicle: String): List<Event> {
        load()
        return events.filter { it.vehicle == vehicle && it.audio.isNotEmpty() && !it.audioUploaded && it.status != STATUS_RECORDING }
    }

    private fun save() {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(JSONArray(events.map { it.toJson() }).toString(), Charsets.UTF_8)
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    private fun load() {
        if (loaded) return
        loaded = true
        val tmp = File(file.path + ".tmp")
        if (!file.exists() && tmp.exists()) tmp.renameTo(file)
        if (!file.exists()) return
        val arr = try { JSONArray(file.readText(Charsets.UTF_8)) } catch (_: Exception) {
            // 손상된 파일은 지우지 않고 옆에 남겨 둔다 (사람이 살펴볼 수 있게)
            file.renameTo(File(file.path + ".broken-" + System.currentTimeMillis()))
            return
        }
        for (i in 0 until arr.length()) runCatching { events += Event.fromJson(arr.getJSONObject(i)) }
    }

    companion object {
        const val SHEET_NAME = "이벤트"
        val HEADERS = listOf("번호", "기록 ID", "날짜", "시각", "GPS위치", "차량속도(km/h)", "말한 내용", "음성 파일", "변환 상태")

        const val STATUS_RECORDING = "녹음 중"
        const val STATUS_DONE = "변환됨"
        const val STATUS_SILENT = "말 없음"
        const val STATUS_FAILED = "변환 실패"
        const val STATUS_NO_AUDIO = "녹음 안 됨"
        const val STATUS_WAITING = "변환 대기"
    }
}
