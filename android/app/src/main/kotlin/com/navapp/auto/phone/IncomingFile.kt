package com.navapp.auto.phone

import android.content.Intent
import android.net.Uri
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * 다른 앱(카카오톡·Quick Share·내 파일)에서 이 앱으로 연 확정 경로 파일.
 *  · '열기'(ACTION_VIEW) 와 '공유 → 수집경로 Auto'(ACTION_SEND) 둘 다 받는다
 *  · content:// 만 받는다 (file:// 는 다른 앱 파일을 권한 없이 읽게 되므로 받지 않는다)
 *  · 크기 제한을 넘으면 끝까지 읽지 않고 멈춘다 — 내용 검사(형식·해시·만료)는 웹앱과 Android(RoutePackage)가 한다
 */
object IncomingFile {

    /** 이 인텐트가 넘긴 파일 주소 (없거나 content:// 가 아니면 null) */
    fun uriOf(i: Intent?): Uri? {
        val uri = when (i?.action) {
            Intent.ACTION_VIEW -> i.data
            Intent.ACTION_SEND -> if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                                  else @Suppress("DEPRECATION") (i.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)
            else -> null
        } ?: i?.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
        return uri?.takeIf { it.scheme == "content" }
    }

    /** UTF-8 텍스트로 읽는다 (앞의 BOM 은 뗀다). limit 바이트를 넘으면 IllegalArgumentException */
    fun readText(input: InputStream, limit: Int): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            require(total <= limit) { "파일이 너무 큽니다 (${limit / 1024 / 1024}MB 초과)" }
            out.write(buf, 0, n)
        }
        return out.toString(Charsets.UTF_8.name()).removePrefix("\uFEFF")
    }
}
