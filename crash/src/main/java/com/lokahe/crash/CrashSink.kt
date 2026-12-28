package com.lokahe.crash

import com.lokahe.log.LogLevel
import com.lokahe.log.LogSink

/**
 * 日志 → rustkv 面包屑：宿主在 [com.lokahe.log.LogConfig.sinks] 注册后，
 * 达标的业务/网络日志自动进崩溃时间线（无需业务主动写 KV）。
 * Crash.init 之前调用安全跳过；单条截断防止挤占环形区。
 */
class CrashSink(override val minLevel: LogLevel = LogLevel.WARN) : LogSink {

    override fun log(level: LogLevel, tag: String, message: String, throwable: Throwable?) {
        val sb = StringBuilder(level.name).append('/').append(tag).append(": ").append(message)
        if (throwable != null) {
            sb.append(" (").append(throwable.javaClass.simpleName)
                .append(": ").append(throwable.message).append(')')
        }
        val line = sb.toString().replace('\n', ' ').take(MAX_LINE)
        Crash.appendBreadcrumb(line)
    }

    private companion object {
        const val MAX_LINE = 400
    }
}
