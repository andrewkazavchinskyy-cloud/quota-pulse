package com.kazavchinskyy.quotapulse.data.remote

import com.kazavchinskyy.quotapulse.domain.model.AccountCredentials
import com.kazavchinskyy.quotapulse.domain.model.QuotaFetchResult
import com.kazavchinskyy.quotapulse.domain.model.SubscriptionAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlin.math.roundToInt

/**
 * Fetches Grok / SuperGrok rolling query window usage via grok.com/rest/rate-limits
 * using the account's isolated session cookie.
 */
class GrokConnector(
    private val client: OkHttpClient = NetworkDefaults.httpClient,
) : QuotaConnector {

    override suspend fun fetch(
        account: SubscriptionAccount,
        credentials: AccountCredentials,
    ): QuotaFetchOutcome = withContext(Dispatchers.IO) {
        val cookie = credentials.cookieHeader?.trim().orEmpty()
        if (cookie.isEmpty()) {
            return@withContext QuotaFetchOutcome.ReauthRequired("Войдите в Grok для получения лимитов")
        }

        val payload = """{"requestKind":"DEFAULT","modelName":"grok-3"}"""
            .toRequestBody("application/json; charset=utf-8".toMediaType())

        val req = Request.Builder()
            .url("https://grok.com/rest/rate-limits")
            .header("Cookie", cookie)
            .header("Accept", "application/json")
            .header("Origin", "https://grok.com")
            .header("Referer", "https://grok.com/")
            .header("User-Agent", NetworkDefaults.MOBILE_USER_AGENT)
            .post(payload)
            .build()

        runCatching {
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                when (resp.code) {
                    200 -> {
                        val parsed = parseRateLimitsJson(body)
                            ?: return@use QuotaFetchOutcome.Failure("Не удалось разобрать JSON Grok")
                        QuotaFetchOutcome.Success(parsed)
                    }
                    401, 403 -> QuotaFetchOutcome.ReauthRequired("Сессия Grok истекла (${resp.code})")
                    else -> QuotaFetchOutcome.Failure("Grok HTTP ${resp.code}")
                }
            }
        }.getOrElse { QuotaFetchOutcome.Failure("Сеть Grok: ${it.message}") }
    }

    companion object {
        fun parseRateLimitsJson(
            body: String,
            nowEpochMillis: Long = System.currentTimeMillis(),
        ): QuotaFetchResult? {
            return runCatching {
                val root = NetworkDefaults.json.parseToJsonElement(body).jsonObject
                val remaining = root["remainingQueries"]?.jsonPrimitive?.intOrNull
                    ?: root["remainingTokens"]?.jsonPrimitive?.intOrNull
                    ?: return null
                val total = root["totalQueries"]?.jsonPrimitive?.intOrNull
                    ?: root["maxQueries"]?.jsonPrimitive?.intOrNull
                    ?: root["limit"]?.jsonPrimitive?.intOrNull
                    ?: root["totalTokens"]?.jsonPrimitive?.intOrNull

                val usedPct = if (total != null && total > 0) {
                    (((total - remaining).toDouble() / total.toDouble()) * 100.0)
                        .roundToInt()
                        .coerceIn(0, 100)
                } else if (remaining <= 0) {
                    100
                } else {
                    0
                }

                val waitSeconds = root["waitTimeSeconds"]?.jsonPrimitive?.longOrNull
                    ?.takeIf { it > 0 }
                    ?: root["windowSizeSeconds"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0 }
                val resetIso = root["resetAt"]?.jsonPrimitive?.contentOrNull
                val resetAt = NetworkDefaults.parseIsoToEpochMillis(resetIso)
                    ?: waitSeconds?.let { nowEpochMillis + it * 1000L }

                QuotaFetchResult(
                    primaryUsedPercent = usedPct,
                    primaryResetAtEpochMillis = resetAt,
                )
            }.getOrNull()
        }
    }
}
