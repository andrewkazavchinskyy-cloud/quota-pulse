# QuotaPulse architecture

How the app is put together, how each service is read, and the device behaviour it has to work around. User-facing setup is in [README.md](README.md).

## Overview

```
UI (Jetpack Compose, Material 3)            Glance widgets (2×2, 4×2, 4×3)
  QuotaPulseScreen                             QuotaPulseMiniWidget
  WebSessionLoginDialog (in-app sign-in)       QuotaPulseMediumWidget
  SubscriptionDialogs (add/edit, quota)        QuotaPulseDashboardWidget
            │                                              ▲
            ▼                                              │ QuotaWidgetUpdater.refreshAll()
  QuotaPulseViewModel ── GoogleLogin + SignInKeepAliveService (browser OAuth)
            │                                              │
            ▼                                              │
  SubscriptionRepository ◄──────────── QuotaSyncWorker (every 15 min, WorkManager)
   ├── Room: quota_pulse.db (v2)       RenewalReminderWorker (every 12 h, notifications)
   ├── EncryptedCredentialStore (Android Keystore, AES-256-GCM, one entry per account)
   ├── PlanPrices (list prices by detected plan)
   └── connectors: Claude (+ ClaudeWebViewFetcher), ChatGPT, Grok, Google AI Pro, OpenRouter
```

Principles:

1. **Phone only.** Accounts, prices, dates, usage and encrypted sessions live on the device. There is no backend.
2. **One isolated sign-in per card.** Each subscription row has its own id and its own encrypted credential entry. The in-app browser clears `CookieManager` and `WebStorage` before the page loads and right after the session is captured, so two accounts of one service never share cookies.
3. **Data model.** `SubscriptionAccount` holds provider, scope (`PERSONAL` / `WORK`, badge `P` / `W`), plan, price in USD, billing cycle, renewal date, auto-renew, two usage windows with reset times, sync status and last error. A sync returns a `QuotaFetchOutcome`: `Success(QuotaFetchResult)`, `ReauthRequired(reason)`, `Failure(reason)` or `Unsupported`.

## Sign-in flows

| Provider | Flow | Stored |
|---|---|---|
| Claude, ChatGPT, Grok | `WebSessionLoginDialog` loads the site in a WebView. The user signs in with email (Google blocks its own sign-in inside WebViews). “Use this session and sync” reads every cookie for the domain via `CookieManager.getCookie`, HttpOnly ones included. | Cookie header |
| Google AI Pro | `GoogleLogin`: PKCE authorization-code flow with the Antigravity OAuth client in the system browser, redirect to a loopback server on `http://127.0.0.1:<random port>/`. | Access and refresh token |
| OpenRouter | API key pasted in the Token tab. | API key |
| Advanced fallback (any provider) | Token / Cookie tab: OAuth token, Claude Code credentials JSON, Cookie header. | As pasted |

The Google flow has two Android-specific parts:

- **IPv4 loopback.** On Android `InetAddress.getLoopbackAddress()` is `::1`, but Google redirects the browser to `127.0.0.1`. The server binds `127.0.0.1` explicitly; the desktop JVM in unit tests can't show the difference.
- **Keep-alive.** While the user is in the browser, Android 16 freezes the cached app (`cgroup.freeze`) and blocks its network (`netpolicy` reason `APP_BACKGROUND`). `SignInKeepAliveService`, a `shortService` foreground service (at most 3 minutes, with a notification), runs from the tap until the tokens are saved, so the loopback server can answer and the code exchange can reach `oauth2.googleapis.com`.

## Connectors

### Claude (`ClaudeConnector`, `ClaudeWebViewFetcher`)

- **Web session (default).** `GET claude.ai/api/organizations`, then picks the organization with the `chat` capability. A personal account can list a Console API organization first; that one's `/usage` returns `403 permission_denied`. Then `GET /api/organizations/{org}/usage`: `five_hour` and `seven_day` with `utilization` already in percent (0–100) and ISO `resets_at`. Plan: `claude_pro` → Pro, otherwise from `rate_limit_tier` (Max 5x, Max 20x, Team…).
- **Cloudflare fallback.** If OkHttp gets a Cloudflare 403, the same calls run inside a short-lived off-screen WebView with the session cookies. The WebView wipes its cookies and is destroyed afterwards.
- **Errors.** `403` with `account_session_invalid`, or a 401, means the session expired: the card shows “Sign in needed”.
- **Price.** `GET /api/stripe/{org}/upcoming_invoice` (Stripe invoice, `total` in cents, `currency`) plus `subscription_details.billing_interval`. Taken only for USD, and only together with the interval, so a yearly total is never shown per month.
- **OAuth token (advanced).** `GET api.anthropic.com/api/oauth/usage` with Claude Code headers. On 429 it reads the `anthropic-ratelimit-unified-5h/7d-utilization` headers (fractions 0–1) from a one-token request instead. On 401 it refreshes if a refresh token is stored. Refreshing rotates the token family, so a token shared with Claude Code on a computer logs that computer out.

### ChatGPT (`ChatGptConnector`)

- Refreshes the JWT from the cookie session via `GET chatgpt.com/api/auth/session` when needed.
- `GET /backend-api/accounts/check/v4-2023-04-27` gives the paid workspace, plan (`chatgptprolite` → Pro Lite, Plus, Pro, Team, Business, Enterprise), renewal date (`renews_at` → `cancels_at` → `active_until` → `expires_at`), auto-renew and billing period.
- `GET /backend-api/wham/usage` with `ChatGPT-Account-Id` gives the usage windows. A window of 8 hours or less goes to the 5-hour bar and a longer one to the weekly bar; Pro Lite has only a weekly window.

### Grok (`GrokConnector`)

- `GET grok.com/rest/subscriptions` gives the active subscription: tier (`SUBSCRIPTION_TIER_GROK_PRO` → SuperGrok, `…_HEAVY` → SuperGrok Heavy), `billingPeriodEnd`, auto-renew and interval.
- `POST /rest/rate-limits` for `grok-4` and `grok-3`; the busier window is shown.

### Google AI Pro (`GoogleAiProConnector`)

- Refresh token → `oauth2.googleapis.com/token` → `cloudcode-pa…/v1internal:loadCodeAssist` (plan `paidTier.name`) → `retrieveUserQuotaSummary`. Buckets `gemini-5h` and `gemini-weekly` fill the two bars; the third-party model group is ignored.
- Antigravity's terms don't allow third-party clients, so background polling runs at most hourly (failed attempts count) and stops after 401/403 until the user signs in again. ↻ in the app or on a widget syncs immediately.
- Google exposes no renewal date or price API. The card links to Play subscriptions, and the price comes from `PlanPrices`.

### OpenRouter (`OpenRouterConnector`)

- `GET openrouter.ai/api/v1/auth/key` → `usage` / `limit` as a percentage.

## Sync

- `SubscriptionRepository.syncAccount` runs the connector and writes the result. On success it stores usage, plan, renewal, auto-renew, cycle and price, plus any refreshed tokens or organization id. `ReauthRequired` sets “Sign in needed”. `Failure` sets “Sync error”, but only when `ConnectivityManager.activeNetwork` is non-null. When the app is offline, or Android has blocked its network after it left the screen mid-sync, the card keeps its last good data.
- `QuotaSyncWorker` runs every 15 minutes with a network constraint. Doze may defer it. Manual runs (↻) skip the hourly Google throttle.
- **Prices.** `PlanPrices.resolve` takes the provider's exact amount first, then the list price of a monthly plan in its table, then the card's current value. The table covers Claude, ChatGPT and Google AI Pro, with prices checked in November 2026 and no tax. Grok's current lineup no longer lists SuperGrok, so Grok is not in the table.
- `RenewalCalculator` rolls auto-renewing dates forward by a month or a year, marks lapsed plans expired, and treats usage whose reset time has passed as 0%. `RenewalReminderWorker` notifies `reminderDaysBefore` days ahead, at most once a day per account.

## Storage

- **Room `quota_pulse.db`, version 2.** The v1 → v2 migration rewrote the badges of the old Russian starter cards (`Л`, `Р`, `Л1`, `Л2` → `P`, `W`, `P1`, `P2`) and touches no other value. New installs start empty.
- **`EncryptedCredentialStore`.** JSON per account, encrypted with AES/GCM/NoPadding. The key lives in `AndroidKeyStore` under the alias `quota_pulse_cred_master_key`.

## Widgets

All three use `GlanceTheme` (dynamic colors) and `TelemetryWidgetComponents`. The dashboard uses a `LazyColumn` (Glance caps a `Column` at 10 children), a scope filter stored in widget state (`CycleWidgetScopeAction`), a red banner when something renews within 3 days, and a footer with the next renewal and the monthly total. The app pins widgets with `AppWidgetManager.requestPinAppWidget`.

## Tests

`./gradlew testDebugUnitTest` runs the JVM unit tests: provider parsers against real response shapes, Google sign-in callbacks, the renewal calculator and plan prices. Android-only behaviour (WebView capture, the keep-alive service, loopback binding, network blocking) was checked on a Pixel 10 Pro with Android 16 over adb and has no automated test.
