package com.lokahe.http

import okhttp3.Interceptor
import okhttp3.logging.HttpLoggingInterceptor

/**
 * Network-only configuration. Provided by the app module (e.g. baseUrl from BuildConfig);
 * contains no business logic.
 */
data class HttpConfig(
    val baseUrl: String,
    val connectTimeoutSeconds: Long = 30,
    val readTimeoutSeconds: Long = 30,
    val writeTimeoutSeconds: Long = 30,
    val loggingLevel: HttpLoggingInterceptor.Level = HttpLoggingInterceptor.Level.BODY,
    /** Headers added to every request by the backend module (e.g. X-Client-Platform). */
    val defaultHeaders: Map<String, String> = emptyMap(),
    /** Extra application interceptors supplied by the host (e.g. crash breadcrumbs). */
    val interceptors: List<Interceptor> = emptyList()
)