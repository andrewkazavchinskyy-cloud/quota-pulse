package com.kazavchinskyy.quotapulse.data.remote

import com.kazavchinskyy.quotapulse.domain.model.AccountCredentials
import com.kazavchinskyy.quotapulse.domain.model.QuotaFetchResult
import com.kazavchinskyy.quotapulse.domain.model.SubscriptionAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.math.roundToInt

/**
 * Official OpenRouter key usage endpoint (GET https://openrouter.ai/api/v1/auth/key).
 */
class OpenRouterConnector(
    private val client: OkHttpClient = NetworkDefaults.httpClient,
) : QuotaConnector {

    override suspend fun fetch(
        account: SubscriptionAccount,
        credentials: AccountCredentials,
    ): QuotaFetchOutcome = withContext(Dispatchers.IO) {
        val key = credentials.apiKey?.trim().orEmpty().ifEmpty { credentials.accessToken?.trim().orEmpty() }
        if (key.isEmpty()) {
            return@withContext QuotaFetchOutcome.ReauthRequired("Добавьте API-ключ OpenRouter")
        }

        val req = Request.Builder()
            .url("https://openrouter.ai/api/v1/auth/key")
            .header("Authorization", "Bearer $key")
            .header("Accept", "application/json")
            .get()
            .build()

        runCatching {
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                when (resp.code) {
                    200 -> {
                        val parsed = parseKeyUsageJson(body)
                            ?: return@use QuotaFetchOutcome.Failure("Не удалось разобрать JSON OpenRouter")
                        QuotaFetchOutcome.Success(parsed)
                    }
                    401, 403 -> QuotaFetchOutcome.ReauthRequired("Ключ OpenRouter недействителен (${resp.code})")
                    else -> QuotaFetchOutcome.Failure("OpenRouter HTTP ${resp.code}")
                }
            }
        }.getOrElse { QuotaFetchOutcome.Failure("Сеть OpenRouter: ${it.message}") }
    }

    companion object {
        fun parseKeyUsageJson(body: String): QuotaFetchResult? {
            return runCatching {
                val root = NetworkDefaults.json.parseToJsonElement(body).jsonObject
                val data = root["data"] as? JsonObject ?: root
                val usage = data["usage"]?.jsonPrimitive?.doubleOrNull ?: 0.0
                val limit = data["limit"]?.jsonPrimitive?.doubleOrNull
                val pct = if (limit != null && limit > 0.0) {
                    ((usage / limit) * 100.0).roundToInt().coerceIn(0, 100)
                } else {
                    0
                }
                QuotaFetchResult(primaryUsedPercent = pct)
            }.getOrNull()
        }
    }
}
