package com.navapp.auto.data

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** WGS84 좌표. routes.json 과 같은 [위도, 경도] 순서로 읽는다. */
data class LatLng(val lat: Double, val lng: Double)

/** 위경도 범위 */
data class Bounds(val south: Double, val west: Double, val north: Double, val east: Double) {
    fun intersects(o: Bounds) = !(o.west > east || o.east < west || o.south > north || o.north < south)

    companion object {
        fun of(points: List<LatLng>): Bounds? {
            if (points.isEmpty()) return null
            var s = 90.0; var w = 180.0; var n = -90.0; var e = -180.0
            for (p in points) {
                if (p.lat < s) s = p.lat
                if (p.lat > n) n = p.lat
                if (p.lng < w) w = p.lng
                if (p.lng > e) e = p.lng
            }
            return Bounds(s, w, n, e)
        }
    }
}

object Geo {
    /** 두 좌표 사이 거리(m) — 웹앱 haversine() 과 같은 식 */
    fun distanceM(a: LatLng, b: LatLng): Double {
        val r = 6371000.0
        val rad = Math.PI / 180
        val dLat = (b.lat - a.lat) * rad
        val dLng = (b.lng - a.lng) * rad
        val h = sin(dLat / 2) * sin(dLat / 2) +
            cos(a.lat * rad) * cos(b.lat * rad) * sin(dLng / 2) * sin(dLng / 2)
        return 2 * r * asin(sqrt(h))
    }

    fun lengthM(path: List<LatLng>): Double {
        var m = 0.0
        for (i in 1 until path.size) m += distanceM(path[i - 1], path[i])
        return m
    }
}
