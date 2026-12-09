package me.diamondforge.tokn.backup.qr

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.diamondforge.tokn.domain.usecase.GetAccountsUseCase
import me.diamondforge.tokn.importer.otpauth.OtpAuthMigrationExporter
import javax.inject.Inject

data class MigrationExportUiState(
    val isLoading: Boolean = true,
    /** One otpauth-migration URI per QR page. */
    val uris: List<String> = emptyList(),
    val totalAccounts: Int = 0,
    /** Non-blank when an account secret could not be encoded; export is aborted. */
    val failedAccountLabel: String? = null,
)

/**
 * Builds Google Authenticator-compatible export QR codes for every account in the vault.
 * The URIs are produced once up front; QR bitmaps are rendered lazily per page by the
 * screen so a large vault does not decode/render eagerly.
 */
@HiltViewModel
class MigrationExportViewModel @Inject constructor(
    private val getAccountsUseCase: GetAccountsUseCase,
    private val exporter: OtpAuthMigrationExporter,
) : ViewModel() {

    private val _uiState = MutableStateFlow(MigrationExportUiState())
    val uiState: StateFlow<MigrationExportUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            val accounts = withContext(Dispatchers.IO) { getAccountsUseCase().first() }
            try {
                val uris = withContext(Dispatchers.Default) { exporter.exportBatches(accounts) }
                _uiState.update {
                    it.copy(isLoading = false, uris = uris, totalAccounts = accounts.size)
                }
            } catch (e: OtpAuthMigrationExporter.InvalidSecretException) {
                _uiState.update {
                    it.copy(isLoading = false, failedAccountLabel = e.accountLabel)
                }
            }
        }
    }
}
