package com.glassmail

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.*
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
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

/**
 * Lays the mail out [forced] pixels wide, or at its own fixed width, so the view can shrink it to fit.
 * The spacer at the end lets the last line scroll up above the floating buttons.
 */
private fun page(html: String, forced: Int?, viewDp: Int, bottomDp: Int, dark: Boolean): String {
    val app = if (dark) "#000" else "#fff" // the theme's background colour
    val invert = dark && isLightMail(html)
    // a light mail is drawn light and then flipped, so its own dark-mode rules must stay off
    val mail = if (invert) keepColours(html.replace("prefers-color-scheme", "x-off", ignoreCase = true)) else html
    val responsive = html.contains("@media", ignoreCase = true)
    val width = forced ?: if (responsive) null else fixedWidth.findAll(html).map { it.groupValues[1].toInt() }.filter { it in 400..1200 }.maxOrNull()
    val gap = bottomDp + 24 // clear of the buttons, with some breathing room
    val spacer = if (width == null || viewDp <= 0) gap else gap * width / viewDp
    return "<meta name=\"viewport\" content=\"width=${width ?: "device-width"}\">" +
            "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; img-src data: https:; style-src 'unsafe-inline' https:; font-src https:; upgrade-insecure-requests\">" +
            "<style>body{margin:0;background:${if (dark && !invert) "#000;color:#eee" else "#fff;color:#111"};font-family:sans-serif;overflow-wrap:break-word}" +
            "img{max-width:100%!important;object-fit:contain}pre{white-space:pre-wrap}" +
            // mail that sets height:100% would otherwise leave the spacer in the middle, not at the end
            "html,body{height:auto!important;min-height:0!important;max-height:none!important;overflow-y:visible!important}" +
            // the mail's colour stays inside its body; the end space and anything below it use the app's
            "html{background:$app!important}body{display:flow-root!important}" +
            "html::after{content:'';display:block!important;clear:both;height:${spacer}px!important}" +
            (if (invert) INVERT_CSS else "") + "</style>" +
            mail.replace(viewport, "")
}

private class FitWebView(context: Context) : WebView(context) {
    var html = ""
    var viewDp = 0
    var bottomDp = 0
    private var fitted = false
    var mirror: Mirror? = null

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        copy()
    }

    /** Copies what is under the floating buttons for their glass to blur. */
    fun copy() {
        val target = mirror ?: return
        val strip = ((bottomDp + 24) * resources.displayMetrics.density).toInt().coerceAtMost(height)
        if (width < 2 || strip < 2) return
        val bitmap = Bitmap.createBitmap(width / 2, strip / 2, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        canvas.scale(0.5f, 0.5f)
        canvas.translate(-scrollX.toFloat(), -(scrollY + height - strip).toFloat())
        draw(canvas)
        val location = IntArray(2)
        getLocationInWindow(location)
        target.at = IntOffset(location[0], location[1] + height - strip)
        target.image = bitmap.asImageBitmap()
    }

    fun show(newHtml: String, width: Int, bottom: Int) {
        if (newHtml == html && width == viewDp && bottom == bottomDp) return
        html = newHtml; viewDp = width; bottomDp = bottom; fitted = false
        load(null)
    }

    private fun load(forced: Int?) = loadDataWithBaseURL(null, page(
        html, forced, viewDp, bottomDp,
        resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES,
    ), "text/html", "utf-8", null)

    /** Some mail is still wider than the screen once laid out: measure it and load once more at that width. */
    @Suppress("DEPRECATION")
    fun fit() {
        if (fitted || width == 0) return
        val range = computeHorizontalScrollRange()
        if (range > width + width / 50) {
            fitted = true
            load((range / scale).toInt())
        }
    }
}

/**
 * HTML mail. Email is untrusted input: no JavaScript, no file access and no navigation inside the view.
 * Remote images load straight from their links and are not saved in the mail database.
 */
@Composable
fun HtmlBody(html: String, modifier: Modifier = Modifier, bottom: Dp = 0.dp, mirror: Mirror? = null) {
    val dark = isSystemInDarkTheme()
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val width = maxWidth.value.toInt()
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                FitWebView(context).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    // page() does the dark colours itself; the engine must not convert them a second time
                    if (dark) {
                        settings.isAlgorithmicDarkeningAllowed = false
                        setBackgroundColor(android.graphics.Color.BLACK)
                    }
                    isVerticalScrollBarEnabled = false
                    isHorizontalScrollBarEnabled = false
                    settings.javaScriptEnabled = false
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true // start zoomed out to fit, like Gmail
                    settings.builtInZoomControls = true
                    settings.displayZoomControls = false
                    settings.blockNetworkLoads = !LOAD_REMOTE_IMAGES
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String?) {
                            val web = view as FitWebView
                            web.postDelayed({ if (web.isAttachedToWindow) web.fit() }, 300)
                            // again once late pictures have appeared
                            for (wait in longArrayOf(500, 1500, 3000)) web.postDelayed({ if (web.isAttachedToWindow) web.copy() }, wait)
                        }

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
                view.mirror = mirror
                view.show(html, width, bottom.value.toInt())
            },
            onRelease = { webView ->
                webView.stopLoading()
                webView.webViewClient = WebViewClient()
                (webView.parent as? ViewGroup)?.removeView(webView)
                webView.destroy()
            },
        )
    }
}

/**
 * A WebView cannot be part of the layer the glass samples (it crashes), so the strip of mail under the
 * buttons is copied here, at half size, and drawn into that layer instead. The real view hides it.
 */
class Mirror {
    var image by mutableStateOf<ImageBitmap?>(null)
    var at by mutableStateOf(IntOffset.Zero)
}

@Composable
fun MirrorLayer(mirror: Mirror, modifier: Modifier) = Canvas(modifier) {
    val image = mirror.image ?: return@Canvas
    drawImage(image, dstOffset = mirror.at, dstSize = IntSize(image.width * 2, image.height * 2))
}

/**
 * Dark mode for light mail. The body is inverted (hues kept), then pictures and coloured blocks are
 * inverted a second time, so photos, icons and buttons look exactly as the sender made them.
 */
private val backgrounds = Regex(
    "(?:bgcolor\\s*=\\s*[\"']?|background(?:-color)?\\s*:\\s*)(#[0-9a-f]{3,8}\\b|rgba?\\([^)]*\\)|white\\b|black\\b|red\\b|blue\\b|green\\b|orange\\b|yellow\\b)",
    RegexOption.IGNORE_CASE,
)
private val blocks = Regex("<(table|tbody|tr|td|th|div|span|a|p|button)\\b([^>]*)>", RegexOption.IGNORE_CASE)

/** Lightness and colourfulness, both 0..1. Null for anything unreadable or transparent. */
private fun tone(value: String): Pair<Float, Float>? {
    val v = value.lowercase()
    val rgb: List<Int> = when {
        v.startsWith("#") -> {
            val hex = v.drop(1).let { if (it.length < 6) it.take(3).map { c -> "$c$c" }.joinToString("") else it.take(6) }
            hex.chunked(2).mapNotNull { it.toIntOrNull(16) }
        }
        v.startsWith("rgb") -> {
            val parts = Regex("[\\d.]+").findAll(v).mapNotNull { it.value.toFloatOrNull() }.toList()
            if (parts.size > 3 && parts[3] == 0f) return null
            parts.take(3).map { it.toInt() }
        }
        else -> mapOf(
            "white" to listOf(255, 255, 255), "black" to listOf(0, 0, 0), "red" to listOf(255, 0, 0), "blue" to listOf(0, 0, 255),
            "green" to listOf(0, 128, 0), "orange" to listOf(255, 165, 0), "yellow" to listOf(255, 255, 0),
        )[v].orEmpty()
    }
    if (rgb.size != 3) return null
    val high = rgb.max()
    val low = rgb.min()
    return (high + low) / 510f to (high - low) / 255f
}

/** True unless the mail mostly paints dark backgrounds itself. No background at all means white. */
fun isLightMail(html: String): Boolean {
    val tones = backgrounds.findAll(html).mapNotNull { tone(it.groupValues[1]) }.filter { it.second < 0.3f }.toList()
    return tones.count { it.first < 0.3f } <= tones.count { it.first > 0.75f }
}

/** Marks buttons, coloured banners and background pictures so they keep their own colours. */
fun keepColours(html: String): String = blocks.replace(html) { tag ->
    val attributes = tag.groupValues[2]
    val coloured = backgrounds.findAll(attributes).any { (tone(it.groupValues[1])?.second ?: 0f) >= 0.3f }
    val picture = attributes.contains("url(", true) || attributes.contains("background=", true)
    if (coloured || picture) "<${tag.groupValues[1]} data-keep$attributes>" else tag.value
}

private const val FLIP = "filter:invert(1) hue-rotate(180deg)!important"

const val INVERT_CSS = "body{$FLIP}" +
        "img,video,[data-keep]{$FLIP}" +
        // already restored by the block around them
        "[data-keep] img,[data-keep] [data-keep]{filter:none!important}"