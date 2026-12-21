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
 * 주행기록 엑셀을 구글 드라이브에 올리고(Torres·Ioniq/<n>호차/ — 입장할 때 고른 차량),
 * 추천 경로(Route Viewer 수집 계획·확정 경로 JSON)를 드라이브에서 받는다.
 *
 *  · 여기서는 구글 권한(drive — 사람이 만든 폴더와 Route Viewer 가 PC 동기화로 올린 파일도 봐야 한다)만 받고,
 *    올리기·확인·받기는 DriveApi 가 한다. 권한을 넓힌 뒤 처음 한 번은 태블릿마다 다시 허용해야 한다.
 *  · 드라이브에서 다시 읽어 크기·MD5 까지 확인돼야만 성공으로 알린다 — 웹앱은 성공일 때만 기록을 초기화한다.
 *  · 계정: BuildConfig.DRIVE_ACCOUNT (휴대폰에 그 구글 계정이 추가돼 있어야 한다).
 *    처음 한 번은 휴대폰에 구글 허용 창이 뜬다 — 차량 화면에서는 로그인 창을 띄울 수 없다.
 */
object DriveUploader {
    private const val TAG = "DriveUploader"
    private const val SCOPE = "https://www.googleapis.com/auth/drive"
    const val REQ_AUTH = 31

    private val main = Handler(Looper.getMainLooper())
    /** 업로드는 한 번에 하나씩 — 버튼을 연달아 눌러도 폴더가 두 개 생기지 않게 */
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
    /** work: 토큰으로 드라이브 일을 하고 (성공, 문구 또는 결과) — 실패 예외는 fail 문구로 */
    private class Job(val label: String, val fail: String, val work: (String) -> Pair<Boolean, String>, val done: (Boolean, String) -> Unit)
    private var pending: Job? = null
    private val queue = java.util.ArrayDeque<Pair<Activity, Job>>()
    private var busy = false

    /** 올린다. 결과는 메인 스레드에서 done(성공, 사람이 읽을 문구) */
    fun upload(a: Activity, name: String, mime: String, bytes: ByteArray, vehicle: String, sub: String = DriveApi.LOG_FOLDER, done: (Boolean, String) -> Unit) {
        Log.i(TAG, "업로드 요청: $name ${bytes.size}B 차량=$vehicle")
        enqueue(a, Job("업로드 $name", "드라이브 업로드 실패 — 기록은 그대로 있습니다", { token ->
            val saved = DriveApi(token).upload(vehicle, name, mime, bytes, sub)
            Log.i(TAG, "업로드 확인: ${saved.path} ${saved.size}B id=${saved.id}")
            true to "드라이브 ${saved.path} 저장 확인 (${kb(saved.size)})"
        }, done))
    }

    /** 드라이브의 추천 경로 목록 — done(성공, 성공이면 JSON 배열 [{id,name,folder,modifiedTime,size}] / 실패면 문구) */
    fun listRoutes(a: Activity, vehicle: String, done: (Boolean, String) -> Unit) =
        enqueue(a, Job("추천 경로 목록", "드라이브에서 추천 경로를 찾지 못했습니다", { token ->
            val api = DriveApi(token)
            val files = api.listRoutes(vehicle)
            Log.i(TAG, "추천 경로 ${files.size}개 (차량=$vehicle)")
            true to org.json.JSONArray(files.mapIndexed { i, f ->
                val o = org.json.JSONObject().put("id", f.id).put("name", f.name).put("folder", f.folder)
                    .put("modifiedTime", f.modifiedTime).put("size", f.size)
                // 최근 20개 수집 계획은 날짜·버전을 읽어 둔다 — 주행자가 오늘 계획을 바로 알아보게
                if (i < 20 && f.name.startsWith("collectionplan_", ignoreCase = true)) api.planSummary(f.id)?.let { o.put("plan", it) }
                o
            }).toString()
        }, done))

    /** 추천 경로 파일 하나를 받는다 — done(성공, 성공이면 파일 내용 / 실패면 문구) */
    fun fetchRoute(a: Activity, id: String, maxBytes: Int, done: (Boolean, String) -> Unit) =
        enqueue(a, Job("추천 경로 받기 $id", "드라이브에서 파일을 받지 못했습니다", { token ->
            true to DriveApi(token).downloadText(id, maxBytes)
        }, done))

    private fun enqueue(a: Activity, job: Job) {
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
                job.work(token)
            } catch (e: Exception) {
                Log.w(TAG, "${job.label} 실패", e)
                false to "${job.fail} (${e.message?.take(80)})"
            }
            main.post { finish(job, result.first, result.second) }
        }
    }

    private fun finish(job: Job, ok: Boolean, message: String) {
        try { job.done(ok, message) } finally { busy = false; next() }
    }

    private fun kb(n: Int) = if (n >= 1024 * 1024) "%.1fMB".format(n / 1048576.0) else "${(n + 1023) / 1024}KB"
}
