package com.kazavchinskyy.quotapulse

import com.kazavchinskyy.quotapulse.data.SubscriptionRepository
import com.kazavchinskyy.quotapulse.data.remote.GoogleAiProConnector
import com.kazavchinskyy.quotapulse.data.remote.GoogleLogin
import com.kazavchinskyy.quotapulse.domain.model.AccountScope
import com.kazavchinskyy.quotapulse.domain.model.AuthMode
import com.kazavchinskyy.quotapulse.domain.model.BillingCycle
import com.kazavchinskyy.quotapulse.domain.model.ProviderType
import com.kazavchinskyy.quotapulse.domain.model.SubscriptionAccount
import com.kazavchinskyy.quotapulse.domain.model.SyncStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class GoogleAntigravityTest {

    // Real retrieveUserQuotaSummary response (Google AI Pro, 2026-11-28), descriptions trimmed.
    private val summaryJson = """
        {
          "groups": [
            {
              "buckets": [
                {"bucketId": "gemini-weekly", "window": "weekly", "resetTime": "2026-12-03T15:47:05Z", "remainingFraction": 0.31767467},
                {"bucketId": "gemini-5h", "window": "5h", "resetTime": "2026-11-28T21:26:27Z", "remainingFraction": 0.009431867}
              ],
              "displayName": "Gemini Models"
            },
            {
              "buckets": [
                {"bucketId": "3p-weekly", "window": "weekly", "resetTime": "2026-12-05T20:30:59Z", "remainingFraction": 0.5},
                {"bucketId": "3p-5h", "window": "5h", "resetTime": "2026-11-29T01:30:59Z", "remainingFraction": 0}
              ],
              "displayName": "Claude and GPT models"
            }
          ]
        }
    """.trimIndent()

    @Test
    fun quotaSummaryMapsGeminiFiveHourToPrimaryAndWeeklyToSecondary() {
        val result = GoogleAiProConnector.parseQuotaSummaryJson(summaryJson)!!

        assertEquals(99, result.primaryUsedPercent)
        assertEquals(Instant.parse("2026-11-28T21:26:27Z").toEpochMilli(), result.primaryResetAtEpochMillis)
        assertEquals(68, result.secondaryUsedPercent)
        assertEquals(Instant.parse("2026-12-03T15:47:05Z").toEpochMilli(), result.secondaryResetAtEpochMillis)
    }

    @Test
    fun quotaSummaryWithoutGeminiGroupIsNotAResult() {
        val onlyThirdParty = """{"groups":[{"buckets":[{"bucketId":"3p-5h","remainingFraction":0}]}]}"""

        assertNull(GoogleAiProConnector.parseQuotaSummaryJson(onlyThirdParty))
    }

    @Test
    fun loadCodeAssistReadsPaidTierAndProject() {
        val json = """
            {"currentTier":{"id":"free-tier","name":"Antigravity"},
             "cloudaicompanionProject":"aicode-consumers",
             "paidTier":{"id":"g1-pro-tier","name":"Google AI Pro"}}
        """.trimIndent()

        val info = GoogleAiProConnector.parseLoadCodeAssistJson(json)!!

        assertEquals("aicode-consumers", info.project)
        assertEquals("Google AI Pro", info.tier)
    }

    @Test
    fun pastedAntigravityTokenFileWithoutAccessTokenIsAccepted() {
        val acpTokenFile = """
            {"client_id":"cid.apps.googleusercontent.com","client_secret":"sec",
             "refresh_token":"1//refresh","token_uri":"https://oauth2.googleapis.com/token",
             "scopes":["https://www.googleapis.com/auth/cloud-platform"],"project_id":"aicode-consumers"}
        """.trimIndent()

        val blob = GoogleAiProConnector.parseGeminiOAuthJson(acpTokenFile)!!

        assertNull(blob.accessToken)
        assertEquals("1//refresh", blob.refreshToken)
        assertEquals("cid.apps.googleusercontent.com", blob.clientId)
        assertEquals("sec", blob.clientSecret)
    }

    @Test
    fun loopbackCallbackYieldsCodeOnlyForMatchingState() {
        val ok = "GET /?state=s1&code=4%2F0Abc&scope=email HTTP/1.1"

        assertEquals("4/0Abc", GoogleLogin.parseCallback(ok, "s1")?.getOrNull())
        assertTrue(GoogleLogin.parseCallback(ok, "other")!!.isFailure)
        assertTrue(GoogleLogin.parseCallback("GET /?state=s1&error=access_denied HTTP/1.1", "s1")!!.isFailure)
        assertNull(GoogleLogin.parseCallback("GET /favicon.ico HTTP/1.1", "s1"))
    }

    @Test
    fun idTokenEmailIsReadFromJwtPayload() {
        val payload = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"email":"me@example.com"}""".toByteArray())

        assertEquals("me@example.com", GoogleLogin.emailFromIdToken("h.$payload.sig"))
        assertNull(GoogleLogin.emailFromIdToken(null))
    }

    @Test
    fun googleSyncsInBackgroundAtMostHourlyAndNeverAfterReauth() {
        val now = 10 * 3_600_000L
        val hourAgo = now - 60 * 60_000L
        val live = account(ProviderType.GOOGLE_AI_PRO, SyncStatus.LIVE, lastSynced = now - 20 * 60_000L)
        val failing = live.copy(syncStatus = SyncStatus.ERROR, lastSyncedEpochMillis = 0)

        assertFalse(SubscriptionRepository.isDueInBackground(live, null, now))
        assertTrue(SubscriptionRepository.isDueInBackground(live.copy(lastSyncedEpochMillis = hourAgo), null, now))
        assertTrue(SubscriptionRepository.isDueInBackground(failing, hourAgo, now))
        assertFalse(SubscriptionRepository.isDueInBackground(failing, now - 15 * 60_000L, now))
        assertFalse(SubscriptionRepository.isDueInBackground(live.copy(syncStatus = SyncStatus.REAUTH_REQUIRED, lastSyncedEpochMillis = 0), null, now))
        assertTrue(SubscriptionRepository.isDueInBackground(account(ProviderType.CLAUDE, SyncStatus.ERROR, now), now, now))
    }

    private fun account(provider: ProviderType, status: SyncStatus, lastSynced: Long?) = SubscriptionAccount(
        id = "a", provider = provider, label = "a", shortTag = "P1", planName = "", scope = AccountScope.PERSONAL,
        billingCycle = BillingCycle.MONTHLY, priceUsd = 0.0, renewsAtEpochMillis = 0, autoRenew = true,
        reminderDaysBefore = 3, authMode = AuthMode.OAUTH_TOKEN, syncStatus = status, lastError = null,
        primaryUsedPercent = 0, primaryResetAtEpochMillis = null, secondaryUsedPercent = null,
        secondaryResetAtEpochMillis = null, lastSyncedEpochMillis = lastSynced, sortOrder = 0,
    )
}
