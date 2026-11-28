package com.kazavchinskyy.quotapulse.data.remote

import com.kazavchinskyy.quotapulse.domain.model.AccountCredentials
import com.kazavchinskyy.quotapulse.domain.model.QuotaFetchResult
import com.kazavchinskyy.quotapulse.domain.model.SubscriptionAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.math.roundToInt

/**
 * Fetches ChatGPT Plus / Pro / Team usage windows and subscription status via:
 * 1) GET https://chatgpt.com/api/auth/session (refreshes accessToken using isolated cookie)
 * 2) GET https://chatgpt.com/backend-api/wham/usage (primary & secondary rate-limit windows)
 * 3) Best-effort GET https://chatgpt.com/backend-api/subscriptions (renewal date detection)
 */
class ChatGptConnector(
    private val client: OkHttpClient = NetworkDefaults.httpClient,
) : QuotaConnector {

    override suspend fun fetch(
        account: SubscriptionAccount,
        credentials: AccountCredentials,
    ): QuotaFetchOutcome = withContext(Dispatchers.IO) {
        var token = credentials.accessToken?.trim().orEmpty()
        var accountId = credentials.accountOrOrgId?.trim()
        val cookie = credentials.cookieHeader?.trim().orEmpty()

        if (token.isEmpty() && cookie.isNotEmpty()) {
            val session = refreshSessionToken(cookie)
            if (session == null) {
                return@withContext QuotaFetchOutcome.ReauthRequired("Сессия ChatGPT истекла — обновите вход")
            }
            token = session.first
            if (accountId.isNullOrBlank()) accountId = session.second
        }

        if (token.isEmpty()) {
            return@withContext QuotaFetchOutcome.ReauthRequired("Войдите в ChatGPT для получения квот")
        }

        var outcome = queryWhamUsage(token, accountId, cookie)
        if (outcome is QuotaFetchOutcome.ReauthRequired && cookie.isNotEmpty()) {
            val refreshed = refreshSessionToken(cookie)
            if (refreshed != null) {
                token = refreshed.first
                if (accountId.isNullOrBlank()) accountId = refreshed.second
                outcome = queryWhamUsage(token, accountId, cookie)
            }
        }
        outcome
    }

    private fun refreshSessionToken(cookie: String): Pair<String, String?>? {
        val req = Request.Builder()
            .url("https://chatgpt.com/api/auth/session")
            .header("Cookie", cookie)
            .header("Accept", "application/json")
            .header("User-Agent", NetworkDefaults.MOBILE_USER_AGENT)
            .get()
            .build()

        return runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                parseAuthSessionJson(resp.body?.string().orEmpty())
            }
        }.getOrNull()
    }

    private fun queryWhamUsage(
        token: String,
        accountId: String?,
        cookie: String,
    ): QuotaFetchOutcome {
        val reqBuilder = Request.Builder()
            .url("https://chatgpt.com/backend-api/wham/usage")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .header("User-Agent", NetworkDefaults.MOBILE_USER_AGENT)
            .get()
        if (!accountId.isNullOrBlank()) {
            reqBuilder.header("ChatGPT-Account-Id", accountId)
        }
        if (cookie.isNotEmpty()) {
            reqBuilder.header("Cookie", cookie)
        }

        return runCatching {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                when (resp.code) {
                    200 -> {
                        val subBody = fetchSubscriptionsBestEffort(token, accountId, cookie)
                        val parsed = parseWhamUsageJson(body, subBody)
                            ?: return@use QuotaFetchOutcome.Failure("Не удалось разобрать JSON ChatGPT usage")
                        QuotaFetchOutcome.Success(
                            parsed.copy(
                                updatedAccessToken = token,
                                updatedAccountOrOrgId = accountId ?: parsed.updatedAccountOrOrgId,
                            )
                        )
                    }
                    401, 403 -> QuotaFetchOutcome.ReauthRequired("Токен ChatGPT истёк (${resp.code})")
                    else -> QuotaFetchOutcome.Failure("ChatGPT HTTP ${resp.code}")
                }
            }
        }.getOrElse { QuotaFetchOutcome.Failure("Сеть ChatGPT: ${it.message}") }
    }

    private fun fetchSubscriptionsBestEffort(
        token: String,
        accountId: String?,
        cookie: String,
    ): String? {
        val reqBuilder = Request.Builder()
            .url("https://chatgpt.com/backend-api/subscriptions")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .header("User-Agent", NetworkDefaults.MOBILE_USER_AGENT)
            .get()
        if (!accountId.isNullOrBlank()) reqBuilder.header("ChatGPT-Account-Id", accountId)
        if (cookie.isNotEmpty()) reqBuilder.header("Cookie", cookie)

        return runCatching {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull()
    }

    companion object {
        fun parseAuthSessionJson(body: String): Pair<String, String?>? {
            return runCatching {
                val root = NetworkDefaults.json.parseToJsonElement(body).jsonObject
                val accessToken = root["accessToken"]?.jsonPrimitive?.contentOrNull ?: return null
                val accountObj = root["account"] as? JsonObject
                val accountId = accountObj?.get("id")?.jsonPrimitive?.contentOrNull
                    ?: root["account_id"]?.jsonPrimitive?.contentOrNull
                accessToken to accountId
            }.getOrNull()
        }

        fun parseWhamUsageJson(
            usageBody: String,
            subscriptionsBody: String? = null,
            nowEpochMillis: Long = System.currentTimeMillis(),
        ): QuotaFetchResult? {
            return runCatching {
                val root = NetworkDefaults.json.parseToJsonElement(usageBody).jsonObject
                val rateLimit = root["rate_limit"] as? JsonObject ?: return null
                val primary = rateLimit["primary_window"] as? JsonObject
                val secondary = rateLimit["secondary_window"] as? JsonObject

                val primaryPct = primary?.get("used_percent")?.jsonPrimitive?.doubleOrNull
                    ?.roundToInt()?.coerceIn(0, 100) ?: 0
                val secondaryPct = secondary?.get("used_percent")?.jsonPrimitive?.doubleOrNull
                    ?.roundToInt()?.coerceIn(0, 100)

                val primaryReset = parseWindowReset(primary, nowEpochMillis)
                val secondaryReset = parseWindowReset(secondary, nowEpochMillis)
                val planType = root["plan_type"]?.jsonPrimitive?.contentOrNull
                    ?.replaceFirstChar { it.uppercaseChar() }
                val accountId = root["account_id"]?.jsonPrimitive?.contentOrNull
                val renewalMillis = subscriptionsBody?.let(::parseSubscriptionRenewalMillis)

                QuotaFetchResult(
                    primaryUsedPercent = primaryPct,
                    primaryResetAtEpochMillis = primaryReset,
                    secondaryUsedPercent = secondaryPct,
                    secondaryResetAtEpochMillis = secondaryReset,
                    detectedPlanName = planType,
                    detectedRenewsAtEpochMillis = renewalMillis,
                    updatedAccountOrOrgId = accountId,
                )
            }.getOrNull()
        }

        private fun parseWindowReset(window: JsonObject?, nowEpochMillis: Long): Long? {
            if (window == null) return null
            val resetAtSec = window["reset_at"]?.jsonPrimitive?.longOrNull
            if (resetAtSec != null && resetAtSec > 0) {
                return if (resetAtSec > 10_000_000_000L) resetAtSec else resetAtSec * 1000L
            }
            val resetAfterSec = window["reset_after_seconds"]?.jsonPrimitive?.longOrNull
            if (resetAfterSec != null && resetAfterSec > 0) {
                return nowEpochMillis + resetAfterSec * 1000L
            }
            return null
        }

        private fun parseSubscriptionRenewalMillis(body: String): Long? {
            return runCatching {
                val root = NetworkDefaults.json.parseToJsonElement(body).jsonObject
                val iso = root["active_until"]?.jsonPrimitive?.contentOrNull
                    ?: root["current_period_end"]?.jsonPrimitive?.contentOrNull
                NetworkDefaults.parseIsoToEpochMillis(iso)
            }.getOrNull()
        }
    }
}
