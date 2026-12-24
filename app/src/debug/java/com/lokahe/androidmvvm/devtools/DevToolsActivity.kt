package com.lokahe.androidmvvm.devtools

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lokahe.androidmvvm.R
import com.lokahe.crash.Crash

/**
 * 开发者工具页（仅 debug 变体参与编译：代码与 manifest 都在 src/debug，
 * release 产物里物理不存在）。入口：Account 页 Debug 分区 → Developer tools。
 */
class DevToolsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val scheme = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (isSystemInDarkTheme()) dynamicDarkColorScheme(this)
                else dynamicLightColorScheme(this)
            } else {
                if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
            }
            MaterialTheme(colorScheme = scheme) {
                DevToolsScreen()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DevToolsScreen() {
    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.dev_tools)) }) }
    ) { padding ->
        Column(
            modifier = Modifier.padding(padding)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
        ) {
            Card(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        text = stringResource(R.string.crash_test),
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        modifier = Modifier.padding(top = 4.dp),
                        text = stringResource(R.string.crash_test_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(onClick = { triggerTestJavaCrash() }) {
                            Text(stringResource(R.string.crash_test_java))
                        }
                        Button(onClick = { triggerTestCrash() }) {
                            Text(stringResource(R.string.crash_test_native))
                        }
                        Button(onClick = { triggerTestAnr() }) {
                            Text(stringResource(R.string.crash_test_anr))
                        }
                    }
                }
            }
        }
    }
}

/**
 * Same flow as DebugCrashReceiver (adb): breadcrumb KV + lastwords line, then
 * a deliberate SIGSEGV. The process dies here by design; the recovered report
 * uploads on the next launch.
 */
private fun triggerTestCrash() {
    // Stamp each tap: rustkv reports carry no timestamp, so identical test
    // crashes produce the same fingerprint and the server dedups them away
    // (200, no new admin row). A unique marker makes every tap visible.
    val stamp = java.time.LocalTime.now().withNano(0)
    Crash.store.putStr("debug_marker", "ui-crash-test@$stamp")
    Crash.store.appendLastwords("UI crash test requested at $stamp")
    Crash.store.debugCrash()
}

/**
 * Java-crash variant: same breadcrumb stamping, then a real uncaught
 * exception. The Crash facade's UncaughtExceptionHandler writes the FATAL
 * stack (with this call site's file:line) into the ring before forwarding
 * to the system handler — this is the channel that surfaces full stacks in
 * admin, which the native path cannot (no unwind window inside a signal).
 */
private fun triggerTestJavaCrash() {
    val stamp = java.time.LocalTime.now().withNano(0)
    Crash.store.putStr("debug_marker", "ui-java-crash-test@$stamp")
    Crash.store.appendLastwords("UI Java crash test requested at $stamp")
    throw IllegalStateException("java crash test @ $stamp")
}

// 主线程睡 6s：watchdog 4s 命中实时上报，系统 5s 弹 ANR 框（点 Wait 恢复）
private fun triggerTestAnr() {
    val stamp = java.time.LocalTime.now().withNano(0)
    Crash.store.putStr("debug_marker", "ui-anr-test@$stamp")
    Crash.store.appendLastwords("UI ANR test requested at $stamp (main thread sleeps 6s)")
    Thread.sleep(6000)
}
