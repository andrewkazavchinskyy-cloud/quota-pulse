package com.kazavchinskyy.quotapulse.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.kazavchinskyy.quotapulse.domain.RenewalCalculator
import com.kazavchinskyy.quotapulse.domain.model.AccountScope
import com.kazavchinskyy.quotapulse.domain.model.AuthMode
import com.kazavchinskyy.quotapulse.domain.model.BillingCycle
import com.kazavchinskyy.quotapulse.domain.model.ProviderType
import com.kazavchinskyy.quotapulse.domain.model.SyncStatus
import java.time.LocalDate

@Database(
    entities = [SubscriptionEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class QuotaPulseDatabase : RoomDatabase() {
    abstract fun subscriptionDao(): SubscriptionDao

    companion object {
        @Volatile
        private var instance: QuotaPulseDatabase? = null

        fun getInstance(context: Context): QuotaPulseDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    QuotaPulseDatabase::class.java,
                    "quota_pulse.db",
                ).build().also { instance = it }
            }

        /**
         * Starter preset matching the user's 6 real subscriptions:
         * 2x Claude (Personal + Work), 1x ChatGPT (Work), 1x Grok (Personal), 2x Google AI Pro (Personal).
         * Dates are editable directly in the app; once signed in, live quota bars populate automatically.
         */
        fun defaultStarterSubscriptions(): List<SubscriptionEntity> {
            val today = LocalDate.now()
            return listOf(
                SubscriptionEntity(
                    id = "claude-personal",
                    provider = ProviderType.CLAUDE.name,
                    label = "Claude",
                    shortTag = "Л",
                    planName = "Pro / Max",
                    scope = AccountScope.PERSONAL.name,
                    billingCycle = BillingCycle.MONTHLY.name,
                    priceUsd = 20.0,
                    renewsAtEpochMillis = RenewalCalculator.localDateToEpochMillis(today.plusDays(14)),
                    autoRenew = true,
                    reminderDaysBefore = 3,
                    authMode = AuthMode.NONE.name,
                    syncStatus = SyncStatus.MANUAL.name,
                    lastError = null,
                    primaryUsedPercent = 0,
                    primaryResetAtEpochMillis = null,
                    secondaryUsedPercent = 0,
                    secondaryResetAtEpochMillis = null,
                    lastSyncedEpochMillis = null,
                    sortOrder = 0,
                ),
                SubscriptionEntity(
                    id = "claude-work",
                    provider = ProviderType.CLAUDE.name,
                    label = "Claude",
                    shortTag = "Р",
                    planName = "Pro / Max",
                    scope = AccountScope.WORK.name,
                    billingCycle = BillingCycle.MONTHLY.name,
                    priceUsd = 20.0,
                    renewsAtEpochMillis = RenewalCalculator.localDateToEpochMillis(today.plusDays(7)),
                    autoRenew = true,
                    reminderDaysBefore = 3,
                    authMode = AuthMode.NONE.name,
                    syncStatus = SyncStatus.MANUAL.name,
                    lastError = null,
                    primaryUsedPercent = 0,
                    primaryResetAtEpochMillis = null,
                    secondaryUsedPercent = 0,
                    secondaryResetAtEpochMillis = null,
                    lastSyncedEpochMillis = null,
                    sortOrder = 1,
                ),
                SubscriptionEntity(
                    id = "chatgpt-work",
                    provider = ProviderType.CHATGPT.name,
                    label = "ChatGPT",
                    shortTag = "Р",
                    planName = "Plus / Team",
                    scope = AccountScope.WORK.name,
                    billingCycle = BillingCycle.MONTHLY.name,
                    priceUsd = 20.0,
                    renewsAtEpochMillis = RenewalCalculator.localDateToEpochMillis(today.plusDays(10)),
                    autoRenew = true,
                    reminderDaysBefore = 3,
                    authMode = AuthMode.NONE.name,
                    syncStatus = SyncStatus.MANUAL.name,
                    lastError = null,
                    primaryUsedPercent = 0,
                    primaryResetAtEpochMillis = null,
                    secondaryUsedPercent = 0,
                    secondaryResetAtEpochMillis = null,
                    lastSyncedEpochMillis = null,
                    sortOrder = 2,
                ),
                SubscriptionEntity(
                    id = "grok-personal",
                    provider = ProviderType.GROK.name,
                    label = "Grok",
                    shortTag = "Л",
                    planName = "SuperGrok",
                    scope = AccountScope.PERSONAL.name,
                    billingCycle = BillingCycle.MONTHLY.name,
                    priceUsd = 30.0,
                    renewsAtEpochMillis = RenewalCalculator.localDateToEpochMillis(today.plusDays(12)),
                    autoRenew = true,
                    reminderDaysBefore = 3,
                    authMode = AuthMode.NONE.name,
                    syncStatus = SyncStatus.MANUAL.name,
                    lastError = null,
                    primaryUsedPercent = 0,
                    primaryResetAtEpochMillis = null,
                    secondaryUsedPercent = null,
                    secondaryResetAtEpochMillis = null,
                    lastSyncedEpochMillis = null,
                    sortOrder = 3,
                ),
                SubscriptionEntity(
                    id = "google-ai-pro-1",
                    provider = ProviderType.GOOGLE_AI_PRO.name,
                    label = "Google AI Pro #1",
                    shortTag = "Л1",
                    planName = "AI Pro",
                    scope = AccountScope.PERSONAL.name,
                    billingCycle = BillingCycle.MONTHLY.name,
                    priceUsd = 19.99,
                    renewsAtEpochMillis = RenewalCalculator.localDateToEpochMillis(today.plusDays(18)),
                    autoRenew = true,
                    reminderDaysBefore = 3,
                    authMode = AuthMode.NONE.name,
                    syncStatus = SyncStatus.MANUAL.name,
                    lastError = null,
                    primaryUsedPercent = 0,
                    primaryResetAtEpochMillis = null,
                    secondaryUsedPercent = 0,
                    secondaryResetAtEpochMillis = null,
                    lastSyncedEpochMillis = null,
                    sortOrder = 4,
                ),
                SubscriptionEntity(
                    id = "google-ai-pro-2",
                    provider = ProviderType.GOOGLE_AI_PRO.name,
                    label = "Google AI Pro #2",
                    shortTag = "Л2",
                    planName = "AI Pro",
                    scope = AccountScope.PERSONAL.name,
                    billingCycle = BillingCycle.MONTHLY.name,
                    priceUsd = 19.99,
                    renewsAtEpochMillis = RenewalCalculator.localDateToEpochMillis(today.plusDays(25)),
                    autoRenew = true,
                    reminderDaysBefore = 3,
                    authMode = AuthMode.NONE.name,
                    syncStatus = SyncStatus.MANUAL.name,
                    lastError = null,
                    primaryUsedPercent = 0,
                    primaryResetAtEpochMillis = null,
                    secondaryUsedPercent = 0,
                    secondaryResetAtEpochMillis = null,
                    lastSyncedEpochMillis = null,
                    sortOrder = 5,
                ),
            )
        }
    }
}
