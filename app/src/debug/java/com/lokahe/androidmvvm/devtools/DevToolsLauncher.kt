package com.lokahe.androidmvvm.devtools

import android.content.Context
import android.content.Intent

/** debug 变体：真正启动开发者工具页。 */
fun startDevTools(context: Context) {
    // 独立任务且清掉原任务栈：崩溃/被 ANR 强杀后没有下层 MainActivity 可
    // 恢复，系统不会自动拉起进程（否则会立刻回到主页，像“崩溃后马上重启”）。
    context.startActivity(
        Intent(context, DevToolsActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK,
        ),
    )
}
