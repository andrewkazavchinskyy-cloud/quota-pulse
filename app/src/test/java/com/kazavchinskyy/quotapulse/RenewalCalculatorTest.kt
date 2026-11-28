package com.kazavchinskyy.quotapulse

import com.kazavchinskyy.quotapulse.domain.RenewalCalculator
import com.kazavchinskyy.quotapulse.domain.model.BillingCycle
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class RenewalCalculatorTest {

    private val utc = ZoneOffset.UTC

    @Test
    fun autoRenewRollsPastMonthlyDateForward() {
        val now = LocalDate.of(2026, 11, 28).atStartOfDay(utc).toInstant().toEpochMilli()
        val pastBilling = LocalDate.of(2026, 10, 5).atStartOfDay(utc).toInstant().toEpochMilli()

        val effective = RenewalCalculator.effectiveRenewalDate(
            renewsAtEpochMillis = pastBilling,
            billingCycle = BillingCycle.MONTHLY,
            autoRenew = true,
            nowEpochMillis = now,
            zoneId = utc,
        )
        assertEquals(LocalDate.of(2026, 12, 5), effective)

        val days = RenewalCalculator.daysUntilRenewal(
            renewsAtEpochMillis = pastBilling,
            billingCycle = BillingCycle.MONTHLY,
            autoRenew = true,
            nowEpochMillis = now,
            zoneId = utc,
        )
        assertEquals(7L, days)
    }

    @Test
    fun cancelledSubscriptionDoesNotRollForward() {
        val now = LocalDate.of(2026, 11, 28).atStartOfDay(utc).toInstant().toEpochMilli()
        val expiredDate = LocalDate.of(2026, 11, 25).atStartOfDay(utc).toInstant().toEpochMilli()

        val days = RenewalCalculator.daysUntilRenewal(
            renewsAtEpochMillis = expiredDate,
            billingCycle = BillingCycle.MONTHLY,
            autoRenew = false,
            nowEpochMillis = now,
            zoneId = utc,
        )
        assertEquals(-3L, days)
        assertEquals(
            "expired",
            RenewalCalculator.formatRenewalCompact(days, LocalDate.of(2026, 11, 25)),
        )
    }

    @Test
    fun expiredResetWindowDecaysUsageToZero() {
        val now = 1_700_000_000_000L
        assertEquals(0, RenewalCalculator.effectiveUsagePercent(87, now - 60_000L, now))
        assertEquals(87, RenewalCalculator.effectiveUsagePercent(87, now + 60_000L, now))
        assertEquals("reset", RenewalCalculator.formatResetCountdown(now - 1_000L, now))
        assertEquals("1h 40m", RenewalCalculator.formatResetCountdown(now + 100 * 60_000L, now))
    }
}
