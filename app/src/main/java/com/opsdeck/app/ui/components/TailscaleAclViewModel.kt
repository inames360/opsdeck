package com.opsdeck.app.ui.components

import android.app.Application
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.TailscaleApiSettings
import com.opsdeck.app.model.TailscaleDerpEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Immutable
data class TailscaleAclUiState(
    val policyText: String = "",
    val originalText: String = "",
    val currentEtag: String = "",
    val derpEntries: List<TailscaleDerpEntry> = emptyList(),
    val isBusy: Boolean = false,
    val statusBanner: Pair<Boolean, String>? = null
) {
    val hasUnsavedChanges: Boolean get() = policyText != originalText
}

/**
 * Feature ViewModel for [TailscaleAclSheet], managing Tailscale HuJSON ACL fetch, validation,
 * DERP map parsing, and ETag-protected saves via constructor-injected [AppContainer] gateways.
 */
class TailscaleAclViewModel(
    application: Application,
    private val container: AppContainer
) : AndroidViewModel(application) {

    constructor(application: Application) : this(application, AppContainer.get(application.applicationContext))

    private val _uiState = MutableStateFlow(TailscaleAclUiState())
    val uiState: StateFlow<TailscaleAclUiState> = _uiState.asStateFlow()

    val adminAclsUrl: String get() = container.tailscaleAclGateway.adminAclsUrl

    fun updatePolicyText(nextText: String) {
        _uiState.update { it.copy(policyText = nextText) }
    }

    fun loadPolicy(settings: TailscaleApiSettings) {
        if (_uiState.value.isBusy || !settings.isConfigured) return
        _uiState.update { it.copy(isBusy = true, statusBanner = null) }
        viewModelScope.launch {
            try {
                val res = container.tailscaleAclGateway.fetchPolicy(settings)
                res.onSuccess { doc ->
                    _uiState.update {
                        it.copy(
                            policyText = doc.hujson,
                            originalText = doc.hujson,
                            currentEtag = doc.etag,
                            derpEntries = doc.derpEntries,
                            statusBanner = true to "Loaded ${doc.hujson.lines().size} lines (${settings.authModeLabel})."
                        )
                    }
                }.onFailure { err ->
                    _uiState.update {
                        it.copy(statusBanner = false to (err.localizedMessage ?: "Failed to load Tailscale policy."))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                _uiState.update { it.copy(isBusy = false) }
            }
        }
    }

    fun validateCurrentPolicy(settings: TailscaleApiSettings) {
        val currentText = _uiState.value.policyText
        if (_uiState.value.isBusy || !settings.isConfigured || currentText.isBlank()) return
        _uiState.update { it.copy(isBusy = true) }
        viewModelScope.launch {
            try {
                val res = container.tailscaleAclGateway.validatePolicy(settings, currentText)
                res.onSuccess { v ->
                    val parsedDerp = container.tailscaleAclGateway.parseDerpEntries(currentText)
                    _uiState.update {
                        it.copy(
                            statusBanner = v.valid to v.message,
                            derpEntries = parsedDerp
                        )
                    }
                }.onFailure { err ->
                    _uiState.update {
                        it.copy(statusBanner = false to (err.localizedMessage ?: "Validation request failed."))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                _uiState.update { it.copy(isBusy = false) }
            }
        }
    }

    fun saveCurrentPolicy(
        settings: TailscaleApiSettings,
        onSavedSuccess: () -> Unit = {}
    ) {
        val snapshot = _uiState.value
        if (snapshot.isBusy || !settings.isConfigured || snapshot.policyText.isBlank()) return
        _uiState.update { it.copy(isBusy = true) }
        viewModelScope.launch {
            try {
                val validation = container.tailscaleAclGateway.validatePolicy(settings, snapshot.policyText)
                val vResult = validation.getOrNull()
                if (vResult == null) {
                    val reason = validation.exceptionOrNull()?.localizedMessage ?: "validation request failed"
                    _uiState.update {
                        it.copy(statusBanner = false to "Blocked save — could not validate policy: $reason")
                    }
                    return@launch
                }
                if (!vResult.valid) {
                    _uiState.update {
                        it.copy(statusBanner = false to "Blocked save — ${vResult.message}")
                    }
                    return@launch
                }
                val saved = container.tailscaleAclGateway.savePolicy(
                    settings = settings,
                    hujson = snapshot.policyText,
                    etag = snapshot.currentEtag
                )
                saved.onSuccess { doc ->
                    _uiState.update {
                        it.copy(
                            policyText = doc.hujson,
                            originalText = doc.hujson,
                            currentEtag = doc.etag.ifBlank { snapshot.currentEtag },
                            derpEntries = doc.derpEntries,
                            statusBanner = true to "Saved Tailscale ACL policy successfully."
                        )
                    }
                    onSavedSuccess()
                }.onFailure { err ->
                    _uiState.update {
                        it.copy(statusBanner = false to (err.localizedMessage ?: "Failed to save Tailscale ACL."))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                _uiState.update { it.copy(isBusy = false) }
            }
        }
    }
}
