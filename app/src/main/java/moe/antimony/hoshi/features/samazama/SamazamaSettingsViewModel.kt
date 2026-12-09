package moe.antimony.hoshi.features.samazama

import android.app.Activity
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import moe.antimony.hoshi.R
import moe.antimony.hoshi.ui.UiText
import moe.antimony.hoshi.ui.withErrorDetails

@HiltViewModel
internal class SamazamaSettingsViewModel @Inject constructor(
    private val auth: SamazamaAuth,
) : ViewModel() {
    val account: StateFlow<SamazamaAccount?> = auth.account
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()

    private val _error = MutableStateFlow<UiText?>(null)
    val error = _error.asStateFlow()

    fun dismissError() { _error.value = null }

    fun signIn(launch: (Intent) -> Unit) = run(R.string.samazama_sign_in_failed) {
        launch(auth.authorizationIntent())
    }

    fun onAuthorizationResult(resultCode: Int, data: Intent?) = run(R.string.samazama_sign_in_failed) {
        if (resultCode == Activity.RESULT_CANCELED) auth.cancelAuthorization() else auth.accept(data)
    }

    fun setReportProgress(enabled: Boolean) = run(R.string.samazama_server_save_failed) { auth.setReportProgress(enabled) }

    fun signOut() = run(R.string.samazama_sign_out_failed) { auth.signOut() }

    /** Returns false when the URL is not a samazama Convex deployment. */
    fun setServerUrl(input: String): Boolean {
        if (normalizeSamazamaServerUrl(input) == null) return false
        run(R.string.samazama_server_save_failed) { auth.setServerUrl(input) }
        return true
    }

    private fun run(failure: Int, operation: suspend () -> Unit) {
        if (_busy.value) return
        _busy.value = true
        _error.value = null
        viewModelScope.launch {
            try {
                operation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SamazamaSignInCancelledException) {
            } catch (error: Exception) {
                _error.value = UiText.Resource(failure).withErrorDetails(error)
            } finally {
                _busy.value = false
            }
        }
    }
}
