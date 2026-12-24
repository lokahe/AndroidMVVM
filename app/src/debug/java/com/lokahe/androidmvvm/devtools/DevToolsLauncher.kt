package com.lokahe.androidmvvm.devtools

import android.content.Context
import android.content.Intent

/** debug 变体：真正启动开发者工具页。 */
fun startDevTools(context: Context) {
    context.startActivity(Intent(context, DevToolsActivity::class.java))
}
