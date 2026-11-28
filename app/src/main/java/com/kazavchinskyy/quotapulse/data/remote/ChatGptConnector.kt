package com.kazavchinskyy.quotapulse.data.remote

import com.kazavchinskyy.quotapulse.domain.model.AccountCredentials
import com.kazavchinskyy.quotapulse.domain.model.BillingCycle
import com.kazavchinskyy.quotapulse.domain.model.QuotaFetchResult
import com.kazavchinskyy.quotapulse.domain.model.SubscriptionAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.math.roundToInt

/**
 * Fetches ChatGPT Plus / Pro / Pro Lite / Team / Business usage windows, exact subscription tier,
 * and billing expiration/renewal date via:
 * 1) GET https://chatgpt.com/api/auth/session (refreshes accessToken using isolated cookie)
 * 2) GET https://chatgpt.com/backend-api/accounts/check/v4-2023-04-27 (tier, active_until, will_renew, billing_period, paid workspace account_id)
 * 3) GET https://chatgpt.com/backend-api/wham/usage (5h + 7d rate-limit windows routed by limit_window_seconds)
 * 4) GET https://chatgpt.com/backend-api/subscriptions (fallback renewal date & billing info)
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
                return@withContext QuotaFetchOutcome.ReauthRequired("ChatGPT session expired — sign in again")
            }
            token = session.first
            if (accountId.isNullOrBlank()) accountId = session.second
        }

        if (token.isEmpty()) {
            return@withContext QuotaFetchOutcome.ReauthRequired("Sign in to ChatGPT to load quotas")
        }

        var outcome = fetchAll(token, accountId, cookie)
        if (outcome is QuotaFetchOutcome.ReauthRequired && cookie.isNotEmpty()) {
            val refreshed = refreshSessionToken(cookie)
            if (refreshed != null) {
                token = refreshed.first
                if (accountId.isNullOrBlank()) accountId = refreshed.second
                outcome = fetchAll(token, accountId, cookie)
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

    private fun fetchAll(
        token: String,
        initialAccountId: String?,
        cookie: String,
    ): QuotaFetchOutcome {
        // Step 1: Query accounts/check to resolve paid workspace account_id, exact tier, active_until, will_renew
        val accountsCheckBody = getJsonBestEffort(
            url = "https://chatgpt.com/backend-api/accounts/check/v4-2023-04-27",
            token = token,
            accountId = initialAccountId,
            cookie = cookie,
        )
        val entitlement = accountsCheckBody?.let { parseAccountsCheckJson(it, initialAccountId) }
        val resolvedAccountId = initialAccountId?.takeIf { it.isNotBlank() } ?: entitlement?.accountId

        // Step 2: Query wham/usage with resolved ChatGPT-Account-Id
        val reqBuilder = Request.Builder()
            .url("https://chatgpt.com/backend-api/wham/usage")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .header("User-Agent", NetworkDefaults.MOBILE_USER_AGENT)
            .get()
        if (!resolvedAccountId.isNullOrBlank()) {
            reqBuilder.header("ChatGPT-Account-Id", resolvedAccountId)
        }
        if (cookie.isNotEmpty()) {
            reqBuilder.header("Cookie", cookie)
        }

        return runCatching {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                val usageBody = resp.body?.string().orEmpty()
                when (resp.code) {
                    200 -> {
                        val subBody = getJsonBestEffort(
                            url = "https://chatgpt.com/backend-api/subscriptions",
                            token = token,
                            accountId = resolvedAccountId,
                            cookie = cookie,
                        )
                        val parsed = parseWhamUsageJson(
                            usageBody = usageBody,
                            subscriptionsBody = subBody,
                            accountsCheckBody = accountsCheckBody,
                            preferredAccountId = resolvedAccountId,
                        ) ?: return@use QuotaFetchOutcome.Failure("Couldn't parse ChatGPT usage JSON")

                        QuotaFetchOutcome.Success(
                            parsed.copy(
                                updatedAccessToken = token,
                                updatedAccountOrOrgId = resolvedAccountId ?: parsed.updatedAccountOrOrgId,
                            )
                        )
                    }
                    401, 403 -> QuotaFetchOutcome.ReauthRequired("ChatGPT token expired (${resp.code})")
                    else -> QuotaFetchOutcome.Failure("ChatGPT HTTP ${resp.code}")
                }
            }
        }.getOrElse { QuotaFetchOutcome.Failure("ChatGPT network error: ${it.message}") }
    }

    private fun getJsonBestEffort(
        url: String,
        token: String,
        accountId: String?,
        cookie: String,
    ): String? {
        val reqBuilder = Request.Builder()
            .url(url)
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

    data class ParsedEntitlement(
        val accountId: String? = null,
        val planName: String? = null,
        val renewsAtMillis: Long? = null,
        val autoRenew: Boolean? = null,
        val billingCycle: BillingCycle? = null,
    )

    companion object {
        private const val SHORT_WINDOW_MAX_SECONDS = 28_800L // <= 8h counts as 5h session window

        fun formatPlanName(raw: String?): String? {
            val clean = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            return when (clean) {
                "prolite", "pro_lite", "pro-lite", "chatgptprolite" -> "Pro Lite"
                "plus", "chatgptplusplan" -> "Plus"
                "pro", "chatgptproplan" -> "Pro"
                "team", "chatgptteamplan" -> "Team"
                "business", "chatgptbusinessplan" -> "Business"
                "enterprise", "chatgptenterpriseplan" -> "Enterprise"
                "go", "chatgptgo" -> "Go"
                "free" -> "Free"
                else -> clean.replace('_', ' ').replaceFirstChar { it.uppercaseChar() }
            }
        }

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

        fun parseAccountsCheckJson(
            body: String,
            preferredAccountId: String? = null,
        ): ParsedEntitlement? {
            return runCatching {
                val root = NetworkDefaults.json.parseToJsonElement(body).jsonObject
                val accountsMap = root["accounts"] as? JsonObject ?: return null

                val candidates = accountsMap.entries.mapNotNull { (key, value) ->
                    val entry = value as? JsonObject ?: return@mapNotNull null
                    val accObj = entry["account"] as? JsonObject
                    val entObj = entry["entitlement"] as? JsonObject
                    val id = accObj?.get("account_id")?.jsonPrimitive?.contentOrNull
                        ?: key.takeUnless { it == "default" }
                    val rawPlan = entObj?.get("subscription_plan")?.jsonPrimitive?.contentOrNull
                        ?: entObj?.get("tier")?.jsonPrimitive?.contentOrNull
                        ?: accObj?.get("plan_type")?.jsonPrimitive?.contentOrNull
                        ?: entry["plan_type"]?.jsonPrimitive?.contentOrNull
                    val renewsAt = parseFlexibleTimestamp(entObj?.get("renews_at"))
                    val cancelsAt = parseFlexibleTimestamp(entObj?.get("cancels_at"))
                    val activeUntil = renewsAt
                        ?: cancelsAt
                        ?: parseFlexibleTimestamp(entObj?.get("active_until"))
                        ?: parseFlexibleTimestamp(entObj?.get("expires_at"))
                    val hasCancelsAtKey = entObj?.containsKey("cancels_at") == true
                    val cancelsAtIsNull = entObj?.get("cancels_at") == null || entObj["cancels_at"] is JsonNull
                    val willRenew = entObj?.get("will_renew")?.jsonPrimitive?.booleanOrNull
                        ?: entObj?.get("auto_renew")?.jsonPrimitive?.booleanOrNull
                        ?: entObj?.get("cancel_at_period_end")?.jsonPrimitive?.booleanOrNull?.let { !it }
                        ?: when {
                            cancelsAt != null -> false
                            renewsAt != null && (!hasCancelsAtKey || cancelsAtIsNull) -> true
                            else -> null
                        }
                    val period = parseBillingCycle(entObj?.get("billing_period")?.jsonPrimitive?.contentOrNull)
                    val isPaid = rawPlan != null && !rawPlan.equals("free", ignoreCase = true)

                    Triple(
                        key == preferredAccountId || id == preferredAccountId,
                        isPaid,
                        ParsedEntitlement(
                            accountId = id,
                            planName = formatPlanName(rawPlan),
                            renewsAtMillis = activeUntil,
                            autoRenew = willRenew,
                            billingCycle = period,
                        ),
                    )
                }

                candidates.firstOrNull { it.first }?.third
                    ?: candidates.firstOrNull { it.second }?.third
                    ?: candidates.firstOrNull()?.third
            }.getOrNull()
        }

        fun parseSubscriptionsJson(body: String): ParsedEntitlement? {
            return runCatching {
                val root = NetworkDefaults.json.parseToJsonElement(body).jsonObject
                val target = when (val dataElem = root["data"]) {
                    is JsonArray -> dataElem.firstOrNull() as? JsonObject ?: root
                    is JsonObject -> dataElem
                    else -> root
                }

                val activeUntil = parseFlexibleTimestamp(target["active_until"])
                    ?: parseFlexibleTimestamp(target["current_period_end"])
                    ?: parseFlexibleTimestamp(target["expires_at"])
                    ?: parseFlexibleTimestamp(target["renews_at"])
                val planRaw = target["plan_type"]?.jsonPrimitive?.contentOrNull
                    ?: target["plan_id"]?.jsonPrimitive?.contentOrNull
                    ?: target["subscription_plan"]?.jsonPrimitive?.contentOrNull
                val willRenew = target["will_renew"]?.jsonPrimitive?.booleanOrNull
                    ?: target["auto_renew"]?.jsonPrimitive?.booleanOrNull
                    ?: target["cancel_at_period_end"]?.jsonPrimitive?.booleanOrNull?.let { !it }
                val cycle = parseBillingCycle(
                    target["billing_period"]?.jsonPrimitive?.contentOrNull
                        ?: target["billing_interval"]?.jsonPrimitive?.contentOrNull
                )

                if (activeUntil == null && planRaw == null && willRenew == null) return null
                ParsedEntitlement(
                    accountId = target["account_id"]?.jsonPrimitive?.contentOrNull,
                    planName = formatPlanName(planRaw),
                    renewsAtMillis = activeUntil,
                    autoRenew = willRenew,
                    billingCycle = cycle,
                )
            }.getOrNull()
        }

        fun parseWhamUsageJson(
            usageBody: String,
            subscriptionsBody: String? = null,
            accountsCheckBody: String? = null,
            preferredAccountId: String? = null,
            nowEpochMillis: Long = System.currentTimeMillis(),
        ): QuotaFetchResult? {
            return runCatching {
                val root = NetworkDefaults.json.parseToJsonElement(usageBody).jsonObject
                val rateLimit = root["rate_limit"] as? JsonObject ?: return null
                val primaryObj = rateLimit["primary_window"] as? JsonObject
                val secondaryObj = rateLimit["secondary_window"] as? JsonObject

                var shortPct: Int? = null
                var shortReset: Long? = null
                var longPct: Int? = null
                var longReset: Long? = null

                fun assignWindow(window: JsonObject?, defaultIsLong: Boolean) {
                    if (window == null) return
                    val pct = window["used_percent"]?.jsonPrimitive?.doubleOrNull
                        ?.roundToInt()?.coerceIn(0, 100) ?: return
                    val reset = parseWindowReset(window, nowEpochMillis)
                    val windowSec = window["limit_window_seconds"]?.jsonPrimitive?.longOrNull
                    val isLong = when {
                        windowSec != null -> windowSec > SHORT_WINDOW_MAX_SECONDS
                        else -> defaultIsLong
                    }
                    if (isLong) {
                        if (longPct == null) {
                            longPct = pct
                            longReset = reset
                        }
                    } else {
                        if (shortPct == null) {
                            shortPct = pct
                            shortReset = reset
                        }
                    }
                }

                assignWindow(primaryObj, defaultIsLong = false)
                assignWindow(secondaryObj, defaultIsLong = true)

                // If primary_window was actually a 7-day window (e.g. secondary_window == null on Pro Lite),
                // check additional_rate_limits for a 5h window if one exists.
                if (shortPct == null) {
                    val extras = root["additional_rate_limits"] as? JsonArray
                    extras?.forEach { elem ->
                        val item = elem as? JsonObject ?: return@forEach
                        val rl = item["rate_limit"] as? JsonObject ?: item
                        assignWindow(rl["primary_window"] as? JsonObject, defaultIsLong = false)
                        assignWindow(rl["secondary_window"] as? JsonObject, defaultIsLong = true)
                    }
                }

                val entCheck = accountsCheckBody?.let { parseAccountsCheckJson(it, preferredAccountId) }
                val entSubs = subscriptionsBody?.let(::parseSubscriptionsJson)

                val planName = formatPlanName(root["plan_type"]?.jsonPrimitive?.contentOrNull)
                    ?: entCheck?.planName
                    ?: entSubs?.planName
                val renewsAt = entCheck?.renewsAtMillis ?: entSubs?.renewsAtMillis
                val autoRenew = entCheck?.autoRenew ?: entSubs?.autoRenew
                val billingCycle = entCheck?.billingCycle ?: entSubs?.billingCycle
                val accountId = root["account_id"]?.jsonPrimitive?.contentOrNull
                    ?: entCheck?.accountId
                    ?: entSubs?.accountId

                QuotaFetchResult(
                    primaryUsedPercent = shortPct ?: 0,
                    primaryResetAtEpochMillis = shortReset,
                    secondaryUsedPercent = longPct,
                    secondaryResetAtEpochMillis = longReset,
                    detectedPlanName = planName,
                    detectedRenewsAtEpochMillis = renewsAt,
                    detectedAutoRenew = autoRenew,
                    detectedBillingCycle = billingCycle,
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

        private fun parseFlexibleTimestamp(elem: JsonElement?): Long? {
            val prim = elem?.jsonPrimitive ?: return null
            val num = prim.longOrNull
            if (num != null && num > 0L) {
                return if (num > 10_000_000_000L) num else num * 1000L
            }
            return NetworkDefaults.parseIsoToEpochMillis(prim.contentOrNull)
        }

        private fun parseBillingCycle(raw: String?): BillingCycle? = when (raw?.trim()?.lowercase()) {
            "monthly", "month" -> BillingCycle.MONTHLY
            "annual", "yearly", "year" -> BillingCycle.YEARLY
            else -> null
        }
    }
}
