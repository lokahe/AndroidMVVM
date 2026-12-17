package com.lokahe.crash

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.kv_ffi.KvPair
import uniffi.kv_ffi.RustKv

/**
 * :crash 模块真机验证：绑定加载 + KV 往返 + 遗言链路 + Crash 门面。
 * （由 spike-rustkv 迁移而来；so/绑定随本模块 jniLibs 分发。）
 */
@RunWith(AndroidJUnit4::class)
class CrashModuleTest {

    private fun newKv(name: String): Pair<String, RustKv> {
        val dir = InstrumentationRegistry.getInstrumentation()
            .targetContext.filesDir.resolve("crash-test").absolutePath
        return dir to RustKv.open(dir, name)
    }

    @Test
    fun putGetRoundtrip() {
        val (_, kv) = newKv("m1")
        kv.use {
            assertTrue(kv.putStr("hello", "你好 rustkv"))
            assertEquals("你好 rustkv", kv.getString("hello"))
            kv.remove("hello")
            assertFalse(kv.contains("hello"))
            assertTrue(kv.putBytes("blob", byteArrayOf(1, 2, 3)))
            assertTrue(kv.getBytes("blob").contentEquals(byteArrayOf(1, 2, 3)))
        }
    }

    @Test
    fun crashReportInstallableButEmpty() {
        val (dir, kv) = newKv("m2")
        kv.use {
            assertTrue(kv.installCrashLastwords(dir, "m2", 0u))
            assertEquals(null, kv.takeCrashReport(dir, "m2", listOf(KvPair("ver", "0.1.0"))))
            assertFalse(kv.isDegraded())
        }
    }

    @Test
    fun appendLastwordsLandsInReport() {
        val (dir, kv) = newKv("m3")
        kv.use {
            kv.installCrashLastwords(dir, "m3", 0u)
            kv.putStr("payment_state", "submitting")
            kv.appendLastwords("HEARTBEAT pss=42mb")
            val report = kv.takeCrashReport(dir, "m3", listOf(KvPair("ver", "0.1.0")))
            assertTrue(report != null)
            assertTrue(report!!.contains("SET payment_state"))
            assertTrue(report.contains("HEARTBEAT pss=42mb"))
            assertEquals(null, kv.takeCrashReport(dir, "m3", emptyList()))
        }
    }

    @Test
    fun crashFacadeInitAndStore() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // 无崩溃历史 → 后台恢复为 no-op，无网络调用
        Crash.init(context, "https://api.lokahe.top/api/crash")
        Crash.store.putStr("facade_probe", "alive")
        assertEquals("alive", Crash.store.getString("facade_probe"))
        Thread.sleep(300) // 给后台 recoverAndFlush 一点时间，确认不炸
    }

    @Test
    fun rawTcpConnectToBackend() {
        // app uid 的裸 TCP 连通性探针（与 adb shell nc 对照）：
        // instrumentation 以 app 身份运行，能暴露 per-uid 网络封锁。
        // 对照组：baidu（公网正常站）→ 区分"全量封锁"vs"仅该服务器"。
        val baidu = java.net.Socket()
        baidu.connect(java.net.InetSocketAddress("www.baidu.com", 443), 8000)
        baidu.close()
        val backend = java.net.Socket()
        backend.connect(java.net.InetSocketAddress("45.76.71.93", 8443), 10000)
        backend.close()
    }
}
