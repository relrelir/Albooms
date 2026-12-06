package com.familytv.phone.drive

import android.accounts.Account
import android.content.Context
import android.content.Intent
import com.familytv.shared.drive.DriveClient
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.tasks.await
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Access to the user's Drive with the narrow `drive.file` permission: the app sees only the
 * files it created, and may add files to the family folder by its ID (checked in stage 4).
 *
 * The first time, Google shows its account and consent screens. They come back as a pending
 * intent in the [AuthorizationResult]; the caller launches it and reads the answer with
 * [resultFromIntent]. After that, [requestToken] answers without any screen.
 */
class DriveAccess(context: Context) {

    private val client = Identity.getAuthorizationClient(context.applicationContext)

    private val baseHttp = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()

    /** A token for drive.file. If Google needs the user first, the result carries a pending intent. */
    suspend fun requestToken(accountName: String?): AuthorizationResult {
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(DRIVE_FILE_SCOPE)))
            .apply { accountName?.let { setAccount(Account(it, GOOGLE_ACCOUNT_TYPE)) } }
            .build()
        return client.authorize(request).await()
    }

    /** A token without showing anything, or null when the user must sign in again. For background work. */
    suspend fun silentToken(accountName: String?): String? {
        val result = requestToken(accountName)
        return if (result.hasResolution()) null else result.accessToken
    }

    /** Drops a token Drive rejected, so the next request gets a fresh one. */
    suspend fun clearToken(token: String) {
        client.clearToken(ClearTokenRequest.builder().setToken(token).build()).await()
    }

    /** Reads the answer of Google's screens. Throws ApiException if the user did not approve. */
    fun resultFromIntent(data: Intent?): AuthorizationResult = client.getAuthorizationResultFromIntent(data)

    /** A Drive client that sends [accessToken] with every request. */
    fun drive(accessToken: String): DriveClient = DriveClient(
        baseHttp.newBuilder()
            .addInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder()
                        .header("Authorization", "Bearer $accessToken")
                        .build(),
                )
            }
            .build(),
    )

    companion object {
        const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        private const val GOOGLE_ACCOUNT_TYPE = "com.google"
    }
}
