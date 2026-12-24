package com.lokahe.androidmvvm.devtools

import android.content.Context

/**
 * release 变体 no-op：开发者工具不参与 release 编译（代码/manifest 都在
 * src/debug）。AccountScreen 的入口仅在 BuildConfig.DEBUG 下显示，正常
 * 走不到这里；提供同签名 stub 纯粹为了让两套变体都编得过。
 */
fun startDevTools(context: Context) = Unit
