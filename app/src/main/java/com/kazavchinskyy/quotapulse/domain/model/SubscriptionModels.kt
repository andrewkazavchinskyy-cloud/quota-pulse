package com.kazavchinskyy.quotapulse.domain.model

enum class AccountScope(
    val label: String,
    val shortBadge: String,
) {
    PERSONAL("Personal", "P"),
    WORK("Work", "W");

    companion object {
        fun fromName(name: String): AccountScope =
            entries.firstOrNull { it.name == name } ?: PERSONAL
    }
}

enum class BillingCycle(
    val label: String,
) {
    MONTHLY("Monthly"),
    YEARLY("Yearly"),
    ONE_TIME("One-time / no renewal");

    companion object {
        fun fromName(name: String): BillingCycle =
            entries.firstOrNull { it.name == name } ?: MONTHLY
    }
}

enum class AuthMode {
    NONE,
    WEB_SESSION,
    OAUTH_TOKEN,
    API_KEY;

    companion object {
        fun fromName(name: String): AuthMode =
            entries.firstOrNull { it.name == name } ?: NONE
    }
}

enum class SyncStatus(val label: String) {
    MANUAL("Manual"),
    LIVE("Live"),
    REAUTH_REQUIRED("Sign in needed"),
    ERROR("Sync error");

    companion object {
        fun fromName(name: String): SyncStatus =
            entries.firstOrNull { it.name == name } ?: MANUAL
    }
}

data class SubscriptionAccount(
    val id: String,
    val provider: ProviderType,
    val label: String,
    val shortTag: String,
    val planName: String,
    val scope: AccountScope,
    val billingCycle: BillingCycle,
    val priceUsd: Double,
    val renewsAtEpochMillis: Long,
    val autoRenew: Boolean,
    val reminderDaysBefore: Int,
    val authMode: AuthMode,
    val syncStatus: SyncStatus,
    val lastError: String?,
    val primaryUsedPercent: Int,
    val primaryResetAtEpochMillis: Long?,
    val secondaryUsedPercent: Int?,
    val secondaryResetAtEpochMillis: Long?,
    val lastSyncedEpochMillis: Long?,
    val sortOrder: Int,
) {
    val telemetryCode: String
        get() = "${provider.shortCode}-${shortTag.ifBlank { scope.shortBadge }}"
}

data class AccountCredentials(
    val cookieHeader: String? = null,
    val accessToken: String? = null,
    val refreshToken: String? = null,
    val accountOrOrgId: String? = null,
    val apiKey: String? = null,
)

data class QuotaFetchResult(
    val primaryUsedPercent: Int,
    val primaryResetAtEpochMillis: Long? = null,
    val secondaryUsedPercent: Int? = null,
    val secondaryResetAtEpochMillis: Long? = null,
    val detectedPlanName: String? = null,
    val detectedRenewsAtEpochMillis: Long? = null,
    val detectedAutoRenew: Boolean? = null,
    val detectedBillingCycle: BillingCycle? = null,
    val detectedPriceUsd: Double? = null,
    val updatedAccessToken: String? = null,
    val updatedRefreshToken: String? = null,
    val updatedAccountOrOrgId: String? = null,
)
