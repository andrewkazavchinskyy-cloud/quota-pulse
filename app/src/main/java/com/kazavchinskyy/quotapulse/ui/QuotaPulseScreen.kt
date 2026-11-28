package com.kazavchinskyy.quotapulse.ui

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kazavchinskyy.quotapulse.domain.RenewalCalculator
import com.kazavchinskyy.quotapulse.domain.model.AccountScope
import com.kazavchinskyy.quotapulse.domain.model.AuthMode
import com.kazavchinskyy.quotapulse.domain.model.BillingCycle
import com.kazavchinskyy.quotapulse.domain.model.ProviderType
import com.kazavchinskyy.quotapulse.domain.model.SubscriptionAccount
import com.kazavchinskyy.quotapulse.domain.model.SyncStatus
import com.kazavchinskyy.quotapulse.ui.components.AddEditSubscriptionDialog
import com.kazavchinskyy.quotapulse.ui.components.QuickQuotaDialog
import com.kazavchinskyy.quotapulse.ui.components.WebSessionLoginDialog
import com.kazavchinskyy.quotapulse.ui.theme.StatusPalette
import com.kazavchinskyy.quotapulse.widget.QuotaPulseDashboardWidgetReceiver
import com.kazavchinskyy.quotapulse.widget.QuotaPulseMediumWidgetReceiver
import com.kazavchinskyy.quotapulse.widget.QuotaPulseMiniWidgetReceiver
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuotaPulseScreen(viewModel: QuotaPulseViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var showAddDialog by remember { mutableStateOf(false) }
    var editingAccount by remember { mutableStateOf<SubscriptionAccount?>(null) }
    var loginAccount by remember { mutableStateOf<SubscriptionAccount?>(null) }
    var quickQuotaAccount by remember { mutableStateOf<SubscriptionAccount?>(null) }

    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearMessage()
        }
    }

    if (showAddDialog || editingAccount != null) {
        AddEditSubscriptionDialog(
            existing = editingAccount,
            nextSortOrder = state.accounts.size,
            onDismiss = {
                showAddDialog = false
                editingAccount = null
            },
            onSave = { viewModel.saveSubscription(it) },
            onDelete = if (editingAccount != null) { id -> viewModel.deleteSubscription(id) } else null,
        )
    }

    loginAccount?.let { acc ->
        WebSessionLoginDialog(
            account = acc,
            onDismiss = { loginAccount = null },
            onCredentialsCaptured = { mode, creds ->
                viewModel.connectCredentials(acc.id, mode, creds)
            },
            onDisconnect = { viewModel.disconnectAccount(acc.id) },
        )
        return
    }

    quickQuotaAccount?.let { acc ->
        QuickQuotaDialog(
            account = acc,
            onDismiss = { quickQuotaAccount = null },
            onApply = { p, hrs, s ->
                viewModel.saveManualQuota(acc.id, p, hrs, s)
            },
        )
    }

    val now = System.currentTimeMillis()
    val monthlyTotalUsd = state.accounts.sumOf {
        when (it.billingCycle) {
            BillingCycle.MONTHLY -> it.priceUsd
            BillingCycle.YEARLY -> it.priceUsd / 12.0
            BillingCycle.ONE_TIME -> 0.0
        }
    }
    val soonest = state.accounts.minByOrNull {
        RenewalCalculator.daysUntilRenewal(it.renewsAtEpochMillis, it.billingCycle, it.autoRenew, now)
    }
    val soonestDays = soonest?.let {
        RenewalCalculator.daysUntilRenewal(it.renewsAtEpochMillis, it.billingCycle, it.autoRenew, now)
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "QUOTAPULSE // TELEMETRY",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                            ),
                        )
                        Text(
                            text = "${state.accounts.size} subscriptions · widgets 2×2 · 4×2 · 4×3",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.syncAll() }, enabled = !state.isSyncing) {
                        if (state.isSyncing) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh all")
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { showAddDialog = true }) {
                Icon(Icons.Default.Add, contentDescription = "Add subscription")
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 92.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SummaryTelemetryHeader(
                    monthlyTotalUsd = monthlyTotalUsd,
                    soonest = soonest,
                    soonestDays = soonestDays,
                    liveCount = state.accounts.count { it.syncStatus == SyncStatus.LIVE },
                    totalCount = state.accounts.size,
                )
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ScopeFilter.entries.forEach { scopeFilter ->
                        val count = when (scopeFilter) {
                            ScopeFilter.ALL -> state.accounts.size
                            ScopeFilter.PERSONAL -> state.accounts.count { it.scope == AccountScope.PERSONAL }
                            ScopeFilter.WORK -> state.accounts.count { it.scope == AccountScope.WORK }
                        }
                        FilterChip(
                            selected = state.filter == scopeFilter,
                            onClick = { viewModel.setFilter(scopeFilter) },
                            label = { Text("${scopeFilter.label} ($count)") },
                        )
                    }
                }
            }

            if (state.accounts.isEmpty()) {
                item {
                    Text(
                        text = "No subscriptions yet. Tap + to add Claude, ChatGPT, Grok, Google AI Pro or any other plan, then tap Sign in on its card.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 24.dp),
                    )
                }
            }

            items(state.filteredAccounts, key = { it.id }) { account ->
                SubscriptionTelemetryCard(
                    account = account,
                    nowMillis = now,
                    onConnect = { loginAccount = account },
                    onQuickQuota = { quickQuotaAccount = account },
                    onSyncOne = { viewModel.syncAccount(account.id) },
                    onGoogleSignIn = { openUrl -> viewModel.signInGoogle(account.id, openUrl) },
                    onEdit = { editingAccount = account },
                )
            }
        }
    }
}

@Composable
private fun SummaryTelemetryHeader(
    monthlyTotalUsd: Double,
    soonest: SubscriptionAccount?,
    soonestDays: Long?,
    liveCount: Int,
    totalCount: Int,
) {
    val context = LocalContext.current
    val pinWidget: (Class<*>) -> Unit = { receiverClass ->
        val awm = AppWidgetManager.getInstance(context)
        if (awm.isRequestPinAppWidgetSupported) {
            awm.requestPinAppWidget(ComponentName(context, receiverClass), null, null)
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        shape = RoundedCornerShape(22.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = String.format(Locale.US, "$%.2f / mo", monthlyTotalUsd),
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                    ),
                )
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Text(
                        text = "LIVE $liveCount/$totalCount",
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }

            if (soonest != null && soonestDays != null) {
                val urgent = soonestDays <= 3L
                Text(
                    text = "Next: ${soonest.label} (${soonest.scope.label}) — " +
                        when {
                            soonestDays < 0L -> "expired"
                            soonestDays == 0L -> "today"
                            soonestDays == 1L -> "tomorrow"
                            else -> "in ${soonestDays} days"
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (urgent) StatusPalette.Hot else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = if (urgent) FontWeight.SemiBold else FontWeight.Normal,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Default.Widgets,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "Add to home:",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                AssistChip(
                    onClick = { pinWidget(QuotaPulseMiniWidgetReceiver::class.java) },
                    label = { Text("2×2", fontFamily = FontFamily.Monospace) },
                )
                AssistChip(
                    onClick = { pinWidget(QuotaPulseMediumWidgetReceiver::class.java) },
                    label = { Text("4×2", fontFamily = FontFamily.Monospace) },
                )
                AssistChip(
                    onClick = { pinWidget(QuotaPulseDashboardWidgetReceiver::class.java) },
                    label = { Text("4×3", fontFamily = FontFamily.Monospace) },
                )
            }
        }
    }
}

@Composable
private fun SubscriptionTelemetryCard(
    account: SubscriptionAccount,
    nowMillis: Long,
    onConnect: () -> Unit,
    onQuickQuota: () -> Unit,
    onSyncOne: () -> Unit,
    onGoogleSignIn: ((String) -> Unit) -> Unit,
    onEdit: () -> Unit,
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
    val showPrimaryInCard = primaryUsed > 0 || account.primaryResetAtEpochMillis != null || account.secondaryResetAtEpochMillis == null
    val peakUsed = maxOf(if (showPrimaryInCard) primaryUsed else 0, secondaryUsed ?: 0)
    val statusColor = when {
        account.syncStatus == SyncStatus.REAUTH_REQUIRED -> StatusPalette.Warn
        peakUsed >= 80 -> StatusPalette.Hot
        peakUsed >= 55 -> StatusPalette.Warn
        else -> StatusPalette.Ok
    }

    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Top row: status dot + telemetry code + label + scope + sync badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(statusColor),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = account.telemetryCode,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                    ),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${account.label} · ${account.planName}",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = "${account.scope.label} · ${String.format(Locale.US, "$%.2f", account.priceUsd)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = when (account.syncStatus) {
                        SyncStatus.LIVE -> StatusPalette.Ok.copy(alpha = 0.16f)
                        SyncStatus.REAUTH_REQUIRED -> StatusPalette.Warn.copy(alpha = 0.2f)
                        SyncStatus.ERROR -> StatusPalette.Hot.copy(alpha = 0.18f)
                        SyncStatus.MANUAL -> MaterialTheme.colorScheme.surfaceVariant
                    },
                ) {
                    Text(
                        text = account.syncStatus.label,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = when (account.syncStatus) {
                            SyncStatus.LIVE -> StatusPalette.Ok
                            SyncStatus.REAUTH_REQUIRED -> StatusPalette.Warn
                            SyncStatus.ERROR -> StatusPalette.Hot
                            SyncStatus.MANUAL -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }

            // Dual telemetry bars: Primary (5h) + Secondary (7d)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (showPrimaryInCard) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${account.provider.primaryWindowLabel}: ${primaryUsed}% used (${100 - primaryUsed}% left)",
                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                        )
                        Text(
                            text = "resets: ${RenewalCalculator.formatResetCountdown(account.primaryResetAtEpochMillis, nowMillis)}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    LinearProgressIndicator(
                        progress = { primaryUsed / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(7.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = statusColor,
                        gapSize = 0.dp,
                        drawStopIndicator = {},
                    )
                }

                if (secondaryUsed != null && account.provider.secondaryWindowLabel != null) {
                    if (showPrimaryInCard) Spacer(modifier = Modifier.height(2.dp))
                    val secBarColor = if (showPrimaryInCard) StatusPalette.SecondaryBar else statusColor
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = if (showPrimaryInCard) {
                                "${account.provider.secondaryWindowLabel}: ${secondaryUsed}%"
                            } else {
                                "${account.provider.secondaryWindowLabel}: ${secondaryUsed}% used (${100 - secondaryUsed}% left)"
                            },
                            style = (if (showPrimaryInCard) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelMedium)
                                .copy(fontFamily = FontFamily.Monospace),
                            color = if (showPrimaryInCard) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        )
                        if (account.secondaryResetAtEpochMillis != null) {
                            Text(
                                text = "resets: ${RenewalCalculator.formatResetCountdown(account.secondaryResetAtEpochMillis, nowMillis)}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    LinearProgressIndicator(
                        progress = { secondaryUsed / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(if (showPrimaryInCard) 4.dp else 7.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = secBarColor,
                        gapSize = 0.dp,
                        drawStopIndicator = {},
                    )
                }
            }

            // Renewal countdown line
            Text(
                text = RenewalCalculator.formatRenewalDetailed(days, effectiveDate, account.autoRenew),
                style = MaterialTheme.typography.bodySmall,
                color = if (days <= 3L) StatusPalette.Hot else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = if (days <= 3L) FontWeight.SemiBold else FontWeight.Normal,
            )

            if (!account.lastError.isNullOrBlank()) {
                Text(
                    text = account.lastError,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFF59E0B),
                )
            }

            // Actions row
            val context = LocalContext.current
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val openUrl: (String) -> Unit = { url ->
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                }
                if (account.provider == ProviderType.GOOGLE_AI_PRO) {
                    val needsLogin = account.authMode == AuthMode.NONE || account.syncStatus == SyncStatus.REAUTH_REQUIRED
                    var menuOpen by remember { mutableStateOf(false) }
                    Box {
                        AssistChip(
                            onClick = { if (needsLogin) onGoogleSignIn(openUrl) else menuOpen = true },
                            leadingIcon = { Icon(Icons.Default.Key, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            label = { Text(if (needsLogin) "Sign in with Google" else "Google") },
                        )
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("Switch account") },
                                onClick = { menuOpen = false; onGoogleSignIn(openUrl) },
                            )
                            DropdownMenuItem(
                                text = { Text("Google subscriptions") },
                                leadingIcon = { Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null) },
                                onClick = { menuOpen = false; openUrl("https://play.google.com/store/account/subscriptions") },
                            )
                            DropdownMenuItem(
                                text = { Text("Token / disconnect") },
                                onClick = { menuOpen = false; onConnect() },
                            )
                        }
                    }
                } else if (account.provider.supportsLiveSessionSync) {
                    AssistChip(
                        onClick = onConnect,
                        leadingIcon = { Icon(Icons.Default.Key, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        label = { Text(if (account.authMode == AuthMode.NONE) "Connect" else "Sign in") },
                    )
                }
                AssistChip(
                    onClick = onQuickQuota,
                    leadingIcon = { Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text("Quota") },
                )
                Spacer(modifier = Modifier.weight(1f))
                if (account.authMode != AuthMode.NONE && account.provider.supportsLiveSessionSync) {
                    IconButton(onClick = onSyncOne) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                }
                IconButton(onClick = onEdit) {
                    Icon(Icons.Default.Edit, contentDescription = "Edit")
                }
            }
        }
    }
}
