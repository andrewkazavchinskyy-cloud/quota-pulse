package com.kazavchinskyy.quotapulse.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontFamily
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.kazavchinskyy.quotapulse.domain.RenewalCalculator
import com.kazavchinskyy.quotapulse.domain.model.AccountScope
import com.kazavchinskyy.quotapulse.domain.model.SubscriptionAccount
import com.kazavchinskyy.quotapulse.domain.model.SyncStatus
import com.kazavchinskyy.quotapulse.worker.QuotaSyncWorker

enum class WidgetScopeFilter(val labelRu: String) {
    ALL("Все"),
    PERSONAL("Лич"),
    WORK("Раб");

    fun next(): WidgetScopeFilter = when (this) {
        ALL -> PERSONAL
        PERSONAL -> WORK
        WORK -> ALL
    }

    fun matches(account: SubscriptionAccount): Boolean = when (this) {
        ALL -> true
        PERSONAL -> account.scope == AccountScope.PERSONAL
        WORK -> account.scope == AccountScope.WORK
    }

    companion object {
        val PREF_KEY = stringPreferencesKey("widget_scope_filter")
        fun fromName(raw: String?): WidgetScopeFilter =
            entries.firstOrNull { it.name == raw } ?: ALL
    }
}

object TelemetryColors {
    val ok: ColorProvider = ColorProvider(day = Color(0xFF059669), night = Color(0xFF34D399))
    val warn: ColorProvider = ColorProvider(day = Color(0xFFD97706), night = Color(0xFFFBBF24))
    val hot: ColorProvider = ColorProvider(day = Color(0xFFDC2626), night = Color(0xFFF87171))
    val secondaryBar: ColorProvider = ColorProvider(day = Color(0xFF4F46E5), night = Color(0xFF818CF8))
    val track: ColorProvider = ColorProvider(day = Color(0x22000000), night = Color(0x2EFFFFFF))
    val urgentBg: ColorProvider = ColorProvider(day = Color(0x1ADC2626), night = Color(0x2AF87171))
    val divider: ColorProvider = ColorProvider(day = Color(0x18000000), night = Color(0x22FFFFFF))

    fun forUsage(usedPercent: Int, syncStatus: SyncStatus): ColorProvider = when {
        syncStatus == SyncStatus.REAUTH_REQUIRED -> warn
        usedPercent >= 80 -> hot
        usedPercent >= 55 -> warn
        else -> ok
    }
}

class RefreshQuotasAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        QuotaSyncWorker.enqueueNow(context)
        QuotaWidgetUpdater.refreshAll(context)
    }
}

class CycleWidgetScopeAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        updateAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId) { prefs ->
            val current = WidgetScopeFilter.fromName(prefs[WidgetScopeFilter.PREF_KEY])
            prefs.toMutablePreferences().apply {
                this[WidgetScopeFilter.PREF_KEY] = current.next().name
            }
        }
        QuotaPulseDashboardWidget().update(context, glanceId)
    }
}

@Composable
fun TelemetryStatusDot(usedPercent: Int, syncStatus: SyncStatus) {
    Box(
        modifier = GlanceModifier
            .size(8.dp)
            .cornerRadius(4.dp)
            .background(TelemetryColors.forUsage(usedPercent, syncStatus)),
    ) {}
}

@Composable
fun TelemetryDualRow(
    account: SubscriptionAccount,
    nowMillis: Long,
    showResetDetail: Boolean,
    showBottomDivider: Boolean = true,
) {
    val primaryUsed = RenewalCalculator.effectiveUsagePercent(
        account.primaryUsedPercent,
        account.primaryResetAtEpochMillis,
        nowMillis,
    )
    val secondaryUsed = account.secondaryUsedPercent?.let {
        RenewalCalculator.effectiveUsagePercent(it, account.secondaryResetAtEpochMillis, nowMillis)
    }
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
    val renewText = RenewalCalculator.formatRenewalCompact(days, effectiveDate)
    val urgentRenewal = days <= 3L

    val primaryShortLabel = when (account.provider.primaryWindowLabel) {
        "5h" -> "5ч"
        "pro" -> "pr"
        "окно" -> "ок"
        "квота" -> "кв"
        else -> "лм"
    }
    val secondaryShortLabel = when (account.provider.secondaryWindowLabel) {
        "7d" -> "7д"
        "flash" -> "fl"
        "месяц" -> "мс"
        else -> "7д"
    }
    val primaryColor = TelemetryColors.forUsage(primaryUsed, account.syncStatus)
    val showPrimaryBar = primaryUsed > 0 || account.primaryResetAtEpochMillis != null || account.secondaryResetAtEpochMillis == null
    val effectivePeakUsed = maxOf(
        if (showPrimaryBar) primaryUsed else 0,
        secondaryUsed ?: 0,
    )
    val secondaryColor = if (!showPrimaryBar && secondaryUsed != null) {
        TelemetryColors.forUsage(secondaryUsed, account.syncStatus)
    } else {
        TelemetryColors.secondaryBar
    }

    Column(modifier = GlanceModifier.fillMaxWidth()) {
        Row(
            modifier = GlanceModifier.fillMaxWidth().padding(vertical = if (showResetDetail) 8.dp else 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TelemetryStatusDot(effectivePeakUsed, account.syncStatus)
            Spacer(modifier = GlanceModifier.width(6.dp))

            // Account telemetry code + reset/plan subtitle
            Column(modifier = GlanceModifier.width(74.dp)) {
                Text(
                    text = account.telemetryCode,
                    maxLines = 1,
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurface,
                        fontSize = if (showResetDetail) 14.sp else 13.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                    ),
                )
                if (showResetDetail) {
                    val activeReset = account.primaryResetAtEpochMillis ?: account.secondaryResetAtEpochMillis
                    val subLabel = when {
                        account.syncStatus == SyncStatus.REAUTH_REQUIRED -> "вход!"
                        activeReset != null ->
                            RenewalCalculator.formatResetCountdown(activeReset, nowMillis)
                        else -> account.planName.take(9)
                    }
                    Text(
                        text = subLabel,
                        maxLines = 1,
                        style = TextStyle(
                            color = if (account.syncStatus == SyncStatus.REAUTH_REQUIRED) {
                                TelemetryColors.warn
                            } else {
                                GlanceTheme.colors.onSurfaceVariant
                            },
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                        ),
                    )
                }
            }

            Spacer(modifier = GlanceModifier.width(6.dp))

            // Explicitly labeled 5ч + 7д bars with individual percentages
            Column(modifier = GlanceModifier.defaultWeight()) {
                if (showPrimaryBar) {
                    Row(
                        modifier = GlanceModifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = primaryShortLabel,
                            modifier = GlanceModifier.width(22.dp),
                            maxLines = 1,
                            style = TextStyle(
                                color = primaryColor,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                            ),
                        )
                        LinearProgressIndicator(
                            progress = primaryUsed / 100f,
                            modifier = GlanceModifier.defaultWeight().height(6.dp).cornerRadius(3.dp),
                            color = primaryColor,
                            backgroundColor = TelemetryColors.track,
                        )
                        Spacer(modifier = GlanceModifier.width(5.dp))
                        Text(
                            text = "${primaryUsed}%",
                            modifier = GlanceModifier.width(34.dp),
                            maxLines = 1,
                            style = TextStyle(
                                color = GlanceTheme.colors.onSurface,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                            ),
                        )
                    }
                }

                if (secondaryUsed != null) {
                    if (showPrimaryBar) {
                        Spacer(modifier = GlanceModifier.height(4.dp))
                    }
                    Row(
                        modifier = GlanceModifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = secondaryShortLabel,
                            modifier = GlanceModifier.width(22.dp),
                            maxLines = 1,
                            style = TextStyle(
                                color = secondaryColor,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                            ),
                        )
                        LinearProgressIndicator(
                            progress = secondaryUsed / 100f,
                            modifier = GlanceModifier.defaultWeight().height(if (showPrimaryBar) 5.dp else 6.dp).cornerRadius(3.dp),
                            color = secondaryColor,
                            backgroundColor = TelemetryColors.track,
                        )
                        Spacer(modifier = GlanceModifier.width(5.dp))
                        Text(
                            text = "${secondaryUsed}%",
                            modifier = GlanceModifier.width(34.dp),
                            maxLines = 1,
                            style = TextStyle(
                                color = if (showPrimaryBar) GlanceTheme.colors.onSurfaceVariant else GlanceTheme.colors.onSurface,
                                fontSize = 11.sp,
                                fontWeight = if (showPrimaryBar) FontWeight.Normal else FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                            ),
                        )
                    }
                }
            }

            Spacer(modifier = GlanceModifier.width(6.dp))

            // Renewal / expiry date column
            Row(
                modifier = GlanceModifier.width(56.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalAlignment = Alignment.End,
            ) {
                Text(
                    text = renewText,
                    maxLines = 1,
                    style = TextStyle(
                        color = if (urgentRenewal) TelemetryColors.hot else GlanceTheme.colors.onSurface,
                        fontSize = if (showResetDetail) 12.sp else 11.sp,
                        fontWeight = if (urgentRenewal) FontWeight.Bold else FontWeight.Medium,
                        fontFamily = FontFamily.Monospace,
                    ),
                )
            }
        }
        if (showBottomDivider) {
            Box(modifier = GlanceModifier.fillMaxWidth().height(1.dp).background(TelemetryColors.divider)) {}
        }
    }
}

@Composable
fun TelemetryRefreshBadge(syncAgeLabel: String) {
    Text(
        text = "↻ $syncAgeLabel",
        modifier = GlanceModifier
            .cornerRadius(8.dp)
            .background(GlanceTheme.colors.secondaryContainer)
            .clickable(actionRunCallback<RefreshQuotasAction>())
            .padding(horizontal = 8.dp, vertical = 3.dp),
        style = TextStyle(
            color = GlanceTheme.colors.onSecondaryContainer,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
        ),
    )
}
