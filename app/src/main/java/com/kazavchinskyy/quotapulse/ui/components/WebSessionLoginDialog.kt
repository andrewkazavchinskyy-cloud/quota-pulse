package com.kazavchinskyy.quotapulse.ui.components

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.kazavchinskyy.quotapulse.domain.model.AccountCredentials
import com.kazavchinskyy.quotapulse.domain.model.AuthMode
import com.kazavchinskyy.quotapulse.domain.model.ProviderType
import com.kazavchinskyy.quotapulse.domain.model.SubscriptionAccount

/**
 * Full-screen isolated WebView sign-in overlay (hosted directly in Activity window, not Dialog,
 * avoiding WebView wrap-content measurement bugs). Clears cookies before & after each login so
 * Personal and Work accounts of the same provider never collide.
 */
@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebSessionLoginDialog(
    account: SubscriptionAccount,
    onDismiss: () -> Unit,
    onCredentialsCaptured: (AuthMode, AccountCredentials) -> Unit,
    onDisconnect: () -> Unit,
) {
    val defaultTab = if (
        account.provider == ProviderType.OPENROUTER ||
        account.provider == ProviderType.GOOGLE_AI_PRO ||
        account.provider.loginUrl.isBlank()
    ) 1 else 0
    var selectedTab by remember { mutableIntStateOf(defaultTab) }
    var manualToken by remember { mutableStateOf("") }
    var manualCookie by remember { mutableStateOf("") }
    var currentUrl by remember { mutableStateOf(account.provider.loginUrl) }
    var captureError by remember { mutableStateOf<String?>(null) }

    BackHandler(onBack = onDismiss)

    DisposableEffect(account.id) {
        clearWebViewCookies()
        onDispose { clearWebViewCookies() }
    }

    val captureSession: () -> Unit = {
        val cm = CookieManager.getInstance()
        cm.flush()
        val domainCookie = cm.getCookie(account.provider.cookieDomain).orEmpty()
        val currentCookie = cm.getCookie(currentUrl).orEmpty()
        val captured = if (domainCookie.length >= currentCookie.length) domainCookie else currentCookie
        if (captured.isBlank()) {
            captureError = "No session cookies yet. Finish signing in, then tap again."
        } else {
            clearWebViewCookies()
            onCredentialsCaptured(
                AuthMode.WEB_SESSION,
                AccountCredentials(cookieHeader = captured),
            )
            onDismiss()
        }
    }

    Surface(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.fillMaxSize().imePadding(),
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = "Sign in: ${account.label}",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = "${account.scope.label} · isolated session",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "Close")
                        }
                    },
                    actions = {
                        if (account.authMode != AuthMode.NONE) {
                            OutlinedButton(
                                onClick = {
                                    onDisconnect()
                                    onDismiss()
                                },
                                modifier = Modifier.padding(end = 8.dp),
                            ) {
                                Text("Disconnect")
                            }
                        }
                    },
                )
            },
            bottomBar = {
                if (selectedTab == 0 && account.provider.loginUrl.isNotBlank()) {
                    Surface(
                        tonalElevation = 4.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                        ) {
                            Button(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = captureSession,
                            ) {
                                Text("Use this session and sync")
                            }
                        }
                    }
                }
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        enabled = account.provider.loginUrl.isNotBlank(),
                        shape = SegmentedButtonDefaults.itemShape(0, 2),
                    ) {
                        Text("Sign in")
                    }
                    SegmentedButton(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        shape = SegmentedButtonDefaults.itemShape(1, 2),
                    ) {
                        Text("Token / Cookie")
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                if (selectedTab == 0 && account.provider.loginUrl.isNotBlank()) {
                    Text(
                        text = "Sign in to your ${account.scope.label.lowercase()} account with email and the one-time code (Google sign-in is blocked inside in-app browsers), then tap the button below. The session is encrypted and cleared from this browser.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (captureError != null) {
                        Text(
                            text = captureError!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))

                    AndroidView(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                )
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.userAgentString = settings.userAgentString.replace("; wv", "")
                                CookieManager.getInstance().setAcceptCookie(true)
                                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                    ): Boolean = false

                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        if (url != null) currentUrl = url
                                    }
                                }
                                loadUrl(account.provider.loginUrl)
                            }
                        },
                    )
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = when (account.provider) {
                                ProviderType.CLAUDE -> "Advanced: paste the Claude Code credentials JSON (macOS Keychain item Claude Code-credentials; the token then refreshes itself), an OAuth token (sk-ant-oat…) or a sessionKey."
                                ProviderType.CHATGPT -> "Advanced: paste the accessToken from chatgpt.com/api/auth/session or a Cookie header."
                                ProviderType.GOOGLE_AI_PRO -> "Easier: use “Sign in with Google” on the card. Advanced: paste ~/.gemini/antigravity-acp/acp_token.json to load Gemini 5h and weekly limits."
                                ProviderType.OPENROUTER -> "Paste your OpenRouter API key (sk-or-v1-…)."
                                else -> "Paste a Cookie header or Bearer token for this account."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        OutlinedTextField(
                            value = manualToken,
                            onValueChange = { manualToken = it },
                            label = {
                                Text(
                                    if (account.provider == ProviderType.OPENROUTER) "API Key"
                                    else "OAuth / Bearer token (optional)"
                                )
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        if (account.provider != ProviderType.OPENROUTER) {
                            OutlinedTextField(
                                value = manualCookie,
                                onValueChange = { manualCookie = it },
                                label = { Text("Cookie header (optional)") },
                                minLines = 2,
                                maxLines = 4,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            Button(
                                enabled = manualToken.isNotBlank() || manualCookie.isNotBlank(),
                                onClick = {
                                    val mode = when {
                                        account.provider == ProviderType.OPENROUTER -> AuthMode.API_KEY
                                        manualToken.isNotBlank() -> AuthMode.OAUTH_TOKEN
                                        else -> AuthMode.WEB_SESSION
                                    }
                                    onCredentialsCaptured(
                                        mode,
                                        AccountCredentials(
                                            accessToken = manualToken.trim().takeIf { it.isNotEmpty() && mode == AuthMode.OAUTH_TOKEN },
                                            apiKey = manualToken.trim().takeIf { it.isNotEmpty() && mode == AuthMode.API_KEY },
                                            cookieHeader = manualCookie.trim().takeIf { it.isNotEmpty() },
                                        ),
                                    )
                                    onDismiss()
                                },
                            ) {
                                Text("Save and check")
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun clearWebViewCookies() {
    runCatching {
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        WebStorage.getInstance().deleteAllData()
    }
}
