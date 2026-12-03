package com.lokahe.androidmvvm.viewmodels

import androidx.lifecycle.viewModelScope
import com.lokahe.androidmvvm.R
import com.lokahe.androidmvvm.data.local.UserManager
import com.lokahe.androidmvvm.str
import com.lokahe.androidmvvm.toast
import com.lokahe.domain.model.IdentityInfo
import com.lokahe.domain.model.SessionInfo
import com.lokahe.domain.repository.UserRepository
import com.lokahe.http.ApiResult
import com.lokahe.store.repository.PreferencesRepository
import com.lokahe.domain.repository.AuthRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import jakarta.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch

@HiltViewModel
class AccountViewModel @Inject constructor(
    repository: PreferencesRepository,
    authRepository: AuthRepository,
    userRepository: UserRepository,
    userManager: UserManager
) : BaseViewModel(repository, authRepository, userRepository, userManager) {

    val identities = MutableStateFlow<List<IdentityInfo>>(emptyList())
    val sessions = MutableStateFlow<List<SessionInfo>>(emptyList())

    fun refresh() {
        viewModelScope.launch {
            val token = getAccessToken() ?: return@launch
            userRepository.fetchIdentities(token).cole()
                .onSuccess { identities.value = it }
                .onFailure { toast(it.message) }
                .onException { toast(it.message ?: R.string.unkown_error.str()) }
            userRepository.fetchSessions(token).cole()
                .onSuccess { sessions.value = it }
                .onFailure { toast(it.message) }
                .onException { toast(it.message ?: R.string.unkown_error.str()) }
            updateProfileLocal()
        }
    }

    fun kick(id: String) {
        viewModelScope.launch {
            val token = getAccessToken() ?: return@launch
            userRepository.kickSession(token, id).cole()
                .onSuccess {
                    toast(R.string.success.str())
                    userRepository.fetchSessions(token).cole()
                        .onSuccess { sessions.value = it }
                }
                .onFailure { toast(it.message) }
                .onException { toast(it.message ?: R.string.unkown_error.str()) }
        }
    }

    /** Returns true when the change was accepted (UI keeps the dialog open on failure). */
    suspend fun changeDisplayName(displayName: String): Boolean =
        getAccessToken()?.let { token ->
            userRepository.updateDisplayName(token, displayName).cole()
                .onSuccess { profile ->
                    userManager.userFlow.firstOrNull()?.let { user ->
                        userManager.saveUser(user.copy(fullName = profile.name ?: user.fullName, profile = profile))
                    }
                    toast(R.string.success.str())
                }
                .onFailure { toast(it.message) }
                .onException { toast(it.message ?: R.string.unkown_error.str()) }
        }.let { it is ApiResult.Success }

    /** Returns true when the change was accepted (UI keeps the dialog open on failure). */
    suspend fun changeUsername(newUsername: String): Boolean =
        getAccessToken()?.let { token ->
            userRepository.changeUsername(token, newUsername).cole()
                .onSuccess { updated ->
                    userManager.userFlow.firstOrNull()?.let { user ->
                        userManager.saveUser(
                            user.copy(
                                name = updated.name,
                                fullName = updated.fullName,
                                profile = updated.profile ?: user.profile
                            )
                        )
                    }
                    toast(R.string.success.str())
                }
                .onFailure { toast(it.message) }
                .onException { toast(it.message ?: R.string.unkown_error.str()) }
        }.let { it is ApiResult.Success }
}
