@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package me.diamondforge.tokn.backup

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.diamondforge.tokn.ui.auth.VaultAuthGate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupScreen(
    onBack: () -> Unit,
    onScanMigration: () -> Unit = {},
    onExportMigration: () -> Unit = {},
    onAutoBackup: () -> Unit = {},
    onAuthenticate: suspend () -> Boolean = { true },
    viewModel: BackupViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var showExportDialog by remember { mutableStateOf(false) }
    var showSourcePicker by remember { mutableStateOf(false) }

    // Non-null once an export format is chosen and awaiting the auth gate
    // (biometric or vault password) before the file picker opens.
    var pendingAuthRequest by remember { mutableStateOf<ExportRequest?>(null) }

    // True while the QR export entry awaits the same auth gate before navigating.
    var pendingQrExport by remember { mutableStateOf(false) }

    // Captured at OK-time and replayed once the file picker returns the target Uri.
    var pendingExportRequest by remember { mutableStateOf<ExportRequest?>(null) }
    var pendingExportUri by remember { mutableStateOf<Uri?>(null) }
    var pendingExternalUri by remember { mutableStateOf<Uri?>(null) }
    var importResult by remember { mutableStateOf<ImportResult?>(null) }
    var pendingError by remember { mutableStateOf<BackupError?>(null) }

    val pickerOptions = remember(viewModel) {
        viewModel.externalImporters.map { ImportPickerOption(it.id, it.displayName, it.noteRes) }
    }
    var selectedImporterId by rememberSaveable {
        mutableStateOf(pickerOptions.firstOrNull()?.id.orEmpty())
    }
    var externalPassword by rememberSaveable { mutableStateOf("") }
    var externalPasswordVisible by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri -> pendingExportUri = uri }

    val externalLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> pendingExternalUri = uri }

    val proceedWithExport: (ExportRequest) -> Unit = { request ->
        pendingExportRequest = request
        viewModel.suppressLock()
        exportLauncher.launch(filenameFor(request))
    }

    LaunchedEffect(pendingExportUri) {
        val uri = pendingExportUri ?: return@LaunchedEffect
        when (val request = pendingExportRequest) {
            is ExportRequest.ToknEncrypted -> viewModel.exportBackup(uri, request.password)
            ExportRequest.ToknPlain -> viewModel.exportUnencryptedBackup(uri)
            ExportRequest.OtpAuth -> viewModel.exportOtpAuthUriList(uri)
            ExportRequest.PlainText -> viewModel.exportPlainText(uri)
            null -> Unit
        }
        pendingExportUri = null
        pendingExportRequest = null
    }

    LaunchedEffect(pendingExternalUri) {
        pendingExternalUri?.let { uri ->
            viewModel.importExternal(uri, selectedImporterId)
            pendingExternalUri = null
        }
    }

    val exportSuccessMsg = stringResource(R.string.export_success)

    LaunchedEffect(uiState.exportSuccess) {
        if (uiState.exportSuccess) {
            snackbarHostState.showSnackbar(exportSuccessMsg)
            viewModel.clearMessages()
        }
    }

    LaunchedEffect(uiState.importResult) {
        uiState.importResult?.let { result ->
            importResult = result
            viewModel.clearMessages()
        }
    }

    LaunchedEffect(uiState.error) {
        uiState.error?.let {
            pendingError = it
            viewModel.clearMessages()
        }
    }

    if (showExportDialog) {
        ExportVaultDialog(
            onDismiss = { showExportDialog = false },
            onConfirm = { request ->
                showExportDialog = false
                pendingAuthRequest = request
            },
        )
    }

    VaultAuthGate(
        active = pendingAuthRequest != null,
        resolveMode = viewModel::authMode,
        authenticateBiometric = onAuthenticate,
        verifyPassword = viewModel::verifyVaultPassword,
        onAuthorized = {
            val request = pendingAuthRequest
            pendingAuthRequest = null
            if (request != null) proceedWithExport(request)
        },
        onCancelled = { pendingAuthRequest = null },
    )

    VaultAuthGate(
        active = pendingQrExport,
        resolveMode = viewModel::authMode,
        authenticateBiometric = onAuthenticate,
        verifyPassword = viewModel::verifyVaultPassword,
        onAuthorized = {
            pendingQrExport = false
            viewModel.suppressLock()
            onExportMigration()
        },
        onCancelled = { pendingQrExport = false },
    )

    if (showSourcePicker) {
        SourcePickerDialog(
            options = pickerOptions,
            selectedId = selectedImporterId,
            onSelect = { selectedImporterId = it },
            onDismiss = { showSourcePicker = false },
            onConfirm = {
                showSourcePicker = false
                viewModel.suppressLock()
                val mimes = viewModel.externalImporters
                    .first { it.id == selectedImporterId }
                    .acceptedMimeTypes
                externalLauncher.launch(mimes)
            },
        )
    }

    importResult?.let { result ->
        AlertDialog(
            onDismissRequest = { importResult = null },
            title = { Text(stringResource(R.string.import_result_title)) },
            text = {
                val mainText = when {
                    result.found == 0 -> stringResource(R.string.import_result_empty)
                    result.imported == 0 -> stringResource(
                        R.string.import_result_all_duplicates,
                        result.found,
                    )

                    result.skipped == 0 -> stringResource(
                        R.string.import_result_all_imported,
                        result.imported,
                    )

                    else -> stringResource(
                        R.string.import_result_partial,
                        result.imported,
                        result.skipped,
                    )
                }
                val unsupportedText = if (result.unsupportedCount > 0) {
                    "\n\n" + stringResource(
                        R.string.import_result_unsupported_types,
                        result.unsupportedCount
                    )
                } else ""
                Text(mainText + unsupportedText)
            },
            confirmButton = {
                TextButton(onClick = { importResult = null }) {
                    Text(stringResource(R.string.ok))
                }
            },
        )
    }

    uiState.pendingExternal?.let { pending ->
        AlertDialog(
            onDismissRequest = {
                viewModel.cancelExternalImport()
                externalPassword = ""
                externalPasswordVisible = false
            },
            title = {
                Text(stringResource(R.string.external_password_title, pending.displayName))
            },
            text = {
                OutlinedTextField(
                    value = externalPassword,
                    onValueChange = { externalPassword = it },
                    label = { Text(stringResource(R.string.backup_password)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    visualTransformation = if (externalPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = {
                            externalPasswordVisible = !externalPasswordVisible
                        }) {
                            Icon(
                                if (externalPasswordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = null,
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.importExternal(pending.uri, pending.importerId, externalPassword)
                        externalPassword = ""
                        externalPasswordVisible = false
                    },
                    enabled = externalPassword.isNotEmpty(),
                ) {
                    Text(stringResource(R.string.external_password_import))
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    viewModel.cancelExternalImport()
                    externalPassword = ""
                    externalPasswordVisible = false
                }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    pendingError?.let { err ->
        AlertDialog(
            onDismissRequest = { pendingError = null },
            title = { Text(stringResource(err.titleRes)) },
            text = {
                Text(
                    if (err.messageArg != null) stringResource(err.messageRes, err.messageArg)
                    else stringResource(err.messageRes),
                )
            },
            confirmButton = {
                TextButton(onClick = { pendingError = null }) {
                    Text(stringResource(R.string.ok))
                }
            },
        )
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.backup_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        if (uiState.isLoading) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                LoadingIndicator()
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                item {
                    BackupSectionHeader(stringResource(R.string.section_import))
                }
                item {
                    BackupGroup(
                        items = listOf(
                            {
                                BackupRow(
                                    title = stringResource(R.string.import_from_file),
                                    subtitle = stringResource(R.string.import_from_file_desc),
                                    icon = Icons.Default.FileOpen,
                                    enabled = pickerOptions.isNotEmpty(),
                                    onClick = { showSourcePicker = true },
                                )
                            },
                            {
                                BackupRow(
                                    title = stringResource(R.string.import_from_google_auth),
                                    subtitle = stringResource(R.string.import_from_google_auth_desc),
                                    icon = Icons.Default.QrCodeScanner,
                                    onClick = {
                                        viewModel.suppressLock()
                                        onScanMigration()
                                    },
                                )
                            },
                        ),
                    )
                }
                item {
                    BackupSectionHeader(stringResource(R.string.section_export))
                }
                item {
                    BackupGroup(
                        items = listOf(
                            {
                                BackupRow(
                                    title = stringResource(R.string.export_vault),
                                    subtitle = stringResource(R.string.export_vault_desc),
                                    icon = Icons.Default.FileDownload,
                                    onClick = { showExportDialog = true },
                                )
                            },
                            {
                                BackupRow(
                                    title = stringResource(R.string.export_to_google_auth),
                                    subtitle = stringResource(R.string.export_to_google_auth_desc),
                                    icon = Icons.Default.QrCode,
                                    onClick = { pendingQrExport = true },
                                )
                            },
                        ),
                    )
                }
                item {
                    BackupSectionHeader(stringResource(R.string.section_automatic))
                }
                item {
                    BackupGroup(
                        items = listOf(
                            {
                                BackupRow(
                                    title = stringResource(R.string.auto_backup_entry_title),
                                    subtitle = stringResource(R.string.auto_backup_entry_desc),
                                    icon = Icons.Default.Autorenew,
                                    onClick = onAutoBackup,
                                    trailing = {
                                        Icon(
                                            Icons.AutoMirrored.Filled.ArrowForwardIos,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    },
                                )
                            },
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun SourcePickerDialog(
    options: List<ImportPickerOption>,
    selectedId: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.import_source_picker_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                options.forEach { option ->
                    SourceOptionRow(
                        option = option,
                        selected = selectedId == option.id,
                        onClick = { onSelect(option.id) },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = selectedId.isNotEmpty(),
            ) {
                Text(stringResource(R.string.other_import_action_select_file))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun SourceOptionRow(
    option: ImportPickerOption,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val container = if (selected)
        MaterialTheme.colorScheme.primaryContainer
    else
        MaterialTheme.colorScheme.surfaceContainerHigh
    val onContainer = if (selected)
        MaterialTheme.colorScheme.onPrimaryContainer
    else
        MaterialTheme.colorScheme.onSurface
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(20.dp),
        color = container,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected, onClick = onClick)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    option.displayName,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = onContainer,
                )
                option.noteRes?.let { res ->
                    Text(
                        stringResource(res),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (selected)
                            MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                        else
                            MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Accent-tinted label that introduces a [BackupGroup]. */
@Composable
private fun BackupSectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 28.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
    )
}

@Composable
private fun BackupGroup(items: List<@Composable () -> Unit>) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column {
            items.forEachIndexed { index, item ->
                item()
                if (index != items.lastIndex) {
                    HorizontalDivider(
                        modifier = Modifier.padding(start = 64.dp),
                        thickness = Dp.Hairline,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    )
                }
            }
        }
    }
}

/** Leading icon, title and supporting text row inside a [BackupGroup]. */
@Composable
private fun BackupRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    onClick: () -> Unit,
    enabled: Boolean = true,
    trailing: @Composable (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(20.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (trailing != null) {
            Spacer(Modifier.width(16.dp))
            trailing()
        }
    }
}

private fun filenameFor(request: ExportRequest): String {
    val ts = java.time.LocalDateTime.now()
        .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm"))
    return when (request) {
        is ExportRequest.ToknEncrypted -> "tokn_backup_$ts.enc.kv"
        ExportRequest.ToknPlain -> "tokn_backup_$ts.kv"
        ExportRequest.OtpAuth -> "tokn_otpauth_$ts.txt"
        ExportRequest.PlainText -> "tokn_export_$ts.txt"
    }
}

private data class ImportPickerOption(
    val id: String,
    val displayName: String,
    val noteRes: Int?,
)
