package com.lokahe.crash

import android.content.Context
import android.os.Build
import android.os.Process
import android.util.Log
import com.lokahe.log.L
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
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
    private lateinit var appContext: Context

    /** 业务状态 KV（init 之后可用；面包屑自动联动崩溃时间线）。 */
    val store: RustKv get() = kv

    private val io = Executors.newSingleThreadExecutor()
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    // 实时上报专用：崩溃/ANR 场景进程濒死或主线程堵死，不值得等满 25s——
    // 10s 内传不出去就落 pending，下次启动兜底。
    private val clientFast = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    /**
     * 安装遗言区 + 恢复上次崩溃报告。幂等（重复调用只警告不崩）。
     * 主线程同步开销 ≈ 两次 mmap open（毫秒级）；恢复与上报在后台线程。
     */
    fun init(context: Context, endpoint: String) {
        check(!this::kv.isInitialized) { "Crash.init called twice" }
        appContext = context.applicationContext
        this.endpoint = endpoint
        kvDir = File(context.filesDir, KV_SUBDIR).apply { mkdirs() }.absolutePath
        kv = RustKv.open(kvDir, KV_NAME)
        val installed = kv.installCrashLastwords(kvDir, KV_NAME, 0u)
        pendingDir = File(context.filesDir, "crash-pending").apply { mkdirs() }
        installJavaCrashHandler()
        L.i(TAG) { "rustkv lastwords installed=$installed degraded=${kv.isDegraded()}" }
        io.execute { recoverAndFlush() }
    }

    /** 启动主线程 ANR watchdog（4s 心跳抢在系统 5s 判定前实时上报）。幂等。 */
    fun startAnrWatchdog() = AnrWatchdog.start()

    /**
     * Java 未捕获异常走这里：完整堆栈写进遗言（FATAL 前缀 → 服务端
     * crash_event 段），弥补 native SIGSEGV 路径只能带寄存器现场的缺口。
     * 截断 4KB 保护环形区；随后转发系统默认 handler 保持 FATAL EXCEPTION
     * logcat / tombstone 原有行为。
     */
    private fun installJavaCrashHandler() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            writeFatalAndReport(t, e)
            prev?.uncaughtException(t, e)
        }
    }

    /** FATAL 栈进遗言 + 实时上报（趁进程还活着传出；失败落 pending 兜底）。 */
    private fun writeFatalAndReport(t: Thread, e: Throwable) {
        runCatching {
            Crash.store.appendLastwords("FATAL ${t.name}\n${Log.getStackTraceString(e)}".take(4000))
        }
        runCatching { realtimeReport() }
    }

    /**
     * 【仅 debug 测试】Java 崩溃实时上报（不杀进程）：FATAL + 实时上报与
     * 真实 uncaught handler 同码。系统对"进程意外死亡"的拉起不看 crash
     * 通知——死亡瞬间屏幕上还有可恢复的任务就一律重启，所以调用方必须先
     * finishAffinity 摘掉任务再杀进程（延迟），杀进程交给 [debugSelfKill]。
     */
    fun debugJavaCrashReport(e: Throwable) {
        writeFatalAndReport(Thread.currentThread(), e)
    }

    /**
     * 【仅 debug 测试】无通知自杀：不走系统 handler → 不弹"已停止"框。
     * 必须在任务移除（finishAffinity 完成后）调用，否则会因可见任务被拉起。
     */
    fun debugSelfKill() {
        Process.killProcess(Process.myPid())
        System.exit(10)
    }

    /** 拼当前遗言（含刚写入的 FATAL）→ 落 pending → 立即上传，成功即删文件。 */
    private fun realtimeReport() {
        val report = kv.takeCrashReport(kvDir, KV_NAME, appInfo()) ?: return
        val f = savePending(report)
        when (upload(report, fast = true)) {
            UploadResult.OK, UploadResult.REJECTED -> f.delete()
            UploadResult.RETRY -> {}
        }
    }

    private fun recoverAndFlush() {
        try {
            uploadPending()
            val report = kv.takeCrashReport(kvDir, KV_NAME, appInfo())
            if (report != null) {
                savePending(report)
                L.i(TAG) { "recovered crash report (${report.length}b), uploading" }
                uploadPending()
            }
        } catch (t: Throwable) {
            L.e(TAG, t) { "crash recovery failed" }
        }
    }

    private fun appInfo(): List<KvPair> {
        val pkg = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        // "name" 键被服务端 extract_app_summary 提取为列表页的 App 列（缺了显示 "—"）。
        return listOf(
            KvPair("name", appContext.packageName),
            KvPair("app_version", pkg.versionName ?: "?"),
            KvPair("app_version_code", pkg.longVersionCode.toString()),
            KvPair("os", "Android ${Build.VERSION.RELEASE} API${Build.VERSION.SDK_INT}"),
            KvPair("model", "${Build.MANUFACTURER} ${Build.MODEL}"),
        )
    }

    // ---- pending 队列（文件名带时间戳，字典序 = 时间序） ----

    private fun savePending(report: String): File {
        val files = pendingDir.listFiles()?.sortedBy { it.name } ?: emptyList()
        val overflow = files.size - (MAX_PENDING - 1)
        if (overflow > 0) {
            files.take(overflow).forEach { it.delete() }
        }
        return File(pendingDir, "crash-${System.currentTimeMillis()}.json").apply { writeText(report) }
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

    private fun upload(report: String, fast: Boolean = false): UploadResult {
        val body = try {
            // 服务端契约：{"payload": <报告JSON对象>}（报告本体是 JSON 字符串）
            JSONObject().put("payload", JSONObject(report)).toString()
                .toRequestBody("application/json".toMediaType())
        } catch (e: JSONException) {
            return UploadResult.REJECTED
        }
        return try {
            (if (fast) clientFast else client).newCall(Request.Builder().url(endpoint).post(body).build())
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

    // ---- ANR watchdog（实时上报第二路：进程不死的"崩溃"） ----

    /** 遗言只读快照（不清空、不过崩溃门槛）：ANR 报告的面包屑时间线。 */
    internal fun timelineSnapshot(): List<String> =
        runCatching { kv.lastwordsSnapshot(kvDir, KV_NAME) ?: emptyList() }
            .getOrDefault(emptyList())

    /** watchdog 触发入口：组装报告 → 落 pending → 实时上传（短超时）。 */
    internal fun uploadAnrReport(eventText: String) {
        runCatching {
            val timeline = timelineSnapshot()
            val report = buildAnrReport(eventText, timeline).toString()
            val f = savePending(report)
            when (upload(report, fast = true)) {
                UploadResult.OK, UploadResult.REJECTED -> f.delete()
                UploadResult.RETRY -> {}
            }
            L.i(TAG) { "anr report uploaded (timeline=${timeline.size})" }
        }.onFailure { L.e(TAG, it) { "anr report failed" } }
    }

    /** ANR 报告：crash_event = 触发现场（栈/主循环消息），timeline = 遗言快照。
     *  服务端契约只要求 crash_event 非空；final_state 无原生快照通道，暂缺。 */
    private fun buildAnrReport(eventText: String, timeline: List<String>): JSONObject {
        val payload = JSONObject()
        payload.put(
            "crash_event",
            JSONArray().put(JSONObject().put("seq", 0).put("text", eventText))
        )
        payload.put(
            "timeline",
            JSONArray().apply {
                timeline.forEachIndexed { i, t -> put(JSONObject().put("seq", i).put("text", t)) }
            }
        )
        payload.put(
            "app",
            JSONArray().apply {
                appInfo().forEach { p -> put(JSONObject().put("key", p.key).put("value", p.value)) }
            }
        )
        return payload
    }
}
