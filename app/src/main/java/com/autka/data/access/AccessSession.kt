package com.autka.data.access

import android.net.Uri
import com.autka.BuildConfig
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.ProviderException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.ResponseTypeValues
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

internal object AutkaAccess {
    private const val HOST = "cargate.travny.workers.dev"
    const val RESOURCE = "https://$HOST"
    const val REDIRECT_URI = "${BuildConfig.APPLICATION_ID}:/oauth/callback"
    private const val ISSUER = "https://travny.cloudflareaccess.com/cdn-cgi/access/oauth"
    // Public OAuth client, Authorization Code with PKCE.
    const val CLIENT_ID = "ff1ba175-574f-4e56-bf05-843146106733"
    const val TOKEN_ENDPOINT = "$ISSUER/token"
    val enabled: Boolean get() = BuildConfig.BACKEND_BASE_URL.trimEnd('/') == RESOURCE

    fun owns(url: HttpUrl): Boolean =
        url.isHttps && url.host == HOST && url.port == 443

    fun authorizationRequest(): AuthorizationRequest {
        val configuration = AuthorizationServiceConfiguration(
            Uri.parse("$ISSUER/authorization"),
            Uri.parse(TOKEN_ENDPOINT),
        )
        return AuthorizationRequest.Builder(configuration, CLIENT_ID, ResponseTypeValues.CODE, Uri.parse(REDIRECT_URI))
            .setNonce(null)
            .setAdditionalParameters(mapOf("resource" to RESOURCE))
            .build()
    }
}

@Serializable
internal class AccessTokens(
    val accessToken: String,
    val refreshToken: String?,
    val expiresAt: Long,
)

@Serializable
private class TokenResponse(
    @SerialName("access_token") val accessToken: String,
    @SerialName("refresh_token") val refreshToken: String? = null,
    @SerialName("token_type") val tokenType: String,
    @SerialName("expires_in") val expiresIn: Long,
)

@Serializable
private class TokenError(val error: String? = null)

@Singleton
class AccessSession @Inject internal constructor(
    private val store: AccessTokenStore,
    private val json: Json,
) {
    private val tokenClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    private val signedInState = MutableStateFlow<Boolean?>(null)
    val signedIn = signedInState.asStateFlow()
    private var tokens: AccessTokens? = null
    private var restored = false

    @Synchronized
    private fun restore() {
        if (restored || !AutkaAccess.enabled) return
        tokens = try {
            withKeystore { store.load() }
        } catch (failure: IOException) {
            signedInState.value = false
            throw failure
        }
        signedInState.value = tokens != null
        restored = true
    }

    @Synchronized
    internal fun signIn(response: AuthorizationResponse) {
        val request = response.request
        val code = response.authorizationCode ?: throw IOException("Missing authorization code")
        val verifier = request.codeVerifier ?: throw IOException("Missing PKCE verifier")
        if (!AutkaAccess.enabled || request.clientId != AutkaAccess.CLIENT_ID ||
            request.redirectUri.toString() != AutkaAccess.REDIRECT_URI ||
            response.state.isNullOrEmpty() || response.state != request.state
        ) {
            throw IOException("Unexpected authorization response")
        }
        val session = requestTokens(
            "grant_type" to "authorization_code",
            "code" to code,
            "code_verifier" to verifier,
            "redirect_uri" to AutkaAccess.REDIRECT_URI,
        )
        replace(session ?: throw IOException("Authorization expired"))
    }

    @Synchronized
    internal fun accessToken(): String? {
        restore()
        val current = tokens ?: return null
        if (current.expiresAt > System.currentTimeMillis() + 30_000) return current.accessToken
        val refresh = current.refreshToken
        val session = if (refresh == null) null else requestTokens(
            "grant_type" to "refresh_token",
            "refresh_token" to refresh,
            previousRefreshToken = refresh,
        )
        replace(session)
        return session?.accessToken
    }

    @Synchronized
    internal fun reject(accessToken: String) {
        val current = tokens ?: return
        if (current.accessToken == accessToken) {
            replace(current.refreshToken?.let { AccessTokens(current.accessToken, it, expiresAt = 0) })
        }
    }

    @Synchronized
    internal fun signOut() = replace(null)

    private fun replace(session: AccessTokens?) {
        withKeystore { store.save(session) }
        tokens = session
        signedInState.value = session != null
        restored = true
    }

    private inline fun <T> withKeystore(block: () -> T): T = try {
        block()
    } catch (failure: GeneralSecurityException) {
        throw IOException("Could not access the encrypted Autka session", failure)
    } catch (failure: ProviderException) {
        throw IOException("Could not access the encrypted Autka session", failure)
    }

    private fun requestTokens(
        vararg parameters: Pair<String, String>,
        previousRefreshToken: String? = null,
    ): AccessTokens? {
        val form = FormBody.Builder()
            .add("client_id", AutkaAccess.CLIENT_ID)
            .add("resource", AutkaAccess.RESOURCE)
        parameters.forEach { (name, value) -> form.add(name, value) }
        val request = Request.Builder()
            .url(AutkaAccess.TOKEN_ENDPOINT)
            .header("Accept", "application/json")
            .post(form.build())
            .build()

        return tokenClient.newCall(request).execute().use { response ->
            val body = response.body.string()
            if (!response.isSuccessful) {
                val error = runCatching { json.decodeFromString<TokenError>(body) }.getOrNull()
                if (response.code == 400 && error?.error == "invalid_grant") return null
                throw IOException("Access token request failed (HTTP ${response.code})")
            }
            val result = try {
                json.decodeFromString<TokenResponse>(body)
            } catch (_: IllegalArgumentException) {
                throw IOException("Invalid Access token response")
            }
            if (!result.tokenType.equals("Bearer", ignoreCase = true) ||
                result.accessToken.isBlank() || result.accessToken.any { it !in '!'..'~' } || result.expiresIn <= 0
            ) {
                throw IOException("Invalid Access token response")
            }
            AccessTokens(
                accessToken = result.accessToken,
                refreshToken = result.refreshToken ?: previousRefreshToken,
                expiresAt = System.currentTimeMillis() + result.expiresIn.coerceAtMost(86_400) * 1000,
            )
        }
    }
}
