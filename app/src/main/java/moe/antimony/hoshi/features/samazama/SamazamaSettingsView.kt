package moe.antimony.hoshi.features.samazama

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.antimony.hoshi.R
import moe.antimony.hoshi.features.settings.GroupCard
import moe.antimony.hoshi.features.settings.GroupDivider
import moe.antimony.hoshi.features.settings.StaticSettingsDetailScaffold
import moe.antimony.hoshi.ui.ErrorDetailsText
import moe.antimony.hoshi.ui.HoshiAlertDialog
import moe.antimony.hoshi.ui.asString
import moe.antimony.hoshi.ui.hoshiOutlinedTextFieldColors
import moe.antimony.hoshi.ui.hoshiSingleLineTextFieldLineLimits
import moe.antimony.hoshi.ui.rememberSyncedTextFieldState
import moe.antimony.hoshi.ui.theme.hoshiSurfaces

@Composable
internal fun SamazamaSettingsView(
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SamazamaSettingsViewModel = hiltViewModel(),
) {
    val account by viewModel.account.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    var editingServer by remember { mutableStateOf(false) }
    var confirmingSignOut by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        viewModel.onAuthorizationResult(result.resultCode, result.data)
    }

    error?.let { message ->
        HoshiAlertDialog(
            onDismissRequest = viewModel::dismissError,
            title = { Text(stringResource(R.string.dialog_error_title)) },
            text = { ErrorDetailsText(message.asString()) },
            confirmButton = {
                TextButton(onClick = viewModel::dismissError) { Text(stringResource(R.string.action_ok)) }
            },
        )
    }
    if (confirmingSignOut) {
        HoshiAlertDialog(
            onDismissRequest = { confirmingSignOut = false },
            title = { Text(stringResource(R.string.samazama_sign_out_title)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmingSignOut = false
                    viewModel.signOut()
                }) { Text(stringResource(R.string.action_sign_out)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmingSignOut = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
    account?.let { current ->
        if (editingServer) {
            ServerUrlDialog(
                initial = current.serverUrl,
                onSave = viewModel::setServerUrl,
                onDismiss = { editingServer = false },
            )
        }
    }

    StaticSettingsDetailScaffold(
        title = stringResource(R.string.samazama_title),
        onClose = onClose,
        modifier = modifier.fillMaxSize(),
        containerColor = hoshiSurfaces.page,
    ) { innerPadding ->
        val current = account ?: return@StaticSettingsDetailScaffold
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            item {
                Text(
                    text = stringResource(R.string.samazama_description),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
            item {
                GroupCard {
                    ListItem(
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        headlineContent = { Text(stringResource(R.string.samazama_server)) },
                        supportingContent = { Text(current.serverUrl) },
                        modifier = Modifier.clickable(enabled = !current.signedIn && !busy) { editingServer = true },
                    )
                    GroupDivider()
                    ListItem(
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        headlineContent = {
                            Text(
                                stringResource(
                                    when {
                                        busy -> R.string.samazama_working
                                        current.signedIn -> R.string.action_sign_out
                                        else -> R.string.samazama_sign_in_with_google
                                    },
                                ),
                                color = if (current.signedIn && !busy) MaterialTheme.colorScheme.error else Color.Unspecified,
                            )
                        },
                        supportingContent = if (current.signedIn) {
                            { Text(stringResource(R.string.samazama_signed_in)) }
                        } else {
                            null
                        },
                        modifier = Modifier.clickable(enabled = !busy) {
                            if (current.signedIn) confirmingSignOut = true else viewModel.signIn(launcher::launch)
                        },
                    )
                }
            }
            if (current.signedIn) {
                item {
                    GroupCard {
                        ListItem(
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            headlineContent = { Text(stringResource(R.string.samazama_report_progress)) },
                            supportingContent = { Text(stringResource(R.string.samazama_report_progress_description)) },
                            trailingContent = {
                                Switch(
                                    checked = current.reportProgress,
                                    onCheckedChange = viewModel::setReportProgress,
                                    enabled = !busy,
                                )
                            },
                            modifier = Modifier.toggleable(
                                value = current.reportProgress,
                                enabled = !busy,
                                role = Role.Switch,
                                onValueChange = viewModel::setReportProgress,
                            ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ServerUrlDialog(
    initial: String,
    onSave: (String) -> Boolean,
    onDismiss: () -> Unit,
) {
    var input by remember { mutableStateOf(initial) }
    var invalid by remember { mutableStateOf(false) }
    val state = rememberSyncedTextFieldState(value = input, onValueChange = {
        input = it
        invalid = false
    })
    HoshiAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.samazama_server)) },
        text = {
            OutlinedTextField(
                state = state,
                lineLimits = hoshiSingleLineTextFieldLineLimits(),
                colors = hoshiOutlinedTextFieldColors(),
                isError = invalid,
                supportingText = {
                    Text(stringResource(if (invalid) R.string.samazama_server_invalid else R.string.samazama_server_hint))
                },
            )
        },
        confirmButton = {
            TextButton(onClick = { if (onSave(input)) onDismiss() else invalid = true }) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
