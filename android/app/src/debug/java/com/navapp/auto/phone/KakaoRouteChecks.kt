package com.navapp.auto.phone

import kotlin.math.*

/** Check required WGS84 points against the route, in their required order. */
object KakaoRouteChecks {
    fun passesInOrder(route: List<Pair<Double, Double>>, points: List<Pair<Double, Double>>, toleranceM: Double = 30.0): Boolean {
        if (route.size < 2 || toleranceM <= 0) return false
        var previous = 0.0
        for ((lat, lon) in points) {
            var bestDistance = Double.POSITIVE_INFINITY
            var bestProgress = -1.0
            val latScale = 111_195.0
            val lonScale = latScale * cos(Math.toRadians(lat))
            for (i in 0 until route.lastIndex) {
                val a = route[i]; val b = route[i + 1]
                val ax = (a.second - lon) * lonScale; val ay = (a.first - lat) * latScale
                val bx = (b.second - lon) * lonScale; val by = (b.first - lat) * latScale
                val dx = bx - ax; val dy = by - ay
                val length2 = dx * dx + dy * dy
                val t = if (length2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / length2).coerceIn(0.0, 1.0)
                val progress = i + t
                if (progress + 1e-9 < previous) continue
                val dist = hypot(ax + t * dx, ay + t * dy)
                if (dist < bestDistance) { bestDistance = dist; bestProgress = progress }
            }
            if (bestDistance > toleranceM || bestProgress < 0.0) return false
            previous = bestProgress
        }
        return true
    }
}
