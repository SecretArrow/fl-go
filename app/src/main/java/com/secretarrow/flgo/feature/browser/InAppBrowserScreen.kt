package com.secretarrow.flgo.feature.browser

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.secretarrow.flgo.core.designsystem.BannerSeverity
import com.secretarrow.flgo.core.designsystem.ErrorState
import com.secretarrow.flgo.core.designsystem.FlTextButton
import com.secretarrow.flgo.core.designsystem.InlineBanner
import com.secretarrow.flgo.core.util.copyToClipboard
import com.secretarrow.flgo.nav.Nav

/**
 * In-app browser overlay. Every URL inside FL GO (docs, official links,
 * explorer, the web faucet fallback, announcement sources) opens HERE, inside
 * the app — the app never launches an external browser or any other app.
 *
 * Behavior contract:
 * - http/https navigations stay inside this WebView; back first walks the
 *   WebView history, then pops the screen.
 * - Non-web schemes (mailto:, tel:, intent:, market:, ...) are never handed to
 *   the OS: the address is copied to the clipboard and an inline notice
 *   explains why (the app policy forbids leaving the app).
 * - Download-style links are likewise copied to the clipboard instead of
 *   invoking the system downloader.
 * - SSL failures and load errors surface as an inline error state with retry —
 *   never a silent blank view, never a snackbar/toast.
 */
@Composable
fun InAppBrowserScreen(
    nav: Nav,
    url: String,
    title: String? = null,
) {
    val context = LocalContext.current
    var progress by remember { mutableIntStateOf(0) }
    var pageTitle by remember { mutableStateOf<String?>(title) }
    var currentUrl by remember { mutableStateOf(url) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var reloadTick by remember { mutableIntStateOf(0) }
    var canGoBack by remember { mutableStateOf(false) }

    val webView =
        remember {
            @SuppressLint("SetJavaScriptEnabled")
            WebView(context).apply {
                layoutParams =
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                settings.supportZoom()
                webViewClient =
                    object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView,
                            request: WebResourceRequest,
                        ): Boolean {
                            val scheme = request.url.scheme ?: return true
                            return if (scheme.equals("http", true) || scheme.equals("https", true)) {
                                false // keep the navigation inside the in-app browser
                            } else {
                                // Never leave the app: copy the address instead.
                                runCatching { copyToClipboard(context, request.url.toString()) }
                                notice = "This link type ($scheme:) would open outside the app, " +
                                    "so the address was copied to the clipboard instead."
                                true
                            }
                        }

                        override fun onPageStarted(
                            view: WebView,
                            url: String,
                            favicon: Bitmap?,
                        ) {
                            currentUrl = url
                            loadError = null
                            progress = 5
                        }

                        override fun onPageFinished(
                            view: WebView,
                            url: String,
                        ) {
                            progress = 100
                            canGoBack = view.canGoBack()
                        }

                        override fun doUpdateVisitedHistory(
                            view: WebView,
                            url: String,
                            isReload: Boolean,
                        ) {
                            canGoBack = view.canGoBack()
                        }

                        override fun onReceivedError(
                            view: WebView,
                            request: WebResourceRequest,
                            error: WebResourceError,
                        ) {
                            if (request.isForMainFrame) {
                                loadError = "This page could not be loaded. " +
                                    "${error.description ?: "Network error"}"
                            }
                        }
                    }
                webChromeClient =
                    object : WebChromeClient() {
                        override fun onProgressChanged(
                            view: WebView?,
                            newProgress: Int,
                        ) {
                            progress = newProgress
                        }

                        override fun onReceivedTitle(
                            view: WebView?,
                            title: String?,
                        ) {
                            pageTitle = title
                        }
                    }
                setDownloadListener { link, _, _, _, _ ->
                    runCatching { copyToClipboard(context, link) }
                    notice = "Downloads are handled outside this app — the file link was " +
                        "copied to the clipboard so you can save it with your usual tool."
                }
            }
        }

    DisposableEffect(Unit) {
        onDispose { webView.destroy() }
    }

    val webViewBackground = MaterialTheme.colorScheme.background
    LaunchedEffect(url, reloadTick) {
        webView.setBackgroundColor(webViewBackground.toArgb())
        if (reloadTick == 0) webView.loadUrl(url) else webView.reload()
    }

    // System back: first walk the WebView history, then pop this screen.
    BackHandler {
        if (canGoBack && loadError == null) {
            webView.goBack()
        } else {
            nav.popSelf()
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { nav.popSelf() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close browser")
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = pageTitle ?: runCatching { java.net.URI(currentUrl).host }.getOrDefault(""),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = currentUrl,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = {
                    runCatching { copyToClipboard(context, currentUrl) }
                    notice = "Link copied to the clipboard."
                },
            ) {
                Icon(Icons.Default.ContentCopy, contentDescription = "Copy link")
            }
            IconButton(onClick = { reloadTick++ }) {
                Icon(Icons.Default.Refresh, contentDescription = "Reload page")
            }
        }
        if (progress < 100) {
            LinearProgressIndicator(
                progress = { progress / 100f },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
        }
        notice?.let { message ->
            InlineBanner(
                text = message,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                severity = BannerSeverity.Info,
                action = { FlTextButton(text = "Dismiss", onClick = { notice = null }) },
            )
        }
        val error = loadError
        if (error != null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                ErrorState(
                    message = error,
                    onRetry = { reloadTick++ },
                    retryLabel = "Reload page",
                )
            }
        } else {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(top = 6.dp, bottom = 8.dp)
                        .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(16.dp))
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp)),
            ) {
                AndroidView(
                    factory = { view ->
                        view.setBackgroundColor(webViewBackground.toArgb())
                        webView
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}
