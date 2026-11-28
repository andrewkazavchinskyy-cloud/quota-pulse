package com.kazavchinskyy.quotapulse.data.remote

import android.content.Context
import com.kazavchinskyy.quotapulse.domain.model.AccountCredentials
import com.kazavchinskyy.quotapulse.domain.model.BillingCycle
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
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlin.math.roundToInt

/**
 * Fetches Claude Pro / Max 5h + 7d quota utilization via:
 * 1) OAuth usage endpoint: GET https://api.anthropic.com/api/oauth/usage
 * 2) Automatic fallback on HTTP 429: 1-token Haiku probe to POST https://api.anthropic.com/v1/messages
 *    reading real-time `anthropic-ratelimit-unified-5h-utilization` & `7d-utilization` headers
 * 3) Auto-refresh via console.anthropic.com/v1/oauth/token when a refreshToken is available
 * 4) Isolated web session cookie (`sessionKey=sk-ant-sid...`): claude.ai/api/organizations/{orgId}/usage
 *    (Also auto-detects if a user pasted `sk-ant-sid...` or Claude Code JSON into the token field!)
 */
class ClaudeConnector(
    private val client: OkHttpClient = NetworkDefaults.httpClient,
    private val appContext: Context? = null,
) : QuotaConnector {

    override suspend fun fetch(
        account: SubscriptionAccount,
        credentials: AccountCredentials,
    ): QuotaFetchOutcome = withContext(Dispatchers.IO) {
        val rawToken = credentials.accessToken?.trim().orEmpty()
        val rawCookie = credentials.cookieHeader?.trim().orEmpty()

        // Auto-detect if user pasted the entire Claude Code keychain JSON into the token box
        val parsedBlob = if (rawToken.startsWith("{")) parseKeychainJson(rawToken) else null
        var oauthToken = parsedBlob?.accessToken ?: rawToken
        var refreshToken = parsedBlob?.refreshToken ?: credentials.refreshToken?.trim()
        val detectedPlanFromBlob = parsedBlob?.planName

        // Auto-detect if user accidentally pasted a web sessionKey (sk-ant-sid...) into the OAuth Token box
        val effectiveCookie = when {
            rawCookie.isNotEmpty() -> normalizeSessionCookie(rawCookie)
            oauthToken.startsWith("sk-ant-sid") || oauthToken.contains("sessionKey=") -> {
                val c = normalizeSessionCookie(oauthToken)
                oauthToken = ""
                c
            }
            else -> ""
        }

        if (oauthToken.isNotEmpty()) {
            var outcome = fetchViaOAuthWithFallback(oauthToken, detectedPlanFromBlob)

            // Only refresh on genuine 401 (never on 403) so we don't rotate a live token shared with Mac
            if (outcome is QuotaFetchOutcome.ReauthRequired && outcome.reason.contains("(401)") && !refreshToken.isNullOrBlank()) {
                val refreshed = refreshOAuthToken(refreshToken)
                if (refreshed != null) {
                    oauthToken = refreshed.first
                    refreshToken = refreshed.second ?: refreshToken
                    outcome = fetchViaOAuthWithFallback(oauthToken, detectedPlanFromBlob)
                    if (outcome is QuotaFetchOutcome.Success) {
                        return@withContext QuotaFetchOutcome.Success(
                            outcome.result.copy(
                                updatedAccessToken = oauthToken,
                                updatedRefreshToken = refreshToken,
                            )
                        )
                    }
                }
            }

            if (outcome is QuotaFetchOutcome.Success) {
                val res = outcome.result
                return@withContext QuotaFetchOutcome.Success(
                    res.copy(
                        updatedAccessToken = if (parsedBlob != null) oauthToken else res.updatedAccessToken,
                        updatedRefreshToken = if (parsedBlob != null) refreshToken else res.updatedRefreshToken,
                    )
                )
            }

            if (effectiveCookie.isNotEmpty()) {
                return@withContext fetchViaWebSession(effectiveCookie, credentials.accountOrOrgId)
            }
            return@withContext outcome
        }

        if (effectiveCookie.isNotEmpty()) {
            return@withContext fetchViaWebSession(effectiveCookie, credentials.accountOrOrgId)
        }

        QuotaFetchOutcome.ReauthRequired("Войдите в Claude или вставьте OAuth-токен / sessionKey")
    }

    private fun fetchViaOAuthWithFallback(
        token: String,
        detectedPlan: String?,
    ): QuotaFetchOutcome {
        val req = Request.Builder()
            .url("https://api.anthropic.com/api/oauth/usage")
            .header("Authorization", "Bearer $token")
            .header("anthropic-beta", OAUTH_BETA_HEADER)
            .header("Accept", "application/json")
            .header("User-Agent", CLAUDE_CODE_UA)
            .get()
            .build()

        val firstAttempt = runCatching {
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                when (resp.code) {
                    200 -> {
                        val parsed = parseUsageJson(body)
                            ?: return@use QuotaFetchOutcome.Failure("Не удалось разобрать JSON Claude OAuth")
                        QuotaFetchOutcome.Success(
                            parsed.copy(detectedPlanName = detectedPlan ?: parsed.detectedPlanName)
                        )
                    }
                    401 -> QuotaFetchOutcome.ReauthRequired("Токен Claude истёк (401) — обновите JSON из Keychain")
                    403 -> QuotaFetchOutcome.Failure("Claude отклонил проверку (403) — повторит позже")
                    429 -> null // trigger unified rate-limit header fallback via /v1/messages
                    else -> QuotaFetchOutcome.Failure("Claude OAuth HTTP ${resp.code}")
                }
            }
        }.getOrElse { return QuotaFetchOutcome.Failure("Сеть Claude: ${it.message}") }

        if (firstAttempt != null) return firstAttempt

        // /api/oauth/usage returned 429 -> fall back to unified rate-limit headers from a tiny 1-token Haiku probe
        return fetchViaUnifiedHeadersProbe(token, detectedPlan)
    }

    private fun fetchViaUnifiedHeadersProbe(
        token: String,
        detectedPlan: String?,
    ): QuotaFetchOutcome {
        val bodyJson = """{"model":"claude-haiku-4-5-20251001","max_tokens":1,"system":[{"type":"text","text":"You are Claude Code, Anthropic's official CLI for Claude."}],"messages":[{"role":"user","content":"."}]}"""
        val req = Request.Builder()
            .url("https://api.anthropic.com/v1/messages")
            .header("Authorization", "Bearer $token")
            .header("anthropic-version", "2023-06-01")
            .header("anthropic-beta", OAUTH_BETA_HEADER)
            .header("Accept", "application/json")
            .header("User-Agent", CLAUDE_CODE_UA)
            .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        return runCatching {
            client.newCall(req).execute().use { resp ->
                val parsedFromHeaders = parseUnifiedRateLimitHeaders(resp.headers)
                if (parsedFromHeaders != null) {
                    return@use QuotaFetchOutcome.Success(
                        parsedFromHeaders.copy(detectedPlanName = detectedPlan ?: parsedFromHeaders.detectedPlanName)
                    )
                }
                when (resp.code) {
                    401 -> QuotaFetchOutcome.ReauthRequired("Токен Claude истёк (401)")
                    403, 429 -> QuotaFetchOutcome.Failure("Лимит проверок Claude (${resp.code}) — повторю автоматически")
                    else -> QuotaFetchOutcome.Failure("Claude probe HTTP ${resp.code}")
                }
            }
        }.getOrElse { QuotaFetchOutcome.Failure("Сеть Claude probe: ${it.message}") }
    }

    private fun refreshOAuthToken(refreshToken: String): Pair<String, String?>? {
        val payload = """{"grant_type":"refresh_token","refresh_token":"$refreshToken","client_id":"$CLAUDE_OAUTH_CLIENT_ID"}"""
        val req = Request.Builder()
            .url("https://console.anthropic.com/v1/oauth/token")
            .header("Accept", "application/json")
            .header("User-Agent", CLAUDE_CODE_UA)
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        return runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val root = NetworkDefaults.json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val newAccess = root["access_token"]?.jsonPrimitive?.contentOrNull ?: return@use null
                val newRefresh = root["refresh_token"]?.jsonPrimitive?.contentOrNull
                newAccess to newRefresh
            }
        }.getOrNull()
    }

    private suspend fun fetchViaWebSession(cookie: String, cachedOrgId: String?): QuotaFetchOutcome {
        var detectedPlan: String? = null
        val orgId = cachedOrgId?.takeIf { it.isNotBlank() } ?: run {
            val orgReq = Request.Builder()
                .url("https://claude.ai/api/organizations")
                .header("Cookie", cookie)
                .header("Accept", "application/json")
                .header("User-Agent", NetworkDefaults.MOBILE_USER_AGENT)
                .get()
                .build()

            val orgInfo = runCatching {
                client.newCall(orgReq).execute().use { resp ->
                    if (resp.code == 401) {
                        return@fetchViaWebSession QuotaFetchOutcome.ReauthRequired("Сессия Claude истекла (401)")
                    }
                    if (resp.code == 403) {
                        if (appContext != null) {
                            return@fetchViaWebSession ClaudeWebViewFetcher.fetchUsage(appContext, cookie)
                        }
                        return@fetchViaWebSession QuotaFetchOutcome.ReauthRequired("Cloudflare заблокировал Cookie (403)")
                    }
                    if (!resp.isSuccessful) {
                        return@fetchViaWebSession QuotaFetchOutcome.Failure("Claude org HTTP ${resp.code}")
                    }
                    parseChatOrgInfo(resp.body?.string().orEmpty())
                }
            }.getOrElse {
                return QuotaFetchOutcome.Failure("Сеть Claude org: ${it.message}")
            }

            detectedPlan = orgInfo?.second
            orgInfo?.first ?: return QuotaFetchOutcome.ReauthRequired("Не найдена организация Claude — обновите вход")
        }

        val usageReq = Request.Builder()
            .url("https://claude.ai/api/organizations/$orgId/usage")
            .header("Cookie", cookie)
            .header("Accept", "application/json")
            .header("User-Agent", NetworkDefaults.MOBILE_USER_AGENT)
            .get()
            .build()

        return runCatching {
            client.newCall(usageReq).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                when (resp.code) {
                    200 -> {
                        val parsed = parseUsageJson(body)
                            ?: return@use QuotaFetchOutcome.Failure("Не удалось разобрать JSON Claude usage")
                        val billing = parseBilling(
                            getOrNull(cookie, "https://claude.ai/api/stripe/$orgId/upcoming_invoice"),
                            getOrNull(cookie, "https://claude.ai/api/organizations/$orgId/subscription_details"),
                        )
                        QuotaFetchOutcome.Success(
                            parsed.copy(
                                detectedPlanName = detectedPlan ?: parsed.detectedPlanName,
                                updatedAccountOrOrgId = orgId,
                                detectedPriceUsd = billing?.first,
                                detectedBillingCycle = billing?.second,
                            )
                        )
                    }
                    401 -> QuotaFetchOutcome.ReauthRequired("Сессия Claude истекла (401)")
                    403 -> {
                        if (appContext != null) {
                            ClaudeWebViewFetcher.fetchUsage(appContext, cookie)
                        } else {
                            QuotaFetchOutcome.ReauthRequired("Cloudflare заблокировал Cookie (403)")
                        }
                    }
                    else -> QuotaFetchOutcome.Failure("Claude usage HTTP ${resp.code}")
                }
            }
        }.getOrElse { QuotaFetchOutcome.Failure("Сеть Claude: ${it.message}") }
    }

    private fun getOrNull(cookie: String, url: String): String? = runCatching {
        val req = Request.Builder()
            .url(url)
            .header("Cookie", cookie)
            .header("Accept", "application/json")
            .header("User-Agent", NetworkDefaults.MOBILE_USER_AGENT)
            .get()
            .build()
        client.newCall(req).execute().use { if (it.isSuccessful) it.body?.string() else null }
    }.getOrNull()

    data class KeychainOAuthBlob(
        val accessToken: String,
        val refreshToken: String?,
        val planName: String?,
    )

    companion object {
        private const val CLAUDE_CODE_UA = "claude-code/2.1.0"
        private const val OAUTH_BETA_HEADER = "oauth-2025-04-20,claude-code-20250219"
        private const val CLAUDE_OAUTH_CLIENT_ID = "9d1c250a-e61b-44d9-88ed-5944d1962f5e"

        fun normalizeSessionCookie(raw: String): String {
            val trimmed = raw.trim()
            return if (trimmed.startsWith("sk-ant-sid") && !trimmed.contains("=")) {
                "sessionKey=$trimmed"
            } else {
                trimmed
            }
        }

        fun formatClaudePlan(raw: String?): String? {
            val clean = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            return when {
                clean.contains("max_20x") || clean.contains("20x") -> "Max 20x"
                clean.contains("max_5x") || clean.contains("5x") -> "Max 5x"
                clean.contains("max") -> "Max"
                clean.contains("team") -> "Team"
                clean.contains("enterprise") -> "Enterprise"
                clean.contains("pro") -> "Pro"
                else -> clean.replace('_', ' ').replaceFirstChar { it.uppercaseChar() }
            }
        }

        fun parseKeychainJson(body: String): KeychainOAuthBlob? {
            return runCatching {
                val root = NetworkDefaults.json.parseToJsonElement(body).jsonObject
                val oauth = root["claudeAiOauth"] as? JsonObject ?: root
                val access = oauth["accessToken"]?.jsonPrimitive?.contentOrNull
                    ?: oauth["access_token"]?.jsonPrimitive?.contentOrNull
                    ?: return null
                val refresh = oauth["refreshToken"]?.jsonPrimitive?.contentOrNull
                    ?: oauth["refresh_token"]?.jsonPrimitive?.contentOrNull
                val tier = formatClaudePlan(oauth["rateLimitTier"]?.jsonPrimitive?.contentOrNull)
                val sub = formatClaudePlan(oauth["subscriptionType"]?.jsonPrimitive?.contentOrNull)
                val combinedPlan = when {
                    sub != null && tier != null && !sub.equals(tier, ignoreCase = true) -> "$sub · $tier"
                    else -> tier ?: sub
                }
                KeychainOAuthBlob(
                    accessToken = access,
                    refreshToken = refresh,
                    planName = combinedPlan,
                )
            }.getOrNull()
        }

        fun parseUnifiedRateLimitHeaders(headers: Headers): QuotaFetchResult? {
            val util5h = headers["anthropic-ratelimit-unified-5h-utilization"]?.toDoubleOrNull()
            val util7d = headers["anthropic-ratelimit-unified-7d-utilization"]?.toDoubleOrNull()
            if (util5h == null && util7d == null) return null

            val reset5h = headers["anthropic-ratelimit-unified-5h-reset"]?.toLongOrNull()?.let(::toMillis)
            val reset7d = headers["anthropic-ratelimit-unified-7d-reset"]?.toLongOrNull()?.let(::toMillis)

            return QuotaFetchResult(
                primaryUsedPercent = toPercent((util5h ?: 0.0) * 100),
                primaryResetAtEpochMillis = reset5h,
                secondaryUsedPercent = util7d?.let { toPercent(it * 100) },
                secondaryResetAtEpochMillis = reset7d,
            )
        }

        fun parseChatOrgInfo(body: String): Pair<String, String?>? {
            return runCatching {
                val orgs = (NetworkDefaults.json.parseToJsonElement(body) as? JsonArray)
                    ?.map { it.jsonObject } ?: return null
                val org = orgs.firstOrNull { "chat" in capabilitiesOf(it) } ?: orgs.firstOrNull() ?: return null
                val uuid = org["uuid"]?.jsonPrimitive?.contentOrNull ?: return null
                val tier = org["rate_limit_tier"]?.jsonPrimitive?.contentOrNull
                    ?: (org["settings"] as? JsonObject)?.get("rate_limit_tier")?.jsonPrimitive?.contentOrNull
                val plan = if ("claude_pro" in capabilitiesOf(org)) "Pro" else formatClaudePlan(tier)
                uuid to plan
            }.getOrNull()
        }

        // ponytail: next Stripe invoice total (cents, incl. tax); a one-off proration or credit skews it, sum non-proration lines if that bites.
        fun parseBilling(invoiceBody: String?, detailsBody: String?): Pair<Double, BillingCycle>? = runCatching {
            val invoice = NetworkDefaults.json.parseToJsonElement(invoiceBody ?: return null).jsonObject
            if (invoice["currency"]?.jsonPrimitive?.contentOrNull?.lowercase() != "usd") return null
            val cents = invoice["total"]?.jsonPrimitive?.doubleOrNull ?: return null
            val details = NetworkDefaults.json.parseToJsonElement(detailsBody ?: return null).jsonObject
            val cycle = when (details["billing_interval"]?.jsonPrimitive?.contentOrNull) {
                "monthly", "month" -> BillingCycle.MONTHLY
                "yearly", "year" -> BillingCycle.YEARLY
                else -> return null
            }
            cents / 100.0 to cycle
        }.getOrNull()

        fun webSessionErrorOutcome(status: Int, body: String): QuotaFetchOutcome =
            if (status == 401 || "account_session_invalid" in body) {
                QuotaFetchOutcome.ReauthRequired("Сессия Claude истекла — войдите заново")
            } else {
                QuotaFetchOutcome.Failure("Claude HTTP $status: ${body.take(120)}")
            }

        private fun capabilitiesOf(org: JsonObject): List<String> =
            (org["capabilities"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()

        fun parseUsageJson(body: String): QuotaFetchResult? {
            return runCatching {
                val root = NetworkDefaults.json.parseToJsonElement(body).jsonObject
                val fiveHour = root["five_hour"] as? JsonObject
                val sevenDay = root["seven_day"] as? JsonObject

                val primaryRaw = fiveHour?.get("utilization")?.jsonPrimitive?.doubleOrNull
                val secondaryRaw = sevenDay?.get("utilization")?.jsonPrimitive?.doubleOrNull
                if (primaryRaw == null && secondaryRaw == null) return null

                val primaryPct = toPercent(primaryRaw ?: 0.0)
                val secondaryPct = secondaryRaw?.let(::toPercent)

                val primaryReset = NetworkDefaults.parseIsoToEpochMillis(
                    fiveHour?.get("resets_at")?.jsonPrimitive?.contentOrNull
                )
                val secondaryReset = NetworkDefaults.parseIsoToEpochMillis(
                    sevenDay?.get("resets_at")?.jsonPrimitive?.contentOrNull
                )

                QuotaFetchResult(
                    primaryUsedPercent = primaryPct,
                    primaryResetAtEpochMillis = primaryReset,
                    secondaryUsedPercent = secondaryPct,
                    secondaryResetAtEpochMillis = secondaryReset,
                )
            }.getOrNull()
        }

        private fun toMillis(ts: Long): Long = if (ts > 10_000_000_000L) ts else ts * 1000L

        private fun toPercent(value: Double): Int = value.roundToInt().coerceIn(0, 100)
    }
}
