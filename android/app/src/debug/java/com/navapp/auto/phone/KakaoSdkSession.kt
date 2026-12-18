package com.navapp.auto.phone

/** 이 프로세스에서 카카오 SDK 인증을 이미 마친 키 — 지도·안내 화면이 같은 키로 다시 인증(네트워크 왕복)하지 않게 한다. */
object KakaoSdkSession {
    @Volatile var initializedKey: String? = null
    fun isReady(key: String?): Boolean = key != null && key == initializedKey
}
