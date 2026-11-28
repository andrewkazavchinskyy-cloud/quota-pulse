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
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.math.roundToInt

/**
 * Fetches Claude Pro / Max 5h + 7d quota utilization via:
 * 1) Official OAuth usage endpoint: GET https://api.anthropic.com/api/oauth/usage
 * 2) Isolated web session cookie: GET https://claude.ai/api/organizations/{orgId}/usage
 */
class ClaudeConnector(
    private val client: OkHttpClient = NetworkDefaults.httpClient,
) : QuotaConnector {

    override suspend fun fetch(
        account: SubscriptionAccount,
        credentials: AccountCredentials,
    ): QuotaFetchOutcome = withContext(Dispatchers.IO) {
        val oauthToken = credentials.accessToken?.trim().orEmpty()
        val cookie = credentials.cookieHeader?.trim().orEmpty()

        if (oauthToken.isNotEmpty()) {
            val oauthOutcome = fetchViaOAuth(oauthToken)
            if (oauthOutcome is QuotaFetchOutcome.Success || cookie.isEmpty()) {
                return@withContext oauthOutcome
            }
            // If OAuth is throttled (429) or expired and we also have a web cookie, fall back cleanly.
            return@withContext fetchViaWebSession(cookie, credentials.accountOrOrgId)
        }

        if (cookie.isNotEmpty()) {
            val normalizedCookie = if (cookie.startsWith("sk-ant-sid") && !cookie.contains("=")) {
                "sessionKey=$cookie"
            } else {
                cookie
            }
            return@withContext fetchViaWebSession(normalizedCookie, credentials.accountOrOrgId)
        }

        QuotaFetchOutcome.ReauthRequired("Войдите в Claude или вставьте OAuth-токен")
    }

    private fun fetchViaOAuth(token: String): QuotaFetchOutcome {
        val req = Request.Builder()
            .url("https://api.anthropic.com/api/oauth/usage")
            .header("Authorization", "Bearer $token")
            .header("anthropic-beta", "oauth-2025-04-20")
            .header("Accept", "application/json")
            .header("User-Agent", "claude-code/2.1.0")
            .get()
            .build()

        return runCatching {
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                when (resp.code) {
                    200 -> {
                        val parsed = parseUsageJson(body)
                            ?: return@use QuotaFetchOutcome.Failure("Не удалось разобрать JSON Claude OAuth")
                        QuotaFetchOutcome.Success(parsed)
                    }
                    401, 403 -> QuotaFetchOutcome.ReauthRequired("Токен Claude истёк (${resp.code})")
                    429 -> QuotaFetchOutcome.Failure("Claude временно ограничил частоту проверок (429) — обновится позже или добавь Cookie sessionKey")
                    else -> QuotaFetchOutcome.Failure("Claude OAuth HTTP ${resp.code}")
                }
            }
        }.getOrElse { QuotaFetchOutcome.Failure("Сеть Claude: ${it.message}") }
    }

    private fun fetchViaWebSession(cookie: String, cachedOrgId: String?): QuotaFetchOutcome {
        val orgId = cachedOrgId?.takeIf { it.isNotBlank() } ?: run {
            val orgReq = Request.Builder()
                .url("https://claude.ai/api/organizations")
                .header("Cookie", cookie)
                .header("Accept", "application/json")
                .header("User-Agent", NetworkDefaults.MOBILE_USER_AGENT)
                .get()
                .build()

            val resolved = runCatching {
                client.newCall(orgReq).execute().use { resp ->
                    if (resp.code == 401 || resp.code == 403) {
                        return@fetchViaWebSession QuotaFetchOutcome.ReauthRequired("Сессия Claude истекла (${resp.code})")
                    }
                    if (!resp.isSuccessful) {
                        return@fetchViaWebSession QuotaFetchOutcome.Failure("Claude org HTTP ${resp.code}")
                    }
                    parseFirstOrgId(resp.body?.string().orEmpty())
                }
            }.getOrElse {
                return QuotaFetchOutcome.Failure("Сеть Claude org: ${it.message}")
            }

            resolved ?: return QuotaFetchOutcome.ReauthRequired("Не найдена организация Claude — обновите вход")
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
                        QuotaFetchOutcome.Success(parsed.copy(updatedAccountOrOrgId = orgId))
                    }
                    401, 403 -> QuotaFetchOutcome.ReauthRequired("Сессия Claude требует повторного входа (${resp.code})")
                    else -> QuotaFetchOutcome.Failure("Claude usage HTTP ${resp.code}")
                }
            }
        }.getOrElse { QuotaFetchOutcome.Failure("Сеть Claude: ${it.message}") }
    }

    companion object {
        fun parseFirstOrgId(body: String): String? {
            return runCatching {
                val elem = NetworkDefaults.json.parseToJsonElement(body)
                if (elem is JsonArray) {
                    elem.firstOrNull()?.jsonObject?.get("uuid")?.jsonPrimitive?.contentOrNull
                } else {
                    null
                }
            }.getOrNull()
        }

        fun parseUsageJson(body: String): QuotaFetchResult? {
            return runCatching {
                val root = NetworkDefaults.json.parseToJsonElement(body).jsonObject
                val fiveHour = root["five_hour"] as? JsonObject
                val sevenDay = root["seven_day"] as? JsonObject

                val primaryRaw = fiveHour?.get("utilization")?.jsonPrimitive?.doubleOrNull
                val secondaryRaw = sevenDay?.get("utilization")?.jsonPrimitive?.doubleOrNull
                if (primaryRaw == null && secondaryRaw == null) return null

                val primaryPct = normalizePercent(primaryRaw ?: 0.0)
                val secondaryPct = secondaryRaw?.let(::normalizePercent)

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

        private fun normalizePercent(value: Double): Int {
            val scaled = if (value > 0.0 && value <= 1.0) value * 100.0 else value
            return scaled.roundToInt().coerceIn(0, 100)
        }
    }
}
