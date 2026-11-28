package app.sideping.feature.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.sideping.core.identity.IdentityRepository
import app.sideping.core.identity.Username
import app.sideping.core.settings.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class OnboardingUiState(
    val username: String = "",
    val usernameError: Username.Result? = null,
    val creatingIdentity: Boolean = false,
    val identityError: Boolean = false,
    /** Relay consent is a separate, optional choice and starts off (spec §11). */
    val relayOptIn: Boolean = false,
    val finished: Boolean = false,
)

/** One landing page: pick a username, optionally allow relaying, then Get started. */
@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val identity: IdentityRepository,
    private val settings: SettingsRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(OnboardingUiState())
    val state: StateFlow<OnboardingUiState> = _state.asStateFlow()

    fun onUsernameChanged(value: String) {
        _state.update { it.copy(username = value, usernameError = null) }
    }

    fun onRelayOptInChanged(value: Boolean) {
        _state.update { it.copy(relayOptIn = value) }
    }

    /** Validates the username, creates the identity (once), saves the choices and finishes. */
    fun getStarted() {
        if (_state.value.creatingIdentity || _state.value.finished) return
        val result = Username.validate(_state.value.username)
        if (result !is Username.Result.Valid) {
            _state.update { it.copy(usernameError = result) }
            return
        }
        _state.update { it.copy(creatingIdentity = true, identityError = false) }
        viewModelScope.launch {
            runCatching {
                // If the app was closed right after creating the identity, don't make a second one.
                if (identity.observeLocalIdentity().first() == null) identity.createLocalIdentity(result.value)
                settings.setRelayEnabled(_state.value.relayOptIn)
                settings.setOnboardingComplete(true)
            }
                .onSuccess { _state.update { it.copy(creatingIdentity = false, finished = true) } }
                .onFailure { _state.update { it.copy(creatingIdentity = false, identityError = true) } }
        }
    }
}
