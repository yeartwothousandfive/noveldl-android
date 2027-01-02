package com.noveldl.app.ui.webview

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import com.noveldl.app.core.browse.NovelUrlMatcher
import com.noveldl.app.core.logging.AppLogger
import com.noveldl.app.core.network.CloudflareDetector
import com.noveldl.app.core.network.PersistentCookieJar
import com.noveldl.app.core.network.SsrfGuard
import com.noveldl.app.core.network.UserAgentProvider
import com.noveldl.app.core.preferences.UserSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import javax.inject.Inject

@HiltViewModel
class CloudflareWebViewViewModel @Inject constructor(
    private val cookieJar: PersistentCookieJar,
    private val userAgentProvider: UserAgentProvider,
    private val logger: AppLogger,
) : ViewModel() {

    val userAgent: String
        get() = userAgentProvider.currentUserAgent()

    val desktopUserAgent: String
        get() = UserSettings.toDesktopUserAgent(userAgent)

    fun syncCookiesFromWebView(initialUrl: String, urls: List<String>): Boolean {
        val allowedUrls = filterAllowedCookieUrls(initialUrl, urls)
        if (allowedUrls.isEmpty()) return false
        val cookieManager = CookieManager.getInstance()
        cookieManager.flush()
        var hasClearance = false
        var syncedHosts = 0
        for (url in allowedUrls) {
            val rawCookie = cookieManager.getCookie(url)
            if (!rawCookie.isNullOrBlank()) {
                cookieJar.importCookieHeader(url, rawCookie)
                syncedHosts++
            }
            if (cookieJar.hasClearanceCookie(url)) {
                hasClearance = true
            }
        }
        val host = NovelUrlMatcher.extractDisplayHost(allowedUrls.lastOrNull() ?: initialUrl)
        logger.i("WebView", "Synced cookies for $host ($syncedHosts URL(s), clearance=$hasClearance)")
        return hasClearance
    }

    companion object {
        internal fun filterAllowedCookieUrls(
            initialUrl: String,
            candidateUrls: List<String>,
        ): List<String> {
            val initialParsed = initialUrl.trim().toHttpUrlOrNull() ?: return emptyList()
            if (initialParsed.scheme != "http" && initialParsed.scheme != "https") return emptyList()
            if (SsrfGuard.isBlockedHostOrLiteral(initialParsed.host)) return emptyList()
            val allowedPartition = PersistentCookieJar.registrableDomain(initialParsed.host)
            return candidateUrls
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .filter { candidate ->
                    val parsed = candidate.toHttpUrlOrNull() ?: return@filter false
                    (parsed.scheme == "http" || parsed.scheme == "https") &&
                        !SsrfGuard.isBlockedHostOrLiteral(parsed.host) &&
                        PersistentCookieJar.registrableDomain(parsed.host) == allowedPartition
                }
                .toList()
        }

        internal fun isNavigationUrlAllowed(rawUrl: String?): Boolean {
            val parsed = rawUrl?.trim()?.toHttpUrlOrNull() ?: return false
            if (parsed.scheme != "http" && parsed.scheme != "https") return false
            if (SsrfGuard.isBlockedHostOrLiteral(parsed.host)) return false
            return parsed.host.contains('.') || SsrfGuard.parseIpLiteralOrNull(parsed.host) != null
        }
    }
}

/**
 * Full-screen in-app Android WebView helper allowing the user to complete Cloudflare / bot
 * verification or source login interactively, then syncing WebView cookies directly into
 * [PersistentCookieJar] so OkHttp + QuickJS plugin calls reuse the exact same session and User-Agent.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloudflareWebViewDialog(
    initialUrl: String,
    title: String = "Source Verification",
    onDismiss: () -> Unit,
    onCookiesApplied: () -> Unit,
    viewModel: CloudflareWebViewViewModel = hiltViewModel(),
) {
    var currentUrl by remember(initialUrl) { mutableStateOf(initialUrl) }
    var pageTitle by remember(title) { mutableStateOf(title) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var clearanceReady by remember { mutableStateOf(false) }
    var desktopMode by remember(initialUrl) { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.let { view ->
                view.stopLoading()
                view.webViewClient = WebViewClient()
                view.webChromeClient = null
                view.destroy()
            }
            webViewRef = null
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
        ),
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            topBar = {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Close verification",
                            )
                        }
                    },
                    title = {
                        Column {
                            Text(
                                text = pageTitle.ifBlank { title },
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = NovelUrlMatcher.extractDisplayHost(currentUrl),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    actions = {
                        IconToggleButton(
                            checked = desktopMode,
                            onCheckedChange = { enabled ->
                                desktopMode = enabled
                                webViewRef?.let { view ->
                                    view.settings.userAgentString = if (enabled) {
                                        viewModel.desktopUserAgent
                                    } else {
                                        viewModel.userAgent
                                    }
                                    val targetUrl = NovelUrlMatcher.normalizeInputUrl(
                                        rawInput = view.url ?: currentUrl,
                                        allowLocalhost = false,
                                    )?.toString()
                                        ?: NovelUrlMatcher.normalizeInputUrl(
                                            rawInput = initialUrl,
                                            allowLocalhost = false,
                                        )?.toString()
                                    if (targetUrl != null) {
                                        view.loadUrl(targetUrl)
                                    } else {
                                        view.reload()
                                    }
                                }
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DesktopWindows,
                                contentDescription = if (desktopMode) {
                                    "Switch to mobile view"
                                } else {
                                    "Switch to desktop view"
                                },
                                tint = if (desktopMode) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                        IconButton(onClick = { webViewRef?.reload() }) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Reload page",
                            )
                        }
                        FilledTonalButton(
                            onClick = {
                                viewModel.syncCookiesFromWebView(
                                    initialUrl = initialUrl,
                                    urls = listOf(initialUrl, currentUrl),
                                )
                                onCookiesApplied()
                            },
                            modifier = Modifier.padding(end = 8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = "Apply verification cookies",
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Apply")
                        }
                    },
                )
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (loadProgress in 1..99) {
                    LinearProgressIndicator(
                        progress = { loadProgress / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Surface(
                    color = if (clearanceReady) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = if (clearanceReady) {
                                "Verification cookie detected"
                            } else {
                                "Verification status"
                            },
                            modifier = Modifier.size(18.dp),
                            tint = if (clearanceReady) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
                        )
                        Text(
                            text = when {
                                clearanceReady && desktopMode ->
                                    "Cookie detected in Desktop view. For Cloudflare checks, switch back to mobile view so downloads match."

                                clearanceReady ->
                                    "Verification cookie detected! Tap Apply to retry."

                                desktopMode ->
                                    "Desktop view active. Switch back to mobile view if a Cloudflare check needs to sync with downloads."

                                else ->
                                    "Complete any Cloudflare check or login below, then tap Apply."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (clearanceReady) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
                        )
                    }
                }

                AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    factory = { context ->
                        createConfiguredWebView(
                            context = context,
                            userAgent = viewModel.userAgent,
                            onUrlChanged = { currentUrl = it },
                            onTitleChanged = { newTitle ->
                                if (!newTitle.isNullOrBlank()) {
                                    pageTitle = newTitle
                                }
                            },
                            onProgressChanged = { loadProgress = it },
                            onPageFinished = { finishedUrl, finishedTitle ->
                                val hasClearance = viewModel.syncCookiesFromWebView(
                                    initialUrl = initialUrl,
                                    urls = listOf(initialUrl, finishedUrl),
                                )
                                clearanceReady = hasClearance &&
                                    !CloudflareDetector.isChallengePageTitle(finishedTitle)
                            },
                        ).also { webView ->
                            webViewRef = webView
                            NovelUrlMatcher.normalizeInputUrl(
                                rawInput = initialUrl,
                                allowLocalhost = false,
                            )?.toString()?.let { safeUrl ->
                                webView.loadUrl(safeUrl)
                            }
                        }
                    },
                )
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun createConfiguredWebView(
    context: android.content.Context,
    userAgent: String,
    onUrlChanged: (String) -> Unit,
    onTitleChanged: (String?) -> Unit,
    onProgressChanged: (Int) -> Unit,
    onPageFinished: (url: String, title: String?) -> Unit,
): WebView {
    return WebView(context).apply {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            allowFileAccess = false
            allowContentAccess = false
            userAgentString = userAgent
        }

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        // Disable third-party cookies to prevent cross-site cookie injection into the
        // verification WebView while keeping first-party cookies for Cloudflare clearance.
        cookieManager.setAcceptThirdPartyCookies(this, false)

        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?,
            ): Boolean {
                return !CloudflareWebViewViewModel.isNavigationUrlAllowed(request?.url?.toString())
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (!url.isNullOrBlank()) {
                    onUrlChanged(url)
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                val finalUrl = url.orEmpty()
                if (finalUrl.isNotBlank()) {
                    onUrlChanged(finalUrl)
                }
                onPageFinished(finalUrl, view?.title)
            }
        }

        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                onProgressChanged(newProgress)
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                onTitleChanged(title)
            }
        }
    }
}
