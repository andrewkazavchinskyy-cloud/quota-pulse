package com.kazavchinskyy.quotapulse.data.remote

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import com.kazavchinskyy.quotapulse.domain.model.QuotaFetchResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Executes claude.ai organization & usage JSON fetches inside an isolated, short-lived
 * Android WebView (real Chromium TLS + JS engine) when OkHttp receives Cloudflare 403.
 * Always wipes WebView cookies and destroys the WebView immediately after completion.
 */
object ClaudeWebViewFetcher {

    private const val TIMEOUT_MS = 25_000L

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun fetchUsage(
        appContext: Context,
        cookieHeader: String,
    ): QuotaFetchOutcome = withContext(Dispatchers.Main) {
        val deferred = CompletableDeferred<QuotaFetchOutcome>()
        var webView: WebView? = null
        var fetchTriggered = false

        try {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies(null)
            cm.setAcceptCookie(true)
            cookieHeader.split(";")
                .map { it.trim() }
                .filter { it.contains("=") }
                .forEach { pair ->
                    cm.setCookie("https://claude.ai", "$pair; Domain=.claude.ai; Path=/; Secure")
                }
            cm.flush()

            val bridge = object {
                @JavascriptInterface
                fun onResult(jsonPayload: String) {
                    val outcome = parseBridgePayload(jsonPayload)
                    deferred.complete(outcome)
                }

                @JavascriptInterface
                fun onError(status: Int, message: String) {
                    deferred.complete(ClaudeConnector.webSessionErrorOutcome(status, message))
                }
            }

            webView = WebView(appContext.applicationContext).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.userAgentString = settings.userAgentString.replace("; wv", "")
                cm.setAcceptThirdPartyCookies(this, true)
                addJavascriptInterface(bridge, "QuotaPulseBridge")
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        if (view == null || fetchTriggered || deferred.isCompleted) return
                        if (url?.contains("claude.ai") != true) return
                        // Wait until page is not a Cloudflare interstitial
                        view.evaluateJavascript(
                            """
                            (function() {
                              var t = (document.title || '').toLowerCase();
                              if (t.indexOf('just a moment') !== -1 || t.indexOf('attention required') !== -1) {
                                return 'CF';
                              }
                              return 'READY';
                            })();
                            """.trimIndent()
                        ) { state ->
                            if (state?.contains("READY") == true && !fetchTriggered && !deferred.isCompleted) {
                                fetchTriggered = true
                                view.evaluateJavascript(FETCH_USAGE_JS, null)
                            }
                        }
                    }
                }
                loadUrl("https://claude.ai/")
            }

            withTimeoutOrNull(TIMEOUT_MS) { deferred.await() }
                ?: QuotaFetchOutcome.Failure("Таймаут проверки Claude через WebView (Cloudflare)")
        } catch (t: Throwable) {
            QuotaFetchOutcome.Failure("Ошибка WebView Claude: ${t.message}")
        } finally {
            runCatching {
                webView?.stopLoading()
                webView?.removeJavascriptInterface("QuotaPulseBridge")
                webView?.destroy()
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
            }
        }
    }

    private fun parseBridgePayload(payload: String): QuotaFetchOutcome {
        return runCatching {
            val root = NetworkDefaults.json.parseToJsonElement(payload).jsonObject
            val orgsJson = root["orgs"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val usageJson = root["usage"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val orgInfo = ClaudeConnector.parseChatOrgInfo(orgsJson)
            val parsed: QuotaFetchResult = ClaudeConnector.parseUsageJson(usageJson)
                ?: return@runCatching QuotaFetchOutcome.Failure("Не удалось разобрать JSON Claude usage")
            val billing = ClaudeConnector.parseBilling(
                root["invoice"]?.jsonPrimitive?.contentOrNull,
                root["details"]?.jsonPrimitive?.contentOrNull,
            )
            QuotaFetchOutcome.Success(
                parsed.copy(
                    detectedPlanName = orgInfo?.second ?: parsed.detectedPlanName,
                    updatedAccountOrOrgId = orgInfo?.first,
                    detectedPriceUsd = billing?.first,
                    detectedBillingCycle = billing?.second,
                )
            )
        }.getOrElse { QuotaFetchOutcome.Failure("Ошибка разбора Claude WebView: ${it.message}") }
    }

    private val FETCH_USAGE_JS = """
        (async function() {
          try {
            const orgResp = await fetch('/api/organizations', { credentials: 'include' });
            if (!orgResp.ok) {
              QuotaPulseBridge.onError(orgResp.status, await orgResp.text());
              return;
            }
            const orgsText = await orgResp.text();
            const orgs = JSON.parse(orgsText);
            const org = Array.isArray(orgs)
              ? (orgs.find(o => (o.capabilities || []).includes('chat')) || orgs[0])
              : null;
            const orgId = org ? org.uuid : null;
            if (!orgId) {
              QuotaPulseBridge.onError(401, 'no organization');
              return;
            }
            const usageResp = await fetch('/api/organizations/' + orgId + '/usage', { credentials: 'include' });
            if (!usageResp.ok) {
              QuotaPulseBridge.onError(usageResp.status, await usageResp.text());
              return;
            }
            const usageText = await usageResp.text();
            const optional = async (path) => {
              try { const r = await fetch(path, { credentials: 'include' }); return r.ok ? await r.text() : null; }
              catch (e) { return null; }
            };
            const invoice = await optional('/api/stripe/' + orgId + '/upcoming_invoice');
            const details = await optional('/api/organizations/' + orgId + '/subscription_details');
            QuotaPulseBridge.onResult(JSON.stringify({ orgs: orgsText, usage: usageText, invoice: invoice, details: details }));
          } catch (e) {
            QuotaPulseBridge.onError(0, String(e));
          }
        })();
    """.trimIndent()
}
