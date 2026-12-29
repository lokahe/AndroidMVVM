package com.lokahe.androidmvvm.devtools

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.lokahe.androidmvvm.R
import com.lokahe.androidmvvm.ui.activites.MainActivity
import com.lokahe.backend.rovortex.RemoteConfigRepository
import dagger.hilt.android.AndroidEntryPoint
import jakarta.inject.Inject
import kotlinx.coroutines.launch

/**
 * 开发者工具页（仅 debug 变体参与编译：代码与 manifest 都在 src/debug，
 * release 产物里物理不存在）。入口：Account 页 Debug 分区 → Developer tools。
 */
@AndroidEntryPoint
class DevToolsActivity : ComponentActivity() {
    @Inject
    lateinit var remoteConfig: RemoteConfigRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 以独立空任务栈启动（见 startDevTools），正常返回时手动切回 MainActivity。
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                startActivity(Intent(this@DevToolsActivity, MainActivity::class.java))
                finish()
            }
        })
        setContent {
            val scheme = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (isSystemInDarkTheme()) dynamicDarkColorScheme(this)
                else dynamicLightColorScheme(this)
            } else {
                if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
            }
            MaterialTheme(colorScheme = scheme) {
                DevToolsScreen(remoteConfig)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DevToolsScreen(remoteConfig: RemoteConfigRepository) {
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
                        Button(
                            modifier = Modifier.weight(1f),
                            onClick = { ExceptionTriggers.javaCrash() }
                        ) {
                            Text(stringResource(R.string.crash_test_java), maxLines = 1)
                        }
                        Button(
                            modifier = Modifier.weight(1f),
                            onClick = { ExceptionTriggers.nativeCrash() }
                        ) {
                            Text(stringResource(R.string.crash_test_native), maxLines = 1)
                        }
                        Button(
                            modifier = Modifier.weight(1f),
                            onClick = { ExceptionTriggers.anr() }
                        ) {
                            Text(stringResource(R.string.crash_test_anr), maxLines = 1)
                        }
                    }
                }
            }
            RemoteConfigCard(remoteConfig)
        }
    }
}

@Composable
private fun RemoteConfigCard(remoteConfig: RemoteConfigRepository) {
    val snapshot by remoteConfig.state.collectAsState()
    val scope = rememberCoroutineScope()
    Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.remote_config_test),
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                modifier = Modifier.padding(top = 4.dp),
                text = stringResource(R.string.remote_config_test_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                modifier = Modifier.padding(top = 8.dp),
                text = "revision ${snapshot.revision}" + if (snapshot.fromCache) " (cached)" else "",
                style = MaterialTheme.typography.labelLarge
            )
            if (snapshot.values.isEmpty()) {
                Text(
                    modifier = Modifier.padding(top = 4.dp),
                    text = stringResource(R.string.remote_config_none),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                snapshot.values.toSortedMap().forEach { (key, value) ->
                    Text(
                        modifier = Modifier.padding(top = 2.dp),
                        text = "$key = $value",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
            Button(
                modifier = Modifier.padding(top = 8.dp),
                onClick = { scope.launch { remoteConfig.refresh() } }
            ) {
                Text(stringResource(R.string.remote_config_fetch), maxLines = 1)
            }
        }
    }
}
