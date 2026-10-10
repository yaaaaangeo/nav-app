package com.navapp.auto.car

import androidx.car.app.CarContext
import androidx.car.app.model.CarIcon
import androidx.car.app.model.DateTimeWithZone
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.Destination
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.navigation.model.Trip
import androidx.core.graphics.drawable.IconCompat
import com.navapp.auto.AppState
import com.navapp.auto.R
import com.navapp.auto.nav.ManeuverType
import com.navapp.auto.nav.TurnStep
import java.util.TimeZone
import kotlin.math.roundToLong

/**
 * 회전 안내를 Android Auto 모델(Maneuver·Step·RoutingInfo·Trip)로 만든다.
 * 아이콘은 앱이 제공해야 한다(호스트가 그려 주지 않음) — res/drawable/ic_mnv_*.
 */
object GuidanceUi {

    /** ManeuverType(=Maneuver.TYPE_*) → 아이콘 */
    private fun iconRes(type: Int): Int = when (type) {
        ManeuverType.STRAIGHT -> R.drawable.ic_mnv_straight
        ManeuverType.TURN_SLIGHT_LEFT, ManeuverType.ON_RAMP_SLIGHT_LEFT, ManeuverType.OFF_RAMP_SLIGHT_LEFT -> R.drawable.ic_mnv_slight_left
        ManeuverType.TURN_SLIGHT_RIGHT, ManeuverType.ON_RAMP_SLIGHT_RIGHT, ManeuverType.OFF_RAMP_SLIGHT_RIGHT -> R.drawable.ic_mnv_slight_right
        ManeuverType.TURN_NORMAL_LEFT -> R.drawable.ic_mnv_left
        ManeuverType.TURN_NORMAL_RIGHT -> R.drawable.ic_mnv_right
        ManeuverType.TURN_SHARP_LEFT -> R.drawable.ic_mnv_sharp_left
        ManeuverType.TURN_SHARP_RIGHT -> R.drawable.ic_mnv_sharp_right
        ManeuverType.U_TURN_LEFT -> R.drawable.ic_mnv_uturn_left
        ManeuverType.KEEP_LEFT -> R.drawable.ic_mnv_keep_left
        ManeuverType.KEEP_RIGHT -> R.drawable.ic_mnv_keep_right
        ManeuverType.DESTINATION -> R.drawable.ic_mnv_destination
        else -> R.drawable.ic_mnv_unknown
    }

    fun maneuver(ctx: CarContext, type: Int): Maneuver =
        Maneuver.Builder(type)
            .setIcon(CarIcon.Builder(IconCompat.createWithResource(ctx, iconRes(type))).build())
            .build()

    /** 안내 문구(cue) = 회전 문구, 도로명은 따로 (예: "우회전" / "잠원로") */
    fun step(ctx: CarContext, s: TurnStep): Step {
        val sel = AppState.selection
        val finalLeg = sel == null || sel.scenario.legs.indexOf(sel.leg) >= sel.scenario.legs.size - 1
        val end = sel?.leg?.leg?.end ?: "목적지"
        // 중간 구간의 끝은 '도착'이 아니라 '구간 끝' — 운전자가 주행이 끝난 줄 알지 않게
        val cue = if (!s.isDestination) s.spec.text else if (finalLeg) "$end 도착" else "$end · 구간 끝"
        val b = Step.Builder(cue)
            .setManeuver(maneuver(ctx, s.spec.type))
        if (s.road.isNotEmpty() && !s.isDestination) b.setRoad(s.road)
        return b.build()
    }

    /** 1km 이상은 0.1km, 그 아래는 10m 단위 — 호스트가 이 단위로 표시한다 */
    fun distance(m: Double): Distance =
        if (m >= 1000) Distance.create(m / 1000.0, Distance.UNIT_KILOMETERS_P1)
        else Distance.create(((m / 10).roundToLong() * 10).toDouble(), Distance.UNIT_METERS)

    fun routingInfo(ctx: CarContext, v: com.navapp.auto.nav.TurnGuide.View): RoutingInfo {
        val b = RoutingInfo.Builder().setCurrentStep(step(ctx, v.step), distance(v.distanceM))
        v.next?.let { b.setNextStep(step(ctx, it)) }
        return b.build()
    }

    /**
     * 남은 거리 m 의 도착 예상 — 고정경로의 TMAP 예상 시간(totalSec)을 남은 비율만큼, 없으면 시속 30km 로 셈.
     * (실시간 교통을 반영한 값이 아니다)
     */
    fun estimate(remainingM: Double): TravelEstimate {
        val r = AppState.selection?.leg?.route
        val sec = if (r?.totalSec != null && r.lengthM > 0) r.totalSec * remainingM / r.lengthM else remainingM / (30 / 3.6)
        val arrive = System.currentTimeMillis() + (sec * 1000).roundToLong()
        return TravelEstimate.Builder(distance(remainingM), DateTimeWithZone.create(arrive, TimeZone.getDefault()))
            .setRemainingTimeSeconds(sec.roundToLong())
            .build()
    }

    /** 계기판·HUD 용 (NavigationManager.updateTrip) */
    fun trip(ctx: CarContext, v: com.navapp.auto.nav.TurnGuide.View, remainingM: Double): Trip {
        val leg = AppState.selection?.leg?.leg
        return Trip.Builder()
            .addStep(step(ctx, v.step), estimate(v.distanceM))
            .addDestination(Destination.Builder().setName(leg?.end ?: "목적지").build(), estimate(remainingM))
            .build()
    }
}
