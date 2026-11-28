package com.kazavchinskyy.quotapulse.domain

import com.kazavchinskyy.quotapulse.domain.model.BillingCycle
import com.kazavchinskyy.quotapulse.domain.model.ProviderType

/**
 * Official monthly list prices in USD for plans the connectors detect, without tax or discounts.
 * Checked 2026-11-29 on claude.com/pricing, help.openai.com (Plus, Pro plans) and gemini.google/subscriptions.
 */
object PlanPrices {

    // ponytail: hand-kept table, edit it when a vendor changes prices; Grok is absent (its current lineup no longer lists SuperGrok).
    private val monthlyUsd: Map<ProviderType, Map<String, Double>> = mapOf(
        ProviderType.CLAUDE to mapOf(
            "Pro" to 20.0,
            "Max 5x" to 100.0,
            "Max 20x" to 200.0,
            "Team" to 25.0,
            "Team · Max 5x" to 125.0,
        ),
        ProviderType.CHATGPT to mapOf(
            "Plus" to 20.0,
            "Pro Lite" to 100.0,
            "Pro" to 200.0,
        ),
        ProviderType.GOOGLE_AI_PRO to mapOf(
            "Google AI Pro" to 19.99,
        ),
    )

    /** The provider's exact amount wins; otherwise the list price of a monthly plan; otherwise what the card already has. */
    fun resolve(
        provider: ProviderType,
        plan: String,
        cycle: BillingCycle,
        exactUsd: Double?,
        currentUsd: Double,
    ): Double = exactUsd
        ?: monthlyUsd[provider]?.get(plan)?.takeIf { cycle == BillingCycle.MONTHLY }
        ?: currentUsd
}
