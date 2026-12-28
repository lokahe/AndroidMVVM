package com.lokahe.crash

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/**
 * OkHttp 请求轨迹 → 遗言面包屑（`HTTP <METHOD> <path> <code> <ms>ms`）。
 * 只记 method/路径/状态码/耗时，不记 query/header/body；开关关闭时透传。
 */
internal class CrashHttpBreadcrumbInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        if (!Crash.httpBreadcrumbsEnabled) return chain.proceed(chain.request())
        val request = chain.request()
        val label = "${request.method} ${request.url.encodedPath}"
        val startNs = System.nanoTime()
        return try {
            val response = chain.proceed(request)
            val ms = (System.nanoTime() - startNs) / 1_000_000
            Crash.appendBreadcrumb("HTTP $label ${response.code} ${ms}ms".take(MAX_LINE))
            response
        } catch (e: IOException) {
            val ms = (System.nanoTime() - startNs) / 1_000_000
            val status = if (chain.call().isCanceled()) "CANCELED" else "ERR(${e.javaClass.simpleName})"
            Crash.appendBreadcrumb("HTTP $label $status ${ms}ms".take(MAX_LINE))
            throw e
        }
    }

    private companion object {
        const val MAX_LINE = 200
    }
}
