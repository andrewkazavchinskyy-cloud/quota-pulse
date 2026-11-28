package com.kazavchinskyy.quotapulse.data

import android.content.Context
import android.net.ConnectivityManager
import com.kazavchinskyy.quotapulse.data.local.SubscriptionDao
import com.kazavchinskyy.quotapulse.data.local.SubscriptionEntity
import com.kazavchinskyy.quotapulse.data.remote.ChatGptConnector
import com.kazavchinskyy.quotapulse.data.remote.ClaudeConnector
import com.kazavchinskyy.quotapulse.data.remote.GoogleAiProConnector
import com.kazavchinskyy.quotapulse.data.remote.GrokConnector
import com.kazavchinskyy.quotapulse.data.remote.OpenRouterConnector
import com.kazavchinskyy.quotapulse.data.remote.QuotaConnector
import com.kazavchinskyy.quotapulse.data.remote.QuotaFetchOutcome
import com.kazavchinskyy.quotapulse.data.security.EncryptedCredentialStore
import com.kazavchinskyy.quotapulse.domain.PlanPrices
import com.kazavchinskyy.quotapulse.domain.model.AccountCredentials
import com.kazavchinskyy.quotapulse.domain.model.AuthMode
import com.kazavchinskyy.quotapulse.domain.model.ProviderType
import com.kazavchinskyy.quotapulse.domain.model.SubscriptionAccount
import com.kazavchinskyy.quotapulse.domain.model.SyncStatus
import com.kazavchinskyy.quotapulse.widget.QuotaWidgetUpdater
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.concurrent.ConcurrentHashMap

class SubscriptionRepository(
    private val appContext: Context,
    private val dao: SubscriptionDao,
    private val credentialStore: EncryptedCredentialStore,
    private val connectors: Map<ProviderType, QuotaConnector> = mapOf(
        ProviderType.CLAUDE to ClaudeConnector(appContext = appContext),
        ProviderType.CHATGPT to ChatGptConnector(),
        ProviderType.GROK to GrokConnector(),
        ProviderType.GOOGLE_AI_PRO to GoogleAiProConnector(),
        ProviderType.OPENROUTER to OpenRouterConnector(),
    ),
) {

    fun observeSubscriptions(): Flow<List<SubscriptionAccount>> =
        dao.observeAll().map { entities -> entities.map { it.toDomain() } }

    suspend fun getAll(): List<SubscriptionAccount> =
        dao.getAll().map { it.toDomain() }

    suspend fun getById(id: String): SubscriptionAccount? =
        dao.getById(id)?.toDomain()

    suspend fun upsert(account: SubscriptionAccount) {
        dao.upsert(SubscriptionEntity.fromDomain(account))
        QuotaWidgetUpdater.refreshAll(appContext)
    }

    suspend fun delete(accountId: String) {
        credentialStore.delete(accountId)
        dao.deleteById(accountId)
        QuotaWidgetUpdater.refreshAll(appContext)
    }

    suspend fun updateManualQuota(
        accountId: String,
        primaryPercent: Int,
        primaryResetHoursFromNow: Int?,
        secondaryPercent: Int?,
    ) {
        val current = dao.getById(accountId)?.toDomain() ?: return
        val now = System.currentTimeMillis()
        val resetAt = primaryResetHoursFromNow?.takeIf { it > 0 }?.let { now + it * 3_600_000L }
        val updated = current.copy(
            primaryUsedPercent = primaryPercent.coerceIn(0, 100),
            primaryResetAtEpochMillis = resetAt,
            secondaryUsedPercent = secondaryPercent?.coerceIn(0, 100),
            syncStatus = if (current.authMode == AuthMode.NONE) SyncStatus.MANUAL else current.syncStatus,
            lastSyncedEpochMillis = now,
            lastError = null,
        )
        dao.upsert(SubscriptionEntity.fromDomain(updated))
        QuotaWidgetUpdater.refreshAll(appContext)
    }

    suspend fun connectCredentialsAndSync(
        accountId: String,
        authMode: AuthMode,
        credentials: AccountCredentials,
    ): QuotaFetchOutcome {
        val current = dao.getById(accountId)?.toDomain()
            ?: return QuotaFetchOutcome.Failure("Account not found")

        credentialStore.save(accountId, credentials)
        dao.upsert(
            SubscriptionEntity.fromDomain(
                current.copy(authMode = authMode, lastError = null)
            )
        )
        return syncAccount(accountId)
    }

    suspend fun disconnectCredentials(accountId: String) {
        val current = dao.getById(accountId)?.toDomain() ?: return
        credentialStore.delete(accountId)
        dao.upsert(
            SubscriptionEntity.fromDomain(
                current.copy(
                    authMode = AuthMode.NONE,
                    syncStatus = SyncStatus.MANUAL,
                    lastError = null,
                )
            )
        )
        QuotaWidgetUpdater.refreshAll(appContext)
    }

    suspend fun syncAccount(accountId: String): QuotaFetchOutcome {
        val account = dao.getById(accountId)?.toDomain()
            ?: return QuotaFetchOutcome.Failure("Account not found")
        lastAttemptAt[accountId] = System.currentTimeMillis()
        val connector = connectors[account.provider] ?: return QuotaFetchOutcome.Unsupported
        val creds = credentialStore.read(accountId) ?: return QuotaFetchOutcome.ReauthRequired("Not signed in")

        val outcome = connector.fetch(account, creds)
        val now = System.currentTimeMillis()

        when (outcome) {
            is QuotaFetchOutcome.Success -> {
                val res = outcome.result
                if (res.updatedAccessToken != null || res.updatedRefreshToken != null || res.updatedAccountOrOrgId != null) {
                    credentialStore.save(
                        accountId,
                        creds.copy(
                            accessToken = res.updatedAccessToken ?: creds.accessToken,
                            refreshToken = res.updatedRefreshToken ?: creds.refreshToken,
                            accountOrOrgId = res.updatedAccountOrOrgId ?: creds.accountOrOrgId,
                        ),
                    )
                }
                val plan = res.detectedPlanName?.takeIf { it.isNotBlank() } ?: account.planName
                val cycle = res.detectedBillingCycle ?: account.billingCycle
                val updated = account.copy(
                    primaryUsedPercent = res.primaryUsedPercent,
                    primaryResetAtEpochMillis = res.primaryResetAtEpochMillis,
                    secondaryUsedPercent = res.secondaryUsedPercent ?: account.secondaryUsedPercent,
                    secondaryResetAtEpochMillis = res.secondaryResetAtEpochMillis ?: account.secondaryResetAtEpochMillis,
                    planName = plan,
                    priceUsd = PlanPrices.resolve(account.provider, plan, cycle, res.detectedPriceUsd, account.priceUsd),
                    renewsAtEpochMillis = res.detectedRenewsAtEpochMillis ?: account.renewsAtEpochMillis,
                    autoRenew = res.detectedAutoRenew ?: account.autoRenew,
                    billingCycle = cycle,
                    syncStatus = SyncStatus.LIVE,
                    lastSyncedEpochMillis = now,
                    lastError = null,
                )
                dao.upsert(SubscriptionEntity.fromDomain(updated))
            }
            is QuotaFetchOutcome.ReauthRequired -> {
                dao.upsert(
                    SubscriptionEntity.fromDomain(
                        account.copy(
                            syncStatus = SyncStatus.REAUTH_REQUIRED,
                            lastError = outcome.reason,
                        )
                    )
                )
            }
            is QuotaFetchOutcome.Failure -> if (hasNetwork()) {
                dao.upsert(
                    SubscriptionEntity.fromDomain(
                        account.copy(
                            syncStatus = SyncStatus.ERROR,
                            lastError = outcome.reason,
                        )
                    )
                )
            }
            QuotaFetchOutcome.Unsupported -> Unit
        }

        QuotaWidgetUpdater.refreshAll(appContext)
        return outcome
    }

    // Android cuts a cached app's network mid-sync (and the phone may be offline); activeNetwork is null then,
    // so a failed request says nothing about the account: keep the last good data instead of flagging an error.
    private fun hasNetwork(): Boolean =
        appContext.getSystemService(ConnectivityManager::class.java)?.activeNetwork != null

    suspend fun syncAllConnected(background: Boolean = false) = coroutineScope {
        val now = System.currentTimeMillis()
        val connected = getAll().filter {
            it.authMode != AuthMode.NONE && connectors.containsKey(it.provider) &&
                (!background || isDueInBackground(it, lastAttemptAt[it.id], now))
        }
        connected.map { account ->
            async { syncAccount(account.id) }
        }.awaitAll()
        QuotaWidgetUpdater.refreshAll(appContext)
    }

    // ponytail: in-memory, so a fresh process may retry Google once early; persist it if that ever matters.
    private val lastAttemptAt = ConcurrentHashMap<String, Long>()

    companion object {
        private const val GOOGLE_BACKGROUND_INTERVAL_MS = 55 * 60_000L

        /** Google (Antigravity OAuth) is polled at most hourly and never after 401/403, to keep ToS exposure low; ↻ syncs any time. */
        fun isDueInBackground(account: SubscriptionAccount, lastAttemptAt: Long?, now: Long): Boolean =
            account.provider != ProviderType.GOOGLE_AI_PRO ||
                (account.syncStatus != SyncStatus.REAUTH_REQUIRED &&
                    now - maxOf(account.lastSyncedEpochMillis ?: 0L, lastAttemptAt ?: 0L) >= GOOGLE_BACKGROUND_INTERVAL_MS)
    }
}
