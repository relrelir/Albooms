package com.familytv.tv.drive

import android.content.Context
import android.util.Log
import okhttp3.FormBody
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import kotlin.math.abs

/** The TV's service account key, built into the APK from secrets/tv-service-account.json. */
data class ServiceAccountKey(
    val clientEmail: String,
    val privateKeyId: String,
    val privateKeyPem: String,
) {
    companion object {
        const val ASSET_NAME = "tv_service_account.json"

        /** Null when this build has no key (see tv/build.gradle.kts). */
        fun fromAssets(context: Context): ServiceAccountKey? = try {
            val json = context.assets.open(ASSET_NAME).bufferedReader().use { JSONObject(it.readText()) }
            ServiceAccountKey(
                clientEmail = json.getString("client_email"),
                privateKeyId = json.getString("private_key_id"),
                privateKeyPem = json.getString("private_key"),
            )
        } catch (e: IOException) {
            null
        } catch (e: JSONException) {
            Log.w(TAG, "The service account key in the APK is not valid", e)
            null
        }
    }
}

/**
 * Gets read-only Drive access tokens for the service account: it signs a JWT with the key and
 * swaps it at Google's token endpoint. A token lasts an hour and is reused until shortly before then.
 */
class ServiceAccountTokens(
    private val key: ServiceAccountKey,
    /** A client without [DriveAuthInterceptor], so token requests don't loop. */
    private val http: OkHttpClient,
) {
    private var token: String? = null
    private var expiresAtMillis = 0L

    /** Google's clock minus ours. TVs often have a wrong clock, and Google rejects JWTs from the "future". */
    private var clockOffsetMillis = 0L

    private val privateKey: PrivateKey by lazy { parsePrivateKey(key.privateKeyPem) }

    @Synchronized
    fun token(): String {
        val cached = token
        if (cached != null && System.currentTimeMillis() < expiresAtMillis - 60_000) return cached
        return try {
            fetch(retryWithServerClock = true)
        } catch (e: GeneralSecurityException) {
            throw IOException("Could not sign the token request", e)
        } catch (e: JSONException) {
            throw IOException("Google sent an unreadable token", e)
        }
    }

    @Synchronized
    fun invalidate() {
        token = null
    }

    private fun fetch(retryWithServerClock: Boolean): String {
        val form = FormBody.Builder()
            .add("grant_type", "urn:ietf:params:oauth:grant-type:jwt-bearer")
            .add("assertion", signedJwt())
            .build()
        http.newCall(Request.Builder().url(TOKEN_URL).post(form).build()).execute().use { response ->
            val body = response.body.string()
            if (!response.isSuccessful) {
                // A wrong TV clock makes the JWT look expired or not yet valid: retry once on Google's clock.
                val serverDate = response.headers.getDate("Date")
                if (retryWithServerClock && response.code == 400 && serverDate != null) {
                    val offset = serverDate.time - System.currentTimeMillis()
                    if (abs(offset - clockOffsetMillis) > 60_000) {
                        clockOffsetMillis = offset
                        Log.i(TAG, "TV clock is off by ${offset / 1000}s; retrying the token request")
                        return fetch(retryWithServerClock = false)
                    }
                }
                throw IOException("Token request failed (${response.code}): ${body.take(200)}")
            }
            val json = JSONObject(body)
            val value = json.getString("access_token")
            token = value
            expiresAtMillis = System.currentTimeMillis() + json.optLong("expires_in", 3600) * 1000
            return value
        }
    }

    private fun signedJwt(): String {
        val now = (System.currentTimeMillis() + clockOffsetMillis) / 1000 - 30
        val header = JSONObject()
            .put("alg", "RS256")
            .put("typ", "JWT")
            .put("kid", key.privateKeyId)
        val claims = JSONObject()
            .put("iss", key.clientEmail)
            .put("scope", DRIVE_READONLY_SCOPE)
            .put("aud", TOKEN_URL)
            .put("iat", now)
            .put("exp", now + 3600)
        val input = base64Url(header.toString().toByteArray()) + "." + base64Url(claims.toString().toByteArray())
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(privateKey)
            update(input.toByteArray())
            sign()
        }
        return input + "." + base64Url(signature)
    }

    private companion object {
        const val TOKEN_URL = "https://oauth2.googleapis.com/token"
        const val DRIVE_READONLY_SCOPE = "https://www.googleapis.com/auth/drive.readonly"

        fun base64Url(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

        fun parsePrivateKey(pem: String): PrivateKey {
            val der = pem
                .replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replace(Regex("\\s"), "")
            return KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(der)))
        }
    }
}

/** Adds the service account's token to Drive API calls, and fetches a new one once if Drive says it expired. */
class DriveAuthInterceptor(private val tokens: ServiceAccountTokens) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        // Drive's resized copies (lh3.googleusercontent.com) are signed links and need no token.
        if (request.url.host != DRIVE_API_HOST) return chain.proceed(request)

        val first = chain.proceed(request.withToken(tokens.token()))
        if (first.code != 401) return first
        first.close()
        tokens.invalidate()
        return chain.proceed(request.withToken(tokens.token()))
    }

    private fun Request.withToken(token: String): Request =
        newBuilder().header("Authorization", "Bearer $token").build()

    private companion object {
        const val DRIVE_API_HOST = "www.googleapis.com"
    }
}

private const val TAG = "FamilyTv"
