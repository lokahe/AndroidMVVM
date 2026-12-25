package com.lokahe.crash

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Printer
import com.lokahe.log.L
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 主线程 ANR watchdog：在系统 input 超时（5s）之前抓住主线程冻结现场并
 * 实时上报（触发时进程还活着；ColorOS 实测 ANR 判定后 ~0.5s 即强杀进程）。
 *
 * - 探针：后台线程每 [POLL_MS] 向主线程 post 一个刷新时刻的任务，主线程
 *   每跑一次就更新 [lastAckUptime]；持续 [UNRESPONSIVE_MS] 没刷新 = 主线程
 *   卡死。旧版"4s 间隔 + 睡完比对"最坏 2×4s 才命中，慢于系统 5s ANR
 *   判定/强杀，导致 ANR 报告从未传出；
 * - 每进程生命周期最多报一份：3s 就命中的严重卡顿（系统未必判 ANR）
 *   也值得留一份现场，但不能不限流刷屏；
 * - 上报内容走 crash_event 单条（与 Java 崩溃 FATAL 前缀同款约定）：
 *   触发原因 + 主线程栈 + 全线程栈 + 主线程最近消息（Printer 环形缓存）；
 * - 冷启动 5s 宽限；后台整进程冻结（cached freezer）时探针同样冻结，
 *   不会误报"被冻住的主线程"。
 */
internal object AnrWatchdog {
    private const val TAG = "AnrWatchdog"
    private const val POLL_MS = 500L
    private const val UNRESPONSIVE_MS = 3000L
    private const val GRACE_MS = 5000L
    private const val MAX_EVENT_TEXT = 64 * 1024
    private const val MAX_LOOP_LINES = 20

    private val started = AtomicBoolean(false)
    private val reported = AtomicBoolean(false)
    private val lastAckUptime = AtomicLong(0)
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
            lastAckUptime.set(SystemClock.uptimeMillis())
            while (true) {
                if (!reported.get()) {
                    mainHandler.post { lastAckUptime.set(SystemClock.uptimeMillis()) }
                }
                SystemClock.sleep(POLL_MS)
                if (!reported.get() &&
                    SystemClock.uptimeMillis() - lastAckUptime.get() >= UNRESPONSIVE_MS
                ) {
                    onTrip()
                }
            }
        }, "anr-watchdog").apply { isDaemon = true }.start()
        L.i(TAG) {
            "watchdog started (poll=${POLL_MS}ms unresponsive=${UNRESPONSIVE_MS}ms grace=${GRACE_MS}ms)"
        }
    }

    private fun onTrip() {
        if (!reported.compareAndSet(false, true)) return
        L.w(TAG) { "main thread unresponsive >= ${UNRESPONSIVE_MS}ms, reporting" }
        Crash.uploadAnrReport(buildEventText())
    }

    private fun buildEventText(): String {
        val sb = StringBuilder("ANR-WATCHDOG main thread unresponsive >= ")
            .append(UNRESPONSIVE_MS).append("ms\n")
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
