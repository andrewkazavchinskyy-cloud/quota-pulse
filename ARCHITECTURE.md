# QuotaPulse — Архитектура, логика работы и настройка

Этот документ фиксирует всю архитектуру, реальные контракты провайдеров, решения по безопасности и инструкцию по настройке **QuotaPulse** — полностью автономного Android-приложения и набора виджетов **Telemetry Pro** для **Pixel 10 Pro** (без зависимости от Mac mini или внешнего бэкенда).

---

## 1. Общая архитектура

```
UI (Jetpack Compose + Material You)       Glance Widgets (2×2, 4×2, 4×3)
   QuotaPulseScreen                           QuotaPulseMiniWidget
   WebSessionLoginDialog (isolated)           QuotaPulseMediumWidget
   AddEditSubscriptionDialog                  QuotaPulseDashboardWidget (LazyColumn + filter)
              │                                          ▲
              ▼                                          │ QuotaWidgetUpdater.refreshAll()
       QuotaPulseViewModel                               │
              │                                          │
              ▼                                          │
      SubscriptionRepository ◄────────────────── QuotaSyncWorker (15m periodic)
       ├── Room DB (quota_pulse.db)              RenewalReminderWorker (12h check + push)
       ├── EncryptedCredentialStore (Android Keystore AES-256-GCM, per-account isolation)
       └── QuotaConnector registry:
            ├── ClaudeConnector (+ ClaudeWebViewFetcher)
            ├── ChatGptConnector
            ├── GrokConnector
            ├── GoogleAiProConnector
            └── OpenRouterConnector
```

### Ключевые принципы реализации
1. **100% на телефоне (Phone-Only):** все подписки, цены, циклы списания, квоты и зашифрованные сессии хранятся локально на устройстве.
2. **Изоляция мультиаккаунтов (Личная / Рабочая на одном провайдере):**
   - Каждый аккаунт имеет собственный `id` (например, `claude-personal`, `claude-work`) и отдельную зашифрованную запись в `EncryptedCredentialStore` (`AES/GCM/NoPadding`, ключ в аппаратном `AndroidKeyStore`).
   - Встроенный экран входа (`WebSessionLoginDialog`) очищает `CookieManager` и `WebStorage` **до** и **сразу после** захвата сессии, поэтому куки личного и рабочего аккаунтов одного провайдера никогда не смешиваются.
3. **Устойчивость к протуханию окон и дат (`RenewalCalculator`):**
   - Автопродлеваемые подписки (`autoRenew = true`) автоматически переносят дату вперёд на месяц/год после прохождения биллинга; отменённые (`autoRenew = false`) показывают статус `Истекла`.
   - Если `resetAtEpochMillis` уже прошёл, процент использования локально обнуляется (`effectiveUsagePercent = 0%`) даже без сетевого запроса.
   - Напоминания (`RenewalReminderWorker`) приходят за `reminderDaysBefore` (по умолчанию 3 дня) с дедупликацией раз в сутки на аккаунт.

---

## 2. Логика коннекторов провайдеров (проверено на реальных аккаунтах)

### Claude (`ClaudeConnector.kt` + `ClaudeWebViewFetcher.kt`)
Поддерживает все способы входа и автообхода ограничений:
1. **OAuth-токен (`sk-ant-oat...`) или полный JSON из macOS Keychain (`Claude Code-credentials`):**
   - Если вставлен весь JSON (`{"claudeAiOauth":{"accessToken":...,"refreshToken":...,"rateLimitTier":...}}`), извлекаются `accessToken`, `refreshToken` и тариф (`Pro` / `Max 5x` / `Max 20x` / `Team`).
   - Основной запрос: `GET https://api.anthropic.com/api/oauth/usage` с заголовками `anthropic-beta: oauth-2025-04-20,claude-code-20250219` и `User-Agent: claude-code/2.1.0`.
   - **Обход `HTTP 429`:** если `/api/oauth/usage` троттлится, автоматически выполняется микро-проба (`max_tokens: 1` на `claude-haiku-4-5-20251001` к `POST https://api.anthropic.com/v1/messages`) и читаются реальные заголовки `anthropic-ratelimit-unified-5h-utilization`, `5h-reset`, `7d-utilization`, `7d-reset`.
   - **Автообновление при `401`:** при наличии `refreshToken` токен обновляется через `POST https://console.anthropic.com/v1/oauth/token`.
2. **Веб-сессия (`sessionKey=sk-ant-sid01-...`):**
   - Автоматически распознаётся, даже если вставить `sk-ant-sid...` в поле токена без префикса `sessionKey=`.
   - Запрашивает `GET https://claude.ai/api/organizations` → `GET https://claude.ai/api/organizations/{orgId}/usage` (`five_hour` → `5ч`, `seven_day` → `7д`, `utilization` уже в процентах 0–100). Берётся организация с capability `chat`: у личного аккаунта первой в списке может идти API-организация Console, её `/usage` отвечает `403 permission_denied`. Тариф: `claude_pro` → `Pro`, иначе по `rate_limit_tier`.
   - `403` с `account_session_invalid` означает протухший `sessionKey` (а не Cloudflare): карточка просит войти заново.
   - При `HTTP 403` от Cloudflare используется изолированный короткоживущий `ClaudeWebViewFetcher` (нативный Chromium WebView), который после получения JSON сразу очищает куки и уничтожает WebView.

### ChatGPT (`ChatGptConnector.kt`)
1. При наличии `cookieHeader` без свежего `accessToken` (или при `401`) обновляет JWT через `GET https://chatgpt.com/api/auth/session`.
2. Опрашивает `GET https://chatgpt.com/backend-api/accounts/check/v4-2023-04-27`:
   - Определяет `account_id` платного workspace (приоритет платному профилю над Free).
   - Из `entitlement` вытягивает:
     - **Тариф:** `subscription_plan` (`chatgptprolite` / `prolite` → **`Pro Lite`**, `plus` → `Plus`, `pro` → `Pro`, `team` → `Team`, `business` → `Business`, `enterprise` → `Enterprise`).
     - **Дату продления / окончания:** `renews_at` → `cancels_at` → `active_until` → `expires_at`.
     - **Автопродление:** `cancels_at == null && renews_at != null` → `autoRenew = true`; `cancels_at != null` → `false`.
     - **Период:** `billing_period` (`monthly` / `annual`).
3. Опрашивает `GET https://chatgpt.com/backend-api/wham/usage` с заголовком `ChatGPT-Account-Id`:
   - **Маршрутизация окон по `limit_window_seconds`:**
     - `<= 28800` сек (≤ 8ч, например `18000` = 5ч) → **`5ч` (`primaryUsedPercent`)**.
     - `> 28800` сек (например `604800` = 7д на **Pro Lite**, где `secondary_window == null`) → **`7д` (`secondaryUsedPercent`)**.
   - Если у тарифа есть только 7-дневное окно (как на `Pro Lite`), пустая строка `5ч` автоматически скрывается в карточке и на виджете, а статус-точка и таймер сброса берут данные из `7д`.

### Grok (`GrokConnector.kt`)
1. Опрашивает `GET https://grok.com/rest/subscriptions` (выбирает активную запись со статусом `SUBSCRIPTION_STATUS_ACTIVE`):
   - **Тариф:** `SUBSCRIPTION_TIER_GROK_PRO` → **`SuperGrok`**, `SUBSCRIPTION_TIER_GROK_HEAVY` → **`SuperGrok Heavy`**.
   - **Дата окончания / продления:** `billingPeriodEnd` (и fallback на `google.expiryTime` / `apple.expiryTime` / `currentPeriodEnd`).
   - **Автопродление и цикл:** `google.autoRenewEnabled` / `!cancelAtPeriodEnd`, `billingInterval` (`BILLING_INTERVAL_MONTHLY` / `YEARLY`).
2. Опрашивает `POST https://grok.com/rest/rate-limits` для `grok-4` и `grok-3`, выбирает окно с наибольшей текущей загрузкой (`remainingQueries` / `totalQueries` или `remainingTokens` / `totalTokens`). Таймер сброса отображается только при `usedPct > 0`.

### Google AI Pro (`GoogleAiProConnector.kt`, `GoogleLogin.kt`)
- **Вход:** кнопка **«Войти в Google»** на карточке `GEM-Л1`/`GEM-Л2` → системный браузер (WebView Google блокирует) → выбор аккаунта → редирект на `http://127.0.0.1:<порт>/`, где его ловит само приложение → обмен кода с PKCE. OAuth-клиент — Antigravity (другие клиенты `cloudcode-pa` отклоняет; кастомные схемы редиректа клиент не принимает). `client_id`/`client_secret` берутся из `local.properties` (`antigravity.clientId`, `antigravity.clientSecret`) в `BuildConfig`, в git их нет. Логин Gemini CLI для AI Pro Google закрыл в июне 2026.
- **Синк:** `refresh_token` → `oauth2.googleapis.com/token` → `POST cloudcode-pa…/v1internal:loadCodeAssist` (`paidTier.name` = «Google AI Pro», проект `aicode-consumers`) → `POST daily-cloudcode-pa…/v1internal:retrieveUserQuotaSummary`. Бакеты группы «Gemini Models»: `gemini-5h` → `5ч`, `gemini-weekly` → `7д` (`remainingFraction`, `resetTime`); группа «Claude and GPT» (`3p-*`) игнорируется.
- **Риск и частота:** правила Antigravity запрещают сторонний доступ, поэтому фоновый воркер опрашивает Google не чаще раза в час (считая и неудачные попытки), а после 401/403 не опрашивает вовсе: статус «Нужен вход» с текстом ошибки Google. `↻` в приложении и на виджете обновляют сразу.
- **Меню «Google»** у подключённой карточки: «Сменить аккаунт», «Подписки Google» (Play → Подписки; даты продления Google One API не отдаёт, ставим через ✏️), «Токен / отвязать» (вставка `acp_token.json` или отвязка).

---

## 3. Виджеты Pixel 10 Pro (Telemetry Pro, Material You)

Все 3 виджета используют `GlanceTheme` (динамические цвета обоев Pixel 10 Pro) и `TelemetryWidgetComponents.kt`:
- **`QuotaPulseMiniWidget` (2×2):** 4 компактные строки (`CLD-Л · 4% · 12 дек`), статус-точка по пиковому `%` из `5ч`/`7д`.
- **`QuotaPulseMediumWidget` (4×2):** прокручиваемый `LazyColumn` со шкалами `5ч`/`7д` и кнопкой обновления `↻`.
- **`QuotaPulseDashboardWidget` (4×3 по умолчанию, растягивается):**
  - Прокручиваемый `LazyColumn` (обходит жёсткий лимит Glance `Column` в 10 дочерних элементов RemoteViews).
  - Крупная моноширинная типографика (`14sp` код аккаунта, `11–12sp` подписи и даты).
  - Явная маркировка шкал с отдельным `%`: **`5ч`** (зелёная/жёлтая/красная) и **`7д`** (фиолетовая; если у тарифа только `7д`, как у ChatGPT Pro Lite, красится по статусу загрузки).
  - Интерактивный фильтр **`Все` / `Лич` / `Раб`** (`CycleWidgetScopeAction` + `PreferencesGlanceStateDefinition`) прямо на виджете.
  - Красный баннер при окончании любой подписки ≤ 3 дней + нижняя сводка (`Ближ: GRK-Л (2д)` · `$210/мес`).
  - 1-тап добавление любого виджета с главного экрана приложения через `AppWidgetManager.requestPinAppWidget` + нативный `widget_preview_telemetry.xml`.

---

## 4. Стартовый набор подписок и быстрая настройка

При чистой установке создаются 6 профилей (`QuotaPulseDatabase.defaultStarterSubscriptions()`):
- `CLD-Л` — Claude (Личная)
- `CLD-Р` — Claude (Рабочая)
- `GPT-Р` — ChatGPT (Рабочая)
- `GRK-Л` — Grok (Личная)
- `GEM-Л1` — Google AI Pro #1 (Личная)
- `GEM-Л2` — Google AI Pro #2 (Личная)

### Подключение реальных аккаунтов
- **Claude:** в терминале Mac `security find-generic-password -s "Claude Code-credentials" -w | pbcopy` → вставить весь JSON в **Подключить → Токен / Cookie → OAuth / Bearer Token** *(или вставить `sessionKey=sk-ant-sid01-...` из Chrome DevTools → Application → Cookies → `claude.ai`)*.
- **ChatGPT:** в браузере (включая `Search.app`) открыть `https://chatgpt.com/api/auth/session` → скопировать `accessToken` *(или войти во встроенном WebView)* → вставить в **Токен / Cookie**.
- **Grok:** в Chrome/Web Inspector на `grok.com` → Network → любой запрос / `rate-limits` → скопировать `Request Headers → Cookie` целиком в **Cookie Header** *(или войти во встроенном WebView)*.
- **Google AI Pro #1 / #2:** на каждой карточке **«Войти в Google»** и выбрать свой аккаунт (для `#1` и `#2` — разные). Дату продления сверить в **«Подписки Google»** и выставить через ✏️.

---

## 5. Сборка, тесты и деплой на Pixel 10 Pro

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
./gradlew testDebugUnitTest assembleDebug
```

Установка по USB или Wireless Debugging (включая Tailscale):

```bash
~/Library/Android/sdk/platform-tools/adb connect <PIXEL_IP>:<PORT>
~/Library/Android/sdk/platform-tools/adb -s <PIXEL_IP>:<PORT> install -r app/build/outputs/apk/debug/app-debug.apk
```
