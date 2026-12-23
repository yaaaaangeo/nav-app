package com.navapp.auto.event

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.car.app.CarContext
import androidx.car.app.media.CarAudioRecord
import com.navapp.auto.AppState
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * 차량 화면 📍 버튼 — 운전자 이벤트 기록.
 *
 *  1. 누르는 순간 시각·위치·속도를 바로 저장한다 (말을 안 해도 이 기록은 남는다)
 *  2. "말씀하세요" 안내가 끝나면 녹음 — 말이 멈추면 자동으로 끝, 최대 10초 (VoiceEndDetector)
 *     녹음 중에 📍 를 다시 누르면 바로 끝낸다
 *  3. "녹음을 마쳤어요" 안내 → 원본 음성을 WAV 로 남기고 휴대폰 음성 인식으로 글자로 바꾼다
 *  4. 결과는 EventStore 에 — 주행기록 엑셀의 '이벤트' 시트로 나간다
 *
 * 마이크: 차량 마이크(CarAudioRecord, Car API 5 이상)를 먼저 쓰고, 안 되면 휴대폰 마이크.
 * 글자 변환: 녹음한 소리를 휴대폰 안 음성 인식기에 넘긴다(Android 13 이상, EXTRA_AUDIO_SOURCE). 음성은 기기 밖으로
 *   보내지 않는다. 휴대폰 안 인식이 없으면 '변환 대기'로 두고 음성 파일만 남긴다.
 */
@SuppressLint("StaticFieldLeak")   // applicationContext 만 들고 있다
object EventRecorder {
    private const val TAG = "EventRecorder"
    private val KST: ZoneId = ZoneId.of("Asia/Seoul")
    private val main = Handler(Looper.getMainLooper())

    private lateinit var app: Context
    val store: EventStore by lazy { EventStore(File(app.filesDir, "events/events.json")) }
    val audioDir: File by lazy { File(app.filesDir, "events/audio") }

    /** 녹음 중인가 — 이때는 길 안내 음성을 내지 않는다 (마이크에 섞이지 않게) */
    @Volatile var recording = false
        private set
    @Volatile private var busy = false
    @Volatile private var stopRequested = false

    /** 휴대폰(태블릿) 화면의 📍 버튼 모양 — idle · prompt(말씀하세요) · recording · busy(정리 중) */
    var state = "idle"
        private set
    /** 휴대폰 화면이 보고 있으면 — 상태가 바뀔 때, 알릴 문구가 있을 때 (메인 스레드) */
    var onState: ((String) -> Unit)? = null
    var onPhoneMessage: ((String) -> Unit)? = null
    private fun setState(s: String) { state = s; onState?.invoke(s) }
    /** 차량 화면과 휴대폰 화면 모두에 잠깐 띄운다 */
    private fun message(text: String) { AppState.carMessage(text); main.post { onPhoneMessage?.invoke(text) } }

    fun init(context: Context) { if (!::app.isInitialized) app = context.applicationContext }

    /** 📍 버튼 (메인 스레드) — 차량 화면이든 휴대폰 화면이든 같다. carContext 가 있으면 차량 마이크를 쓴다 */
    fun onButton(carContext: CarContext?) {
        carContext?.let { init(it) }
        if (!::app.isInitialized) return
        if (recording) { stopRequested = true; return }   // 녹음 중 다시 누름 → 바로 끝
        val vehicle = AppState.session?.first
        if (vehicle.isNullOrBlank()) { message("휴대폰에서 먼저 입장해 주세요"); return }
        val busyNow = busy

        // 1) 시각·위치·속도 — 지금 바로 저장
        val now = ZonedDateTime.now(KST)
        val loc = AppState.location?.takeIf { SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos < LOCATION_MAX_AGE_NS }
        val ev = EventStore.Event(
            id = "ev_${System.currentTimeMillis()}_${(1000..9999).random()}",
            vehicle = vehicle,
            date = now.format(DateTimeFormatter.ISO_LOCAL_DATE),
            time = now.format(TIME),
            lat = loc?.latitude, lng = loc?.longitude,
            speedKmh = loc?.takeIf { it.hasSpeed() }?.let { it.speed * 3.6 },
        )
        store.add(ev)
        val nth = store.countOn(vehicle, ev.date)
        Log.i(TAG, "📍 이벤트 저장 ${ev.id} ${ev.date} ${ev.time} 위치=${loc != null}")
        AppState.notifyEventsChanged()

        if (busyNow) {
            // 앞 기록을 아직 글자로 바꾸는 중 — 녹음은 못 하지만 이번 시각·위치는 남긴다 (놓치지 않게)
            store.update(ev.id) { it.copy(status = EventStore.STATUS_NO_AUDIO) }
            message("📍 $nth 번째 기록 — 앞 기록 정리 중이라 시각·위치만 저장했습니다")
            return
        }
        if (!hasMicPermission()) {
            store.update(ev.id) { it.copy(status = EventStore.STATUS_NO_AUDIO) }
            carContext?.let { cc -> runCatching { cc.requestPermissions(listOf(Manifest.permission.RECORD_AUDIO)) { _, _ -> } } }
            message("📍 $nth 번째 기록 저장 — 마이크 권한이 없어 시각·위치만 남겼습니다 (휴대폰에서 허용)")
            say("시각과 위치만 저장했어요. 휴대폰에서 마이크를 허용해 주세요")
            return
        }

        // 2) "말씀하세요" 가 끝나면 녹음 — 음성이 안 나오거나 끝 알림이 안 오면 4초 뒤 그냥 시작
        busy = true
        setState("prompt")
        message("📍 $nth 번째 기록 — 말씀하세요 (다시 누르면 녹음 끝)")
        var started = false
        val begin = Runnable { if (!started) { started = true; startRecording(ev, carContext) } }
        if (!say("말씀하세요") { main.post(begin) }) main.post(begin)
        else main.postDelayed(begin, PROMPT_TIMEOUT_MS)
    }

    private fun startRecording(ev: EventStore.Event, carContext: CarContext?) {
        recording = true
        stopRequested = false
        setState("recording")
        AppState.speech?.stop()
        Thread({ record(ev, carContext) }, "event-record").start()
    }

    /** 녹음 스레드 */
    private fun record(ev: EventStore.Event, carContext: CarContext?) {
        val audio = app.getSystemService(AudioManager::class.java)
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setOnAudioFocusChangeListener { }
            .build()
        val gotFocus = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (!gotFocus) Log.w(TAG, "녹음 오디오 포커스 거부 — 그래도 녹음한다")

        val pcm = ByteArrayOutputStream()
        val detector = VoiceEndDetector()
        var result = VoiceEndDetector.Result.CONTINUE
        var micName = ""
        var failed: String? = null
        try {
            val mic = openMic(carContext)
            micName = mic.name
            mic.start()
            try {
                val frame = ShortArray(FRAME_SAMPLES)
                val bytes = ByteArray(FRAME_SAMPLES * 2)
                while (result == VoiceEndDetector.Result.CONTINUE && !stopRequested) {
                    val n = mic.read(bytes)
                    if (n < 0) { failed = "마이크 읽기 실패($n)"; break }
                    if (n == 0) { SystemClock.sleep(5); continue }
                    pcm.write(bytes, 0, n)
                    val samples = n / 2
                    for (i in 0 until samples) frame[i] = ((bytes[2 * i + 1].toInt() shl 8) or (bytes[2 * i].toInt() and 0xff)).toShort()
                    result = detector.feed(frame, samples)
                }
            } finally { runCatching { mic.stop() } }
        } catch (e: Exception) {
            Log.w(TAG, "녹음 실패", e)
            failed = e.message ?: e.javaClass.simpleName
        } finally {
            if (gotFocus) audio.abandonAudioFocusRequest(focus)
        }
        val spoke = detector.speechStarted || (stopRequested && detector.speechMs > 0)
        Log.i(TAG, "녹음 끝: ${detector.elapsedMs}ms 결과=$result 말=${detector.speechMs}ms 마이크=$micName 실패=$failed")
        main.post {
            recording = false
            setState("busy")
            // 뒤처리에서 무슨 일이 있어도 다음 📍 를 막지 않는다 (시각·위치는 이미 저장돼 있다)
            try { afterRecording(ev, pcm.toByteArray(), spoke, failed) }
            catch (e: Exception) { Log.w(TAG, "녹음 뒤처리 실패", e); done() }
        }
    }

    /** 3) 녹음이 끝났다 (메인 스레드) */
    private fun afterRecording(ev: EventStore.Event, pcm: ByteArray, spoke: Boolean, failed: String?) {
        val nth = store.countOn(ev.vehicle, ev.date)
        when {
            failed != null && pcm.isEmpty() -> {
                store.update(ev.id) { it.copy(status = EventStore.STATUS_NO_AUDIO) }
                say("녹음하지 못했어요. 시각과 위치는 저장했어요")
                message("📍 녹음 실패 — 시각·위치만 저장 ($failed)")
                done(); return
            }
            !spoke -> {
                store.update(ev.id) { it.copy(status = EventStore.STATUS_SILENT) }
                say("말씀이 없어 시각과 위치만 저장했어요")
                message("📍 $nth 번째 기록 — 말 없음 (시각·위치 저장)")
                done(); return
            }
        }
        val name = audioName(ev)
        try {
            WavWriter.write(File(audioDir, name), pcm)
        } catch (e: Exception) {
            Log.w(TAG, "음성 파일 저장 실패", e)
        }
        val saved = File(audioDir, name).isFile
        store.update(ev.id) { it.copy(audio = if (saved) name else "", status = EventStore.STATUS_WAITING) }
        say("녹음을 마쳤어요. 오늘 ${nth}번째 기록이에요")
        AppState.notifyEventsChanged()
        transcribe(pcm) { text, status ->
            store.update(ev.id) { it.copy(text = text, status = status) }
            Log.i(TAG, "글자 변환 ${ev.id}: $status '$text'")
            message(if (text.isNotBlank()) "📍 기록: $text" else "📍 글자 변환 안 됨 — 음성 파일은 저장했습니다")
            AppState.notifyEventsChanged()
            done()
        }
    }

    private fun done() { busy = false; setState("idle"); AppState.notifyEventsChanged() }

    /* ── 글자 변환 ── */

    /** 녹음한 소리를 음성 인식기에 넘긴다 (메인 스레드). onResult(글자, 상태) 는 한 번만 */
    private fun transcribe(pcm0: ByteArray, onResult: (String, String) -> Unit) {
        if (Build.VERSION.SDK_INT < 33) { onResult("", EventStore.STATUS_WAITING); return }
        val pcm = louder(pcm0)
        // 휴대폰 안 인식만 쓴다 — 기본 인식기는 운전자 음성을 구글 서버로 보낼 수 있어 쓰지 않는다 (개인정보 처리방침).
        // 휴대폰 안 인식이 없는 기기는 '변환 대기'로 두고 음성 파일만 남긴다 (PC 에서 다시 받아쓸 수 있다).
        val engines = buildList {
            if (SpeechRecognizer.isOnDeviceRecognitionAvailable(app)) add(true)
        }
        if (engines.isEmpty()) { onResult("", EventStore.STATUS_WAITING); return }
        tryEngine(pcm, engines, 0, onResult)
    }

    private fun tryEngine(pcm: ByteArray, engines: List<Boolean>, i: Int, onResult: (String, String) -> Unit) {
        if (i >= engines.size) { onResult("", EventStore.STATUS_FAILED); return }
        recognize(pcm, onDevice = engines[i]) { text, error ->
            when {
                text != null -> onResult(text, if (text.isBlank()) EventStore.STATUS_FAILED else EventStore.STATUS_DONE)
                else -> { Log.w(TAG, "인식 실패 (${if (engines[i]) "휴대폰 안" else "기본"}): $error"); tryEngine(pcm, engines, i + 1, onResult) }
            }
        }
    }

    /** done(글자, null) 또는 done(null, 오류) */
    @SuppressLint("NewApi")
    private fun recognize(pcm: ByteArray, onDevice: Boolean, done: (String?, String?) -> Unit) {
        var finished = false
        var partial = ""
        var sr: SpeechRecognizer? = null
        var pipe: Array<ParcelFileDescriptor>? = null
        val timeout = Runnable { finish(sr, pipe) { if (!finished) { finished = true; done(null, "시간 초과") } } }
        val listener = object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                // 휴대폰 안 인식기는 빈 후보를 앞에 줄 때가 있다 (2026-12-23 태블릿: 후보 2개인데 첫 번째가 "") — 비지 않은 첫 후보, 없으면 중간 결과
                val hyps = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                Log.i(TAG, "인식 결과 후보 ${hyps.size}개 ${hyps.map { "'$it'" }} · 중간 '$partial' · 항목 ${results?.keySet()}")
                val text = hyps.firstOrNull { it.isNotBlank() } ?: partial
                main.removeCallbacks(timeout)
                finish(sr, pipe) { if (!finished) { finished = true; done(text.trim(), null) } }
            }
            override fun onError(error: Int) {
                main.removeCallbacks(timeout)
                // 말을 못 알아들음(NO_MATCH) 은 엔진 문제가 아니다 — 다른 엔진으로 넘기지 않고 빈 글자로 끝낸다
                Log.i(TAG, "인식 오류 $error · 중간 '$partial'")
                finish(sr, pipe) { if (!finished) { finished = true
                    when {
                        partial.isNotBlank() -> done(partial, null)   // 끝 처리에서 오류가 나도 알아들은 것은 쓴다
                        error == SpeechRecognizer.ERROR_NO_MATCH -> done("", null)
                        else -> done(null, "오류 $error")
                    } } }
            }
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {
                partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull { it.isNotBlank() }?.let { partial = it }
            }
            // 일부 인식기는 최종 결과를 구간 결과로 준다 (Android 13+) — 이어 붙여 중간 결과로 둔다
            override fun onSegmentResults(segmentResults: Bundle) {
                segmentResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull { it.isNotBlank() }?.let { seg ->
                    Log.i(TAG, "인식 구간 결과 '$seg'")
                    partial = seg
                }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        }
        try {
            val r = if (onDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(app) else SpeechRecognizer.createSpeechRecognizer(app)
            sr = r
            r.setRecognitionListener(listener)
            val p = ParcelFileDescriptor.createPipe()
            pipe = p
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
                .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, onDevice)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                // 엣지 케이스 말(끼어들기·칼치기·라바콘…)을 잘 알아듣게 — event_words.json (Android 13+, 인식기가 지원할 때만 반영)
                .putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(EventWords.words(app)))
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, p[0])
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, VoiceEndDetector.SAMPLE_RATE)
            r.startListening(intent)
            // 녹음한 소리 + 끝을 알 수 있게 조용한 1초를 흘려 넣고 닫는다.
            // 실제 말하는 속도(0.1초 분량씩 0.1초마다)로 넣는다 — 한꺼번에 넣으면 인식기 버퍼가 넘쳐 실패한다
            // (2026-12-23 태블릿: 10초 녹음을 한 번에 넣자 'Audio buffer overflow' 후 오류 11)
            val feed = pcm + ByteArray(VoiceEndDetector.SAMPLE_RATE * 2)
            Thread({
                runCatching {
                    ParcelFileDescriptor.AutoCloseOutputStream(p[1]).use { out ->
                        val chunk = VoiceEndDetector.SAMPLE_RATE * 2 / 10
                        var off = 0
                        while (off < feed.size && !finished) {
                            val n = minOf(chunk, feed.size - off)
                            out.write(feed, off, n); out.flush()
                            off += n
                            SystemClock.sleep(100)
                        }
                    }
                }.onFailure { Log.w(TAG, "인식기에 소리 넘기기 실패", it) }
            }, "event-stt-feed").start()
            // 시간 초과 = 소리 길이 + 15초
            main.postDelayed(timeout, feed.size * 1000L / (VoiceEndDetector.SAMPLE_RATE * 2) + STT_TIMEOUT_MS)
        } catch (e: Exception) {
            main.removeCallbacks(timeout)
            runCatching { sr?.destroy() }
            pipe?.forEach { runCatching { it.close() } }
            if (!finished) { finished = true; done(null, e.message ?: e.javaClass.simpleName) }
        }
    }

    /** 인식기 정리는 콜백 밖에서 (콜백 안에서 destroy 하면 일부 엔진이 오류를 낸다) */
    private fun finish(sr: SpeechRecognizer?, pipe: Array<ParcelFileDescriptor>?, then: () -> Unit) {
        main.post {
            runCatching { sr?.cancel() }
            runCatching { sr?.destroy() }
            runCatching { pipe?.get(0)?.close() }
            then()
        }
    }

    /**
     * 인식기에 넘길 소리를 키운다 — 태블릿 마이크는 말소리가 작다(RMS 300~800). 가장 큰 소리가 최대의 약 70%가 되게,
     * 최대 8배까지. 남기는 WAV 원본은 그대로 둔다.
     */
    private fun louder(pcm: ByteArray): ByteArray {
        val n = pcm.size / 2
        if (n == 0) return pcm
        var peak = 1
        for (i in 0 until n) { val v = kotlin.math.abs(((pcm[2 * i + 1].toInt() shl 8) or (pcm[2 * i].toInt() and 0xff)).toShort().toInt()); if (v > peak) peak = v }
        val gain = minOf(8.0, 23000.0 / peak)
        if (gain <= 1.05) return pcm
        val out = ByteArray(n * 2)
        for (i in 0 until n) {
            val v = ((pcm[2 * i + 1].toInt() shl 8) or (pcm[2 * i].toInt() and 0xff)).toShort().toInt()
            val w = (v * gain).toInt().coerceIn(-32768, 32767)
            out[2 * i] = (w and 0xff).toByte(); out[2 * i + 1] = ((w shr 8) and 0xff).toByte()
        }
        return out
    }

    @Volatile private var retrying = false

    /**
     * 글자로 못 바꾼 기록(변환 실패·변환 대기)을 남긴 음성 파일로 다시 바꾼다 — 앱을 열 때 한 번.
     * 하나씩 하고, 그 사이 📍 녹음이 시작되면 멈춘다 (인식기를 같이 쓰지 않게).
     */
    fun retryPendingTranscriptions() {
        if (!::app.isInitialized || retrying || Build.VERSION.SDK_INT < 33) return
        val list = store.all().filter { it.audio.isNotEmpty() && (it.status == EventStore.STATUS_FAILED || it.status == EventStore.STATUS_WAITING) }
        if (list.isEmpty()) return
        retrying = true
        Log.i(TAG, "글자 다시 변환 ${list.size}건")
        fun next(i: Int) {
            if (i >= list.size || recording || busy) { retrying = false; AppState.notifyEventsChanged(); return }
            val ev = list[i]
            val f = File(audioDir, ev.audio)
            val pcm = runCatching { f.readBytes().let { it.copyOfRange(minOf(44, it.size), it.size) } }.getOrNull()
            if (pcm == null || pcm.isEmpty()) { next(i + 1); return }
            transcribe(pcm) { text, status ->
                if (text.isNotBlank()) store.update(ev.id) { it.copy(text = text, status = status) }
                Log.i(TAG, "다시 변환 ${ev.id}: $status '$text'")
                next(i + 1)
            }
        }
        next(0)
    }

    /* ── 마이크 ── */

    private interface Mic { val name: String; fun start(); fun read(buf: ByteArray): Int; fun stop() }

    @SuppressLint("MissingPermission")   // hasMicPermission 으로 확인한 뒤에만 온다
    private fun openMic(carContext: CarContext?): Mic {
        if (carContext != null && carContext.carAppApiLevel >= 5) {
            runCatching {
                val r = CarAudioRecord.create(carContext)
                return object : Mic {
                    override val name = "차량"
                    override fun start() = r.startRecording()
                    override fun read(buf: ByteArray) = r.read(buf, 0, buf.size)
                    override fun stop() = r.stopRecording()
                }
            }.onFailure { Log.w(TAG, "차량 마이크를 열지 못함 — 휴대폰 마이크로", it) }
        }
        val min = AudioRecord.getMinBufferSize(VoiceEndDetector.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, VoiceEndDetector.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, FRAME_SAMPLES * 2 * 8))
        check(r.state == AudioRecord.STATE_INITIALIZED) { "휴대폰 마이크를 열지 못했습니다" }
        return object : Mic {
            override val name = "휴대폰"
            override fun start() = r.startRecording()
            override fun read(buf: ByteArray) = r.read(buf, 0, buf.size)
            override fun stop() { r.stop(); r.release() }
        }
    }

    fun hasMicPermission(): Boolean =
        app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /* ── 도움 ── */

    private fun say(text: String, onDone: (() -> Unit)? = null): Boolean =
        AppState.speech?.speak(text, onDone) ?: false

    /** event_토레스3호차_20261223_142305.wav — 같은 초에 두 번이면 _2 */
    private fun audioName(ev: EventStore.Event): String {
        val car = ev.vehicle.replace(Regex("""[\s\\/:*?"<>|]"""), "")
        val stem = "event_${car}_${ev.date.replace("-", "")}_${ev.time.replace(":", "")}"
        var name = "$stem.wav"
        var k = 2
        while (File(audioDir, name).exists()) name = "${stem}_${k++}.wav"
        return name
    }

    private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
    private const val LOCATION_MAX_AGE_NS = 10_000_000_000L
    private const val PROMPT_TIMEOUT_MS = 4000L
    private const val STT_TIMEOUT_MS = 15_000L
    /** 20ms (16kHz) */
    private const val FRAME_SAMPLES = 320
}
