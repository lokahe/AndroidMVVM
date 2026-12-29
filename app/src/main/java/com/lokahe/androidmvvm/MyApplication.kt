package com.lokahe.androidmvvm

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.lokahe.backend.rovortex.RemoteConfigRepository
import com.lokahe.log.L
import com.lokahe.log.LogConfig
import com.lokahe.log.LogLevel
import com.lokahe.log.LogcatSink
import com.lokahe.crash.Crash
import com.lokahe.crash.CrashSink
import dagger.hilt.android.HiltAndroidApp
import jakarta.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import android.os.Build.VERSION.SDK_INT as API
import android.os.Build.VERSION_CODES as APIS

@HiltAndroidApp
class MyApplication : Application() {
    val TAG = "MyApplication"

    @Inject
    lateinit var remoteConfig: RemoteConfigRepository

    companion object {
        val liveActivities = mutableSetOf<WeakReference<Activity>>()


        // 1. CHANGE: Use lateinit var, do NOT instantiate it here.
        lateinit var application: MyApplication
            private set // Optional: Prevent external classes from overwriting it

        @JvmStatic
        fun <T : Activity> findActivity(clazz: Class<T>): T? {
            val iterator = liveActivities.iterator()
            while (iterator.hasNext()) {
                val activity = iterator.next().get()
                if (activity == null) {
                    iterator.remove() // Clean up dead references
                } else if (clazz.isInstance(activity)) {
                    return clazz.cast(activity)
                }
            }
            return null
        }
    }

    override fun onCreate() {
        super.onCreate()

        // 2. ASSIGN: Capture the valid context here
        application = this

        // Init unified logging (:log): DEBUG in debug builds, WARN+ in release
        L.init(
            LogConfig(
                minLevel = if (BuildConfig.DEBUG) LogLevel.DEBUG else LogLevel.WARN,
                sinks = listOf(LogcatSink(), CrashSink())
            )
        )

        // Init rustkv crash last-words (:crash): install before anything else
        // can crash; recovery + upload happen on a background thread.
        Crash.init(
            this,
            endpoint = BuildConfig.ROVORTEX_URL.trimEnd('/') + "/api/crash"
        )
        // ANR watchdog：主线程 4s 无响应即实时上报（进程不死场景）
        Crash.startAnrWatchdog()

        // 远程配置：前后台 SSE 订阅 + 兜底拉取；示例消费参数 app.log_level 热更新日志级别
        remoteConfig.start()
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            remoteConfig.state.collect { snapshot ->
                val key = "app.log_level"
                snapshot.values[key]?.let { raw ->
                    parseLogLevel(raw)?.let { level ->
                        L.setLevel(level)
                        L.i(TAG) { "$key=$raw (r${snapshot.revision})" }
                    }
                }
            }
        }

        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                liveActivities.add(WeakReference(activity))
                L.d(TAG) {
                    "onActivityCreated: ${activity.javaClass.simpleName} - ${liveActivities.forEach { it.get() }} "
                }
            }

            override fun onActivityDestroyed(activity: Activity) {
                // Remove the WeakReference pointing to the destroyed activity
                if (API >= APIS.N) {
                    liveActivities.removeIf { it.get() == activity || it.get() == null }
                } else {
                    val iterator = liveActivities.iterator()
                    while (iterator.hasNext()) {
                        val ref = iterator.next()
                        val act = ref.get()
                        if (act == null || act == activity) {
                            iterator.remove()
                        }
                    }
                }
                L.d(TAG) {
                    "onActivityDestroyed: ${activity.javaClass.simpleName} -  ${liveActivities.forEach { it.get() }} "
                }
            }

            // Optional: implement other lifecycle methods if needed
            override fun onActivityStarted(activity: Activity) {
                L.d(TAG) {
                    "onActivityStarted: ${activity.javaClass.simpleName}" +
                            if (activity is AppCompatActivity) "${activity.lifecycle.currentState}" else ""
                }
            }

            override fun onActivityResumed(activity: Activity) {
                L.d(TAG) {
                    "onActivityResumed: ${activity.javaClass.simpleName}" +
                            if (activity is AppCompatActivity) "${activity.lifecycle.currentState}" else ""
                }
            }

            override fun onActivityPaused(activity: Activity) {
                L.d(TAG) {
                    "onActivityPaused: ${activity.javaClass.simpleName}" +
                            if (activity is AppCompatActivity) "${activity.lifecycle.currentState}" else ""
                }
            }

            override fun onActivityStopped(activity: Activity) {
                L.d(TAG) {
                    "onActivityStopped: ${activity.javaClass.simpleName}" +
                            if (activity is AppCompatActivity) "${activity.lifecycle.currentState}" else ""
                }
            }

            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {
                L.d(TAG) {
                    "onActivitySaveInstanceState: ${activity.javaClass.simpleName}" +
                            if (activity is AppCompatActivity) "${activity.lifecycle.currentState}" else ""
                }
            }
        })
    }

    private fun parseLogLevel(raw: String): LogLevel? = when (raw.uppercase().trim()) {
        "VERBOSE" -> LogLevel.VERBOSE
        "DEBUG" -> LogLevel.DEBUG
        "INFO" -> LogLevel.INFO
        "WARN" -> LogLevel.WARN
        "ERROR" -> LogLevel.ERROR
        else -> null
    }
}