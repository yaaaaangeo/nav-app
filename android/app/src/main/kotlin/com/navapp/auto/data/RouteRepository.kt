package com.navapp.auto.data

import android.content.Context
import android.net.Uri
import java.io.File

/**
 * routes.json 을 어디서 읽는가 (앞의 것이 있으면 앞의 것을 쓴다)
 *   1) 가져온 파일 — 앱 상태 화면의 "routes.json 가져오기"로 고른 파일 (현장 시험용)
 *   2) 웹앱 배포본 — 휴대폰 화면에 띄운 웹앱과 같은 배포 주소의 routes.json. 앱을 열 때마다 새로 받는다.
 *   3) 빌드 포함본 — 저장소 루트의 routes.json 을 빌드할 때 APK assets 로 복사한 것 (인터넷이 없을 때)
 *
 * 웹앱이 휴대폰(WebView localStorage)에 저장한 경로 수정은 배포본에 없으므로 여기에 들어오지 않는다.
 * 그 구간은 차량 화면에서 "Android 경로 데이터에 없는 구간"으로 표시된다.
 */
class RouteRepository(private val context: Context) {

    enum class Source(val label: String) { BUNDLED("빌드 포함본"), WEB("웹앱 배포본"), IMPORTED("가져온 파일") }

    data class Loaded(val catalog: RouteCatalog, val source: Source, val detail: String)

    private val importedFile: File get() = File(context.filesDir, "routes.imported.json")
    /** 휴대폰 화면에 띄운 웹앱과 같은 배포 주소에서 받은 routes.json (웹과 같은 경로 데이터를 쓰기 위해) */
    private val webFile: File get() = File(context.filesDir, "routes.web.json")
    private val prefs get() = context.getSharedPreferences("routes", Context.MODE_PRIVATE)

    fun load(): Loaded {
        if (importedFile.isFile) {
            try {
                val catalog = RouteCatalog.parse(importedFile.readText())
                return Loaded(catalog, Source.IMPORTED, prefs.getString(KEY_IMPORTED_NAME, null) ?: "routes.json")
            } catch (e: Exception) {
                // 가져온 파일이 깨졌으면 빌드 포함본으로 돌아간다 (지우지는 않는다 — 원인 확인용)
                android.util.Log.w(TAG, "가져온 routes.json 을 읽지 못함", e)
            }
        }
        if (webFile.isFile) {
            try {
                val catalog = RouteCatalog.parse(webFile.readText())
                return Loaded(catalog, Source.WEB, prefs.getString(KEY_WEB_FROM, null) ?: "웹앱 routes.json")
            } catch (e: Exception) {
                android.util.Log.w(TAG, "웹에서 받은 routes.json 을 읽지 못함", e)
            }
        }
        val text = context.assets.open("routes.json").bufferedReader().use { it.readText() }
        return Loaded(RouteCatalog.parse(text), Source.BUNDLED, "APK 에 포함된 routes.json")
    }

    /** 고른 파일을 검사한 뒤 앱 저장소에 복사한다. 형식이 틀리면 예외를 던지고 기존 파일은 그대로 둔다. */
    fun import(uri: Uri, displayName: String?): RouteCatalog {
        val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            ?: error("파일을 열 수 없습니다")
        val catalog = RouteCatalog.parse(text)
        require(catalog.scenarios.isNotEmpty()) { "customLegs·scMeta 가 없는 파일입니다" }
        importedFile.writeText(text)
        prefs.edit().putString(KEY_IMPORTED_NAME, displayName ?: "routes.json").apply()
        return catalog
    }

    /**
     * 배포된 웹앱 주소에서 routes.json 을 받아 둔다 (백그라운드 스레드에서 부른다).
     * 형식이 맞을 때만 바꾸고, 내용이 바뀌었으면 true. 실패하면 기존 파일을 그대로 쓴다.
     */
    fun downloadFromWeb(baseUrl: String): Boolean {
        val url = java.net.URL(baseUrl.trimEnd('/') + "/routes.json?ts=" + System.currentTimeMillis())
        val conn = (url.openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 10_000; readTimeout = 15_000; useCaches = false
        }
        try {
            if (conn.responseCode != 200) error("HTTP ${conn.responseCode}")
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            require(RouteCatalog.parse(text).scenarios.isNotEmpty()) { "시나리오가 없는 routes.json" }
            if (webFile.isFile && webFile.readText() == text) return false
            webFile.writeText(text)
            prefs.edit().putString(KEY_WEB_FROM, url.host + url.path).apply()
            return true
        } finally {
            conn.disconnect()
        }
    }

    /** 받아 둔 배포본을 지운다. 지웠으면 true */
    fun clearWeb(): Boolean {
        val had = webFile.isFile
        webFile.delete()
        prefs.edit().remove(KEY_WEB_FROM).apply()
        return had
    }

    /* ── 확정 경로 패키지 (RoutePackage) — 웹앱이 넘긴 것을 검증한 뒤 그대로 보관한다 ── */
    private val packageFile: File get() = File(context.filesDir, "route_package.json")

    fun loadPackageText(): String? = packageFile.takeIf { it.isFile }?.readText()
    fun savePackage(text: String) { packageFile.writeText(text) }
    fun clearPackage(): Boolean = packageFile.delete()

    fun clearImported() {
        importedFile.delete()
        prefs.edit().remove(KEY_IMPORTED_NAME).apply()
    }

    fun loadRoads(): RoadNetwork = try {
        context.assets.open("hd_roads.json").bufferedReader().use { RoadNetwork.parse(it.readText()) }
    } catch (e: Exception) {
        android.util.Log.w(TAG, "hd_roads.json 없음 — 도로 배경 없이 그린다", e)
        RoadNetwork.EMPTY
    }

    private companion object {
        const val TAG = "RouteRepository"
        const val KEY_IMPORTED_NAME = "importedName"
        const val KEY_WEB_FROM = "webFrom"
    }
}
