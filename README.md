# QuotaPulse

Нативное Android-приложение (**Kotlin · Jetpack Compose · Jetpack Glance · Material You**) для **Pixel 10 Pro**, которое отслеживает лимиты (`5ч` / `7д`), уровни подписок и даты окончания/продления всех ИИ-аккаунтов (Личных и Рабочих) — **100% на телефоне, без Mac mini и без внешнего сервера**.

Подробная документация по архитектуре, эндпоинтам провайдеров и настройке находится в [ARCHITECTURE.md](ARCHITECTURE.md).

## Возможности

- **3 Telemetry Pro виджета (Material You):**
  - **2×2 Мини** — статус-точка, код (`CLD-Л`, `CLD-Р`, `GPT-Р`, `GRK-Л`), пиковый `%` и дни до окончания.
  - **4×2 Телеметрия** — прокручиваемый список (`LazyColumn`), явные шкалы `5ч` и `7д`, кнопка `↻`.
  - **4×3 Дашборд** (растягивается) — все 6+ подписок с крупной типографикой, раздельными `%` для `5ч` и `7д`, интерактивным фильтром **Все / Лич / Раб**, красным предупреждением при окончании ≤ 3 дней и нижней сводкой расходов.
- **Живые коннекторы и мультиаккаунты:**
  - **Claude (Личная + Рабочая):** OAuth `/api/oauth/usage` + авто-fallback на `anthropic-ratelimit-unified-5h/7d` при 429 + автообновление `refreshToken` из Keychain JSON + изолированный `sessionKey` / WebView-мост.
  - **ChatGPT (Рабочая):** `/backend-api/accounts/check/v4-2023-04-27` (тариф `Pro Lite`/`Plus`/`Pro`/`Team`, дата `renews_at`, `autoRenew`) + `/backend-api/wham/usage` с маршрутизацией окон по `limit_window_seconds`.
  - **Grok (Личная):** `/rest/subscriptions` (`SuperGrok`, `billingPeriodEnd`, автопродление) + `/rest/rate-limits` (`grok-4` и `grok-3`).
  - **Google AI Pro (#1 и #2):** вход «Войти в Google» (OAuth Antigravity через браузер) → тариф из `paidTier` и лимиты Antigravity на Gemini (`gemini-5h` / `gemini-weekly` → `5ч` / `7д`), фон не чаще раза в час. Нужен `local.properties` с `antigravity.clientId` / `antigravity.clientSecret`.
- **Безопасность и фон:**
  - Аппаратное шифрование `AndroidKeyStore` (`AES-256-GCM`) с отдельной записью на каждый аккаунт.
  - `QuotaSyncWorker` (фон каждые 15 мин) + `RenewalReminderWorker` (пуш-напоминания заранее перед списанием/окончанием).

## Сборка и установка

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
# На Mac mini: подписывать debug-ключом с MacBook (им подписана сборка на Pixel), иначе install -r не встанет поверх
export ANDROID_USER_HOME=~/.android/quota-pulse-signing
./gradlew testDebugUnitTest assembleDebug && ./gradlew --stop
~/Library/Android/sdk/platform-tools/adb install -r app/build/outputs/apk/debug/app-debug.apk
```
