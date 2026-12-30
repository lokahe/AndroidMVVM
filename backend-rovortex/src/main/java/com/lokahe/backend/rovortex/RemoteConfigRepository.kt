package com.lokahe.backend.rovortex

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.google.gson.Gson
import com.lokahe.log.L
import dagger.hilt.android.qualifiers.ApplicationContext
import jakarta.inject.Inject
import jakarta.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** 独立 DataStore 文件（:store 的 PreferencesRepository 是类型化 API，不复用）。 */
private val Context.remoteConfigStore: DataStore<Preferences> by preferencesDataStore(
    name = "rovortex_remote_config"
)

/**
 * 远程配置（GET /api/config + SSE /api/config/stream）。
 *
 * 推拉分离：SSE 只推 revision（`event: config`，数据 `{"revision":N}`），
 * 收到后回拉 GET —— 拉取是事实来源，推送只是加速器；onStart 时无条件
 * GET 一次兜底（SSE 断线/漏事件也能收敛）。
 *
 * 前台绑定：ProcessLifecycleOwner onStart 连接+拉取，onStop 断开 ——
 * 后台不占用服务端每 IP SSE 配额（网关有并发上限，超限 429）。
 * 重连退避 1s→30s，onOpen 复位；sseWanted=false（后台）时 cancel 触发的
 * onFailure 不会引起后台重连。
 */
@Singleton
class RemoteConfigRepository @Inject constructor(
    private val apiService: ApiService,
    baseClient: OkHttpClient,
    @ApplicationContext private val context: Context,
) {

    /** 当前快照。fromCache=true 表示尚未在线刷新（离线启动/304 未变）。 */
    data class Snapshot(
        val revision: Long = 0,
        val values: Map<String, String> = emptyMap(),
        val fromCache: Boolean = true,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(Snapshot())
    val state: StateFlow<Snapshot> = _state.asStateFlow()

    private val gson = Gson()
    private val started = AtomicBoolean(false)
    private val sseMutex = Mutex()
    private var eventSource: EventSource? = null

    @Volatile
    private var sseWanted = false

    @Volatile
    private var sseConnected = false

    @Volatile
    private var reconnectDelayMs = INITIAL_BACKOFF_MS

    /** 共享连接池派生的长连客户端：SSE 需要读超时=0（服务端 15s 心跳不能触发断线）。 */
    private val sseClient: OkHttpClient by lazy {
        baseClient.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).build()
    }
    private val sseFactory by lazy { EventSources.createFactory(sseClient) }

    private var etag: String? = null

    /** Application.onCreate 调一次：装缓存 → 首拉 → 绑定前后台。 */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            loadCache()
            refresh()
        }
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                scope.launch {
                    refresh()
                    sseWanted = true
                    connectSse()
                }
            }

            override fun onStop(owner: LifecycleOwner) {
                sseWanted = false
                scope.launch { disconnectSse() }
            }
        })
    }

    /** 手动拉取（DevTools 测试项）；与 onStart 共用，304 无副作用。 */
    suspend fun refresh() {
        try {
            val res = apiService.remoteConfig(PLATFORM, etag)
            when {
                res.code() == 304 ->
                    L.d(TAG) { "remote config unchanged (304), r${_state.value.revision}" }
                res.isSuccessful -> {
                    val body = res.body() ?: run {
                        L.w(TAG) { "remote config 200 with empty body" }
                        return
                    }
                    etag = res.headers()["ETag"] ?: etag
                    persist(body.revision, body.values)
                    _state.value = Snapshot(body.revision, body.values, fromCache = false)
                    reconnectDelayMs = INITIAL_BACKOFF_MS
                    L.i(TAG) { "remote config r${body.revision}, ${body.values.size} entries" }
                }
                else -> L.w(TAG) { "remote config fetch HTTP ${res.code()}" }
            }
        } catch (e: Exception) {
            // 离线等场景：缓存快照原样保留，等待 SSE/下次前台重试
            L.w(TAG, e) { "remote config fetch failed, keeping cached r${_state.value.revision}" }
        }
    }

    // ---- 类型化取值（读内存快照，无 IO）----

    fun string(key: String, default: String): String = _state.value.values[key] ?: default
    fun bool(key: String, default: Boolean): Boolean = when (_state.value.values[key]) {
        "true" -> true
        "false" -> false
        else -> default
    }
    fun int(key: String, default: Int): Int = _state.value.values[key]?.toIntOrNull() ?: default

    // ---- SSE ----

    private suspend fun connectSse() {
        if (!sseWanted) return
        sseMutex.withLock {
            if (sseConnected) return
            sseConnected = true
            val request = Request.Builder()
                .url("${Api.BASE_URL}api/config/stream?since=${_state.value.revision}")
                // :http 的日志守卫按此头跳过 BODY 级日志（否则无限流被卡死）
                .header("Accept", "text/event-stream")
                .build()
            eventSource = sseFactory.newEventSource(request, listener)
        }
    }

    private suspend fun disconnectSse() {
        sseMutex.withLock {
            sseConnected = false
            eventSource?.cancel()
            eventSource = null
        }
    }

    private suspend fun scheduleReconnect(reason: String) {
        sseMutex.withLock {
            sseConnected = false
            eventSource = null
        }
        if (!sseWanted) return // 后台期间断流不重连（cancel 也走 onFailure 路径）
        val delayMs = reconnectDelayMs
        reconnectDelayMs = (reconnectDelayMs * 2).coerceAtMost(MAX_BACKOFF_MS)
        L.w(TAG) { "sse $reason, reconnect in ${delayMs}ms" }
        delay(delayMs)
        connectSse()
    }

    private val listener = object : EventSourceListener() {
        override fun onOpen(eventSource: EventSource, response: okhttp3.Response) {
            reconnectDelayMs = INITIAL_BACKOFF_MS
            L.d(TAG) { "sse open" }
        }

        override fun onEvent(
            eventSource: EventSource,
            id: String?,
            type: String?,
            data: String,
        ) {
            if (type != "config") return
            // Gson 2.8.5 无 JsonParser.parseString；手动取 revision 字段
            val revision = runCatching {
                (gson.fromJson<Map<String, Any?>>(data, Map::class.java)["revision"] as? Number)?.toLong()
            }.getOrNull()
            if (revision != null) scope.launch { refresh() }
        }

        override fun onClosed(eventSource: EventSource) {
            scope.launch { scheduleReconnect("closed") }
        }

        override fun onFailure(eventSource: EventSource, t: Throwable?, response: okhttp3.Response?) {
            scope.launch { scheduleReconnect("failure http=${response?.code}") }
        }
    }

    // ---- 缓存（离线兜底：启动即有上次快照可用）----

    private suspend fun loadCache() {
        val prefs = context.remoteConfigStore.data.first()
        val revision = prefs[KEY_REVISION] ?: return
        val valuesJson = prefs[KEY_VALUES] ?: return
        val values = runCatching {
            @Suppress("UNCHECKED_CAST")
            gson.fromJson<HashMap<String, String>>(valuesJson, HashMap::class.java)
        }.getOrNull().orEmpty()
        etag = prefs[KEY_ETAG]
        _state.value = Snapshot(revision, values, fromCache = true)
        L.d(TAG) { "loaded cached remote config r$revision (${values.size} entries)" }
    }

    private suspend fun persist(revision: Long, values: Map<String, String>) {
        context.remoteConfigStore.edit { prefs ->
            prefs[KEY_REVISION] = revision
            prefs[KEY_VALUES] = gson.toJson(values)
            etag?.let { prefs[KEY_ETAG] = it }
        }
    }

    companion object {
        private const val TAG = "RemoteConfig"
        private const val PLATFORM = "android"
        private const val INITIAL_BACKOFF_MS = 1_000L
        private const val MAX_BACKOFF_MS = 30_000L
        private val KEY_REVISION = longPreferencesKey("revision")
        private val KEY_VALUES = stringPreferencesKey("values_json")
        private val KEY_ETAG = stringPreferencesKey("etag")
    }
}
