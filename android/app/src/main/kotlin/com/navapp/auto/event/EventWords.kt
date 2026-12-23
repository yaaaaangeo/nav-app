package com.navapp.auto.event

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File

/**
 * 📍 이벤트 단어 목록 (저장소 루트 event_words.json) — 음성 인식기에 "나올 가능성이 높은 말"로 알려 준다.
 *
 *  · 단어를 고치려면 event_words.json 만 고친다. 배포 주소(웹앱과 같은 곳)에 올리면 앱이 열릴 때 받아 쓰고,
 *    못 받으면 APK 에 넣은 것을 쓴다 (routes.json 과 같은 방식).
 *  · Route Viewer 도 같은 형식(groups[].type · words)으로 유형을 나눈다.
 */
object EventWords {
    private const val TAG = "EventWords"
    private const val FILE = "event_words.json"

    @Volatile private var cached: List<String>? = null

    /** groups[].words + positions + places — 겹치는 말은 한 번 */
    fun parse(text: String): List<String> {
        val o = JSONObject(text)
        val out = LinkedHashSet<String>()
        o.optJSONArray("groups")?.let { gs ->
            for (i in 0 until gs.length()) gs.optJSONObject(i)?.optJSONArray("words")?.let { ws ->
                for (j in 0 until ws.length()) ws.optString(j).trim().takeIf { it.isNotEmpty() }?.let(out::add)
            }
        }
        for (k in listOf("positions", "places")) o.optJSONArray(k)?.let { ws ->
            for (j in 0 until ws.length()) ws.optString(j).trim().takeIf { it.isNotEmpty() }?.let(out::add)
        }
        return out.toList()
    }

    /** 인식기에 넘길 단어 — 받아 둔 배포본, 없거나 깨졌으면 APK 에 넣은 것. 둘 다 없으면 빈 목록 */
    fun words(context: Context): List<String> {
        cached?.let { return it }
        val web = File(context.filesDir, "event_words.web.json")
        val list = runCatching { if (web.isFile) parse(web.readText()).takeIf { it.isNotEmpty() } else null }.getOrNull()
            ?: runCatching { parse(context.assets.open(FILE).bufferedReader().use { it.readText() }) }
                .onFailure { Log.w(TAG, "event_words.json 없음 — 단어 힌트 없이 인식", it) }.getOrDefault(emptyList())
        cached = list
        return list
    }

    /** 배포 주소에서 새 목록을 받는다 (백그라운드 스레드). 형식이 틀리면 받지 않는다 */
    fun refreshFromWeb(context: Context, baseUrl: String) {
        try {
            val url = java.net.URL(baseUrl.trimEnd('/') + "/$FILE?ts=" + System.currentTimeMillis())
            val conn = (url.openConnection() as java.net.HttpURLConnection).apply { connectTimeout = 10_000; readTimeout = 15_000; useCaches = false }
            try {
                if (conn.responseCode != 200) return   // 아직 배포 안 함 — APK 것을 쓴다
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                val list = parse(text)
                require(list.isNotEmpty()) { "단어가 없는 event_words.json" }
                File(context.filesDir, "event_words.web.json").writeText(text)
                cached = list
                Log.i(TAG, "이벤트 단어 ${list.size}개 받음")
            } finally { conn.disconnect() }
        } catch (e: Exception) {
            Log.w(TAG, "event_words.json 받기 실패 — 기존 목록 사용", e)
        }
    }
}
