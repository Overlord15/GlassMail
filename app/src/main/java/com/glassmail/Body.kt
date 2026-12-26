package com.glassmail

import android.content.ActivityNotFoundException
import android.content.Intent
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.*
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView

private val url = Regex("https?://[^\\s<>\"]+[^\\s<>\".,;:!?)]")

/** Plain-text mail: selectable, with tappable links. */
@Composable
fun PlainBody(body: String, color: Color) {
    val text = remember(body) {
        buildAnnotatedString {
            append(body)
            url.findAll(body).forEach { match ->
                val start = match.range.first.coerceIn(0, length)
                val end = (match.range.last + 1).coerceIn(start, length)
                if (start < end) {
                    addLink(
                        LinkAnnotation.Url(
                            match.value,
                            TextLinkStyles(
                                SpanStyle(
                                    color = Color(0xFF0A7AFF),
                                    textDecoration = TextDecoration.Underline,
                                )
                            ),
                        ),
                        start,
                        end,
                    )
                }
            }
        }
    }
    SelectionContainer {
        Text(text, color = color, fontSize = 16.sp, lineHeight = 21.sp)
    }
}

private const val LOAD_REMOTE_IMAGES = true // later: a setting
private val fixedWidth = Regex("(?<![-\\w])width\\s*[=:]\\s*[\"']?(\\d{3,4})(?![\\d%])", RegexOption.IGNORE_CASE)
private val viewport = Regex("<meta[^>]*name\\s*=\\s*[\"']?viewport[^>]*>", RegexOption.IGNORE_CASE)

/** Lays a fixed-width newsletter out at its own width, so the view can shrink the whole page to fit. */
private fun page(html: String): String {
    val responsive = html.contains("@media", ignoreCase = true)
    val width = if (responsive) null else fixedWidth.findAll(html).map { it.groupValues[1].toInt() }.filter { it in 400..1200 }.maxOrNull()
    val source = if (width == null) html else html.replace(viewport, "")
    return "<meta name=\"viewport\" content=\"width=${width ?: "device-width"}\">" +
        "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; img-src data: https:; style-src 'unsafe-inline' https:; font-src https:; upgrade-insecure-requests\">" +
        "<style>body{margin:0;background:#fff;color:#111;font-family:sans-serif;overflow-wrap:break-word}img{max-width:100%;height:auto}</style>" +
        source
}

/**
 * HTML mail. Email is untrusted input: no JavaScript, no file access and no navigation inside the view.
 * Remote images load straight from their links and are not saved in the mail database.
 */
@Composable
fun HtmlBody(html: String, modifier: Modifier = Modifier) {
    val dark = isSystemInDarkTheme()
    AndroidView(
        modifier = modifier.fillMaxWidth(),
        factory = { context ->
            WebView(context).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                // the web engine recolours light emails for dark mode: white turns dark, text turns light, photos stay
                if (dark) {
                    settings.isAlgorithmicDarkeningAllowed = true
                    setBackgroundColor(android.graphics.Color.BLACK)
                }
                settings.javaScriptEnabled = false
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true // start zoomed out to fit, like Gmail
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                settings.blockNetworkLoads = !LOAD_REMOTE_IMAGES
                webViewClient = object : WebViewClient() {
                    // if Android's web engine dies, don't let it take the app with it
                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail) = true

                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        if (request.hasGesture() && request.url.scheme in setOf("http", "https", "mailto")) {
                            try {
                                view.context.startActivity(Intent(Intent.ACTION_VIEW, request.url))
                            } catch (_: ActivityNotFoundException) {
                            }
                        }
                        return true
                    }
                }
            }
        },
        update = { view ->
            if (view.tag != html) {
                view.tag = html
                view.loadDataWithBaseURL(null, page(html), "text/html", "utf-8", null)
            }
        },
        onRelease = { webView ->
            webView.stopLoading()
            webView.webViewClient = WebViewClient()
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
        },
    )
}
