package com.kazavchinskyy.quotapulse.data.remote

import com.kazavchinskyy.quotapulse.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

data class GoogleTokens(
    val accessToken: String,
    val refreshToken: String,
    val email: String?,
)

/**
 * Google sign-in with the Antigravity OAuth client, entirely on the phone:
 * system browser (Google blocks WebView sign-in) -> loopback redirect to this app -> PKCE code exchange.
 * The client only accepts loopback redirects (custom URI schemes are rejected).
 */
class GoogleLogin private constructor(
    private val server: ServerSocket,
    private val verifier: String,
    private val state: String,
    private val client: OkHttpClient,
) {
    private val redirectUri = "http://$LOOPBACK:${server.localPort}/"

    val authUrl: String = AUTH_URL.toHttpUrl().newBuilder()
        .addQueryParameter("client_id", BuildConfig.ANTIGRAVITY_CLIENT_ID)
        .addQueryParameter("redirect_uri", redirectUri)
        .addQueryParameter("response_type", "code")
        .addQueryParameter("scope", SCOPES)
        .addQueryParameter("access_type", "offline")
        .addQueryParameter("prompt", "consent select_account")
        .addQueryParameter("state", state)
        .addQueryParameter("code_challenge", challengeFor(verifier))
        .addQueryParameter("code_challenge_method", "S256")
        .build()
        .toString()

    suspend fun awaitTokens(): Result<GoogleTokens> = withContext(Dispatchers.IO) {
        runCatching { exchange(awaitCode()) }.also { server.close() }
    }

    private fun awaitCode(): String {
        server.soTimeout = TIMEOUT_MS
        while (true) {
            server.accept().use { socket ->
                socket.soTimeout = 10_000
                val requestLine = runCatching { socket.getInputStream().bufferedReader().readLine() }.getOrNull().orEmpty()
                val result = parseCallback(requestLine, state)
                val page = when {
                    result == null -> "QuotaPulse"
                    result.isSuccess -> SUCCESS_PAGE
                    else -> "<h2>Вход не выполнен</h2><p>Вернитесь в QuotaPulse.</p>"
                }
                val body = "<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width'>" +
                    "<body style='font-family:sans-serif;padding:24px'>$page</body>"
                val bytes = body.toByteArray()
                socket.getOutputStream().write(
                    "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray() + bytes
                )
                if (result != null) return result.getOrThrow()
            }
        }
    }

    private fun exchange(code: String): GoogleTokens {
        val form = FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("code", code)
            .add("redirect_uri", redirectUri)
            .add("client_id", BuildConfig.ANTIGRAVITY_CLIENT_ID)
            .add("client_secret", BuildConfig.ANTIGRAVITY_CLIENT_SECRET)
            .add("code_verifier", verifier)
            .build()
        val request = Request.Builder().url(TOKEN_URL).post(form).build()
        client.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            check(resp.isSuccessful) { "Google OAuth HTTP ${resp.code}: ${GoogleAiProConnector.googleErrorMessage(body)}" }
            val root = NetworkDefaults.json.parseToJsonElement(body).jsonObject
            fun field(name: String) = root[name]?.jsonPrimitive?.contentOrNull
            return GoogleTokens(
                accessToken = checkNotNull(field("access_token")) { "Google не выдал access token" },
                refreshToken = checkNotNull(field("refresh_token")) { "Google не выдал refresh token" },
                email = emailFromIdToken(field("id_token")),
            )
        }
    }

    companion object {
        const val TOKEN_URL = "https://oauth2.googleapis.com/token"
        private const val AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth"
        private const val SCOPES = "https://www.googleapis.com/auth/cloud-platform " +
            "https://www.googleapis.com/auth/userinfo.email https://www.googleapis.com/auth/aicode openid"
        private const val TIMEOUT_MS = 5 * 60_000
        private const val SUCCESS_PAGE = "<h2>Google подключён</h2><p>Можно вернуться в QuotaPulse.</p>" +
            "<p><a href='intent://#Intent;package=com.kazavchinskyy.quotapulse;action=android.intent.action.MAIN;" +
            "category=android.intent.category.LAUNCHER;end'>Открыть QuotaPulse</a></p>"

        val isConfigured: Boolean
            get() = BuildConfig.ANTIGRAVITY_CLIENT_ID.isNotBlank() && BuildConfig.ANTIGRAVITY_CLIENT_SECRET.isNotBlank()

        // Android's getLoopbackAddress() is ::1, but the redirect goes to IPv4 127.0.0.1, so bind that explicitly.
        private const val LOOPBACK = "127.0.0.1"

        fun start(client: OkHttpClient = NetworkDefaults.httpClient): GoogleLogin =
            GoogleLogin(ServerSocket(0, 1, InetAddress.getByName(LOOPBACK)), randomToken(), randomToken(), client)

        /** null: not an OAuth redirect (favicon, preconnect); success: auth code; failure: denied or forged. */
        fun parseCallback(requestLine: String, expectedState: String): Result<String>? {
            val query = requestLine.split(' ').getOrNull(1)?.substringAfter('?', "") ?: return null
            val params = query.split('&').mapNotNull {
                val (k, v) = it.split('=', limit = 2).takeIf { kv -> kv.size == 2 } ?: return@mapNotNull null
                k to URLDecoder.decode(v, "UTF-8")
            }.toMap()
            val code = params["code"]
            val error = params["error"]
            return when {
                code == null && error == null -> null
                params["state"] != expectedState -> Result.failure(IllegalStateException("неверный state"))
                error != null -> Result.failure(IllegalStateException(error))
                else -> Result.success(code!!)
            }
        }

        fun emailFromIdToken(idToken: String?): String? = runCatching {
            val payload = String(Base64.getUrlDecoder().decode(idToken!!.split('.')[1]))
            NetworkDefaults.json.parseToJsonElement(payload).jsonObject["email"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()

        private fun randomToken(): String = ByteArray(32).also { SecureRandom().nextBytes(it) }
            .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

        private fun challengeFor(verifier: String): String =
            Base64.getUrlEncoder().withoutPadding()
                .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
    }
}
