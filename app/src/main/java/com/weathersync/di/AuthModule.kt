package com.weathersync.di

import android.content.Context
import com.google.android.gms.auth.api.identity.BeginSignInRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.SignInClient
import com.google.firebase.auth.ktx.auth
import com.google.firebase.ktx.Firebase
import com.weathersync.BuildConfig
import com.weathersync.features.auth.domain.GoogleAuthRepository
import com.weathersync.features.auth.presentation.AuthViewModel
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module


private fun getOneTapClient(context: Context): SignInClient = Identity.getSignInClient(context)
internal fun webClientId(configuredId: String?, legacyId: String?): String =
    listOfNotNull(configuredId, legacyId).map(String::trim).firstOrNull {
        it.endsWith(".apps.googleusercontent.com")
    } ?: throw MissingWebClientId()

internal class MissingWebClientId : IllegalStateException()

private fun getSignInRequest(context: Context): BeginSignInRequest {
    // The full app receives this resource from the Google Services plugin. localDemo has no Firebase resources.
    val id = context.resources.getIdentifier("default_web_client_id", "string", context.packageName)
    val configuredId = if (id == 0) null else context.getString(id)
    return BeginSignInRequest.Builder()
        .setGoogleIdTokenRequestOptions(
            BeginSignInRequest.GoogleIdTokenRequestOptions.builder()
                .setSupported(true)
                .setServerClientId(webClientId(configuredId, BuildConfig.WEB_CLIENT_ID))
                .setFilterByAuthorizedAccounts(false)
                .build()
        )
        .setAutoSelectEnabled(true)
        .build()
}

val authModule = module {
    factory { AuthViewModel(
        googleAuthRepository = get(),
        analyticsManager = get()) }
    factory { GoogleAuthRepository(
        auth = Firebase.auth,
        oneTapClient = getOneTapClient(androidContext()),
        beginSignInRequest = { getSignInRequest(androidContext()) }) }
}