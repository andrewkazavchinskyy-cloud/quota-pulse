package com.kazavchinskyy.quotapulse

import com.kazavchinskyy.quotapulse.data.remote.ChatGptConnector
import com.kazavchinskyy.quotapulse.data.remote.ClaudeConnector
import com.kazavchinskyy.quotapulse.data.remote.GoogleAiProConnector
import com.kazavchinskyy.quotapulse.data.remote.GrokConnector
import com.kazavchinskyy.quotapulse.data.remote.OpenRouterConnector
import com.kazavchinskyy.quotapulse.data.remote.QuotaFetchOutcome
import okhttp3.Headers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderParsersTest {

    @Test
    fun claudeUsageJsonParsesFiveHourAndSevenDay() {
        val json = """
            {
              "five_hour": {
                "utilization": 54.4,
                "resets_at": "2026-11-28T23:00:00Z"
              },
              "seven_day": {
                "utilization": 31.2,
                "resets_at": "2026-12-03T12:00:00Z"
              }
            }
        """.trimIndent()

        val result = ClaudeConnector.parseUsageJson(json)
        assertNotNull(result)
        assertEquals(54, result!!.primaryUsedPercent)
        assertEquals(31, result.secondaryUsedPercent)
        assertNotNull(result.primaryResetAtEpochMillis)
        assertNotNull(result.secondaryResetAtEpochMillis)
    }

    @Test
    fun claudeUsageJsonUtilizationIsAlreadyPercent() {
        val json = """{"five_hour":{"utilization":1.0,"resets_at":null},"seven_day":{"utilization":0,"resets_at":"2026-11-29T00:00:00+00:00"}}"""
        val result = ClaudeConnector.parseUsageJson(json)
        assertNotNull(result)
        assertEquals(1, result!!.primaryUsedPercent)
        assertEquals(0, result.secondaryUsedPercent)
        assertNotNull(result.secondaryResetAtEpochMillis)
    }

    @Test
    fun claudeOrgListFallsBackToFirstOrgWithoutCapabilities() {
        val json = """[{"uuid":"org-123-abc","name":"Personal","rate_limit_tier":"default_claude_max_5x"}]"""
        assertEquals("org-123-abc" to "Max 5x", ClaudeConnector.parseChatOrgInfo(json))
    }

    @Test
    fun claudeOrgListPicksChatOrgOverApiOrg() {
        val json = """[
            {"uuid":"org-api","capabilities":["api","api_individual","customer_terms:standard"],"rate_limit_tier":"auto_trust_tier_c","billing_type":"prepaid"},
            {"uuid":"org-chat","capabilities":["claude_pro","chat"],"rate_limit_tier":"default_claude_ai","billing_type":"stripe_subscription"}
        ]"""
        assertEquals("org-chat" to "Pro", ClaudeConnector.parseChatOrgInfo(json))
    }

    @Test
    fun claudeWebErrorSeparatesExpiredSessionFromOtherDenials() {
        val expired = """{"type":"error","error":{"type":"permission_error","message":"Invalid authorization","details":{"error_code":"account_session_invalid"}}}"""
        val denied = """{"type":"error","error":{"type":"permission_error","message":"Permission denied."},"code":"permission_denied"}"""
        assertTrue(ClaudeConnector.webSessionErrorOutcome(403, expired) is QuotaFetchOutcome.ReauthRequired)
        assertTrue(ClaudeConnector.webSessionErrorOutcome(403, denied) is QuotaFetchOutcome.Failure)
    }

    @Test
    fun claudeUnifiedHeadersParseFiveHourAndSevenDay() {
        val headers = Headers.Builder()
            .add("anthropic-ratelimit-unified-5h-utilization", "0.24")
            .add("anthropic-ratelimit-unified-5h-reset", "1796000000")
            .add("anthropic-ratelimit-unified-7d-utilization", "0.61")
            .add("anthropic-ratelimit-unified-7d-reset", "1796500000")
            .build()
        val result = ClaudeConnector.parseUnifiedRateLimitHeaders(headers)
        assertNotNull(result)
        assertEquals(24, result!!.primaryUsedPercent)
        assertEquals(61, result.secondaryUsedPercent)
        assertEquals(1_796_000_000_000L, result.primaryResetAtEpochMillis)
        assertEquals(1_796_500_000_000L, result.secondaryResetAtEpochMillis)
    }

    @Test
    fun claudeKeychainBlobParsesAccessRefreshAndTier() {
        val blob = """{"claudeAiOauth":{"accessToken":"sk-ant-oat01-aaa","refreshToken":"sk-ant-ort01-bbb","subscriptionType":"team","rateLimitTier":"default_claude_max_5x"}}"""
        val parsed = ClaudeConnector.parseKeychainJson(blob)
        assertNotNull(parsed)
        assertEquals("sk-ant-oat01-aaa", parsed!!.accessToken)
        assertEquals("sk-ant-ort01-bbb", parsed.refreshToken)
        assertEquals("Team · Max 5x", parsed.planName)
    }

    @Test
    fun chatGptWhamUsageAndSubscriptionParseCleanly() {
        val usageJson = """
            {
              "account_id": "acc-work-42",
              "plan_type": "team",
              "rate_limit": {
                "allowed": true,
                "primary_window": {
                  "used_percent": 35,
                  "reset_after_seconds": 7200
                },
                "secondary_window": {
                  "used_percent": 62,
                  "reset_at": 1796500000
                }
              }
            }
        """.trimIndent()
        val subsJson = """{"active_until":"2026-12-15T00:00:00Z"}"""
        val now = 1_796_000_000_000L

        val result = ChatGptConnector.parseWhamUsageJson(usageJson, subsJson, null, null, now)
        assertNotNull(result)
        assertEquals(35, result!!.primaryUsedPercent)
        assertEquals(62, result.secondaryUsedPercent)
        assertEquals(now + 7_200_000L, result.primaryResetAtEpochMillis)
        assertEquals(1_796_500_000_000L, result.secondaryResetAtEpochMillis)
        assertEquals("Team", result.detectedPlanName)
        assertEquals("acc-work-42", result.updatedAccountOrOrgId)
        assertNotNull(result.detectedRenewsAtEpochMillis)
    }

    @Test
    fun chatGptProLiteRoutesWeeklyPrimaryWindowAndParsesAccountsCheck() {
        val usageJson = """
            {
              "plan_type": "prolite",
              "rate_limit": {
                "primary_window": {
                  "used_percent": 82,
                  "limit_window_seconds": 604800,
                  "reset_after_seconds": 59100
                },
                "secondary_window": null
              }
            }
        """.trimIndent()
        val accountsCheckJson = """
            {
              "accounts": {
                "default": {
                  "account": { "account_id": "acc-prolite-1", "plan_type": "prolite" },
                  "entitlement": {
                    "subscription_plan": "chatgptprolite",
                    "billing_period": "monthly",
                    "renews_at": "2026-12-05T12:33:58+00:00",
                    "expires_at": "2026-12-05T18:33:58+00:00",
                    "cancels_at": null
                  }
                }
              }
            }
        """.trimIndent()
        val now = 1_796_000_000_000L

        val result = ChatGptConnector.parseWhamUsageJson(
            usageBody = usageJson,
            accountsCheckBody = accountsCheckJson,
            nowEpochMillis = now,
        )
        assertNotNull(result)
        assertEquals("Pro Lite", result!!.detectedPlanName)
        assertEquals(0, result.primaryUsedPercent)
        assertEquals(82, result.secondaryUsedPercent)
        assertEquals(now + 59_100_000L, result.secondaryResetAtEpochMillis)
        assertEquals(true, result.detectedAutoRenew)
        assertNotNull(result.detectedRenewsAtEpochMillis)
    }

    @Test
    fun chatGptAuthSessionExtractsAccessTokenAndAccountId() {
        val sessionJson = """{"accessToken":"jwt.token.here","account":{"id":"acct-99"}}"""
        val pair = ChatGptConnector.parseAuthSessionJson(sessionJson)
        assertEquals("jwt.token.here" to "acct-99", pair)
    }

    @Test
    fun grokRateLimitsParsesRemainingQueriesAndWindow() {
        val json = """{"remainingQueries":15,"totalQueries":50,"windowSizeSeconds":7200}"""
        val subsJson = """
            {
              "subscriptions": [
                {
                  "tier": "SUBSCRIPTION_TIER_GROK_PRO",
                  "status": "SUBSCRIPTION_STATUS_ACTIVE",
                  "billingInterval": "BILLING_INTERVAL_MONTHLY",
                  "billingPeriodEnd": "2026-11-30T17:15:00.106Z",
                  "cancelAtPeriodEnd": false,
                  "google": { "expiryTime": "2026-11-30T17:15:00.106Z", "autoRenewEnabled": true }
                }
              ]
            }
        """.trimIndent()
        val now = 1_796_000_000_000L
        val result = GrokConnector.parseRateLimitsJson(json, subsJson, now)
        assertNotNull(result)
        assertEquals(70, result!!.primaryUsedPercent)
        assertEquals(now + 7_200_000L, result.primaryResetAtEpochMillis)
        assertEquals("SuperGrok", result.detectedPlanName)
        assertEquals(true, result.detectedAutoRenew)
        assertNotNull(result.detectedRenewsAtEpochMillis)
    }

    @Test
    fun googleAiProQuotaParsesOnlyGeminiProAndFlashBuckets() {
        val json = """
            {
              "buckets": [
                {"modelId":"claude-sonnet-4-5","remainingFraction":0.05,"resetTime":"2026-12-01T10:00:00Z"},
                {"modelId":"gemini-2.5-pro","remainingFraction":0.65,"resetTime":"2026-12-01T12:00:00Z"},
                {"modelId":"gemini-2.5-flash","remainingFraction":0.90,"resetTime":"2026-12-01T09:00:00Z"}
              ]
            }
        """.trimIndent()
        val result = GoogleAiProConnector.parseRetrieveUserQuotaJson(json)
        assertNotNull(result)
        assertEquals(35, result!!.primaryUsedPercent)
        assertEquals(10, result.secondaryUsedPercent)
        assertNotNull(result.primaryResetAtEpochMillis)
        assertNotNull(result.secondaryResetAtEpochMillis)
    }

    @Test
    fun openRouterKeyUsageParsesPercent() {
        val json = """{"data":{"usage":14.5,"limit":50.0}}"""
        val result = OpenRouterConnector.parseKeyUsageJson(json)
        assertNotNull(result)
        assertEquals(29, result!!.primaryUsedPercent)
    }
}
