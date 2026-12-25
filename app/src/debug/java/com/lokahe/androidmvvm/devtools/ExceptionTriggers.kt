package com.lokahe.androidmvvm.devtools

import android.os.Handler
import android.os.Looper
import android.os.Process
import android.system.OsConstants

/**
 * 异常/ANR 触发测试工具（仅 debug 源集，零模块依赖）。
 * 每个方法都触发真实异常/信号，走线上一致的未捕获异常 / ANR 上报链路。
 */
object ExceptionTriggers {

    /** NullPointerException。 */
    fun npe(): Int = (null as String?)!!.length

    /** OutOfMemoryError（一次性申请约 8GB 数组）。 */
    fun oom(): IntArray = IntArray(Int.MAX_VALUE)

    /** ArithmeticException（除零）。 */
    fun divideByZero(): Int = 1 / 0

    /** StackOverflowError（无限递归）。 */
    fun stackOverflow(): Int = stackOverflow()

    /** ClassCastException。 */
    fun classCast(): String = listOf<Any>(1)[0] as String

    /** ArrayIndexOutOfBoundsException。 */
    fun indexOutOfBounds(): Int = intArrayOf(1, 2, 3)[3]

    /** NumberFormatException。 */
    fun numberFormat(): Int = "not-a-number".toInt()

    /** IllegalStateException。 */
    fun illegalState(): Nothing = throw IllegalStateException("test illegal state")

    /** IllegalArgumentException。 */
    fun illegalArgument(): Nothing = throw IllegalArgumentException("test illegal argument")

    /**
     * 主线程卡死 [durationMs]（默认 15s）：触发系统 input ANR 与 watchdog 上报。
     * 非主线程调用时自动 post 到主线程执行。
     */
    fun anr(durationMs: Long = 15_000L) {
        val block = Runnable { Thread.sleep(durationMs) }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block.run()
        } else {
            Handler(Looper.getMainLooper()).post(block)
        }
    }

    /** 主线程真实未捕获异常。 */
    fun javaCrash(): Nothing = throw IllegalStateException("java crash test")

    /**
     * 向本进程投递真实 SIGSEGV（进程必死）：已安装的崩溃信号处理器
     * （如 rustkv 遗言区）按正常崩溃链路写入遗言并上报。
     */
    fun nativeCrash() {
        Process.sendSignal(Process.myPid(), OsConstants.SIGSEGV)
    }
}
