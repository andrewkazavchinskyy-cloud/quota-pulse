package com.kazavchinskyy.quotapulse.data.remote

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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlin.math.roundToInt

/**
 * Tracks Google AI Pro / Gemini CLI quotas via Google's Cloud Code Assist internal quota endpoint:
 * 1) Accepts pasted `~/.gemini/oauth_creds.json` (with access_token + refresh_token) OR a Bearer `ya29...` token
 * 2) POST https://cloudcode-pa.googleapis.com/v1internal:loadCodeAssist (resolves project & tier)
 * 3) POST https://cloudcode-pa.googleapis.com/v1internal:retrieveUserQuota (Pro & Flash remainingFraction + resetTime)
 */
class GoogleAiProConnector(
    private val client: OkHttpClient = NetworkDefaults.httpClient,
) : QuotaConnector {

    override suspend fun fetch(
        account: SubscriptionAccount,
        credentials: AccountCredentials,
    ): QuotaFetchOutcome = withContext(Dispatchers.IO) {
        val raw = credentials.accessToken?.trim().orEmpty()
        val parsedBlob = if (raw.startsWith("{")) parseGeminiOAuthJson(raw) else null
        var accessToken = parsedBlob?.accessToken ?: raw
        val refreshToken = parsedBlob?.refreshToken ?: credentials.refreshToken?.trim()
        val clientId = parsedBlob?.clientId
        val clientSecret = parsedBlob?.clientSecret

        if (accessToken.isEmpty()) {
            return@withContext QuotaFetchOutcome.ReauthRequired(
                "Вставьте JSON из ~/.gemini/oauth_creds.json или Google OAuth токен (ya29...)"
            )
        }

        var outcome = queryCloudCodeQuota(accessToken, credentials.accountOrOrgId)
        if (outcome is QuotaFetchOutcome.ReauthRequired && !refreshToken.isNullOrBlank() && !clientId.isNullOrBlank()) {
            val refreshed = refreshGoogleToken(refreshToken, clientId, clientSecret)
            if (refreshed != null) {
                accessToken = refreshed
                outcome = queryCloudCodeQuota(accessToken, credentials.accountOrOrgId)
            }
        }

        if (outcome is QuotaFetchOutcome.Success) {
            return@withContext QuotaFetchOutcome.Success(
                outcome.result.copy(
                    updatedAccessToken = if (parsedBlob != null || accessToken != raw) accessToken else null,
                    updatedRefreshToken = refreshToken,
                )
            )
        }
        outcome
    }

    private fun queryCloudCodeQuota(
        accessToken: String,
        cachedProject: String?,
    ): QuotaFetchOutcome {
        val loadPayload = """{"metadata":{"ideType":"GEMINI_CLI","platform":"PLATFORM_UNSPECIFIED","pluginType":"GEMINI"}}"""
            .toRequestBody("application/json; charset=utf-8".toMediaType())

        var projectId = cachedProject?.takeIf { it.isNotBlank() }
        var detectedTier: String? = null

        val loadReq = Request.Builder()
            .url("https://cloudcode-pa.googleapis.com/v1internal:loadCodeAssist")
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .post(loadPayload)
            .build()

        runCatching {
            client.newCall(loadReq).execute().use { resp ->
                if (resp.code == 401) {
                    return QuotaFetchOutcome.ReauthRequired("Токен Google истёк (401) — обновите ~/.gemini/oauth_creds.json")
                }
                if (resp.isSuccessful) {
                    val info = parseLoadCodeAssistJson(resp.body?.string().orEmpty())
                    if (info?.first != null) projectId = info.first
                    if (info?.second != null) detectedTier = info.second
                }
            }
        }

        val quotaPayload = if (!projectId.isNullOrBlank()) {
            """{"project":"$projectId"}"""
        } else {
            "{}"
        }.toRequestBody("application/json; charset=utf-8".toMediaType())

        val quotaReq = Request.Builder()
            .url("https://cloudcode-pa.googleapis.com/v1internal:retrieveUserQuota")
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .post(quotaPayload)
            .build()

        return runCatching {
            client.newCall(quotaReq).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                when (resp.code) {
                    200 -> {
                        val parsed = parseRetrieveUserQuotaJson(body)
                            ?: return@use QuotaFetchOutcome.Failure("Не удалось разобрать квоты Google AI")
                        QuotaFetchOutcome.Success(
                            parsed.copy(
                                detectedPlanName = detectedTier ?: parsed.detectedPlanName,
                                updatedAccountOrOrgId = projectId,
                            )
                        )
                    }
                    401, 403 -> QuotaFetchOutcome.ReauthRequired("Токен Google истёк (${resp.code})")
                    else -> QuotaFetchOutcome.Failure("Google Quota HTTP ${resp.code}")
                }
            }
        }.getOrElse { QuotaFetchOutcome.Failure("Сеть Google: ${it.message}") }
    }

    private fun refreshGoogleToken(
        refreshToken: String,
        clientId: String,
        clientSecret: String?,
    ): String? {
        val form = buildString {
            append("grant_type=refresh_token")
            append("&refresh_token=").append(refreshToken)
            append("&client_id=").append(clientId)
            if (!clientSecret.isNullOrBlank()) append("&client_secret=").append(clientSecret)
        }
        val req = Request.Builder()
            .url("https://oauth2.googleapis.com/token")
            .post(form.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
            .build()
        return runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val root = NetworkDefaults.json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                root["access_token"]?.jsonPrimitive?.contentOrNull
            }
        }.getOrNull()
    }

    data class GeminiOAuthBlob(
        val accessToken: String,
        val refreshToken: String?,
        val clientId: String?,
        val clientSecret: String?,
    )

    companion object {
        fun parseGeminiOAuthJson(body: String): GeminiOAuthBlob? {
            return runCatching {
                val root = NetworkDefaults.json.parseToJsonElement(body).jsonObject
                val access = root["access_token"]?.jsonPrimitive?.contentOrNull
                    ?: root["accessToken"]?.jsonPrimitive?.contentOrNull
                    ?: return null
                GeminiOAuthBlob(
                    accessToken = access,
                    refreshToken = root["refresh_token"]?.jsonPrimitive?.contentOrNull
                        ?: root["refreshToken"]?.jsonPrimitive?.contentOrNull,
                    clientId = root["client_id"]?.jsonPrimitive?.contentOrNull,
                    clientSecret = root["client_secret"]?.jsonPrimitive?.contentOrNull,
                )
            }.getOrNull()
        }

        fun parseLoadCodeAssistJson(body: String): Pair<String?, String?>? {
            return runCatching {
                val root = NetworkDefaults.json.parseToJsonElement(body).jsonObject
                val project = root["cloudaicompanionProject"]?.jsonPrimitive?.contentOrNull
                val paidTier = (root["paidTier"] as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull
                val currentTier = (root["currentTier"] as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull
                val tierLabel = when {
                    paidTier?.contains("ultra", ignoreCase = true) == true -> "AI Ultra"
                    paidTier?.contains("pro", ignoreCase = true) == true -> "AI Pro"
                    paidTier != null -> paidTier
                    currentTier?.contains("pro", ignoreCase = true) == true -> "AI Pro"
                    currentTier?.contains("standard", ignoreCase = true) == true -> "Standard"
                    else -> null
                }
                project to tierLabel
            }.getOrNull()
        }

        fun parseRetrieveUserQuotaJson(body: String): QuotaFetchResult? {
            return runCatching {
                val root = NetworkDefaults.json.parseToJsonElement(body).jsonObject
                val buckets = root["buckets"] as? JsonArray ?: return null
                if (buckets.isEmpty()) return null

                var proUsed: Int? = null
                var proReset: Long? = null
                var flashUsed: Int? = null
                var flashReset: Long? = null
                var fallbackUsed: Int? = null
                var fallbackReset: Long? = null

                buckets.forEach { elem ->
                    val b = elem as? JsonObject ?: return@forEach
                    val model = b["modelId"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
                    // Track ONLY Gemini models, ignoring third-party model buckets
                    if (!model.contains("gemini")) return@forEach
                    val rem = b["remainingFraction"]?.jsonPrimitive?.doubleOrNull ?: return@forEach
                    val used = ((1.0 - rem.coerceIn(0.0, 1.0)) * 100.0).roundToInt().coerceIn(0, 100)
                    val reset = NetworkDefaults.parseIsoToEpochMillis(b["resetTime"]?.jsonPrimitive?.contentOrNull)

                    when {
                        model.contains("pro") -> {
                            if (proUsed == null || used > proUsed!!) {
                                proUsed = used
                                proReset = reset
                            }
                        }
                        model.contains("flash") -> {
                            if (flashUsed == null || used > flashUsed!!) {
                                flashUsed = used
                                flashReset = reset
                            }
                        }
                        else -> {
                            if (fallbackUsed == null || used > fallbackUsed!!) {
                                fallbackUsed = used
                                fallbackReset = reset
                            }
                        }
                    }
                }

                if (proUsed == null && flashUsed == null && fallbackUsed == null) return null

                QuotaFetchResult(
                    primaryUsedPercent = proUsed ?: fallbackUsed ?: flashUsed ?: 0,
                    primaryResetAtEpochMillis = proReset ?: fallbackReset ?: flashReset,
                    secondaryUsedPercent = flashUsed,
                    secondaryResetAtEpochMillis = flashReset,
                )
            }.getOrNull()
        }
    }
}
