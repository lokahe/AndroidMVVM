package com.lokahe.crash

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Printer
import com.lokahe.log.L
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 主线程 ANR watchdog：4s 心跳 < 系统 input 超时 5s，抢在系统判定前
 * 抓住"主线程疑似冻结"现场并实时上报（触发时进程还活着，无 race）。
 *
 * - 探针：后台线程每 4s 向主线程 post 一个计数任务，睡满后对比——
 *   计数没到 = 主线程整整 4s 没处理任何消息；
 * - 每进程生命周期最多报一份：4s 就命中的严重卡顿（系统未必判 ANR）
 *   也值得留一份现场，但不能不限流刷屏；
 * - 上报内容走 crash_event 单条（与 Java 崩溃 FATAL 前缀同款约定）：
 *   触发原因 + 主线程栈 + 全线程栈 + 主线程最近消息（Printer 环形缓存）；
 * - 冷启动 5s 宽限；后台整进程冻结（cached freezer）时探针同样冻结，
 *   不会误报"被冻住的主线程"。
 */
internal object AnrWatchdog {
    private const val TAG = "AnrWatchdog"
    private const val INTERVAL_MS = 4000L
    private const val GRACE_MS = 5000L
    private const val MAX_EVENT_TEXT = 64 * 1024
    private const val MAX_LOOP_LINES = 20

    private val started = AtomicBoolean(false)
    private val reported = AtomicBoolean(false)
    private val tick = AtomicLong()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val loopLines = ArrayDeque<String>()

    fun start() {
        if (!started.compareAndSet(false, true)) return
        Looper.getMainLooper().setMessageLogging(Printer { line ->
            if (line != null) {
                synchronized(loopLines) {
                    loopLines.addLast(line)
                    while (loopLines.size > MAX_LOOP_LINES) loopLines.removeFirst()
                }
            }
        })
        Thread({
            SystemClock.sleep(GRACE_MS)
            while (true) {
                val expected = tick.get() + 1
                mainHandler.post { tick.set(expected) }
                SystemClock.sleep(INTERVAL_MS)
                if (tick.get() != expected) onTrip()
            }
        }, "anr-watchdog").apply { isDaemon = true }.start()
        L.i(TAG) { "watchdog started (interval=${INTERVAL_MS}ms grace=${GRACE_MS}ms)" }
    }

    private fun onTrip() {
        if (!reported.compareAndSet(false, true)) return
        L.w(TAG) { "main thread unresponsive >= ${INTERVAL_MS}ms, reporting" }
        Crash.uploadAnrReport(buildEventText())
    }

    private fun buildEventText(): String {
        val sb = StringBuilder("ANR-WATCHDOG main thread unresponsive >= ")
            .append(INTERVAL_MS).append("ms\n")
        val all = Thread.getAllStackTraces()
        val main = all.entries.firstOrNull { it.key.name == "main" }
        if (main != null) {
            sb.append("\n=== MAIN STACK ===\n").append(formatStack(main.key, main.value))
        }
        sb.append("\n=== ALL THREADS (").append(all.size).append(") ===\n")
        all.entries.asSequence()
            .filter { it.key.name != "main" }
            .sortedBy { it.key.name }
            .forEach { (t, frames) -> sb.append(formatStack(t, frames)).append('\n') }
        sb.append("\n=== MAIN LOOP RECENT ===\n")
        synchronized(loopLines) { loopLines.forEach { sb.append(it).append('\n') } }
        return sb.toString().take(MAX_EVENT_TEXT)
    }

    private fun formatStack(t: Thread, frames: Array<StackTraceElement>): String = buildString {
        append(t.name).append(" state=").append(t.state).append('\n')
        frames.forEach { el -> append("    at ").append(el).append('\n') }
    }
}
