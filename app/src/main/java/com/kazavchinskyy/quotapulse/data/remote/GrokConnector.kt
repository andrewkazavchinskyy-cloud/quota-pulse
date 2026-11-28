package com.kazavchinskyy.quotapulse.data.remote

import com.kazavchinskyy.quotapulse.domain.model.AccountCredentials
import com.kazavchinskyy.quotapulse.domain.model.BillingCycle
import com.kazavchinskyy.quotapulse.domain.model.QuotaFetchResult
import com.kazavchinskyy.quotapulse.domain.model.SubscriptionAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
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
 * Fetches Grok / SuperGrok rolling query/token limits and active subscription details via:
 * 1) GET  https://grok.com/rest/subscriptions (tier, billingPeriodEnd / expiryTime, autoRenew, billingInterval)
 * 2) POST https://grok.com/rest/rate-limits (checks grok-4 flagship + grok-3 fallback)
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

        val subsBody = fetchSubscriptionsBestEffort(cookie)

        // Probe grok-4 first (flagship), then grok-3; pick the highest active usage or first 200.
        val grok4Resp = queryRateLimits(cookie, "grok-4")
        val grok3Resp = queryRateLimits(cookie, "grok-3")

        val chosen = when {
            grok4Resp is RateLimitHttp.AuthError && grok3Resp is RateLimitHttp.AuthError ->
                return@withContext QuotaFetchOutcome.ReauthRequired("Сессия Grok истекла (${grok4Resp.code})")
            grok4Resp is RateLimitHttp.Ok && grok3Resp is RateLimitHttp.Ok -> {
                val r4 = parseRateLimitsJson(grok4Resp.body, subsBody)
                val r3 = parseRateLimitsJson(grok3Resp.body, subsBody)
                when {
                    r4 != null && r3 != null -> if (r4.primaryUsedPercent >= r3.primaryUsedPercent) r4 else r3
                    r4 != null -> r4
                    else -> r3
                }
            }
            grok4Resp is RateLimitHttp.Ok -> parseRateLimitsJson(grok4Resp.body, subsBody)
            grok3Resp is RateLimitHttp.Ok -> parseRateLimitsJson(grok3Resp.body, subsBody)
            grok4Resp is RateLimitHttp.Error -> return@withContext QuotaFetchOutcome.Failure(grok4Resp.message)
            grok3Resp is RateLimitHttp.Error -> return@withContext QuotaFetchOutcome.Failure(grok3Resp.message)
            else -> null
        }

        if (chosen != null) {
            QuotaFetchOutcome.Success(chosen)
        } else {
            QuotaFetchOutcome.Failure("Не удалось разобрать JSON Grok")
        }
    }

    private sealed class RateLimitHttp {
        data class Ok(val body: String) : RateLimitHttp()
        data class AuthError(val code: Int) : RateLimitHttp()
        data class Error(val message: String) : RateLimitHttp()
    }

    private fun queryRateLimits(cookie: String, modelName: String): RateLimitHttp {
        val payload = """{"requestKind":"DEFAULT","modelName":"$modelName"}"""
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

        return runCatching {
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                when (resp.code) {
                    200 -> RateLimitHttp.Ok(body)
                    401, 403 -> RateLimitHttp.AuthError(resp.code)
                    else -> RateLimitHttp.Error("Grok HTTP ${resp.code}")
                }
            }
        }.getOrElse { RateLimitHttp.Error("Сеть Grok: ${it.message}") }
    }

    private fun fetchSubscriptionsBestEffort(cookie: String): String? {
        val req = Request.Builder()
            .url("https://grok.com/rest/subscriptions")
            .header("Cookie", cookie)
            .header("Accept", "application/json")
            .header("Origin", "https://grok.com")
            .header("Referer", "https://grok.com/")
            .header("User-Agent", NetworkDefaults.MOBILE_USER_AGENT)
            .get()
            .build()

        return runCatching {
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull()
    }

    data class GrokSubscriptionInfo(
        val planName: String? = null,
        val renewsAtMillis: Long? = null,
        val autoRenew: Boolean? = null,
        val billingCycle: BillingCycle? = null,
    )

    companion object {
        fun formatGrokTier(raw: String?): String? {
            val clean = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            return when {
                clean.contains("heavy") -> "SuperGrok Heavy"
                clean.contains("grok_pro") || clean.contains("super") -> "SuperGrok"
                clean.contains("plus") || clean.contains("premium_plus") -> "X Premium+"
                clean.contains("premium") -> "X Premium"
                clean.contains("free") -> "Free"
                else -> clean.removePrefix("subscription_tier_").replace('_', ' ')
                    .replaceFirstChar { it.uppercaseChar() }
            }
        }

        fun parseSubscriptionsJson(body: String): GrokSubscriptionInfo? {
            return runCatching {
                val elem = NetworkDefaults.json.parseToJsonElement(body)
                val list = when (elem) {
                    is JsonArray -> elem.mapNotNull { it as? JsonObject }
                    is JsonObject -> {
                        (elem["subscriptions"] as? JsonArray)?.mapNotNull { it as? JsonObject }
                            ?: (elem["data"] as? JsonArray)?.mapNotNull { it as? JsonObject }
                            ?: listOfNotNull(elem["subscription"] as? JsonObject ?: elem)
                    }
                    else -> emptyList()
                }
                val obj = list.firstOrNull {
                    it["status"]?.jsonPrimitive?.contentOrNull?.contains("ACTIVE", ignoreCase = true) == true
                } ?: list.firstOrNull() ?: return null

                val googleObj = obj["google"] as? JsonObject
                val appleObj = obj["apple"] as? JsonObject
                val stripeObj = obj["stripe"] as? JsonObject

                val rawTier = obj["tier"]?.jsonPrimitive?.contentOrNull
                    ?: obj["planName"]?.jsonPrimitive?.contentOrNull
                    ?: obj["plan_name"]?.jsonPrimitive?.contentOrNull
                    ?: obj["productName"]?.jsonPrimitive?.contentOrNull
                    ?: obj["subscriptionTier"]?.jsonPrimitive?.contentOrNull
                    ?: obj["type"]?.jsonPrimitive?.contentOrNull

                val renewsAt = parseFlexibleTs(obj["billingPeriodEnd"])
                    ?: parseFlexibleTs(obj["currentPeriodEnd"])
                    ?: parseFlexibleTs(obj["current_period_end"])
                    ?: parseFlexibleTs(googleObj?.get("expiryTime"))
                    ?: parseFlexibleTs(appleObj?.get("expiryTime"))
                    ?: parseFlexibleTs(stripeObj?.get("currentPeriodEnd"))
                    ?: parseFlexibleTs(obj["expiresAt"])
                    ?: parseFlexibleTs(obj["expires_at"])
                    ?: parseFlexibleTs(obj["activeUntil"])
                    ?: parseFlexibleTs(obj["renewsAt"])

                val cancelAtEnd = obj["cancelAtPeriodEnd"]?.jsonPrimitive?.booleanOrNull
                    ?: obj["cancel_at_period_end"]?.jsonPrimitive?.booleanOrNull
                val autoRenew = googleObj?.get("autoRenewEnabled")?.jsonPrimitive?.booleanOrNull
                    ?: appleObj?.get("autoRenewEnabled")?.jsonPrimitive?.booleanOrNull
                    ?: obj["autoRenew"]?.jsonPrimitive?.booleanOrNull
                    ?: obj["willRenew"]?.jsonPrimitive?.booleanOrNull
                    ?: cancelAtEnd?.let { !it }

                val interval = (obj["billingInterval"]?.jsonPrimitive?.contentOrNull
                    ?: obj["billing_interval"]?.jsonPrimitive?.contentOrNull
                    ?: obj["interval"]?.jsonPrimitive?.contentOrNull)?.lowercase()
                val cycle = when {
                    interval == null -> null
                    interval.contains("year") || interval.contains("annual") -> BillingCycle.YEARLY
                    interval.contains("month") -> BillingCycle.MONTHLY
                    else -> null
                }

                if (rawTier == null && renewsAt == null && autoRenew == null) return null
                GrokSubscriptionInfo(
                    planName = formatGrokTier(rawTier),
                    renewsAtMillis = renewsAt,
                    autoRenew = autoRenew,
                    billingCycle = cycle,
                )
            }.getOrNull()
        }

        fun parseRateLimitsJson(
            body: String,
            subscriptionsBody: String? = null,
            nowEpochMillis: Long = System.currentTimeMillis(),
        ): QuotaFetchResult? {
            return runCatching {
                val root = NetworkDefaults.json.parseToJsonElement(body).jsonObject

                val remainingTokens = root["remainingTokens"]?.jsonPrimitive?.doubleOrNull
                val totalTokens = root["totalTokens"]?.jsonPrimitive?.doubleOrNull
                    ?: root["maxTokens"]?.jsonPrimitive?.doubleOrNull
                    ?: root["tokenLimit"]?.jsonPrimitive?.doubleOrNull

                val remainingQueries = root["remainingQueries"]?.jsonPrimitive?.intOrNull
                val totalQueries = root["totalQueries"]?.jsonPrimitive?.intOrNull
                    ?: root["maxQueries"]?.jsonPrimitive?.intOrNull
                    ?: root["limit"]?.jsonPrimitive?.intOrNull

                val highEffort = root["highEffortRateLimits"] as? JsonObject
                val lowEffort = root["lowEffortRateLimits"] as? JsonObject

                val usedPct = when {
                    remainingTokens != null && totalTokens != null && totalTokens > 0.0 -> {
                        (((totalTokens - remainingTokens) / totalTokens) * 100.0).roundToInt().coerceIn(0, 100)
                    }
                    remainingQueries != null && totalQueries != null && totalQueries > 0 -> {
                        (((totalQueries - remainingQueries).toDouble() / totalQueries.toDouble()) * 100.0)
                            .roundToInt().coerceIn(0, 100)
                    }
                    highEffort != null -> extractBucketUsedPercent(highEffort) ?: 0
                    lowEffort != null -> extractBucketUsedPercent(lowEffort) ?: 0
                    remainingTokens != null && remainingTokens <= 0.0 -> 100
                    remainingQueries != null && remainingQueries <= 0 -> 100
                    else -> 0
                }

                val waitSeconds = root["waitTimeSeconds"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0 }
                    ?: if (usedPct > 0) root["windowSizeSeconds"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0 } else null
                val resetAt = parseFlexibleTs(root["resetAt"])
                    ?: parseFlexibleTs(root["reset_at"])
                    ?: waitSeconds?.let { nowEpochMillis + it * 1000L }

                val sub = subscriptionsBody?.let(::parseSubscriptionsJson)

                QuotaFetchResult(
                    primaryUsedPercent = usedPct,
                    primaryResetAtEpochMillis = resetAt,
                    detectedPlanName = sub?.planName,
                    detectedRenewsAtEpochMillis = sub?.renewsAtMillis,
                    detectedAutoRenew = sub?.autoRenew,
                    detectedBillingCycle = sub?.billingCycle,
                )
            }.getOrNull()
        }

        private fun extractBucketUsedPercent(obj: JsonObject): Int? {
            val rem = obj["remainingQueries"]?.jsonPrimitive?.doubleOrNull
                ?: obj["remainingTokens"]?.jsonPrimitive?.doubleOrNull
                ?: return null
            val tot = obj["totalQueries"]?.jsonPrimitive?.doubleOrNull
                ?: obj["totalTokens"]?.jsonPrimitive?.doubleOrNull
                ?: obj["limit"]?.jsonPrimitive?.doubleOrNull
                ?: return if (rem <= 0.0) 100 else 0
            if (tot <= 0.0) return null
            return (((tot - rem) / tot) * 100.0).roundToInt().coerceIn(0, 100)
        }

        private fun parseFlexibleTs(elem: JsonElement?): Long? {
            val prim = elem?.jsonPrimitive ?: return null
            val num = prim.longOrNull
            if (num != null && num > 0L) {
                return if (num > 10_000_000_000L) num else num * 1000L
            }
            return NetworkDefaults.parseIsoToEpochMillis(prim.contentOrNull)
        }
    }
}
