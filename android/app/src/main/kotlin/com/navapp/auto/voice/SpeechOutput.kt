package com.navapp.auto.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale

/**
 * 한국어 음성 안내 출력.
 *
 *  · 내비게이션 안내 용도(USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)로 말한다 — Android Auto 에 연결돼 있으면
 *    차량 스피커로 나간다. 말하는 동안만 오디오 포커스를 '잠깐, 다른 소리는 줄여서'(GAIN_TRANSIENT_MAY_DUCK)로 잡는다
 *    (Android for Cars 내비게이션 문서 권장값).
 *  · 새 안내는 대기 중인 안내를 지운다(QUEUE_FLUSH) — 늦게 밀린 옛 안내가 나오지 않게.
 *  · TTS 엔진이 없거나 한국어 데이터가 없으면 말하지 않고 상태로 알린다 (휴대폰 화면에 표시).
 */
class SpeechOutput(context: Context, private val onStateChanged: () -> Unit) {

    enum class State(val label: String) {
        INITIALIZING("음성 준비 중"),
        READY("한국어 음성 준비됨"),
        NO_KOREAN("한국어 음성 데이터 없음 — 휴대폰 설정 ▸ 텍스트 음성 변환에서 설치"),
        FAILED("음성 엔진을 쓸 수 없음"),
    }

    var state = State.INITIALIZING
        private set

    private val audio = context.getSystemService(AudioManager::class.java)
    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attrs)
        .build()
    @Volatile private var focusHeld = false
    private var seq = 0
    @Volatile private var lastId: String? = null
    /** 말이 끝나면 부를 것 (utteranceId → 콜백) — 📍 이벤트 녹음은 "말씀하세요"가 끝난 뒤 시작한다 */
    private val doneCallbacks = java.util.concurrent.ConcurrentHashMap<String, () -> Unit>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        state = if (status != TextToSpeech.SUCCESS) State.FAILED else setupKorean()
        Log.i(TAG, "TTS 준비: $state")
        onStateChanged()
    }

    private fun setupKorean(): State {
        return when (tts.setLanguage(Locale.KOREAN)) {
            TextToSpeech.LANG_MISSING_DATA, TextToSpeech.LANG_NOT_SUPPORTED -> State.NO_KOREAN
            else -> {
                tts.setAudioAttributes(attrs)
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) = finished(utteranceId)
                    @Deprecated("API 21 호환") override fun onError(utteranceId: String?) = finished(utteranceId)
                    override fun onError(utteranceId: String?, errorCode: Int) = finished(utteranceId)
                    override fun onStop(utteranceId: String?, interrupted: Boolean) = finished(utteranceId)
                })
                State.READY
            }
        }
    }

    /** 말한다. 준비가 안 됐거나 오디오 포커스를 못 얻으면(통화 중 등) false.
     *  onDone: 말이 끝나거나 끊기면 메인 스레드에서 한 번 (false 를 돌려줄 때는 부르지 않는다) */
    fun speak(text: String, onDone: (() -> Unit)? = null): Boolean {
        if (state != State.READY) return false
        if (!focusHeld) {
            focusHeld = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (!focusHeld) { Log.w(TAG, "오디오 포커스 거부 — 이번 안내는 건너뜀: $text"); return false }
        }
        val id = "nav-${++seq}"
        lastId = id
        Log.i(TAG, "음성 안내: $text")
        if (onDone != null) doneCallbacks[id] = onDone
        val ok = tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) == TextToSpeech.SUCCESS
        if (!ok) doneCallbacks.remove(id)
        return ok
    }

    /** 말하던 것과 대기 중인 것을 모두 멈춘다 (안내 종료·경로 이탈) */
    fun stop() {
        if (state == State.READY) tts.stop()
        releaseFocus()
    }

    fun shutdown() {
        stop()
        tts.shutdown()
    }

    /** 마지막 안내가 끝났을 때만 포커스를 돌려준다 (QUEUE_FLUSH 로 끊긴 앞 안내의 onStop 은 무시) */
    private fun finished(id: String?) {
        id?.let { doneCallbacks.remove(it) }?.let { cb -> main.post(cb) }
        if (id == lastId) releaseFocus()
    }

    private fun releaseFocus() {
        if (focusHeld) {
            audio.abandonAudioFocusRequest(focus)
            focusHeld = false
        }
    }

    private companion object { const val TAG = "SpeechOutput" }
}
