package com.kazavchinskyy.quotapulse.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.kazavchinskyy.quotapulse.domain.model.AccountScope
import com.kazavchinskyy.quotapulse.domain.model.AuthMode
import com.kazavchinskyy.quotapulse.domain.model.BillingCycle
import com.kazavchinskyy.quotapulse.domain.model.ProviderType
import com.kazavchinskyy.quotapulse.domain.model.SubscriptionAccount
import com.kazavchinskyy.quotapulse.domain.model.SyncStatus

@Entity(tableName = "subscriptions")
data class SubscriptionEntity(
    @PrimaryKey val id: String,
    val provider: String,
    val label: String,
    val shortTag: String,
    val planName: String,
    val scope: String,
    val billingCycle: String,
    val priceUsd: Double,
    val renewsAtEpochMillis: Long,
    val autoRenew: Boolean,
    val reminderDaysBefore: Int,
    val authMode: String,
    val syncStatus: String,
    val lastError: String?,
    val primaryUsedPercent: Int,
    val primaryResetAtEpochMillis: Long?,
    val secondaryUsedPercent: Int?,
    val secondaryResetAtEpochMillis: Long?,
    val lastSyncedEpochMillis: Long?,
    val sortOrder: Int,
) {
    fun toDomain(): SubscriptionAccount = SubscriptionAccount(
        id = id,
        provider = ProviderType.fromName(provider),
        label = label,
        shortTag = shortTag,
        planName = planName,
        scope = AccountScope.fromName(scope),
        billingCycle = BillingCycle.fromName(billingCycle),
        priceUsd = priceUsd,
        renewsAtEpochMillis = renewsAtEpochMillis,
        autoRenew = autoRenew,
        reminderDaysBefore = reminderDaysBefore,
        authMode = AuthMode.fromName(authMode),
        syncStatus = SyncStatus.fromName(syncStatus),
        lastError = lastError,
        primaryUsedPercent = primaryUsedPercent,
        primaryResetAtEpochMillis = primaryResetAtEpochMillis,
        secondaryUsedPercent = secondaryUsedPercent,
        secondaryResetAtEpochMillis = secondaryResetAtEpochMillis,
        lastSyncedEpochMillis = lastSyncedEpochMillis,
        sortOrder = sortOrder,
    )

    companion object {
        fun fromDomain(account: SubscriptionAccount): SubscriptionEntity = SubscriptionEntity(
            id = account.id,
            provider = account.provider.name,
            label = account.label,
            shortTag = account.shortTag,
            planName = account.planName,
            scope = account.scope.name,
            billingCycle = account.billingCycle.name,
            priceUsd = account.priceUsd,
            renewsAtEpochMillis = account.renewsAtEpochMillis,
            autoRenew = account.autoRenew,
            reminderDaysBefore = account.reminderDaysBefore,
            authMode = account.authMode.name,
            syncStatus = account.syncStatus.name,
            lastError = account.lastError,
            primaryUsedPercent = account.primaryUsedPercent,
            primaryResetAtEpochMillis = account.primaryResetAtEpochMillis,
            secondaryUsedPercent = account.secondaryUsedPercent,
            secondaryResetAtEpochMillis = account.secondaryResetAtEpochMillis,
            lastSyncedEpochMillis = account.lastSyncedEpochMillis,
            sortOrder = account.sortOrder,
        )
    }
}
