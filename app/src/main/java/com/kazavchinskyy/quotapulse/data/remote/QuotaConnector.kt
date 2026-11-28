package com.kazavchinskyy.quotapulse.data.remote

import com.kazavchinskyy.quotapulse.domain.model.AccountCredentials
import com.kazavchinskyy.quotapulse.domain.model.QuotaFetchResult
import com.kazavchinskyy.quotapulse.domain.model.SubscriptionAccount
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.time.Instant
import java.util.concurrent.TimeUnit

sealed class QuotaFetchOutcome {
    data class Success(val result: QuotaFetchResult) : QuotaFetchOutcome()
    data class ReauthRequired(val reason: String) : QuotaFetchOutcome()
    data class Failure(val reason: String) : QuotaFetchOutcome()
    data object Unsupported : QuotaFetchOutcome()
}

interface QuotaConnector {
    suspend fun fetch(
        account: SubscriptionAccount,
        credentials: AccountCredentials,
    ): QuotaFetchOutcome
}

object NetworkDefaults {
    val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    const val MOBILE_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 16; Pixel 10 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Mobile Safari/537.36"

    fun parseIsoToEpochMillis(iso: String?): Long? {
        if (iso.isNullOrBlank()) return null
        return runCatching { Instant.parse(iso).toEpochMilli() }.getOrNull()
    }
}
