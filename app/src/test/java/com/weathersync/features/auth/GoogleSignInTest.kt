package com.weathersync.features.auth

import android.app.Activity
import android.app.Application
import android.content.Intent
import androidx.activity.result.ActivityResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Status
import com.google.firebase.auth.FirebaseAuthException
import com.weathersync.R
import com.weathersync.common.MainDispatcherRule
import com.weathersync.common.ui.UIText
import com.weathersync.di.MissingWebClientId
import com.weathersync.di.webClientId
import com.weathersync.features.auth.domain.GoogleAuthRepository
import com.weathersync.features.auth.presentation.AuthIntent
import com.weathersync.features.auth.presentation.AuthViewModel
import com.weathersync.ui.AuthUIEvent
import com.weathersync.utils.AnalyticsManager
import com.weathersync.utils.CustomResult
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import kotlin.test.assertFailsWith

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class GoogleSignInTest {
    @get:Rule val main = MainDispatcherRule()
    private val repo = mockk<GoogleAuthRepository>()
    private val vm = AuthViewModel(repo, mockk<AnalyticsManager>(relaxed = true))

    @Test fun generatedClientTakesPriorityOverLocalProperties() {
        val configured = "firebase.apps.googleusercontent.com"
        val previous = "previous.apps.googleusercontent.com"
        assertEquals(configured, webClientId(configured, previous))
        assertEquals(previous, webClientId(null, previous))
        assertFailsWith<MissingWebClientId> { webClientId(null, "null") }
    }

    @Test fun accountPickerErrorReportsGoogleStatusBeforeFirebase() = runTest {
        val intent = Intent()
        every { repo.readGoogleIdToken(intent) } throws ApiException(Status(10))
        val event = async(start = CoroutineStart.UNDISPATCHED) { vm.uiEvent.first() }
        vm.handleIntent(AuthIntent.GoogleAuth(ActivityResult(Activity.RESULT_CANCELED, intent)))
        assertEquals(AuthUIEvent.ShowSnackbar(UIText.StringResource(R.string.auth_error_detail, "google_result/10")), event.await())
        coVerify(exactly = 0) { repo.signInWithToken(any()) }
    }

    @Test fun firebaseRejectionRetainsItsCodeAfterAccountSelection() = runTest {
        val intent = Intent()
        every { repo.readGoogleIdToken(intent) } returns "fixture-token"
        coEvery { repo.signInWithToken("fixture-token") } throws
            FirebaseAuthException("ERROR_OPERATION_NOT_ALLOWED", "test")
        val event = async(start = CoroutineStart.UNDISPATCHED) { vm.uiEvent.first() }
        vm.handleIntent(AuthIntent.GoogleAuth(ActivityResult(Activity.RESULT_OK, intent)))
        assertEquals(AuthUIEvent.ShowSnackbar(UIText.StringResource(R.string.auth_error_detail,
            "firebase_sign_in/ERROR_OPERATION_NOT_ALLOWED")), event.await())
        assertEquals(CustomResult.Error, vm.uiState.value.authResult)
    }
}
