package com.lokahe.androidmvvm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.lokahe.crash.Crash
import com.lokahe.log.L

/**
 * 【仅 debug 构建】adb 触发主动 SIGSEGV，验证崩溃→遗言→重启恢复→上传全链路：
 *   adb shell am broadcast -n com.lokahe.androidmvvm/.DebugCrashReceiver
 * 进程必死（SIGSEGV），属预期。重启 app 后 Crash.init 自动恢复并上传报告。
 */
class DebugCrashReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        L.i("DebugCrash") { "raising SIGSEGV via rustkv debugCrash" }
        // 死前状态：KV 面包屑自动进崩溃时间线
        Crash.store.putStr("payment_state", "submitting")
        Crash.store.putStr("debug_marker", "e2e-crash-test")
        Crash.store.appendLastwords("DBG about to crash on purpose")
        Crash.store.debugCrash()
    }
}
