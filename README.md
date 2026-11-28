# QuotaPulse

Native Android (Kotlin · Jetpack Compose · Jetpack Glance · Material You) AI subscription & quota telemetry app built for **Pixel 10 Pro** — 100% phone-only, no Mac or external server required.

## Features

- **Telemetry Pro Widgets in 3 Sizes** (Material You dynamic color):
  - **2×2 Mini (`QuotaPulseMiniWidget`)**: compact status dot, `CLD-Л` / `CLD-Р` / `GPT-Р` / `GRK-Л`, primary `%` + days until renewal.
  - **4×2 Medium (`QuotaPulseMediumWidget`)**: dual stacked `5h + 7d` telemetry bars, `% | days`, 1-tap refresh (`↻`).
  - **4×4 Dashboard (`QuotaPulseDashboardWidget`)**: all 6+ subscriptions with interactive `Все / Лич / Раб` filter directly on the widget, urgent expiry banner (≤ 3 days), dual bars, and reset countdowns.
- **Multi-Account Support on the Same Provider**:
  - Pre-seeded with 6 starter profiles: **2× Claude (Личная + Рабочая)**, **1× ChatGPT (Рабочая)**, **1× Grok (Личная)**, **2× Google AI Pro (Личные #1 и #2)**.
  - **Isolated WebView Sign-In**: clears WebView cookies before and after each account login so Personal and Work accounts never collide, storing tokens/cookies encrypted via hardware-backed **Android Keystore (AES-256-GCM)**.
- **Subscription Renewal & Expiry Alerts**:
  - Local Room DB tracks billing cycle, auto-renew vs. ends-on date, price, and fires Android notifications ahead of renewal/expiration via `RenewalReminderWorker`.
  - Background `QuotaSyncWorker` refreshes live sessions every 15 minutes via lightweight JSON calls and pushes updates to all home-screen widgets.

## Build

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
./gradlew testDebugUnitTest assembleDebug
```

Install onto a connected Pixel 10 Pro:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
