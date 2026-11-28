package com.kazavchinskyy.quotapulse.domain.model

enum class ProviderType(
    val displayName: String,
    val shortCode: String,
    val defaultPlan: String,
    val loginUrl: String,
    val cookieDomain: String,
    val primaryWindowLabel: String,
    val secondaryWindowLabel: String?,
    val supportsLiveSessionSync: Boolean,
) {
    CLAUDE(
        displayName = "Claude",
        shortCode = "CLD",
        defaultPlan = "Pro / Max",
        loginUrl = "https://claude.ai/login",
        cookieDomain = "https://claude.ai",
        primaryWindowLabel = "5h",
        secondaryWindowLabel = "7d",
        supportsLiveSessionSync = true,
    ),
    CHATGPT(
        displayName = "ChatGPT",
        shortCode = "GPT",
        defaultPlan = "Plus / Pro",
        loginUrl = "https://chatgpt.com/",
        cookieDomain = "https://chatgpt.com",
        primaryWindowLabel = "5h",
        secondaryWindowLabel = "7d",
        supportsLiveSessionSync = true,
    ),
    GROK(
        displayName = "Grok",
        shortCode = "GRK",
        defaultPlan = "SuperGrok",
        loginUrl = "https://grok.com/",
        cookieDomain = "https://grok.com",
        primaryWindowLabel = "окно",
        secondaryWindowLabel = null,
        supportsLiveSessionSync = true,
    ),
    GOOGLE_AI_PRO(
        displayName = "Google AI Pro",
        shortCode = "GEM",
        defaultPlan = "AI Pro",
        loginUrl = "https://one.google.com/about/plans",
        cookieDomain = "https://one.google.com",
        primaryWindowLabel = "квота",
        secondaryWindowLabel = "месяц",
        supportsLiveSessionSync = false,
    ),
    CURSOR(
        displayName = "Cursor",
        shortCode = "CRS",
        defaultPlan = "Pro",
        loginUrl = "https://www.cursor.com/settings",
        cookieDomain = "https://www.cursor.com",
        primaryWindowLabel = "месяц",
        secondaryWindowLabel = null,
        supportsLiveSessionSync = false,
    ),
    OPENROUTER(
        displayName = "OpenRouter",
        shortCode = "ORT",
        defaultPlan = "Credits",
        loginUrl = "https://openrouter.ai/keys",
        cookieDomain = "https://openrouter.ai",
        primaryWindowLabel = "лимит",
        secondaryWindowLabel = null,
        supportsLiveSessionSync = true,
    ),
    CUSTOM(
        displayName = "Другой ИИ",
        shortCode = "AI",
        defaultPlan = "Подписка",
        loginUrl = "",
        cookieDomain = "",
        primaryWindowLabel = "лимит",
        secondaryWindowLabel = null,
        supportsLiveSessionSync = false,
    );

    companion object {
        fun fromName(name: String): ProviderType =
            entries.firstOrNull { it.name == name } ?: CUSTOM
    }
}
