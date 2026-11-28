package com.kazavchinskyy.quotapulse.domain.model

enum class AccountScope(
    val displayRu: String,
    val shortBadge: String,
) {
    PERSONAL("Личная", "Л"),
    WORK("Рабочая", "Р");

    companion object {
        fun fromName(name: String): AccountScope =
            entries.firstOrNull { it.name == name } ?: PERSONAL
    }
}

enum class BillingCycle(
    val displayRu: String,
) {
    MONTHLY("Ежемесячно"),
    YEARLY("Ежегодно"),
    ONE_TIME("Разовая / без продления");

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

enum class SyncStatus(val labelRu: String) {
    MANUAL("Вручную"),
    LIVE("Live"),
    REAUTH_REQUIRED("Нужен вход"),
    ERROR("Ошибка синка");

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
