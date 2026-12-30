package com.lokahe.http.di

import com.lokahe.http.HttpConfig
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

/**
 * Provides the generic HTTP stack (OkHttp + Retrofit).
 * The app module supplies its own [HttpConfig] (e.g. baseUrl from BuildConfig).
 */
@Module
@InstallIn(SingletonComponent::class)
object HttpModule {

    @Provides
    @Singleton
    fun provideLoggingInterceptor(config: HttpConfig): HttpLoggingInterceptor {
        return HttpLoggingInterceptor().apply {
            level = config.loggingLevel
        }
    }

    @Provides
    @Singleton
    fun provideOkHttpClient(
        loggingInterceptor: HttpLoggingInterceptor,
        config: HttpConfig
    ): OkHttpClient {
        // SSE 等流式响应不能过 BODY 级日志：HttpLoggingInterceptor 会等流 EOF 才放行，
        // 无限流被永久卡住（onOpen/onEvent 全部收不到）。流式请求直接透传。
        val loggingGuard = Interceptor { chain ->
            if (chain.request().header("Accept") == "text/event-stream") {
                chain.proceed(chain.request())
            } else {
                loggingInterceptor.intercept(chain)
            }
        }
        val builder = OkHttpClient.Builder()
            .addInterceptor(loggingGuard)
            .connectTimeout(config.connectTimeoutSeconds, TimeUnit.SECONDS)
            .readTimeout(config.readTimeoutSeconds, TimeUnit.SECONDS)
            .writeTimeout(config.writeTimeoutSeconds, TimeUnit.SECONDS)
        config.interceptors.forEach { builder.addInterceptor(it) }
        if (config.defaultHeaders.isNotEmpty()) {
            builder.addInterceptor { chain ->
                val request = chain.request().newBuilder().apply {
                    config.defaultHeaders.forEach { (name, value) -> header(name, value) }
                }.build()
                chain.proceed(request)
            }
        }
        return builder.build()
    }

    @Provides
    @Singleton
    fun provideRetrofit(config: HttpConfig, okHttpClient: OkHttpClient): Retrofit {
        // Fail fast with an actionable message instead of Retrofit's cryptic
        // "baseUrl must end in /" / empty-URL IllegalArgumentException (issue #3).
        require(config.baseUrl.isNotBlank()) {
            "HttpConfig.baseUrl is blank - set SPB_URL in local.properties or the SPB_URL " +
                    "environment variable (see issue #3)."
        }
        return Retrofit.Builder()
            .baseUrl(config.baseUrl)
            .client(okHttpClient)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
    }
}