package com.kazavchinskyy.quotapulse.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.itemsIndexed
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontFamily
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.kazavchinskyy.quotapulse.MainActivity
import com.kazavchinskyy.quotapulse.QuotaPulseApp
import com.kazavchinskyy.quotapulse.domain.RenewalCalculator
import com.kazavchinskyy.quotapulse.domain.model.BillingCycle
import com.kazavchinskyy.quotapulse.domain.model.SubscriptionAccount
import java.util.Locale

private suspend fun loadAccounts(context: Context): List<SubscriptionAccount> {
    val repo = (context.applicationContext as QuotaPulseApp).container.repository
    repo.ensureSeeded()
    return repo.getAll()
}

private fun latestSyncAge(accounts: List<SubscriptionAccount>, now: Long): String {
    val latest = accounts.mapNotNull { it.lastSyncedEpochMillis }.maxOrNull()
    return RenewalCalculator.formatSyncAge(latest, now)
}

/**
 * 2x2 Mini Telemetry Pro Widget:
 * Shows 4 compact monospace rows (status dot + CLD-Л + 5h% + renewal days).
 */
class QuotaPulseMiniWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val accounts = loadAccounts(context)
        val now = System.currentTimeMillis()
        provideContent {
            GlanceTheme {
                MiniWidgetContent(accounts = accounts, nowMillis = now)
            }
        }
    }
}

@Composable
private fun MiniWidgetContent(accounts: List<SubscriptionAccount>, nowMillis: Long) {
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .cornerRadius(24.dp)
            .background(GlanceTheme.colors.widgetBackground)
            .clickable(actionStartActivity<MainActivity>())
            .padding(12.dp),
    ) {
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "QUOTA",
                modifier = GlanceModifier.defaultWeight(),
                style = TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                ),
            )
            Text(
                text = "5ч/дн",
                style = TextStyle(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                ),
            )
        }

        Spacer(modifier = GlanceModifier.height(6.dp))
        Box(modifier = GlanceModifier.fillMaxWidth().height(1.dp).background(TelemetryColors.divider)) {}
        Spacer(modifier = GlanceModifier.height(6.dp))

        accounts.take(4).forEach { account ->
            val primaryUsed = RenewalCalculator.effectiveUsagePercent(
                account.primaryUsedPercent,
                account.primaryResetAtEpochMillis,
                nowMillis,
            )
            val secondaryUsed = account.secondaryUsedPercent?.let {
                RenewalCalculator.effectiveUsagePercent(it, account.secondaryResetAtEpochMillis, nowMillis)
            }
            val used = maxOf(primaryUsed, secondaryUsed ?: 0)
            val days = RenewalCalculator.daysUntilRenewal(
                account.renewsAtEpochMillis,
                account.billingCycle,
                account.autoRenew,
                nowMillis,
            )
            val effectiveDate = RenewalCalculator.effectiveRenewalDate(
                account.renewsAtEpochMillis,
                account.billingCycle,
                account.autoRenew,
                nowMillis,
            )
            val renew = RenewalCalculator.formatRenewalCompact(days, effectiveDate)

            Row(
                modifier = GlanceModifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TelemetryStatusDot(used, account.syncStatus)
                Spacer(modifier = GlanceModifier.width(5.dp))
                Text(
                    text = account.telemetryCode,
                    modifier = GlanceModifier.defaultWeight(),
                    maxLines = 1,
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurface,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                    ),
                )
                Text(
                    text = "${used}%",
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurface,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace,
                    ),
                )
                Spacer(modifier = GlanceModifier.width(5.dp))
                Text(
                    text = renew,
                    style = TextStyle(
                        color = if (days <= 3L) TelemetryColors.hot else GlanceTheme.colors.onSurfaceVariant,
                        fontSize = 13.sp,
                        fontWeight = if (days <= 3L) FontWeight.Bold else FontWeight.Normal,
                        fontFamily = FontFamily.Monospace,
                    ),
                )
            }
        }
    }
}

/**
 * 4x2 Medium Telemetry Pro Widget:
 * Shows 4 rows with dual stacked 5h + 7d bars, % used, and renewal countdown.
 */
class QuotaPulseMediumWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val accounts = loadAccounts(context)
        val now = System.currentTimeMillis()
        provideContent {
            GlanceTheme {
                MediumWidgetContent(accounts = accounts, nowMillis = now)
            }
        }
    }
}

@Composable
private fun MediumWidgetContent(accounts: List<SubscriptionAccount>, nowMillis: Long) {
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .cornerRadius(26.dp)
            .background(GlanceTheme.colors.widgetBackground)
            .clickable(actionStartActivity<MainActivity>())
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "QUOTAPULSE · 5ч / 7д",
                modifier = GlanceModifier.defaultWeight(),
                maxLines = 1,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                ),
            )
            TelemetryRefreshBadge(latestSyncAge(accounts, nowMillis))
        }

        Spacer(modifier = GlanceModifier.height(5.dp))
        Box(modifier = GlanceModifier.fillMaxWidth().height(1.dp).background(TelemetryColors.divider)) {}
        Spacer(modifier = GlanceModifier.height(2.dp))

        LazyColumn(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
            itemsIndexed(accounts) { idx, account ->
                TelemetryDualRow(
                    account = account,
                    nowMillis = nowMillis,
                    showResetDetail = false,
                    showBottomDivider = idx < accounts.lastIndex,
                )
            }
        }
    }
}

/**
 * 4x4 Full Telemetry Pro Dashboard Widget:
 * Displays all 6+ subscriptions with interactive Все/Лич/Раб scope filter,
 * urgent expiry strip, dual 5h+7d progress bars, and reset countdowns.
 */
class QuotaPulseDashboardWidget : GlanceAppWidget() {
    override val stateDefinition = PreferencesGlanceStateDefinition

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val accounts = loadAccounts(context)
        val now = System.currentTimeMillis()
        provideContent {
            val prefs = currentState<Preferences>()
            val filter = WidgetScopeFilter.fromName(prefs[WidgetScopeFilter.PREF_KEY])
            GlanceTheme {
                DashboardWidgetContent(
                    allAccounts = accounts,
                    scopeFilter = filter,
                    nowMillis = now,
                )
            }
        }
    }
}

@Composable
private fun DashboardWidgetContent(
    allAccounts: List<SubscriptionAccount>,
    scopeFilter: WidgetScopeFilter,
    nowMillis: Long,
) {
    val visible = allAccounts.filter { scopeFilter.matches(it) }
    val soonest = visible.minByOrNull {
        RenewalCalculator.daysUntilRenewal(it.renewsAtEpochMillis, it.billingCycle, it.autoRenew, nowMillis)
    }
    val soonestDays = soonest?.let {
        RenewalCalculator.daysUntilRenewal(it.renewsAtEpochMillis, it.billingCycle, it.autoRenew, nowMillis)
    }

    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .cornerRadius(26.dp)
            .background(GlanceTheme.colors.widgetBackground)
            .clickable(actionStartActivity<MainActivity>())
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        // Header with interactive scope toggle + manual refresh
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "QUOTA · 5ч / 7д",
                modifier = GlanceModifier.defaultWeight(),
                maxLines = 1,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                ),
            )
            Text(
                text = scopeFilter.labelRu,
                modifier = GlanceModifier
                    .cornerRadius(8.dp)
                    .background(GlanceTheme.colors.primaryContainer)
                    .clickable(actionRunCallback<CycleWidgetScopeAction>())
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                style = TextStyle(
                    color = GlanceTheme.colors.onPrimaryContainer,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                ),
            )
            Spacer(modifier = GlanceModifier.width(6.dp))
            TelemetryRefreshBadge(latestSyncAge(allAccounts, nowMillis))
        }

        // Urgent expiry banner when any subscription ends/renews within 3 days
        if (soonest != null && soonestDays != null && soonestDays <= 3L) {
            Spacer(modifier = GlanceModifier.height(6.dp))
            Row(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .cornerRadius(10.dp)
                    .background(TelemetryColors.urgentBg)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Скоро: ${soonest.label} (${soonest.scope.shortBadge})",
                    modifier = GlanceModifier.defaultWeight(),
                    maxLines = 1,
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurface,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        fontFamily = FontFamily.Monospace,
                    ),
                )
                Text(
                    text = if (soonestDays <= 0L) "сегодня" else "через ${soonestDays}д",
                    style = TextStyle(
                        color = TelemetryColors.hot,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                    ),
                )
            }
        }

        Spacer(modifier = GlanceModifier.height(6.dp))
        Box(modifier = GlanceModifier.fillMaxWidth().height(1.dp).background(TelemetryColors.divider)) {}
        Spacer(modifier = GlanceModifier.height(2.dp))

        LazyColumn(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
            itemsIndexed(visible) { idx, account ->
                TelemetryDualRow(
                    account = account,
                    nowMillis = nowMillis,
                    showResetDetail = true,
                    showBottomDivider = idx < visible.lastIndex,
                )
            }
        }

        // Compact bottom telemetry summary footer (eliminates dead space and surfaces next billing + burn rate)
        val monthlyTotal = visible.sumOf {
            when (it.billingCycle) {
                BillingCycle.MONTHLY -> it.priceUsd
                BillingCycle.YEARLY -> it.priceUsd / 12.0
                BillingCycle.ONE_TIME -> 0.0
            }
        }
        Box(modifier = GlanceModifier.fillMaxWidth().height(1.dp).background(TelemetryColors.divider)) {}
        Spacer(modifier = GlanceModifier.height(6.dp))
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val nextSummary = if (soonest != null && soonestDays != null) {
                "Ближ: ${soonest.telemetryCode} (${if (soonestDays <= 0L) "сег" else "${soonestDays}д"})"
            } else {
                "${visible.size} подписок"
            }
            Text(
                text = nextSummary,
                modifier = GlanceModifier.defaultWeight(),
                maxLines = 1,
                style = TextStyle(
                    color = if (soonestDays != null && soonestDays <= 3L) {
                        TelemetryColors.hot
                    } else {
                        GlanceTheme.colors.onSurfaceVariant
                    },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = FontFamily.Monospace,
                ),
            )
            Text(
                text = String.format(Locale.US, "$%.0f/мес", monthlyTotal),
                maxLines = 1,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                ),
            )
        }
    }
}

class QuotaPulseMiniWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = QuotaPulseMiniWidget()
}

class QuotaPulseMediumWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = QuotaPulseMediumWidget()
}

class QuotaPulseDashboardWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = QuotaPulseDashboardWidget()
}
