package io.folio.reader.reader

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import io.folio.reader.models.ReaderFontFamily
import io.folio.reader.models.ReaderMargin
import io.folio.reader.models.ReaderTheme
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

sealed class PaginatedReaderAction {
    data object None : PaginatedReaderAction()
    data object NextPage : PaginatedReaderAction()
    data object PrevPage : PaginatedReaderAction()
    data class GoToPage(val page: Int) : PaginatedReaderAction()
    data class GoToRatio(val ratio: Double) : PaginatedReaderAction()
}

data class PaginatedReaderCommand(
    val id: String = UUID.randomUUID().toString(),
    val action: PaginatedReaderAction = PaginatedReaderAction.None,
)

private data class StyleSnapshot(
    val theme: ReaderTheme,
    val fontFamily: ReaderFontFamily,
    val fontSize: Int,
    val marginPx: Int,
)

private class ReaderController {
    var webView: WebView? = null
    var loadedChapterPath: String? = null
    var lastAppliedStyle: StyleSnapshot? = null
    var lastCommandID: String? = null
    var currentPage: Int = 0
    var totalPages: Int = 1
    var totalParas: Int = 1
    var isChapterReady: Boolean = false
    var instantPageTurn: Boolean = true

    var onPageStateChanged: ((page: Int, total: Int, para: Int, userInitiated: Boolean) -> Unit)? = null
    var onRequestNextChapter: (() -> Unit)? = null
    var onRequestPrevChapter: (() -> Unit)? = null
    var onToggleChrome: (() -> Unit)? = null

    val currentRatio: Double
        get() = if (totalPages > 1) currentPage.toDouble() / (totalPages - 1).toDouble() else 0.0

    fun viewportWidthCssPx(): Int {
        val wv = webView ?: return 360
        val density = wv.resources.displayMetrics.density.takeIf { it > 0f } ?: 1f
        return max(1, (wv.width / density).roundToInt())
    }

    fun viewportHeightCssPx(): Int {
        val wv = webView ?: return 640
        val density = wv.resources.displayMetrics.density.takeIf { it > 0f } ?: 1f
        return max(1, (wv.height / density).roundToInt())
    }

    fun applyStyle(style: StyleSnapshot, preserveRatio: Double) {
        val wv = webView ?: return
        val w = viewportWidthCssPx()
        val h = viewportHeightCssPx()
        val escapedFont = style.fontFamily.rawValue.replace("\\", "\\\\").replace("\"", "\\\"")
        val js = """
            window.__folioApplyStyle && window.__folioApplyStyle({
                bg: '${style.theme.cssBackgroundHex}',
                fg: '${style.theme.cssTextHex}',
                fontFamily: "$escapedFont",
                fontSize: ${style.fontSize},
                marginPx: ${style.marginPx},
                viewW: $w,
                viewH: $h,
                preserveRatio: $preserveRatio
            });
        """.trimIndent()
        wv.evaluateJavascript(js, null)
    }

    fun stepPage(delta: Int) {
        if (!isChapterReady) return
        val target = currentPage + delta
        when {
            target < 0 -> onRequestPrevChapter?.invoke()
            target >= totalPages -> onRequestNextChapter?.invoke()
            else -> goToPage(target, userInitiated = true)
        }
    }

    fun goToPage(idx: Int, userInitiated: Boolean) {
        val wv = webView ?: return
        val clamped = max(0, min(totalPages - 1, idx))
        currentPage = clamped
        val smooth = if (instantPageTurn) "false" else "true"
        wv.evaluateJavascript("window.__folioGoToPage && window.__folioGoToPage($clamped, $smooth);", null)
        reportPageState(userInitiated)
    }

    fun reportPageState(userInitiated: Boolean) {
        val ratio = currentRatio
        val estPara = max(
            1,
            min(totalParas, (ratio * max(0, totalParas - 1)).roundToInt() + 1)
        )
        onPageStateChanged?.invoke(currentPage, totalPages, estPara, userInitiated)
    }

    fun makeInjectionJS(
        style: StyleSnapshot,
        initialRatio: Double,
        startAtLast: Boolean,
    ): String {
        val w = viewportWidthCssPx()
        val h = viewportHeightCssPx()
        val escapedFont = style.fontFamily.rawValue.replace("\\", "\\\\").replace("\"", "\\\"")
        return """
        (function() {
            const head = document.head || document.getElementsByTagName('head')[0] || document.documentElement;

            let meta = document.querySelector('meta[name="viewport"]');
            if (!meta) {
                meta = document.createElement('meta');
                meta.setAttribute('name', 'viewport');
                head.appendChild(meta);
            }
            meta.setAttribute('content', 'width=device-width, initial-scale=1.0, minimum-scale=1.0, maximum-scale=1.0, user-scalable=no');

            const oldStyle = document.getElementById('__folio_style');
            if (oldStyle) oldStyle.remove();

            const style = document.createElement('style');
            style.id = '__folio_style';
            style.textContent = `
                html, body {
                    margin: 0 !important;
                    padding: 0 !important;
                    width: ${w}px !important;
                    height: ${h}px !important;
                    overflow: hidden !important;
                    background-color: ${style.theme.cssBackgroundHex} !important;
                    color: ${style.theme.cssTextHex} !important;
                    -webkit-text-size-adjust: 100% !important;
                    user-select: none;
                    -webkit-user-select: none;
                }
                #__folio_stage {
                    position: relative;
                    width: ${w}px;
                    height: ${h}px;
                    overflow: hidden;
                }
                #__folio_content {
                    position: absolute;
                    top: 20px;
                    left: ${style.marginPx}px;
                    box-sizing: border-box;
                    column-fill: auto;
                    -webkit-column-fill: auto;
                    font-family: ${style.fontFamily.rawValue} !important;
                    font-size: ${style.fontSize}px !important;
                    line-height: 1.58 !important;
                    color: ${style.theme.cssTextHex} !important;
                    -webkit-hyphens: auto;
                    hyphens: auto;
                    word-wrap: break-word;
                    will-change: transform;
                }
                #__folio_content p, #__folio_content li, #__folio_content blockquote {
                    color: inherit !important;
                    font-family: inherit !important;
                    font-size: 1em !important;
                    line-height: inherit !important;
                    orphans: 2;
                    widows: 2;
                }
                #__folio_content p {
                    margin-top: 0.4em;
                    margin-bottom: 0.65em;
                }
                #__folio_content img, #__folio_content svg, #__folio_content figure {
                    max-width: 100% !important;
                    max-height: ${max(100, h - 80)}px !important;
                    height: auto !important;
                    object-fit: contain;
                    break-inside: avoid !important;
                    -webkit-column-break-inside: avoid !important;
                    display: block;
                    margin: 0.8em auto;
                }
                #__folio_content h1, #__folio_content h2, #__folio_content h3 {
                    break-after: avoid !important;
                    -webkit-column-break-after: avoid !important;
                    color: inherit !important;
                    font-family: inherit !important;
                    line-height: 1.3 !important;
                }
                #__folio_content pre, #__folio_content table {
                    max-width: 100% !important;
                    overflow: hidden !important;
                }
                #__folio_content a { color: #C84B31 !important; }
            `;
            head.appendChild(style);

            window.__folioState = {
                marginPx: ${style.marginPx},
                viewW: $w,
                viewH: $h,
                total: 1,
                page: 0
            };

            if (!document.getElementById('__folio_stage')) {
                const stage = document.createElement('div');
                stage.id = '__folio_stage';
                const content = document.createElement('div');
                content.id = '__folio_content';
                while (document.body.firstChild) {
                    content.appendChild(document.body.firstChild);
                }
                stage.appendChild(content);
                document.body.appendChild(stage);
            }

            window.__folioGoToPage = function(idx, smooth) {
                const c = document.getElementById('__folio_content');
                if (!c) return;
                const W = window.__folioState.viewW;
                const clamped = Math.max(0, Math.min(window.__folioState.total - 1, idx));
                window.__folioState.page = clamped;
                c.style.transition = smooth ? 'transform 160ms ease-out' : 'none';
                c.style.transform = 'translate3d(' + (-clamped * W) + 'px, 0, 0)';
            };

            function layout(targetRatio, goToLast) {
                const stage = document.getElementById('__folio_stage');
                const content = document.getElementById('__folio_content');
                if (!stage || !content) return;

                const W = window.__folioState.viewW;
                const H = window.__folioState.viewH;
                const M = window.__folioState.marginPx;
                const colWidth = Math.max(100, W - 2 * M);
                const gap = 2 * M;

                document.documentElement.style.setProperty('width', W + 'px', 'important');
                document.documentElement.style.setProperty('height', H + 'px', 'important');
                document.body.style.setProperty('width', W + 'px', 'important');
                document.body.style.setProperty('height', H + 'px', 'important');
                stage.style.width = W + 'px';
                stage.style.height = H + 'px';

                content.style.transition = 'none';
                content.style.transform = 'translate3d(0, 0, 0)';
                content.style.left = M + 'px';
                content.style.width = colWidth + 'px';
                content.style.height = Math.max(100, H - 44) + 'px';
                content.style.columnWidth = colWidth + 'px';
                content.style.webkitColumnWidth = colWidth + 'px';
                content.style.columnGap = gap + 'px';
                content.style.webkitColumnGap = gap + 'px';

                const sw = content.scrollWidth;
                let total = 1;
                if (sw > colWidth + 2 && W > 0) {
                    total = Math.max(1, Math.round((sw + gap) / W));
                }
                window.__folioState.total = total;

                const paras = Math.max(1, document.querySelectorAll('#__folio_content p, #__folio_content h2, #__folio_content li').length);
                let targetPage = 0;
                if (goToLast) {
                    targetPage = total - 1;
                } else if (typeof targetRatio === 'number') {
                    targetPage = total > 1 ? Math.min(total - 1, Math.max(0, Math.round(targetRatio * (total - 1)))) : 0;
                }
                window.__folioGoToPage(targetPage, false);

                requestAnimationFrame(() => {
                    if (window.FolioBridge) {
                        window.FolioBridge.postMessage(JSON.stringify({
                            event: 'layoutComplete',
                            total: total,
                            page: targetPage,
                            paras: paras
                        }));
                    }
                });
            }

            window.__folioApplyStyle = function(opts) {
                document.documentElement.style.setProperty('background-color', opts.bg, 'important');
                document.body.style.setProperty('background-color', opts.bg, 'important');
                document.body.style.setProperty('color', opts.fg, 'important');
                if (typeof opts.marginPx === 'number') window.__folioState.marginPx = opts.marginPx;
                if (typeof opts.viewW === 'number' && opts.viewW > 0) window.__folioState.viewW = opts.viewW;
                if (typeof opts.viewH === 'number' && opts.viewH > 0) window.__folioState.viewH = opts.viewH;
                const c = document.getElementById('__folio_content');
                if (c) {
                    c.style.setProperty('font-family', opts.fontFamily, 'important');
                    c.style.setProperty('font-size', opts.fontSize + 'px', 'important');
                    c.style.setProperty('color', opts.fg, 'important');
                }
                setTimeout(() => layout(opts.preserveRatio ?? 0, false), 30);
            };

            setTimeout(() => {
                layout($initialRatio, ${if (startAtLast) "true" else "false"});
            }, 40);
        })();
        """.trimIndent()
    }
}

@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
fun PaginatedReaderWebView(
    chapterFile: File,
    initialScrollRatio: Double,
    startAtLastPage: Boolean,
    theme: ReaderTheme,
    fontFamily: ReaderFontFamily,
    fontSize: Double,
    margin: ReaderMargin,
    instantPageTurn: Boolean,
    command: PaginatedReaderCommand,
    modifier: Modifier = Modifier,
    onPageStateChanged: (pageIndex: Int, totalPages: Int, estimatedPara: Int, userInitiated: Boolean) -> Unit,
    onRequestNextChapter: () -> Unit,
    onRequestPrevChapter: () -> Unit,
    onToggleChrome: () -> Unit,
) {
    val controller = remember { ReaderController() }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    val latestOnPageState by rememberUpdatedState(onPageStateChanged)
    val latestOnNextChapter by rememberUpdatedState(onRequestNextChapter)
    val latestOnPrevChapter by rememberUpdatedState(onRequestPrevChapter)
    val latestOnToggleChrome by rememberUpdatedState(onToggleChrome)
    val latestTheme by rememberUpdatedState(theme)
    val latestFontFamily by rememberUpdatedState(fontFamily)
    val latestFontSize by rememberUpdatedState(fontSize)
    val latestMargin by rememberUpdatedState(margin)
    val latestInitialRatio by rememberUpdatedState(initialScrollRatio)
    val latestStartAtLast by rememberUpdatedState(startAtLastPage)

    controller.onPageStateChanged = { p, t, para, u -> latestOnPageState(p, t, para, u) }
    controller.onRequestNextChapter = { latestOnNextChapter() }
    controller.onRequestPrevChapter = { latestOnPrevChapter() }
    controller.onToggleChrome = { latestOnToggleChrome() }
    controller.instantPageTurn = instantPageTurn || theme == ReaderTheme.EINK

    val currentStyle = StyleSnapshot(
        theme = theme,
        fontFamily = fontFamily,
        fontSize = fontSize.roundToInt(),
        marginPx = margin.horizontalPx,
    )

    LaunchedEffect(command.id) {
        if (controller.lastCommandID != command.id) {
            controller.lastCommandID = command.id
            when (val action = command.action) {
                PaginatedReaderAction.NextPage -> controller.stepPage(1)
                PaginatedReaderAction.PrevPage -> controller.stepPage(-1)
                is PaginatedReaderAction.GoToPage -> controller.goToPage(action.page, userInitiated = true)
                is PaginatedReaderAction.GoToRatio -> {
                    val target = if (controller.totalPages > 1) {
                        (max(0.0, min(1.0, action.ratio)) * (controller.totalPages - 1)).roundToInt()
                    } else 0
                    controller.goToPage(target, userInitiated = false)
                }
                PaginatedReaderAction.None -> Unit
            }
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { context ->
            val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
            var downX = 0f
            var downY = 0f
            var downTime = 0L

            WebView(context).apply {
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                isHorizontalScrollBarEnabled = false
                isVerticalScrollBarEnabled = false
                overScrollMode = WebView.OVER_SCROLL_NEVER

                settings.apply {
                    javaScriptEnabled = true
                    allowFileAccess = true
                    allowContentAccess = true
                    @Suppress("DEPRECATION")
                    allowFileAccessFromFileURLs = true
                    @Suppress("DEPRECATION")
                    allowUniversalAccessFromFileURLs = false
                    domStorageEnabled = true
                    builtInZoomControls = false
                    displayZoomControls = false
                    setSupportZoom(false)
                    loadWithOverviewMode = false
                    useWideViewPort = false
                    cacheMode = WebSettings.LOAD_NO_CACHE
                    textZoom = 100
                }

                addJavascriptInterface(object {
                    @JavascriptInterface
                    fun postMessage(rawJson: String) {
                        mainHandler.post {
                            val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return@post
                            if (obj.optString("event") == "layoutComplete") {
                                val total = max(1, obj.optInt("total", 1))
                                val page = max(0, min(total - 1, obj.optInt("page", 0)))
                                val paras = max(1, obj.optInt("paras", 1))
                                controller.totalPages = total
                                controller.totalParas = paras
                                controller.currentPage = page
                                controller.isChapterReady = true
                                controller.reportPageState(userInitiated = false)
                            }
                        }
                    }
                }, "FolioBridge")

                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String?) {
                        super.onPageFinished(view, url)
                        val snap = StyleSnapshot(
                            theme = latestTheme,
                            fontFamily = latestFontFamily,
                            fontSize = latestFontSize.roundToInt(),
                            marginPx = latestMargin.horizontalPx,
                        )
                        controller.lastAppliedStyle = snap
                        val js = controller.makeInjectionJS(
                            style = snap,
                            initialRatio = latestInitialRatio,
                            startAtLast = latestStartAtLast,
                        )
                        view.post {
                            view.evaluateJavascript(js, null)
                        }
                    }
                }

                setOnTouchListener { v, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            downX = event.x
                            downY = event.y
                            downTime = event.eventTime
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            val dx = event.x - downX
                            val dy = event.y - downY
                            val dt = event.eventTime - downTime
                            val swipeThreshold = max(touchSlop * 2f, v.width * 0.08f)

                            if (abs(dx) > swipeThreshold && abs(dx) > abs(dy) * 1.2f) {
                                if (dx < 0) controller.stepPage(1) else controller.stepPage(-1)
                            } else if (abs(dx) <= touchSlop * 2f && abs(dy) <= touchSlop * 2f && dt < 500) {
                                val frac = event.x / max(1f, v.width.toFloat())
                                when {
                                    frac < 0.25f -> controller.stepPage(-1)
                                    frac > 0.75f -> controller.stepPage(1)
                                    else -> controller.onToggleChrome?.invoke()
                                }
                            }
                            true
                        }
                        else -> true
                    }
                }

                controller.webView = this
                controller.loadedChapterPath = chapterFile.absolutePath
                controller.lastAppliedStyle = currentStyle
                controller.isChapterReady = false
                loadUrl(android.net.Uri.fromFile(chapterFile).toString())
            }
        },
        update = { webView ->
            controller.webView = webView
            val path = chapterFile.absolutePath
            if (controller.loadedChapterPath != path) {
                controller.loadedChapterPath = path
                controller.currentPage = 0
                controller.totalPages = 1
                controller.isChapterReady = false
                controller.lastAppliedStyle = currentStyle
                webView.loadUrl(android.net.Uri.fromFile(chapterFile).toString())
            } else if (controller.lastAppliedStyle != currentStyle && controller.isChapterReady) {
                controller.lastAppliedStyle = currentStyle
                controller.applyStyle(currentStyle, preserveRatio = controller.currentRatio)
            }
        },
    )
}
