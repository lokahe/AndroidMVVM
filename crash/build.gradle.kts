plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.lokahe.crash"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // R8 混淆必需：JNA 反射访问 + UniFFI 生成代码，随库下发给宿主 app
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
    }
}

dependencies {
    // UniFFI Kotlin 绑定走 JNA（非 JNI），@aar 是 Android 适配版
    implementation("net.java.dev.jna:jna:5.17.0@aar")

    // 统一日志门面（本模块零 Hilt 依赖，Crash.init 手动接线）
    implementation(project(":log"))

    // 上报走平台网络栈（OkHttp 与宿主 app 同版本目录）
    implementation(libs.okhttp)

    // 调试构建 HTTP 报文日志（与 :http 同款拦截器）
    implementation(libs.logging.interceptor)

    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation("androidx.test:runner:1.6.2")
}
