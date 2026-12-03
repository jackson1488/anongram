package com.anongram.app.features.auth.ui.state

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.anongram.app.features.auth.domain.model.AuthState
import com.anongram.app.features.auth.domain.repository.IAuthRepository
import com.anongram.app.features.auth.domain.repository.LinkedDeviceBundle
import com.anongram.app.features.auth.login.LoginViewModel
import com.anongram.app.features.auth.registration.RegistrationViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Координатор auth-модуля, объединяющий независимые подмодули:
 * - [registration] ([RegistrationViewModel]) — 6-шаговая регистрация, пароль, 24 EN слова, ПИН приложения, Стелс-Орб;
 * - [login] ([LoginViewModel]) — вход по `@нику`/ключу + паролю, восстановление по 24 словам и QR.
 */
class AuthViewModel(
    private val authRepository: IAuthRepository,
    appContext: Context
) : ViewModel() {

    val registration = RegistrationViewModel(authRepository, viewModelScope)
    val login = LoginViewModel(authRepository, viewModelScope, appContext.applicationContext)

    val authState: StateFlow<AuthState> = authRepository.authState
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = AuthState.Loading
        )

    private var justCompletedRegistration: Boolean = false

    fun markRegistrationActivated() {
        justCompletedRegistration = true
    }

    fun consumeRegistrationActivated(): Boolean {
        val flag = justCompletedRegistration
        justCompletedRegistration = false
        return flag
    }

    fun resetAllDrafts() {
        registration.reset()
        login.reset()
    }

    suspend fun loginWithLinkedBundle(bundle: LinkedDeviceBundle) =
        login.loginWithLinkedBundle(bundle)

    fun logout() {
        viewModelScope.launch {
            authRepository.logout()
        }
    }

    fun burnAccountForever(onComplete: (Result<Unit>) -> Unit = {}) {
        viewModelScope.launch {
            val result = authRepository.burnAccountForever()
            onComplete(result)
        }
    }
}
