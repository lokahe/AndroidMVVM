package com.lokahe.crash

import android.content.Context
import android.os.Build
import android.util.Log
import com.lokahe.log.L
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject
import uniffi.kv_ffi.KvPair
import uniffi.kv_ffi.RustKv
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * rustkv 崩溃遗言接入门面（零 Hilt 依赖，Application.onCreate 手动 init）。
 *
 * 崩溃时 rustkv 的信号/panic handler 把 SIG 记录 + KV 面包屑写进遗言 mmap；
 * 下次启动 [init] 用 takeCrashReport 恢复成 JSON 报告 → 落 pending 文件 →
 * 上报 rovortex POST /api/crash（body 形态 {"payload": <报告JSON对象>}）。
 *
 * 上报语义（pending 文件驱动，上传成功前进程再崩也不丢）：
 * - 2xx          → 删文件
 * - 429          → 保留（服务端限流，下次启动重试）
 * - 400          → 删文件（服务端明确拒收，重试无意义）
 * - 网络失败/5xx → 保留
 * - pending 上限 10 份，超出丢最老的
 *
 * 业务状态面包屑：往 [store] 写 KV（put/remove 自动进崩溃时间线），
 * 崩溃后报告的 final_state/timeline 就是这套 KV 的死前快照。
 */
object Crash {
    private const val TAG = "Crash"
    private const val KV_SUBDIR = "rustkv"
    private const val KV_NAME = "app"
    private const val MAX_PENDING = 10

    private lateinit var kv: RustKv
    private lateinit var pendingDir: File
    private lateinit var kvDir: String
    private var endpoint: String = ""

    /** 业务状态 KV（init 之后可用；面包屑自动联动崩溃时间线）。 */
    val store: RustKv get() = kv

    private val io = Executors.newSingleThreadExecutor()
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    /**
     * 安装遗言区 + 恢复上次崩溃报告。幂等（重复调用只警告不崩）。
     * 主线程同步开销 ≈ 两次 mmap open（毫秒级）；恢复与上报在后台线程。
     */
    fun init(context: Context, endpoint: String) {
        check(!this::kv.isInitialized) { "Crash.init called twice" }
        this.endpoint = endpoint
        kvDir = File(context.filesDir, KV_SUBDIR).apply { mkdirs() }.absolutePath
        kv = RustKv.open(kvDir, KV_NAME)
        val installed = kv.installCrashLastwords(kvDir, KV_NAME, 0u)
        pendingDir = File(context.filesDir, "crash-pending").apply { mkdirs() }
        installJavaCrashHandler()
        L.i(TAG) { "rustkv lastwords installed=$installed degraded=${kv.isDegraded()}" }
        io.execute { recoverAndFlush(context) }
    }

    /**
     * Java 未捕获异常走这里：完整堆栈写进遗言（FATAL 前缀 → 服务端
     * crash_event 段），弥补 native SIGSEGV 路径只能带寄存器现场的缺口。
     * 截断 4KB 保护环形区；随后转发系统默认 handler 保持 FATAL EXCEPTION
     * logcat / tombstone 原有行为。
     */
    private fun installJavaCrashHandler() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val text = "FATAL ${t.name}\n${Log.getStackTraceString(e)}"
                Crash.store.appendLastwords(text.take(4000))
            }
            prev?.uncaughtException(t, e)
        }
    }

    private fun recoverAndFlush(context: Context) {
        try {
            uploadPending()
            val report = kv.takeCrashReport(kvDir, KV_NAME, appInfo(context))
            if (report != null) {
                savePending(report)
                L.i(TAG) { "recovered crash report (${report.length}b), uploading" }
                uploadPending()
            }
        } catch (t: Throwable) {
            L.e(TAG, t) { "crash recovery failed" }
        }
    }

    private fun appInfo(context: Context): List<KvPair> {
        val pkg = context.packageManager.getPackageInfo(context.packageName, 0)
        // "name" 键被服务端 extract_app_summary 提取为列表页的 App 列（缺了显示 "—"）。
        return listOf(
            KvPair("name", context.packageName),
            KvPair("app_version", pkg.versionName ?: "?"),
            KvPair("app_version_code", pkg.longVersionCode.toString()),
            KvPair("os", "Android ${Build.VERSION.RELEASE} API${Build.VERSION.SDK_INT}"),
            KvPair("model", "${Build.MANUFACTURER} ${Build.MODEL}"),
        )
    }

    // ---- pending 队列（文件名带时间戳，字典序 = 时间序） ----

    private fun savePending(report: String) {
        val files = pendingDir.listFiles()?.sortedBy { it.name } ?: return
        val overflow = files.size - (MAX_PENDING - 1)
        if (overflow > 0) {
            files.take(overflow).forEach { it.delete() }
        }
        File(pendingDir, "crash-${System.currentTimeMillis()}.json").writeText(report)
    }

    private fun uploadPending() {
        val files = pendingDir.listFiles()?.sortedBy { it.name } ?: return
        // 一次启动只传一份：服务端 per-IP 限流 10s 间隔，连发必撞 429
        // 白打请求（2026-12-21 实测 200ms 间隔连吃 5 个 429）。剩余的
        // 留给下次启动自然传出。
        val f = files.firstOrNull() ?: return
        when (upload(f.readText())) {
            UploadResult.OK, UploadResult.REJECTED -> f.delete()
            UploadResult.RETRY -> {} // 保留，下次启动重试
        }
    }

    private enum class UploadResult { OK, REJECTED, RETRY }

    private fun upload(report: String): UploadResult {
        val body = try {
            // 服务端契约：{"payload": <报告JSON对象>}（报告本体是 JSON 字符串）
            JSONObject().put("payload", JSONObject(report)).toString()
                .toRequestBody("application/json".toMediaType())
        } catch (e: JSONException) {
            return UploadResult.REJECTED
        }
        return try {
            client.newCall(Request.Builder().url(endpoint).post(body).build())
                .execute().use { resp ->
                    when {
                        // Success path logs too — "silently worked" is
                        // indistinguishable from "never happened" when
                        // debugging from logcat alone.
                        resp.isSuccessful -> {
                            L.i(TAG) { "upload ok: ${resp.body?.string()}" }
                            UploadResult.OK
                        }
                        resp.code == 429 -> {
                            L.w(TAG) { "upload rate-limited (429), keep pending" }
                            UploadResult.RETRY
                        }
                        resp.code == 400 -> UploadResult.REJECTED
                        else -> {
                            L.w(TAG) { "upload unexpected code ${resp.code}, keep pending" }
                            UploadResult.RETRY
                        }
                    }
                }
        } catch (e: IOException) {
            L.e(TAG, e) { "upload network error, keep pending" }
            UploadResult.RETRY
        }
    }
}
