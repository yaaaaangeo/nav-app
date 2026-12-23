package com.navapp.auto.gnss

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket

/**
 * 로깅 PC(또는 수신기)에서 정밀 GNSS NMEA 를 받는다 — 네트워크로.
 *
 * 연결 방식 (관리자 메뉴 📡 정밀 GNSS 연결, 저장: SharedPreferences "gnss"):
 *  · udp:<포트>        — 이 포트로 오는 NMEA 를 받는다 (기본 udp:10110). 로깅 PC 가 태블릿 주소나 방송 주소로 보낸다.
 *  · tcp:<주소>:<포트>  — 태블릿이 그 주소에 접속해 NMEA 를 읽는다 (수신기 TCP 출력 포트, 또는 tools/gnss-relay.py 서버).
 *                        끊기면 3초마다 다시 접속한다.
 *  · off               — 받지 않는다 (태블릿 GPS 만)
 * 선(USB 이더넷 어댑터)·와이파이·USB 테더링 어느 것이든 네트워크로 이어지면 같다.
 * 받은 위치는 메인 스레드에서 onFix 로 넘긴다. 위치 출처 판단·카카오 SDK 전달은 AppState 가 한다.
 */
class GnssLink(context: Context, private val onFix: (NmeaReader.Fix) -> Unit, private val onStatus: () -> Unit) {
    private val prefs = context.applicationContext.getSharedPreferences("gnss", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())

    @Volatile var config: String = prefs.getString(KEY, DEFAULT) ?: DEFAULT
        private set
    /** 연결 상태 문구 (관리자 메뉴·앱 상태) */
    @Volatile var status: String = "시작 전"
        private set
    @Volatile var lastFix: NmeaReader.Fix? = null
        private set
    /** 받은 문장 줄 수 (연결은 됐는데 위치가 안 나오는지 보기 위해) */
    @Volatile var lines = 0L
        private set

    @Volatile private var generation = 0
    private var socket: java.io.Closeable? = null

    fun start() = restart()

    /** 연결 방식을 바꾼다. 형식이 틀리면 예외(이유) */
    fun setConfig(text: String) {
        val c = normalize(text)
        prefs.edit().putString(KEY, c).apply()
        config = c
        restart()
    }

    fun stop() {
        generation++
        runCatching { socket?.close() }
        socket = null
    }

    private fun restart() {
        stop()
        val gen = generation
        val c = config
        if (c == "off") { setStatus("꺼짐 (태블릿 GPS 만 사용)"); return }
        Thread({ run(gen, c) }, "gnss-link").apply { isDaemon = true }.start()
    }

    private fun run(gen: Int, c: String) {
        val parts = c.split(':')
        while (gen == generation) {
            val reader = NmeaReader()
            try {
                if (parts[0] == "udp") {
                    val port = parts[1].toInt()
                    DatagramSocket(null).use { ds ->
                        ds.reuseAddress = true
                        ds.bind(InetSocketAddress(port))
                        socket = ds
                        setStatus("UDP $port 수신 대기")
                        val buf = ByteArray(4096)
                        while (gen == generation) {
                            val p = DatagramPacket(buf, buf.size)
                            ds.receive(p)
                            handle(reader, String(p.data, 0, p.length, Charsets.US_ASCII), "UDP $port (${p.address.hostAddress})")
                        }
                    }
                } else {
                    val host = parts[1]; val port = parts[2].toInt()
                    setStatus("TCP $host:$port 접속 중…")
                    Socket().use { s ->
                        socket = s
                        s.connect(InetSocketAddress(host, port), 5_000)
                        s.soTimeout = 10_000   // 10초 동안 아무것도 안 오면 끊고 다시 접속
                        setStatus("TCP $host:$port 연결됨")
                        val input = s.getInputStream()
                        val buf = ByteArray(4096)
                        while (gen == generation) {
                            val n = input.read(buf)
                            if (n < 0) break
                            handle(reader, String(buf, 0, n, Charsets.US_ASCII), "TCP $host:$port")
                        }
                    }
                }
            } catch (e: Exception) {
                if (gen != generation) return
                Log.w(TAG, "GNSS 연결 끊김/실패 ($c): ${e.message}")
                setStatus("연결 안 됨 — ${e.message ?: e.javaClass.simpleName} (3초 뒤 다시)")
            }
            if (gen == generation) Thread.sleep(3_000)
        }
    }

    private fun handle(reader: NmeaReader, text: String, from: String) {
        lines += text.count { it == '\n' }.coerceAtLeast(1)
        for (f in reader.feed(text)) {
            lastFix = f
            main.post { onFix(f) }
        }
        val f = lastFix
        val s = if (f != null) "$from · ${f.qualityLabel} · 위성 ${f.satellites ?: "?"}" else "$from · 문장 ${lines}줄, 위치 없음(품질 0?)"
        if (s != status) setStatus(s)
    }

    private fun setStatus(s: String) { status = s; main.post(onStatus) }

    companion object {
        private const val TAG = "GnssLink"
        private const val KEY = "config"
        const val DEFAULT = "udp:10110"

        /** 'udp:10110' · 'tcp:192.168.0.10:5017' · 'off' — 앞뒤 공백·대소문자 정리, 틀리면 예외 */
        fun normalize(text: String): String {
            val t = text.trim().lowercase()
            if (t == "off" || t.isEmpty()) return "off"
            val p = t.split(':')
            fun port(s: String) = s.toIntOrNull()?.takeIf { it in 1..65535 } ?: throw IllegalArgumentException("포트 번호가 틀렸습니다: $s")
            return when {
                p[0] == "udp" && p.size == 2 -> "udp:${port(p[1])}"
                p[0] == "tcp" && p.size == 3 && p[1].isNotBlank() -> "tcp:${p[1]}:${port(p[2])}"
                else -> throw IllegalArgumentException("형식: udp:10110 · tcp:192.168.0.10:5017 · off")
            }
        }
    }
}
