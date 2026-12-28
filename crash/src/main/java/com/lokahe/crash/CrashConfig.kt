package com.lokahe.crash

/**
 * 自动面包屑开关（在 [Crash.init] 传入）。
 *
 * @param activityBreadcrumbs 记录 Activity 生命周期轨迹（`ACT <event> <name>`）
 * @param httpBreadcrumbs 记录 OkHttp 请求轨迹（`HTTP <METHOD> <path> <code> <ms>ms`）
 */
data class CrashConfig(
    val activityBreadcrumbs: Boolean = false,
    val httpBreadcrumbs: Boolean = false,
)
