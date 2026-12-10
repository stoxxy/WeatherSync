package com.weathersync.features.auth.presentation

import android.app.Activity
import android.content.IntentSender
import androidx.activity.result.ActivityResult
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.firebase.auth.FirebaseAuthException
import com.weathersync.BuildConfig
import com.weathersync.R
import com.weathersync.common.ui.UIText
import com.weathersync.features.auth.domain.GoogleAuthRepository
import com.weathersync.features.auth.presentation.ui.AuthTextFieldsState
import com.weathersync.ui.AuthUIEvent
import com.weathersync.utils.AnalyticsManager
import com.weathersync.utils.CustomResult
import com.weathersync.utils.FirebaseEvent
import com.weathersync.di.MissingWebClientId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class AuthViewModel(
    private val googleAuthRepository: GoogleAuthRepository,
    private val analyticsManager: AnalyticsManager,
): ViewModel() {
    private val _uiState = MutableStateFlow(AuthUIState())
    val uiState = _uiState.asStateFlow()

    private val _uiEvent = MutableSharedFlow<AuthUIEvent>()
    val uiEvent = _uiEvent.asSharedFlow()

    fun handleIntent(intent: AuthIntent) {
        when (intent) {
            is AuthIntent.GoogleAuth -> signInWithGoogle(intent.result)
        }
    }

    suspend fun onTapSignIn(): IntentSender? {
        updateAuthResult(CustomResult.InProgress)
        return try {
            googleAuthRepository.onTapSignIn().also {
                if (it == null) reportFailure("google_picker", "NO_INTENT")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFailure("google_picker", e)
            null
        }
    }

    private fun signInWithGoogle(activityResult: ActivityResult) {
        viewModelScope.launch {
            val data = activityResult.data
            if (data == null) {
                if (activityResult.resultCode == Activity.RESULT_CANCELED) updateAuthResult(CustomResult.None)
                else reportFailure("google_result", "NO_INTENT")
                return@launch
            }
            val token = try {
                googleAuthRepository.readGoogleIdToken(data)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFailure("google_result", e)
                return@launch
            }
            if (activityResult.resultCode != Activity.RESULT_OK) {
                if (activityResult.resultCode == Activity.RESULT_CANCELED) updateAuthResult(CustomResult.None)
                else reportFailure("google_result", "RESULT_${activityResult.resultCode}")
                return@launch
            }
            if (token.isNullOrBlank()) {
                reportFailure("google_result", "NO_ID_TOKEN")
                return@launch
            }
            try {
                googleAuthRepository.signInWithToken(token)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFailure("firebase_sign_in", e)
                return@launch
            }
            updateAuthResult(CustomResult.Success)
            _uiEvent.emit(AuthUIEvent.NavigateToHome)
            try {
                analyticsManager.logEvent(event = FirebaseEvent.SIGN_IN_WITH_GOOGLE)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                analyticsManager.recordException(IllegalStateException("sign_in_analytics/${e.javaClass.simpleName}"))
            }
        }
    }

    private suspend fun handleFailure(stage: String, e: Exception) {
        if (e is ApiException && e.statusCode == CommonStatusCodes.CANCELED) {
            updateAuthResult(CustomResult.None)
            return
        }
        val code = when (e) {
            is ApiException -> e.statusCode.toString()
            is FirebaseAuthException -> e.errorCode
            is MissingWebClientId -> "MISSING_WEB_CLIENT_ID"
            else -> e.javaClass.simpleName
        }
        reportFailure(stage, code)
    }

    private suspend fun reportFailure(stage: String, code: String) {
        val detail = "$stage/$code"
        updateAuthResult(CustomResult.Error)
        if (BuildConfig.DEBUG) android.util.Log.w("WeatherSyncAuth", detail)
        val message = if (BuildConfig.DEBUG) UIText.StringResource(R.string.auth_error_detail, detail)
            else UIText.StringResource(R.string.auth_error)
        _uiEvent.emit(AuthUIEvent.ShowSnackbar(message))
        analyticsManager.recordException(IllegalStateException(detail))
    }
    private fun updateAuthResult(customResult: CustomResult) =
        _uiState.update { it.copy(authResult = customResult) }

}

data class AuthUIState(
    val fieldsState: AuthTextFieldsState = AuthTextFieldsState(),
    val authResult: CustomResult = CustomResult.None
)