package com.navapp.auto.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * 지도 배경으로 쓰는 도로망 — 저장소의 hd_roads.json (HD맵 표준노드링크, 웹앱 섹터 도로와 같은 원본).
 * 외부 지도 타일 없이 차량 화면에 도로 윤곽을 그리기 위한 것이다. 지금은 강남 일대만 들어 있다.
 */
class RoadNetwork(val roads: List<Road>) {
    data class Road(val lanes: Int, val coords: List<LatLng>, val bounds: Bounds)

    fun visible(view: Bounds): Sequence<Road> = roads.asSequence().filter { it.bounds.intersects(view) }

    companion object {
        val EMPTY = RoadNetwork(emptyList())

        fun parse(text: String): RoadNetwork {
            val sets = JSONObject(text).optJSONObject("roadSets") ?: return EMPTY
            val out = ArrayList<Road>()
            for (key in sets.keys()) {
                val arr = sets.optJSONArray(key) ?: continue
                for (i in 0 until arr.length()) {
                    // 항목은 {id, ln, nm, c:[[lat,lng]..]} 이거나 좌표 배열 그대로다 (웹앱 roadCoords 와 같다)
                    val o = arr.optJSONObject(i)
                    val c = o?.optJSONArray("c") ?: arr.optJSONArray(i) ?: continue
                    val coords = path(c)
                    if (coords.size < 2) continue
                    out += Road(lanes = o?.optInt("ln", 1) ?: 1, coords = coords, bounds = Bounds.of(coords)!!)
                }
            }
            return RoadNetwork(out)
        }

        private fun path(a: JSONArray): List<LatLng> = (0 until a.length()).mapNotNull { i ->
            val p = a.optJSONArray(i) ?: return@mapNotNull null
            val lat = p.optDouble(0)
            val lng = p.optDouble(1)
            if (lat.isNaN() || lng.isNaN()) null else LatLng(lat, lng)
        }
    }
}
