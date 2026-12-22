package com.lokahe.androidmvvm.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment.Companion.CenterVertically
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lokahe.androidmvvm.BuildConfig
import com.lokahe.androidmvvm.R
import com.lokahe.androidmvvm.UserHeaderOption
import com.lokahe.androidmvvm.ui.widget.MainScaffold
import com.lokahe.androidmvvm.ui.widget.UserHeader
import com.lokahe.androidmvvm.viewmodels.AccountViewModel
import com.lokahe.crash.Crash
import com.lokahe.domain.model.SessionInfo
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.regex.Pattern

/** Mirrors the server rule: 3-32 chars, letter first, letters/digits/'_' only. */
private val USERNAME: Pattern = Pattern.compile("^[A-Za-z][A-Za-z0-9_]{2,31}$")

@Composable
fun AccountScreen(id: String? = null) {
    val viewModel = viewModel<AccountViewModel>()
    val user by viewModel.currentUser.collectAsState()
    val identities by viewModel.identities.collectAsState()
    val sessions by viewModel.sessions.collectAsState()
    var showUsernameEditor by remember { mutableStateOf(false) }
    var showDisplayNameEditor by remember { mutableStateOf(false) }
    var showCrashConfirm by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { viewModel.refresh() }
    MainScaffold(
        title = stringResource(R.string.account)
    ) { contentPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = contentPadding
        ) {
            item { UserHeader(user, UserHeaderOption.Sign) }
            item {
                SectionCard(title = stringResource(R.string.section_account)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.End
                    ) {
                        IconButton(onClick = { viewModel.refresh() }) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = stringResource(R.string.refresh)
                            )
                        }
                    }
                    ProfileRow(
                        label = stringResource(R.string.username),
                        value = user?.name,
                        actionLabel = stringResource(R.string.edit),
                        onAction = { showUsernameEditor = true }
                    )
                    ProfileRow(
                        label = stringResource(R.string.display_name),
                        value = user?.fullName,
                        actionLabel = stringResource(R.string.edit),
                        onAction = { showDisplayNameEditor = true }
                    )
                    ProfileRow(
                        label = stringResource(R.string.email),
                        value = user?.email
                    )
                    ProfileRow(
                        label = stringResource(R.string.email_verified),
                        value = stringResource(
                            if (user?.profile?.emailConfirmedAt?.isNotBlank() == true)
                                R.string.yes else R.string.no
                        )
                    )
                    ProfileRow(
                        label = stringResource(R.string.registered_at),
                        value = user?.profile?.createdAt?.formatDateTime()
                    )
                }
            }
            item {
                SectionCard(title = stringResource(R.string.section_identities)) {
                    if (identities.isEmpty()) {
                        Text(
                            modifier = Modifier.padding(16.dp),
                            text = stringResource(R.string.no_identities),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    } else {
                        identities.forEach { identity ->
                            Row(
                                modifier = Modifier.fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp),
                                verticalAlignment = CenterVertically
                            ) {
                                Icon(
                                    imageVector = platformIcon(identity.provider),
                                    contentDescription = platformName(identity.provider),
                                    modifier = Modifier.padding(end = 8.dp)
                                )
                                Column {
                                    Text(
                                        text = platformName(identity.provider),
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                    Text(
                                        text = listOfNotNull(
                                            identity.email,
                                            identity.createdAt?.formatDateTime()
                                        ).joinToString(" · "),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
            item {
                SectionCard(title = stringResource(R.string.section_devices)) {
                    if (sessions.isEmpty()) {
                        Text(
                            modifier = Modifier.padding(16.dp),
                            text = stringResource(R.string.no_sessions),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    } else {
                        sessions.forEach { session ->
                            SessionRow(session) { viewModel.kick(session.id) }
                        }
                    }
                }
            }
            if (BuildConfig.DEBUG) {
                item {
                    SectionCard(title = stringResource(R.string.section_debug)) {
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = CenterVertically
                        ) {
                            Text(
                                modifier = Modifier.weight(1f),
                                text = stringResource(R.string.crash_test_desc),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            TextButton(onClick = { showCrashConfirm = true }) {
                                Text(text = stringResource(R.string.crash_test))
                            }
                        }
                    }
                }
            }
        }
    }
    if (showUsernameEditor) {
        UsernameEditorDialog(
            current = user?.name ?: "",
            onDismiss = { showUsernameEditor = false },
            onConfirm = { newUsername ->
                // Close only on success: server rejections (e.g. taken) keep
                // the dialog up so the user can edit and retry.
                scope.launch {
                    if (viewModel.changeUsername(newUsername)) showUsernameEditor = false
                }
            }
        )
    }
    if (showDisplayNameEditor) {
        DisplayNameEditorDialog(
            current = user?.fullName ?: "",
            onDismiss = { showDisplayNameEditor = false },
            onConfirm = { newDisplayName ->
                scope.launch {
                    if (viewModel.changeDisplayName(newDisplayName)) showDisplayNameEditor = false
                }
            }
        )
    }
    if (showCrashConfirm) {
        AlertDialog(
            onDismissRequest = { showCrashConfirm = false },
            title = { Text(text = stringResource(R.string.crash_test)) },
            text = { Text(text = stringResource(R.string.crash_test_confirm)) },
            confirmButton = {
                Row {
                    TextButton(onClick = {
                        showCrashConfirm = false
                        triggerTestJavaCrash()
                    }) {
                        Text(stringResource(R.string.crash_test_java))
                    }
                    TextButton(onClick = {
                        showCrashConfirm = false
                        triggerTestCrash()
                    }) {
                        Text(stringResource(R.string.crash_test_native))
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showCrashConfirm = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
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

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Column {
            Text(
                modifier = Modifier.padding(start = 16.dp, top = 12.dp),
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary
            )
            content()
        }
    }
}

@Composable
private fun ProfileRow(
    label: String,
    value: String?,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = CenterVertically
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium)
        Row(verticalAlignment = CenterVertically) {
            Text(
                text = value ?: "-",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (actionLabel != null && onAction != null) {
                TextButton(onClick = onAction) {
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }
}

@Composable
private fun UsernameEditorDialog(
    current: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var name by remember { mutableStateOf(current) }
    val valid = name != current && USERNAME.matcher(name).matches()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.edit_username)) },
        text = {
            OutlinedTextField(
                modifier = Modifier.fillMaxWidth(),
                value = name,
                onValueChange = { name = it },
                label = {
                    Text(
                        stringResource(
                            if (name.isEmpty() || USERNAME.matcher(name).matches())
                                R.string.username else R.string.invalid_username_format
                        )
                    )
                },
                supportingText = { Text(stringResource(R.string.username_rule)) },
                isError = name.isNotEmpty() && !USERNAME.matcher(name).matches(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                singleLine = true
            )
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = { onConfirm(name.trim()) }
            ) {
                Text(stringResource(R.string.confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}

@Composable
private fun DisplayNameEditorDialog(
    current: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var name by remember { mutableStateOf(current) }
    // Server rule: 1-64 chars (validate_profile_patch). Blank input is not
    // allowed — clearing would need an explicit JSON null, which Gson drops.
    val valid = name.isNotBlank() && name.length <= 64 && name.trim() != current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.edit_display_name)) },
        text = {
            OutlinedTextField(
                modifier = Modifier.fillMaxWidth(),
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.display_name)) },
                supportingText = { Text(stringResource(R.string.display_name_rule)) },
                isError = name.length > 64,
                singleLine = true
            )
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = { onConfirm(name.trim()) }
            ) {
                Text(stringResource(R.string.confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}

@Composable
private fun SessionRow(session: SessionInfo, onKick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = CenterVertically
    ) {
        Icon(
            imageVector = Icons.Filled.Smartphone,
            contentDescription = stringResource(R.string.section_devices),
            modifier = Modifier.padding(end = 8.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = session.deviceLabel ?: session.userAgent
                ?: stringResource(R.string.unknown_device),
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = listOfNotNull(
                    session.createdAt?.formatDateTime(),
                    session.ip
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        TextButton(onClick = onKick) {
            Text(text = stringResource(R.string.kick_device))
        }
    }
}

private fun platformName(provider: String): String = when (provider) {
    "github" -> "GitHub"
    "magic" -> "Magic Link"
    else -> provider
}

private fun platformIcon(provider: String): ImageVector = when (provider) {
    "github" -> Icons.Filled.Key
    else -> Icons.Filled.Link
}

private fun String.formatDateTime(): String? = runCatching {
    OffsetDateTime.parse(this).format(
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)
    )
}.getOrNull()
