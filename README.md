# QuotaPulse

QuotaPulse is an Android app with home-screen widgets that shows, in one place, how much of your AI subscriptions you have used: the 5-hour and weekly limits, the plan, the monthly price and the next renewal date. It covers Claude, ChatGPT, Grok, Google AI Pro and OpenRouter, and you can add any other subscription by hand.

Everything runs on the phone. There is no server and no account with us: your sessions are encrypted on the device and the app talks only to the AI services themselves.

## What you get

- **Live limits.** 5-hour and weekly usage bars with reset countdowns for every connected account.
- **Plan, price and renewal.** Plan names are detected automatically. Prices fill in by themselves, and renewal dates are tracked with a reminder a few days before.
- **Personal and work accounts side by side.** Add the same service twice (for example a personal and a work Claude); each card keeps its own isolated sign-in.
- **Three widgets.** 2×2 mini, 4×2 telemetry and a resizable 4×3 dashboard with an All / Personal / Work filter and a monthly total.
- **Background refresh.** Every 15 minutes, plus a ↻ button in the app and on the widgets.

## Install

1. On the phone, download `QuotaPulse-<version>.apk` from the [latest release](https://github.com/andrewkazavchinskyy-cloud/quota-pulse/releases/latest).
2. Open it and allow installing apps from your browser when Android asks.
3. Open QuotaPulse. Allow notifications if you want renewal reminders.

Updates install over the previous release and keep your sign-ins. A build you made yourself is signed with a different key, so uninstall it before installing a release, and the other way round.

Requires Android 12 or newer. Tested on a Pixel 10 Pro with Android 16.

## Connect your accounts

The app starts empty. Tap **+**, pick the service, choose Personal or Work, set the price and renewal date if you like (most of it fills in after sign-in), and save. Then tap **Connect** on the new card.

| Service | How you sign in | What the card shows | Price |
|---|---|---|---|
| **Claude** | **Connect** opens claude.ai inside the app. Use **Continue with email** and type the code from the email, then tap **Use this session and sync**. | 5-hour and weekly usage, plan | Exact amount from your next Claude invoice (personal plans), otherwise the official plan price |
| **ChatGPT** | **Connect** opens chatgpt.com inside the app. Log in with your email, then tap **Use this session and sync**. | Usage windows, plan, renewal date, auto-renew | Official plan price |
| **Grok** | **Connect** opens grok.com inside the app. Sign in with your email, then tap **Use this session and sync**. | Rate-limit usage, plan, renewal date | Enter it yourself (✏️) |
| **Google AI Pro** | **Sign in with Google** opens your normal browser. Pick the account and wait for “Google connected”, then come back to the app. | Gemini 5-hour and weekly limits, plan | Official plan price; check the renewal date via **Google subscriptions** in the card's **Google** menu |
| **OpenRouter** | **Connect**, then paste an API key from openrouter.ai/keys | Key usage against its limit | Enter it yourself |
| **Cursor, other** | Nothing to connect | You set the usage with **Quota** | Enter it yourself |

Sign-in tips:

- **Use email sign-in inside the app.** Google blocks its “Continue with Google” button inside in-app browsers, so for Claude, ChatGPT and Grok sign in with your email address (it works for accounts you created with Google too). Only Google AI Pro uses the Google button, and it opens your real browser.
- **One account per card.** Before showing the page, the in-app browser clears its cookies, and it clears them again once your session is saved. So a personal and a work account of the same service never mix.
- **When a card says “Sign in needed”**, its session expired or was revoked. Tap **Sign in** on the card and sign in again.
- **Token / Cookie tab.** This tab in the sign-in window is an advanced fallback, for example for pasting a Claude Code credentials JSON. You don't need it for normal use.

## Widgets

On the main screen tap **2×2**, **4×2** or **4×3** next to “Add to home”, or add QuotaPulse from the launcher's widget list. The dashboard widget's filter chip cycles All → Personal → Work. Tap ↻ on a widget to refresh now.

## Privacy and security

- Sessions and tokens are stored only on the phone, encrypted with AES-256-GCM using a key kept in the Android Keystore. Each account has its own entry.
- The app sends requests only to the services you connect (claude.ai, api.anthropic.com, chatgpt.com, grok.com, Google's OAuth and Gemini endpoints, openrouter.ai). There are no analytics or third-party SDKs.
- Disconnecting a card deletes its stored session from the phone.

## Limits and risks

- **Unofficial endpoints.** The app reads the same web endpoints the services' own websites and apps use. None of them is a public API, so a service can change one and break a card until the app is updated.
- **Google AI Pro uses the Antigravity sign-in.** Google's terms don't allow third-party apps to use Antigravity's OAuth client. In February 2026 Google suspended Antigravity and Gemini CLI access for accounts that routed models through proxies. QuotaPulse only reads your limits, at most once an hour in the background, and stops polling after Google rejects the sign-in. That keeps the exposure low but doesn't remove it. Connect Google only if you accept the risk.
- **Background refresh is best effort.** Android may postpone the 15-minute refresh while the phone sleeps, and it cuts the network of apps that are not on screen. A card keeps its last good numbers instead of showing an error when that happens, and the next refresh or a tap on ↻ catches up.
- **Prices are estimates where the service doesn't expose the amount.** They are official list prices for monthly plans, without tax or discounts, checked in November 2026. A synced price overwrites one you typed for plans in that list.
- **Renewal dates** are read from ChatGPT and Grok. For other services, set them with ✏️.

## Build from source

Requirements: JDK 17+ (built with JDK 21), Android SDK with platform 35.

1. Create `local.properties` in the project root (it is git-ignored):

   ```properties
   sdk.dir=/path/to/Android/sdk
   # Needed only for "Sign in with Google" (Google AI Pro). Leave out to build without it.
   antigravity.clientId=...
   antigravity.clientSecret=...
   ```

2. Build and test:

   ```bash
   ./gradlew testDebugUnitTest assembleDebug     # debug APK: app/build/outputs/apk/debug/app-debug.apk
   ./gradlew assembleRelease                     # release APK: app/build/outputs/apk/release/
   ```

3. Install with `adb install -r <apk>`, or copy the file to the phone.

A release build is signed only when `local.properties` names a keystore. Keep the keystore and its password safe: updates must be signed with the same key, or Android refuses to install them over the old app.

```properties
release.storeFile=/path/to/release.jks
release.storePassword=...
release.keyAlias=...
release.keyPassword=...
```

Debug builds are signed with `debug.keystore` from `ANDROID_USER_HOME` (by default `~/.android`).

How the app works inside: [ARCHITECTURE.md](ARCHITECTURE.md).
