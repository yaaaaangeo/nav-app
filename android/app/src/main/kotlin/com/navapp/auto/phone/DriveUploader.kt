package com.navapp.auto.phone

import android.accounts.Account
import android.app.Activity
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.navapp.auto.BuildConfig

/**
 * 주행기록 엑셀을 구글 드라이브에 올린다 — 드라이브의 Torres/<n호차>/ 폴더 (입장할 때 고른 차량).
 *
 *  · 여기서는 구글 권한(drive.file)만 받고, 올리기·확인은 DriveApi 가 한다.
 *  · 드라이브에서 다시 읽어 크기·MD5 까지 확인돼야만 성공으로 알린다 — 웹앱은 성공일 때만 기록을 초기화한다.
 *  · 계정: BuildConfig.DRIVE_ACCOUNT (휴대폰에 그 구글 계정이 추가돼 있어야 한다).
 *    처음 한 번은 휴대폰에 구글 허용 창이 뜬다 — 차량 화면에서는 로그인 창을 띄울 수 없다.
 */
object DriveUploader {
    private const val TAG = "DriveUploader"
    private const val SCOPE = "https://www.googleapis.com/auth/drive.file"
    const val REQ_AUTH = 31

    private val main = Handler(Looper.getMainLooper())
    /** 업로드는 한 번에 하나씩 — 버튼을 연달아 눌러도 폴더가 두 개 생기지 않게 */
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private class Job(val name: String, val mime: String, val bytes: ByteArray, val vehicle: String, val done: (Boolean, String) -> Unit)
    private var pending: Job? = null
    private val queue = java.util.ArrayDeque<Pair<Activity, Job>>()
    private var busy = false

    /** 올린다. 결과는 메인 스레드에서 done(성공, 사람이 읽을 문구) */
    fun upload(a: Activity, name: String, mime: String, bytes: ByteArray, vehicle: String, done: (Boolean, String) -> Unit) {
        val job = Job(name, mime, bytes, vehicle, done)
        Log.i(TAG, "업로드 요청: $name ${bytes.size}B 차량=$vehicle")
        queue.addLast(a to job)
        next()
    }

    private fun next() {
        if (busy || queue.isEmpty()) return
        busy = true
        val (a, job) = queue.removeFirst()
        val req = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(SCOPE)))
            .apply { if (BuildConfig.DRIVE_ACCOUNT.isNotBlank()) setAccount(Account(BuildConfig.DRIVE_ACCOUNT, "com.google")) }
            .build()
        Identity.getAuthorizationClient(a).authorize(req)
            .addOnSuccessListener { r ->
                val token = r.accessToken
                Log.i(TAG, "권한 응답: 허용 창 필요=${r.hasResolution()} 토큰=${token != null}")
                if (r.hasResolution()) {
                    // 처음 한 번: 휴대폰에 구글 허용 창
                    pending = job
                    try {
                        a.startIntentSenderForResult(r.pendingIntent!!.intentSender, REQ_AUTH, null, 0, 0, 0, null)
                        Toast.makeText(a, "휴대폰에서 구글 드라이브 허용을 눌러 주세요", Toast.LENGTH_LONG).show()
                    } catch (e: Exception) {
                        pending = null
                        finish(job, false, "구글 허용 창을 열지 못했습니다")
                    }
                } else if (token != null) {
                    run(job, token)
                } else {
                    finish(job, false, "구글 권한을 받지 못했습니다")
                }
            }
            .addOnFailureListener { e ->
                Log.w(TAG, "권한 요청 실패", e)
                finish(job, false, "구글 연결 실패 — 계정(${BuildConfig.DRIVE_ACCOUNT})이 휴대폰에 있는지, 구글 클라우드 설정을 확인하세요")
            }
    }

    /** 휴대폰의 구글 허용 창이 닫혔을 때 (WebActivity.onActivityResult) */
    fun onAuthResult(a: Activity, data: Intent?) {
        val job = pending
        if (job == null) { Log.w(TAG, "허용 결과: 기다리는 업로드 없음"); return }
        pending = null
        try {
            val r = Identity.getAuthorizationClient(a).getAuthorizationResultFromIntent(data)
            val token = r.accessToken ?: return finish(job, false, "구글 드라이브 허용이 취소됐습니다")
            run(job, token)
        } catch (e: Exception) {
            // UNREGISTERED_ON_API_CONSOLE: 구글 클라우드에 이 앱(패키지·SHA-1)의 Android OAuth 클라이언트가 없다
            Log.w(TAG, "구글 허용 실패", e)
            finish(job, false, "구글 드라이브 허용 실패 — 기록은 그대로 있습니다 (${(e as? com.google.android.gms.common.api.ApiException)?.statusCode ?: e.javaClass.simpleName})")
        }
    }

    private fun run(job: Job, token: String) {
        worker.execute {
            val result = try {
                val saved = DriveApi(token).upload(job.vehicle, job.name, job.mime, job.bytes)
                Log.i(TAG, "업로드 확인: ${saved.path} ${saved.size}B id=${saved.id}")
                true to "드라이브 ${saved.path} 저장 확인 (${kb(saved.size)})"
            } catch (e: Exception) {
                Log.w(TAG, "업로드 실패", e)
                false to "드라이브 업로드 실패 — 기록은 그대로 있습니다 (${e.message?.take(80)})"
            }
            main.post { finish(job, result.first, result.second) }
        }
    }

    private fun finish(job: Job, ok: Boolean, message: String) {
        try { job.done(ok, message) } finally { busy = false; next() }
    }

    private fun kb(n: Int) = if (n >= 1024 * 1024) "%.1fMB".format(n / 1048576.0) else "${(n + 1023) / 1024}KB"
}
