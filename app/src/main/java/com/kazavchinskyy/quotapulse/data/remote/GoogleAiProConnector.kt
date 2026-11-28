package com.kazavchinskyy.quotapulse.data.remote

import com.kazavchinskyy.quotapulse.BuildConfig
import com.kazavchinskyy.quotapulse.domain.model.AccountCredentials
import com.kazavchinskyy.quotapulse.domain.model.QuotaFetchResult
import com.kazavchinskyy.quotapulse.domain.model.SubscriptionAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlin.math.roundToInt

/**
 * Google AI Pro limits as Antigravity shows them (Gemini 5h + weekly windows):
 * 1) refresh the access token (Antigravity OAuth client, refresh token from in-app sign-in or a pasted acp_token.json)
 * 2) POST cloudcode-pa v1internal:loadCodeAssist -> project + paidTier ("Google AI Pro")
 * 3) POST daily-cloudcode-pa v1internal:retrieveUserQuotaSummary -> "gemini-5h" / "gemini-weekly" buckets
 */
class GoogleAiProConnector(
    private val client: OkHttpClient = NetworkDefaults.httpClient,
) : QuotaConnector {

    override suspend fun fetch(
        account: SubscriptionAccount,
        credentials: AccountCredentials,
    ): QuotaFetchOutcome = withContext(Dispatchers.IO) {
        val raw = credentials.accessToken?.trim().orEmpty()
        val blob = if (raw.startsWith("{")) parseGeminiOAuthJson(raw) else null
        val refreshToken = blob?.refreshToken ?: credentials.refreshToken?.trim()
        val clientId = blob?.clientId ?: BuildConfig.ANTIGRAVITY_CLIENT_ID
        val clientSecret = blob?.clientSecret ?: BuildConfig.ANTIGRAVITY_CLIENT_SECRET

        runCatching {
            val freshToken: String? = if (!refreshToken.isNullOrBlank() && clientId.isNotBlank()) {
                val (code, body) = postForm(
                    GoogleLogin.TOKEN_URL,
                    FormBody.Builder()
                        .add("grant_type", "refresh_token")
                        .add("refresh_token", refreshToken)
                        .add("client_id", clientId)
                        .add("client_secret", clientSecret)
                        .build(),
                )
                when (code) {
                    200 -> NetworkDefaults.json.parseToJsonElement(body).jsonObject["access_token"]?.jsonPrimitive?.contentOrNull
                    400, 401 -> return@withContext QuotaFetchOutcome.ReauthRequired("Google sign-in revoked (${googleErrorMessage(body)}) — tap “Sign in with Google”")
                    else -> return@withContext QuotaFetchOutcome.Failure("Google OAuth HTTP $code")
                }
            } else {
                blob?.accessToken ?: raw.takeIf { blob == null && it.isNotEmpty() }
            }
            val accessToken = freshToken ?: return@withContext QuotaFetchOutcome.ReauthRequired("Tap “Sign in with Google”")

            queryQuota(accessToken, credentials.accountOrOrgId)
        }.getOrElse { QuotaFetchOutcome.Failure("Google network error: ${it.message}") }
    }

    private fun queryQuota(accessToken: String, cachedProject: String?): QuotaFetchOutcome {
        val (loadCode, loadBody) = postJson(LOAD_URL, LOAD_BODY, accessToken)
        if (loadCode != 200) return httpOutcome(loadCode, loadBody)
        val info = parseLoadCodeAssistJson(loadBody)
        val project = info?.project ?: cachedProject ?: DEFAULT_PROJECT

        val (code, body) = postJson(SUMMARY_URL, """{"project":"$project"}""", accessToken)
        if (code != 200) return httpOutcome(code, body)
        val parsed = parseQuotaSummaryJson(body)
            ?: return QuotaFetchOutcome.Failure("Google returned no Gemini limits")
        return QuotaFetchOutcome.Success(parsed.copy(detectedPlanName = info?.tier, updatedAccountOrOrgId = project))
    }

    private fun httpOutcome(code: Int, body: String): QuotaFetchOutcome = when (code) {
        401, 403 -> QuotaFetchOutcome.ReauthRequired("Google HTTP $code: ${googleErrorMessage(body)}")
        else -> QuotaFetchOutcome.Failure("Google HTTP $code: ${googleErrorMessage(body)}")
    }

    private fun postJson(url: String, json: String, accessToken: String): Pair<Int, String> =
        execute(
            Request.Builder().url(url)
                .header("Authorization", "Bearer $accessToken")
                .header("User-Agent", USER_AGENT)
                .post(json.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
        )

    private fun postForm(url: String, form: FormBody): Pair<Int, String> =
        execute(Request.Builder().url(url).post(form).build())

    private fun execute(request: Request): Pair<Int, String> =
        client.newCall(request).execute().use { it.code to it.body?.string().orEmpty() }

    data class GeminiOAuthBlob(
        val accessToken: String?,
        val refreshToken: String?,
        val clientId: String?,
        val clientSecret: String?,
    )

    data class CodeAssistInfo(val project: String?, val tier: String?)

    companion object {
        private const val LOAD_URL = "https://cloudcode-pa.googleapis.com/v1internal:loadCodeAssist"
        private const val SUMMARY_URL = "https://daily-cloudcode-pa.googleapis.com/v1internal:retrieveUserQuotaSummary"
        private const val LOAD_BODY = """{"metadata":{"ideType":"ANTIGRAVITY","platform":"PLATFORM_UNSPECIFIED","pluginType":"GEMINI"}}"""
        private const val DEFAULT_PROJECT = "aicode-consumers"
        private const val USER_AGENT = "antigravity/2.24.0 darwin/arm64"

        fun parseGeminiOAuthJson(body: String): GeminiOAuthBlob? = runCatching {
            val root = NetworkDefaults.json.parseToJsonElement(body).jsonObject
            fun field(vararg names: String) = names.firstNotNullOfOrNull { root[it]?.jsonPrimitive?.contentOrNull }
            GeminiOAuthBlob(
                accessToken = field("access_token", "accessToken"),
                refreshToken = field("refresh_token", "refreshToken"),
                clientId = field("client_id"),
                clientSecret = field("client_secret"),
            ).takeIf { it.accessToken != null || it.refreshToken != null }
        }.getOrNull()

        fun parseLoadCodeAssistJson(body: String): CodeAssistInfo? = runCatching {
            val root = NetworkDefaults.json.parseToJsonElement(body).jsonObject
            fun tierName(key: String) = (root[key] as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull
            CodeAssistInfo(
                project = root["cloudaicompanionProject"]?.jsonPrimitive?.contentOrNull,
                tier = tierName("paidTier") ?: tierName("currentTier"),
            )
        }.getOrNull()

        fun parseQuotaSummaryJson(body: String): QuotaFetchResult? = runCatching {
            val root = NetworkDefaults.json.parseToJsonElement(body).jsonObject
            val buckets = (root["groups"] as JsonArray)
                .flatMap { (it.jsonObject["buckets"] as? JsonArray).orEmpty() }
                .map { it.jsonObject }
                .associateBy { it["bucketId"]?.jsonPrimitive?.contentOrNull }
            val fiveHour = buckets["gemini-5h"]
            val weekly = buckets["gemini-weekly"]
            if (fiveHour == null && weekly == null) return null
            QuotaFetchResult(
                primaryUsedPercent = usedPercent(fiveHour) ?: 0,
                primaryResetAtEpochMillis = resetAt(fiveHour),
                secondaryUsedPercent = usedPercent(weekly),
                secondaryResetAtEpochMillis = resetAt(weekly),
            )
        }.getOrNull()

        fun googleErrorMessage(body: String): String = runCatching {
            val error = NetworkDefaults.json.parseToJsonElement(body).jsonObject["error"]
            (error as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull
                ?: error?.jsonPrimitive?.contentOrNull
        }.getOrNull()?.take(160) ?: body.take(160)

        private fun usedPercent(bucket: JsonObject?): Int? =
            bucket?.get("remainingFraction")?.jsonPrimitive?.doubleOrNull
                ?.let { ((1.0 - it.coerceIn(0.0, 1.0)) * 100.0).roundToInt() }

        private fun resetAt(bucket: JsonObject?): Long? =
            NetworkDefaults.parseIsoToEpochMillis(bucket?.get("resetTime")?.jsonPrimitive?.contentOrNull)
    }
}
