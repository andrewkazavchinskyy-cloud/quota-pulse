package com.kazavchinskyy.quotapulse.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.kazavchinskyy.quotapulse.data.SubscriptionRepository
import com.kazavchinskyy.quotapulse.data.remote.GoogleLogin
import com.kazavchinskyy.quotapulse.data.remote.QuotaFetchOutcome
import com.kazavchinskyy.quotapulse.domain.model.AccountCredentials
import com.kazavchinskyy.quotapulse.domain.model.AccountScope
import com.kazavchinskyy.quotapulse.domain.model.AuthMode
import com.kazavchinskyy.quotapulse.domain.model.SubscriptionAccount
import com.kazavchinskyy.quotapulse.worker.SignInKeepAliveService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class ScopeFilter(val labelRu: String) {
    ALL("Все"),
    PERSONAL("Личные"),
    WORK("Рабочие"),
}

data class QuotaPulseUiState(
    val accounts: List<SubscriptionAccount> = emptyList(),
    val filter: ScopeFilter = ScopeFilter.ALL,
    val isSyncing: Boolean = false,
    val statusMessage: String? = null,
) {
    val filteredAccounts: List<SubscriptionAccount>
        get() = when (filter) {
            ScopeFilter.ALL -> accounts
            ScopeFilter.PERSONAL -> accounts.filter { it.scope == AccountScope.PERSONAL }
            ScopeFilter.WORK -> accounts.filter { it.scope == AccountScope.WORK }
        }
}

class QuotaPulseViewModel(
    private val repository: SubscriptionRepository,
    private val appContext: Context,
) : ViewModel() {

    private val filter = MutableStateFlow(ScopeFilter.ALL)
    private val isSyncing = MutableStateFlow(false)
    private val statusMessage = MutableStateFlow<String?>(null)

    val uiState: StateFlow<QuotaPulseUiState> = combine(
        repository.observeSubscriptions(),
        filter,
        isSyncing,
        statusMessage,
    ) { accounts, currentFilter, syncing, message ->
        QuotaPulseUiState(
            accounts = accounts,
            filter = currentFilter,
            isSyncing = syncing,
            statusMessage = message,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = QuotaPulseUiState(),
    )

    init {
        viewModelScope.launch {
            repository.ensureSeeded()
        }
    }

    fun setFilter(newFilter: ScopeFilter) {
        filter.value = newFilter
    }

    fun clearMessage() {
        statusMessage.value = null
    }

    fun syncAll() {
        viewModelScope.launch {
            isSyncing.value = true
            runCatching { repository.syncAllConnected() }
                .onSuccess { statusMessage.value = "Квоты обновлены" }
                .onFailure { statusMessage.value = "Ошибка синхронизации: ${it.message}" }
            isSyncing.value = false
        }
    }

    fun syncAccount(accountId: String) {
        viewModelScope.launch {
            isSyncing.value = true
            when (val res = repository.syncAccount(accountId)) {
                is QuotaFetchOutcome.Success -> statusMessage.value = "Квота обновлена"
                is QuotaFetchOutcome.ReauthRequired -> statusMessage.value = res.reason
                is QuotaFetchOutcome.Failure -> statusMessage.value = res.reason
                QuotaFetchOutcome.Unsupported -> statusMessage.value = "Для этого провайдера используется ручной трекинг"
            }
            isSyncing.value = false
        }
    }

    fun saveSubscription(account: SubscriptionAccount) {
        viewModelScope.launch {
            repository.upsert(account)
            statusMessage.value = "Подписка сохранена"
        }
    }

    fun deleteSubscription(accountId: String) {
        viewModelScope.launch {
            repository.delete(accountId)
            statusMessage.value = "Подписка удалена"
        }
    }

    fun saveManualQuota(
        accountId: String,
        primaryPercent: Int,
        primaryResetHours: Int?,
        secondaryPercent: Int?,
    ) {
        viewModelScope.launch {
            repository.updateManualQuota(accountId, primaryPercent, primaryResetHours, secondaryPercent)
            statusMessage.value = "Квота обновлена на виджете"
        }
    }

    fun connectCredentials(
        accountId: String,
        authMode: AuthMode,
        credentials: AccountCredentials,
    ) {
        viewModelScope.launch {
            isSyncing.value = true
            when (val res = repository.connectCredentialsAndSync(accountId, authMode, credentials)) {
                is QuotaFetchOutcome.Success -> statusMessage.value = "Аккаунт подключён и синхронизирован"
                is QuotaFetchOutcome.ReauthRequired -> statusMessage.value = "Сессия сохранена, но: ${res.reason}"
                is QuotaFetchOutcome.Failure -> statusMessage.value = "Сессия сохранена, ошибка ответа: ${res.reason}"
                QuotaFetchOutcome.Unsupported -> statusMessage.value = "Подключено"
            }
            isSyncing.value = false
        }
    }

    fun signInGoogle(accountId: String, openBrowser: (String) -> Unit) {
        if (!GoogleLogin.isConfigured) {
            statusMessage.value = "В сборке нет OAuth-клиента Antigravity (local.properties)"
            return
        }
        viewModelScope.launch {
            val login = runCatching { withContext(Dispatchers.IO) { GoogleLogin.start() } }
                .getOrElse {
                    statusMessage.value = "Не удалось начать вход Google: ${it.message}"
                    return@launch
                }
            SignInKeepAliveService.start(appContext)
            try {
                openBrowser(login.authUrl)
                val tokens = login.awaitTokens().getOrElse {
                    statusMessage.value = "Вход Google не завершён: ${it.message}"
                    return@launch
                }
                isSyncing.value = true
                val res = repository.connectCredentialsAndSync(
                    accountId,
                    AuthMode.OAUTH_TOKEN,
                    AccountCredentials(accessToken = tokens.accessToken, refreshToken = tokens.refreshToken),
                )
                val who = tokens.email ?: "Google"
                statusMessage.value = when (res) {
                    is QuotaFetchOutcome.Success -> "$who подключён, лимиты Gemini получены"
                    is QuotaFetchOutcome.ReauthRequired -> "$who: ${res.reason}"
                    is QuotaFetchOutcome.Failure -> "$who подключён, но ${res.reason}"
                    QuotaFetchOutcome.Unsupported -> "$who подключён"
                }
                isSyncing.value = false
            } finally {
                SignInKeepAliveService.stop(appContext)
            }
        }
    }

    fun disconnectAccount(accountId: String) {
        viewModelScope.launch {
            repository.disconnectCredentials(accountId)
            statusMessage.value = "Сессия удалена с устройства"
        }
    }

    class Factory(
        private val repository: SubscriptionRepository,
        private val appContext: Context,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            QuotaPulseViewModel(repository, appContext) as T
    }
}
