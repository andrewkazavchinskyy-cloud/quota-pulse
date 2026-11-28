package com.kazavchinskyy.quotapulse

import com.kazavchinskyy.quotapulse.domain.PlanPrices
import com.kazavchinskyy.quotapulse.domain.model.BillingCycle
import com.kazavchinskyy.quotapulse.domain.model.ProviderType
import org.junit.Assert.assertEquals
import org.junit.Test

class PlanPricesTest {

    @Test
    fun exactAmountBeatsListPrice() {
        assertEquals(24.0, PlanPrices.resolve(ProviderType.CLAUDE, "Pro", BillingCycle.MONTHLY, 24.0, 5.0), 0.0)
    }

    @Test
    fun monthlyKnownPlanGetsListPrice() {
        assertEquals(125.0, PlanPrices.resolve(ProviderType.CLAUDE, "Team · Max 5x", BillingCycle.MONTHLY, null, 20.0), 0.0)
        assertEquals(19.99, PlanPrices.resolve(ProviderType.GOOGLE_AI_PRO, "Google AI Pro", BillingCycle.MONTHLY, null, 0.0), 0.0)
        assertEquals(100.0, PlanPrices.resolve(ProviderType.CHATGPT, "Pro Lite", BillingCycle.MONTHLY, null, 20.0), 0.0)
    }

    @Test
    fun yearlyOrUnknownPlanKeepsCurrentPrice() {
        assertEquals(200.0, PlanPrices.resolve(ProviderType.CLAUDE, "Pro", BillingCycle.YEARLY, null, 200.0), 0.0)
        assertEquals(30.0, PlanPrices.resolve(ProviderType.GROK, "SuperGrok", BillingCycle.MONTHLY, null, 30.0), 0.0)
    }
}
