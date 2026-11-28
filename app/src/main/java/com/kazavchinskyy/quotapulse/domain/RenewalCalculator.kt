package com.kazavchinskyy.quotapulse.domain

import com.kazavchinskyy.quotapulse.domain.model.BillingCycle
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.max

object RenewalCalculator {

    private val shortDateRu = DateTimeFormatter.ofPattern("d MMM", Locale("ru"))
    private val fullDateRu = DateTimeFormatter.ofPattern("d MMM yyyy", Locale("ru"))

    fun effectiveRenewalDate(
        renewsAtEpochMillis: Long,
        billingCycle: BillingCycle,
        autoRenew: Boolean,
        nowEpochMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): LocalDate {
        val today = Instant.ofEpochMilli(nowEpochMillis).atZone(zoneId).toLocalDate()
        var target = Instant.ofEpochMilli(renewsAtEpochMillis).atZone(zoneId).toLocalDate()
        if (!autoRenew || billingCycle == BillingCycle.ONE_TIME) {
            return target
        }
        var guard = 0
        while (target.isBefore(today) && guard < 120) {
            target = when (billingCycle) {
                BillingCycle.MONTHLY -> target.plusMonths(1)
                BillingCycle.YEARLY -> target.plusYears(1)
                BillingCycle.ONE_TIME -> target
            }
            guard++
        }
        return target
    }

    fun daysUntilRenewal(
        renewsAtEpochMillis: Long,
        billingCycle: BillingCycle,
        autoRenew: Boolean,
        nowEpochMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long {
        val today = Instant.ofEpochMilli(nowEpochMillis).atZone(zoneId).toLocalDate()
        val effective = effectiveRenewalDate(renewsAtEpochMillis, billingCycle, autoRenew, nowEpochMillis, zoneId)
        return ChronoUnit.DAYS.between(today, effective)
    }

    fun formatRenewalCompact(
        daysRemaining: Long,
        effectiveDate: LocalDate,
    ): String = when {
        daysRemaining < 0 -> "истек"
        daysRemaining == 0L -> "сег"
        daysRemaining <= 9L -> "${daysRemaining}д"
        else -> effectiveDate.format(shortDateRu).replace(".", "")
    }

    fun formatRenewalDetailed(
        daysRemaining: Long,
        effectiveDate: LocalDate,
        autoRenew: Boolean,
    ): String {
        val dateText = effectiveDate.format(fullDateRu).replace(".", "")
        val verb = if (autoRenew) "Продление" else "Истекает"
        return when {
            daysRemaining < 0 -> "Подписка истекла ($dateText)"
            daysRemaining == 0L -> "$verb сегодня ($dateText)"
            daysRemaining == 1L -> "$verb завтра ($dateText)"
            else -> "$verb через ${daysRemaining} дн · $dateText"
        }
    }

    fun effectiveUsagePercent(
        rawPercent: Int,
        resetAtEpochMillis: Long?,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Int {
        if (resetAtEpochMillis != null && resetAtEpochMillis <= nowEpochMillis) {
            return 0
        }
        return rawPercent.coerceIn(0, 100)
    }

    fun formatResetCountdown(
        resetAtEpochMillis: Long?,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): String {
        if (resetAtEpochMillis == null) return "—"
        val diffMillis = resetAtEpochMillis - nowEpochMillis
        if (diffMillis <= 0L) return "сброшен"
        val totalMinutes = max(1L, diffMillis / 60_000L)
        val days = totalMinutes / (60L * 24L)
        val hours = (totalMinutes % (60L * 24L)) / 60L
        val minutes = totalMinutes % 60L
        return when {
            days > 0 -> "${days}д ${hours}ч"
            hours > 0 -> "${hours}ч ${minutes}м"
            else -> "${minutes}м"
        }
    }

    fun formatSyncAge(
        lastSyncedEpochMillis: Long?,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): String {
        if (lastSyncedEpochMillis == null) return "manual"
        val diffMinutes = max(0L, (nowEpochMillis - lastSyncedEpochMillis) / 60_000L)
        return when {
            diffMinutes < 1L -> "<1м"
            diffMinutes < 60L -> "${diffMinutes}м"
            diffMinutes < 24 * 60L -> "${diffMinutes / 60L}ч"
            else -> "${diffMinutes / (24 * 60L)}д"
        }
    }

    fun localDateToEpochMillis(
        date: LocalDate,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long = date.atStartOfDay(zoneId).toInstant().toEpochMilli()
}
