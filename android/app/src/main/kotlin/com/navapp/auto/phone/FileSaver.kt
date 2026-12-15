package com.navapp.auto.phone

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.File

/**
 * 웹앱이 내보내는 파일(주행기록 엑셀·설정·routes.json)을 휴대폰 다운로드 폴더에 저장한다.
 * WebView 는 브라우저처럼 blob 다운로드를 하지 못해 웹앱이 내용을 넘기고, 여기서 저장한 뒤 공유 창을 띄운다
 * (카카오톡 등으로 바로 보낼 수 있게).
 */
object FileSaver {
    private const val TAG = "FileSaver"
    private const val FOLDER = "수집경로"

    /** 저장한 파일의 Uri, 실패하면 null */
    fun save(a: Activity, name: String, mime: String, bytes: ByteArray, unique: Boolean = false): Uri? = try {
        val safe = name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safe)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER)
            }
            val uri = a.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("다운로드 폴더에 파일을 만들 수 없음")
            a.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
            uri
        } else {
            // Android 9 이하: 앱 전용 다운로드 폴더 (권한 없이 쓸 수 있는 곳)
            val dir = File(a.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), FOLDER).apply { mkdirs() }
            var f = File(dir, safe)
            if (unique) {
                val stem = safe.substringBeforeLast('.', safe)
                val ext = if (safe.contains('.')) "." + safe.substringAfterLast('.') else ""
                var n = 2
                while (f.exists()) { f = File(dir, "$stem ($n)$ext"); n++ }
            }
            f.writeBytes(bytes)
            Uri.fromFile(f)
        }
    } catch (e: Exception) {
        Log.w(TAG, "저장 실패: $name", e)
        null
    }

    /**
     * 공유 창 (카카오톡·Quick Share·메일 등).
     *  · 받는 앱이 파일을 읽을 수 있게 ClipData 에도 주소를 담고 읽기 권한을 준다 —
     *    EXTRA_STREAM 만 주면 공유 창(chooser)을 거치며 권한이 빠지는 기기가 있다.
     *  · 본문(EXTRA_TEXT)은 넣지 않는다 — 메신저가 파일 대신 글만 보내는 경우가 있다.
     */
    fun share(a: Activity, uri: Uri, mime: String, name: String? = null) {
        if (uri.scheme != "content") return   // 파일 Uri 는 다른 앱에 넘길 수 없다 (Android 9 이하는 저장만)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            name?.let { putExtra(Intent.EXTRA_SUBJECT, it); putExtra(Intent.EXTRA_TITLE, it) }
            clipData = android.content.ClipData.newRawUri(name ?: "file", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val title = if (name != null && name.startsWith("route_")) "확정 경로 보내기 (카카오톡·Quick Share)" else "보내기"
        runCatching {
            a.startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }
    }
}
