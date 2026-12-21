package com.navapp.auto.phone

import android.content.Context
import java.time.LocalDate
import java.time.ZoneId

/**
 * 카카오 길찾기 SDK 하루 사용량 막이 — 무료 범위(하루 10만 건)를 넘겨 과금되지 않게 한다.
 *
 * · 카카오 앱 키 하나를 모든 태블릿(최대 9대)이 같이 쓰므로, 태블릿마다 하루 DAILY_LIMIT(1만 건)까지만 쓴다
 *   → 9대가 모두 한도까지 써도 9만 건으로 무료 범위 안이다.
 * · 세는 것: 경로 만들기(makeTrip)·경로 탐색(route)·안내 시작, 안내 중 카카오가 스스로 한 재탐색·경로 갱신.
 *   실제로 무엇이 1건으로 차감되는지 공개되어 있지 않아, 서버에 갈 수 있는 것은 모두 1건씩 넉넉하게 센다.
 * · 날짜는 한국 시간 자정에 바뀐다.
 * · 한도에 닿으면 새 경로 요청을 보내지 않고, 안내 중이면 안내를 멈춘다 (기록은 닫아 남긴다).
 */
object KakaoQuota {
    const val DAILY_LIMIT = 10_000
    private const val PREFS = "kakao_quota"
    private val KST: ZoneId = ZoneId.of("Asia/Seoul")

    /** 한도를 넘었을 때 화면에 띄울 말 */
    const val BLOCKED_MESSAGE = "오늘 카카오 경로 요청 한도(태블릿당 ${DAILY_LIMIT}건)에 닿아 카카오 안내를 멈췄습니다. " +
        "과금을 막기 위한 것으로, 내일 0시(한국 시간)에 다시 쓸 수 있습니다."

    /** 하루 사용량 계산 — 날짜가 바뀌면 0부터. (저장된 날, 저장된 수, 오늘) → 오늘까지 쓴 수 */
    fun usedToday(storedDay: String?, storedCount: Int, today: String) = if (storedDay == today) storedCount else 0

    /** n 건을 더 써도 되는지 */
    fun allows(used: Int, n: Int, limit: Int = DAILY_LIMIT) = used + n <= limit

    private fun today() = LocalDate.now(KST).toString()

    @Synchronized fun used(context: Context): Int {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return usedToday(p.getString("day", null), p.getInt("count", 0), today())
    }

    /** 우리가 보내는 요청 — 한도 안이면 세고 true, 넘으면 세지 않고 false (요청을 보내지 말 것) */
    @Synchronized fun tryUse(context: Context, n: Int = 1): Boolean {
        val used = used(context)
        if (!allows(used, n)) return false
        save(context, used + n)
        return true
    }

    /** 카카오가 스스로 한 요청(안내 중 재탐색 등) — 막을 수 없으니 세기만 한다. 한도 안이면 true */
    @Synchronized fun note(context: Context, n: Int = 1): Boolean {
        val after = used(context) + n
        save(context, after)
        return after <= DAILY_LIMIT
    }

    private fun save(context: Context, count: Int) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("day", today()).putInt("count", count).commit()
    }
}
