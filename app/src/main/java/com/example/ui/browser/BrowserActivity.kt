package com.example.ui.browser

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.DownloadListener
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.ui.theme.MyApplicationTheme

private val BrowserBg = Color(0xFF07060A)
private val BrowserBarBg = Color(0xFF130F1C)
private val BrowserGold = Color(0xFFFFB300)
private val BrowserAmber = Color(0xFFFFD54F)

/**
 * In-App Mini Browser in Rafel Dark + Amber/Gold aesthetic.
 * Security hardened: strictly enforces http/https schemes, blocks file/javascript/content URLs,
 * disables file access and universal access from file URLs.
 */
class BrowserActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val initialUrl = sanitizeNavigationUrl(intent?.getStringExtra(EXTRA_URL))
            ?: "https://www.google.com"

        setContent {
            MyApplicationTheme(darkTheme = true) {
                RafelMiniBrowserScreen(
                    initialUrl = initialUrl,
                    onClose = { finish() }
                )
            }
        }
    }

    companion object {
        const val EXTRA_URL = "extra_browser_url"

        fun launch(context: Context, rawUrl: String): Boolean {
            val safe = sanitizeNavigationUrl(rawUrl) ?: return false
            return try {
                val intent = Intent(context, BrowserActivity::class.java).apply {
                    putExtra(EXTRA_URL, safe)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                com.example.phone.PhoneControlManager.startActivitySafe(context, intent)
            } catch (_: Exception) {
                false
            }
        }

        fun sanitizeNavigationUrl(raw: String?): String? {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isBlank()) return null

            // Reject any explicit URI scheme other than http/https (e.g. javascript:, data:, file:, content:, intent:)
            val lowered = trimmed.lowercase()
            val firstColon = lowered.indexOf(':')
            if (firstColon > 0) {
                val beforeColon = lowered.substring(0, firstColon)
                val isValidSchemeToken = beforeColon.matches(Regex("^[a-z][a-z0-9+.-]*$"))
                if (isValidSchemeToken) {
                    val afterColon = lowered.substring(firstColon + 1)
                    val looksLikeHostPort = beforeColon.contains(".") ||
                        (beforeColon == "localhost" && afterColon.matches(Regex("^\\d+(/.*)?$")))
                    if (!looksLikeHostPort && !lowered.startsWith("http://") && !lowered.startsWith("https://")) {
                        return null
                    }
                }
            }

            val candidate = if (!trimmed.contains("://")) {
                if (trimmed.contains(".") && !trimmed.contains(" ")) {
                    "https://$trimmed"
                } else {
                    "https://www.google.com/search?q=${Uri.encode(trimmed)}"
                }
            } else {
                trimmed
            }
            val parsed = runCatching { Uri.parse(candidate) }.getOrNull() ?: return null
            val scheme = parsed.scheme?.lowercase().orEmpty()
            if (scheme != "http" && scheme != "https") return null
            if (parsed.host.isNullOrBlank()) return null
            return candidate
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun RafelMiniBrowserScreen(
    initialUrl: String,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    var currentUrl by remember { mutableStateOf(initialUrl) }
    var addressInput by remember { mutableStateOf(initialUrl) }
    var pageTitle by remember { mutableStateOf("Rafel Mini Browser") }
    var loadProgress by remember { mutableIntStateOf(0) }
    var isDesktopMode by remember { mutableStateOf(false) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    BackHandler(enabled = canGoBack) {
        webViewRef?.goBack()
    }

    Scaffold(
        containerColor = BrowserBg,
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(BrowserBarBg)
                    .statusBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onClose,
                        modifier = Modifier.testTag("browser_close_button")
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Close Browser", tint = BrowserGold)
                    }
                    OutlinedTextField(
                        value = addressInput,
                        onValueChange = { addressInput = it },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 44.dp)
                            .testTag("browser_url_input"),
                        textStyle = MaterialTheme.typography.bodySmall.copy(color = Color.White, fontSize = 13.sp),
                        placeholder = { Text("Search or enter URL", color = Color(0xFF9088A4), fontSize = 12.sp) },
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = BrowserGold,
                            unfocusedBorderColor = BrowserGold.copy(alpha = 0.25f),
                            focusedContainerColor = Color(0xFF0A0810),
                            unfocusedContainerColor = Color(0xFF0A0810)
                        ),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(
                            onGo = {
                                val safe = BrowserActivity.sanitizeNavigationUrl(addressInput)
                                if (safe != null) {
                                    currentUrl = safe
                                    addressInput = safe
                                    webViewRef?.loadUrl(safe)
                                } else {
                                    Toast.makeText(context, "Only http/https links are supported.", Toast.LENGTH_SHORT).show()
                                }
                            }
                        )
                    )
                    IconButton(
                        onClick = { webViewRef?.reload() },
                        modifier = Modifier.testTag("browser_reload_button")
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "Reload", tint = BrowserAmber)
                    }
                }
                Text(
                    text = pageTitle,
                    color = Color(0xFFAFA7C0),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 12.dp, top = 2.dp, bottom = 2.dp)
                )
                if (loadProgress in 1..99) {
                    LinearProgressIndicator(
                        progress = { loadProgress / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp),
                        color = BrowserGold,
                        trackColor = Color(0xFF1F1A2C)
                    )
                }
            }
        },
        bottomBar = {
            Surface(color = BrowserBarBg) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { webViewRef?.goBack() },
                        enabled = canGoBack,
                        modifier = Modifier.testTag("browser_back_button")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = if (canGoBack) BrowserAmber else Color(0xFF4D465E)
                        )
                    }
                    IconButton(
                        onClick = { webViewRef?.goForward() },
                        enabled = canGoForward,
                        modifier = Modifier.testTag("browser_forward_button")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = "Forward",
                            tint = if (canGoForward) BrowserAmber else Color(0xFF4D465E)
                        )
                    }
                    IconButton(
                        onClick = {
                            isDesktopMode = !isDesktopMode
                            webViewRef?.let { wv ->
                                wv.settings.userAgentString = if (isDesktopMode) {
                                    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
                                } else {
                                    WebSettings.getDefaultUserAgent(context)
                                }
                                wv.settings.useWideViewPort = isDesktopMode
                                wv.settings.loadWithOverviewMode = isDesktopMode
                                wv.reload()
                            }
                            Toast.makeText(
                                context,
                                if (isDesktopMode) "Desktop site ON" else "Mobile site ON",
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        modifier = Modifier.testTag("browser_desktop_toggle")
                    ) {
                        Icon(
                            if (isDesktopMode) Icons.Default.DesktopWindows else Icons.Default.PhoneAndroid,
                            contentDescription = "Toggle Desktop Site",
                            tint = if (isDesktopMode) BrowserGold else Color(0xFFAFA7C0)
                        )
                    }
                    IconButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("URL", currentUrl))
                            Toast.makeText(context, "URL copied", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.testTag("browser_copy_button")
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy URL", tint = Color(0xFFAFA7C0))
                    }
                    IconButton(
                        onClick = {
                            val share = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, currentUrl)
                            }
                            context.startActivity(Intent.createChooser(share, "Share Link"))
                        },
                        modifier = Modifier.testTag("browser_share_button")
                    ) {
                        Icon(Icons.Default.Share, contentDescription = "Share URL", tint = Color(0xFFAFA7C0))
                    }
                    IconButton(
                        onClick = {
                            val safe = BrowserActivity.sanitizeNavigationUrl(currentUrl) ?: return@IconButton
                            val external = Intent(Intent.ACTION_VIEW, Uri.parse(safe)).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            runCatching { context.startActivity(external) }
                        },
                        modifier = Modifier.testTag("browser_open_external_button")
                    ) {
                        Icon(Icons.Default.OpenInBrowser, contentDescription = "Open in External Browser", tint = BrowserGold)
                    }
                }
            }
        }
    ) { padding ->
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            factory = { ctx ->
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    @Suppress("DEPRECATION")
                    settings.allowUniversalAccessFromFileURLs = false
                    @Suppress("DEPRECATION")
                    settings.allowFileAccessFromFileURLs = false
                    settings.setSupportMultipleWindows(false)
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW

                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                            val urlStr = request?.url?.toString() ?: return true
                            val safe = BrowserActivity.sanitizeNavigationUrl(urlStr)
                            if (safe == null) {
                                Toast.makeText(ctx, "Blocked unsafe URL scheme.", Toast.LENGTH_SHORT).show()
                                return true
                            }
                            currentUrl = safe
                            addressInput = safe
                            return false
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            super.onPageFinished(view, url)
                            url?.let {
                                currentUrl = it
                                addressInput = it
                            }
                            canGoBack = view?.canGoBack() == true
                            canGoForward = view?.canGoForward() == true
                        }
                    }

                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                            loadProgress = newProgress
                        }

                        override fun onReceivedTitle(view: WebView?, title: String?) {
                            if (!title.isNullOrBlank()) {
                                pageTitle = title
                            }
                        }
                    }

                    setDownloadListener(DownloadListener { url, _, _, _, _ ->
                        val safe = BrowserActivity.sanitizeNavigationUrl(url)
                        if (safe != null) {
                            runCatching {
                                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(safe)).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                })
                            }
                        }
                    })

                    webViewRef = this
                    loadUrl(initialUrl)
                }
            },
            onRelease = { webView ->
                webView.stopLoading()
                webView.destroy()
            }
        )
    }
}
