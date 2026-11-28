package com.kazavchinskyy.quotapulse.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.kazavchinskyy.quotapulse.domain.RenewalCalculator
import com.kazavchinskyy.quotapulse.domain.model.AccountScope
import com.kazavchinskyy.quotapulse.domain.model.AuthMode
import com.kazavchinskyy.quotapulse.domain.model.BillingCycle
import com.kazavchinskyy.quotapulse.domain.model.ProviderType
import com.kazavchinskyy.quotapulse.domain.model.SubscriptionAccount
import com.kazavchinskyy.quotapulse.domain.model.SyncStatus
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AddEditSubscriptionDialog(
    existing: SubscriptionAccount?,
    nextSortOrder: Int,
    onDismiss: () -> Unit,
    onSave: (SubscriptionAccount) -> Unit,
    onDelete: ((String) -> Unit)? = null,
) {
    var provider by remember { mutableStateOf(existing?.provider ?: ProviderType.CLAUDE) }
    var scope by remember { mutableStateOf(existing?.scope ?: AccountScope.PERSONAL) }
    var label by remember { mutableStateOf(existing?.label ?: provider.displayName) }
    var shortTag by remember { mutableStateOf(existing?.shortTag ?: scope.shortBadge) }
    var planName by remember { mutableStateOf(existing?.planName ?: provider.defaultPlan) }
    var priceText by remember { mutableStateOf(existing?.priceUsd?.toString() ?: "20.0") }
    var billingCycle by remember { mutableStateOf(existing?.billingCycle ?: BillingCycle.MONTHLY) }
    var autoRenew by remember { mutableStateOf(existing?.autoRenew ?: true) }
    var reminderDays by remember { mutableIntStateOf(existing?.reminderDaysBefore ?: 3) }
    var renewsAtMillis by remember {
        mutableLongStateOf(
            existing?.renewsAtEpochMillis
                ?: RenewalCalculator.localDateToEpochMillis(LocalDate.now().plusDays(14))
        )
    }
    var showDatePicker by remember { mutableStateOf(false) }

    val dateFormatter = remember { DateTimeFormatter.ofPattern("d MMM yyyy", Locale("ru")) }
    val selectedLocalDate = remember(renewsAtMillis) {
        Instant.ofEpochMilli(renewsAtMillis).atZone(ZoneId.systemDefault()).toLocalDate()
    }

    if (showDatePicker) {
        val utcInitialMillis = selectedLocalDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val pickerState = rememberDatePickerState(initialSelectedDateMillis = utcInitialMillis)
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        pickerState.selectedDateMillis?.let { utcMs ->
                            val picked = Instant.ofEpochMilli(utcMs).atZone(ZoneOffset.UTC).toLocalDate()
                            renewsAtMillis = RenewalCalculator.localDateToEpochMillis(picked)
                        }
                        showDatePicker = false
                    },
                ) { Text("Выбрать") }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) { Text("Отмена") }
            },
        ) {
            DatePicker(state = pickerState)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "Новая подписка" else "Настройка подписки") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Провайдер", style = MaterialTheme.typography.labelMedium)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    ProviderType.entries.forEach { p ->
                        FilterChip(
                            selected = provider == p,
                            onClick = {
                                provider = p
                                if (existing == null) {
                                    label = p.displayName
                                    planName = p.defaultPlan
                                }
                            },
                            label = { Text(p.displayName) },
                        )
                    }
                }

                Text("Профиль аккаунта", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AccountScope.entries.forEach { sc ->
                        FilterChip(
                            selected = scope == sc,
                            onClick = {
                                scope = sc
                                if (shortTag == "Л" || shortTag == "Р") {
                                    shortTag = sc.shortBadge
                                }
                            },
                            label = { Text(sc.displayRu) },
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = label,
                        onValueChange = { label = it },
                        label = { Text("Название") },
                        singleLine = true,
                        modifier = Modifier.weight(2f),
                    )
                    OutlinedTextField(
                        value = shortTag,
                        onValueChange = { shortTag = it.take(3) },
                        label = { Text("Тег") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = planName,
                        onValueChange = { planName = it },
                        label = { Text("Тариф") },
                        singleLine = true,
                        modifier = Modifier.weight(1.4f),
                    )
                    OutlinedTextField(
                        value = priceText,
                        onValueChange = { priceText = it },
                        label = { Text("Цена $") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f),
                    )
                }

                Text("Дата окончания / списания", style = MaterialTheme.typography.labelMedium)
                OutlinedButton(
                    onClick = { showDatePicker = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(selectedLocalDate.format(dateFormatter))
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Автопродление", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = if (autoRenew) "Продлевается автоматически" else "Заканчивается в эту дату",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = autoRenew, onCheckedChange = { autoRenew = it })
                }

                Text("Период", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    BillingCycle.entries.forEach { cycle ->
                        FilterChip(
                            selected = billingCycle == cycle,
                            onClick = { billingCycle = cycle },
                            label = { Text(cycle.displayRu) },
                        )
                    }
                }

                Text("Напомнить за (дней)", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(1, 3, 5, 7).forEach { d ->
                        FilterChip(
                            selected = reminderDays == d,
                            onClick = { reminderDays = d },
                            label = { Text("${d}д") },
                        )
                    }
                }

                if (existing != null && onDelete != null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    TextButton(
                        onClick = {
                            onDelete(existing.id)
                            onDismiss()
                        },
                    ) {
                        Text("Удалить подписку", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val parsedPrice = priceText.replace(",", ".").toDoubleOrNull() ?: 0.0
                    val updated = SubscriptionAccount(
                        id = existing?.id ?: UUID.randomUUID().toString(),
                        provider = provider,
                        label = label.trim().ifBlank { provider.displayName },
                        shortTag = shortTag.trim().ifBlank { scope.shortBadge },
                        planName = planName.trim().ifBlank { provider.defaultPlan },
                        scope = scope,
                        billingCycle = billingCycle,
                        priceUsd = parsedPrice,
                        renewsAtEpochMillis = renewsAtMillis,
                        autoRenew = autoRenew,
                        reminderDaysBefore = reminderDays,
                        authMode = existing?.authMode ?: AuthMode.NONE,
                        syncStatus = existing?.syncStatus ?: SyncStatus.MANUAL,
                        lastError = existing?.lastError,
                        primaryUsedPercent = existing?.primaryUsedPercent ?: 0,
                        primaryResetAtEpochMillis = existing?.primaryResetAtEpochMillis,
                        secondaryUsedPercent = existing?.secondaryUsedPercent
                            ?: if (provider.secondaryWindowLabel != null) 0 else null,
                        secondaryResetAtEpochMillis = existing?.secondaryResetAtEpochMillis,
                        lastSyncedEpochMillis = existing?.lastSyncedEpochMillis,
                        sortOrder = existing?.sortOrder ?: nextSortOrder,
                    )
                    onSave(updated)
                    onDismiss()
                },
            ) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QuickQuotaDialog(
    account: SubscriptionAccount,
    onDismiss: () -> Unit,
    onApply: (primaryPercent: Int, resetHours: Int?, secondaryPercent: Int?) -> Unit,
) {
    var primarySlider by remember { mutableFloatStateOf(account.primaryUsedPercent.toFloat()) }
    var secondarySlider by remember { mutableFloatStateOf((account.secondaryUsedPercent ?: 0).toFloat()) }
    var resetHours by remember { mutableStateOf<Int?>(5) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Квота: ${account.label} (${account.scope.shortBadge})") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Основное окно (${account.provider.primaryWindowLabel}): ${primarySlider.roundToInt()}%",
                    style = MaterialTheme.typography.bodyMedium,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0, 25, 50, 75, 100).forEach { pct ->
                        FilterChip(
                            selected = primarySlider.roundToInt() == pct,
                            onClick = { primarySlider = pct.toFloat() },
                            label = { Text("$pct%") },
                        )
                    }
                }
                Slider(
                    value = primarySlider,
                    onValueChange = { primarySlider = it },
                    valueRange = 0f..100f,
                )

                Text("Сброс основного окна через", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(null to "Без таймера", 2 to "2ч", 5 to "5ч", 24 to "24ч").forEach { (h, caption) ->
                        FilterChip(
                            selected = resetHours == h,
                            onClick = { resetHours = h },
                            label = { Text(caption) },
                        )
                    }
                }

                if (account.provider.secondaryWindowLabel != null) {
                    Text(
                        text = "Второе окно (${account.provider.secondaryWindowLabel}): ${secondarySlider.roundToInt()}%",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Slider(
                        value = secondarySlider,
                        onValueChange = { secondarySlider = it },
                        valueRange = 0f..100f,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onApply(
                        primarySlider.roundToInt(),
                        resetHours,
                        if (account.provider.secondaryWindowLabel != null) secondarySlider.roundToInt() else null,
                    )
                    onDismiss()
                },
            ) {
                Text("Применить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        },
    )
}
