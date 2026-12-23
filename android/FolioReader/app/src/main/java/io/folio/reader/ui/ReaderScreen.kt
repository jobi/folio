package io.folio.reader.ui

import android.app.Activity
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.folio.reader.models.Book
import io.folio.reader.models.FolioAccent
import io.folio.reader.models.LocalEPUBBook
import io.folio.reader.models.ReaderFontFamily
import io.folio.reader.models.ReaderMargin
import io.folio.reader.models.ReaderTheme
import io.folio.reader.models.ReadingProgress
import io.folio.reader.reader.PaginatedReaderAction
import io.folio.reader.reader.PaginatedReaderCommand
import io.folio.reader.reader.PaginatedReaderWebView
import io.folio.reader.services.OfflineLibraryStore
import io.folio.reader.services.ServerDiscoveryService
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
    book: Book,
    discovery: ServerDiscoveryService,
    store: OfflineLibraryStore,
    instantEInkEnabled: Boolean,
    pageTurnEvents: SharedFlow<Int>,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences(ServerDiscoveryService.PREFS_NAME, Context.MODE_PRIVATE) }
    val activeBaseURL by discovery.activeBaseURL.collectAsState()

    var localBook by remember { mutableStateOf<LocalEPUBBook?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var chapterIndex by remember { mutableIntStateOf(0) }
    var pageIndex by remember { mutableIntStateOf(0) }
    var totalPages by remember { mutableIntStateOf(1) }
    var lastParaIndex by remember { mutableIntStateOf(1) }
    var initialChapterRatio by remember { mutableDoubleStateOf(0.0) }
    var startAtLastPage by remember { mutableStateOf(false) }
    var showChrome by remember { mutableStateOf(true) }
    var showTOC by remember { mutableStateOf(false) }
    var showTypography by remember { mutableStateOf(false) }
    var isSyncing by remember { mutableStateOf(false) }
    var syncToast by remember { mutableStateOf<String?>(null) }
    var remoteConflict by remember { mutableStateOf<ReadingProgress?>(null) }
    var command by remember { mutableStateOf(PaginatedReaderCommand()) }

    var theme by remember {
        mutableStateOf(ReaderTheme.fromRaw(prefs.getString("folio.reader.theme", ReaderTheme.EINK.rawValue)))
    }
    var fontFamily by remember {
        mutableStateOf(ReaderFontFamily.fromRaw(prefs.getString("folio.reader.fontFamily", ReaderFontFamily.BOOK_SERIF.rawValue)))
    }
    var fontSize by remember {
        mutableDoubleStateOf(prefs.getFloat("folio.reader.fontSize", 21f).toDouble())
    }
    var margin by remember {
        mutableStateOf(ReaderMargin.fromRaw(prefs.getString("folio.reader.margin", ReaderMargin.STANDARD.rawValue)))
    }

    fun showToast(message: String) {
        syncToast = message
        scope.launch {
            delay(2200)
            if (syncToast == message) syncToast = null
        }
    }

    fun currentOverallPercentage(): Double {
        val opened = localBook ?: return 0.0
        if (opened.chapters.isEmpty()) return 0.0
        val ch = opened.chapters[chapterIndex.coerceIn(0, opened.chapters.lastIndex)]
        val ratio = if (totalPages > 1) pageIndex.toDouble() / (totalPages - 1).toDouble() else 0.0
        return ch.startPct + ratio * (ch.endPct - ch.startPct)
    }

    fun resolvePosition(progress: ReadingProgress, opened: LocalEPUBBook): Pair<Int, Double> {
        if (opened.chapters.isEmpty()) return 0 to 0.0
        val pct = progress.percentage.coerceIn(0.0, 1.0)

        var targetSpine: Int? = null
        progress.position?.let { pos ->
            val candidate = pos.spine
            if (candidate in opened.chapters.indices) {
                val ch = opened.chapters[candidate]
                if (pct >= ch.startPct - 0.02 && pct <= ch.endPct + 0.02) {
                    targetSpine = candidate
                }
            }
        }
        if (targetSpine == null) {
            targetSpine = opened.chapters.indexOfFirst { pct in it.startPct..it.endPct }
                .takeIf { it >= 0 }
                ?: if (pct >= 0.99) opened.chapters.lastIndex else 0
        }
        val spine = targetSpine ?: 0
        val ch = opened.chapters[spine]
        val ratio = if (ch.endPct > ch.startPct) {
            ((pct - ch.startPct) / (ch.endPct - ch.startPct)).coerceIn(0.0, 1.0)
        } else 0.0
        return spine to ratio
    }

    fun jumpTo(progress: ReadingProgress) {
        val opened = localBook ?: return
        val (targetSpine, targetRatio) = resolvePosition(progress, opened)
        startAtLastPage = false
        if (targetSpine == chapterIndex) {
            command = PaginatedReaderCommand(action = PaginatedReaderAction.GoToRatio(targetRatio))
        } else {
            initialChapterRatio = targetRatio
            chapterIndex = targetSpine
        }
        showToast("Jumped to ${(progress.percentage * 100).roundToInt()}%")
    }

    suspend fun pushCurrentPosition(force: Boolean) {
        val pct = currentOverallPercentage()
        store.recordProgress(
            book = book,
            percentage = pct,
            spineIndex = chapterIndex,
            pageIndex = pageIndex,
            totalPages = totalPages,
            paraIndex = lastParaIndex,
            baseURL = discovery.activeBaseURL.value,
            force = force,
        )
        showToast("Synced ${(pct * 100).roundToInt()}%")
    }

    suspend fun syncProgress(userTriggered: Boolean) {
        if (discovery.activeBaseURL.value.isNullOrBlank()) {
            if (userTriggered) showToast("Offline — will sync when connected")
            return
        }
        isSyncing = true
        try {
            val latest = store.syncLatestProgress(book, discovery.activeBaseURL.value)
            val currentPct = currentOverallPercentage()
            if (latest != null && latest.percentage > currentPct + 0.005) {
                remoteConflict = latest
            } else if (userTriggered) {
                pushCurrentPosition(force = false)
            }
        } finally {
            isSyncing = false
        }
    }

    // Listen to hardware volume button page turn events (BOOX Palma!)
    LaunchedEffect(pageTurnEvents) {
        pageTurnEvents.collect { delta ->
            if (localBook != null) {
                command = PaginatedReaderCommand(
                    action = if (delta > 0) PaginatedReaderAction.NextPage else PaginatedReaderAction.PrevPage
                )
            }
        }
    }

    // Toggle system status bar visibility for distraction-free reading
    LaunchedEffect(showChrome, theme) {
        val window = (view.context as? Activity)?.window ?: return@LaunchedEffect
        val controller = WindowCompat.getInsetsController(window, view)
        controller.isAppearanceLightStatusBars = !theme.isDark
        if (showChrome) {
            controller.show(WindowInsetsCompat.Type.statusBars())
        } else {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.statusBars())
        }
    }

    // Restore status bar on exit
    DisposableEffect(Unit) {
        onDispose {
            val window = (view.context as? Activity)?.window ?: return@onDispose
            val controller = WindowCompat.getInsetsController(window, view)
            controller.show(WindowInsetsCompat.Type.statusBars())
            controller.isAppearanceLightStatusBars = true
        }
    }

    // Open EPUB & pull latest progress on mount
    LaunchedEffect(book.id) {
        try {
            val opened = store.openLocalEPUB(book, discovery.activeBaseURL.value)
            val remoteProgress = store.syncLatestProgress(book, discovery.activeBaseURL.value)
            val lp = remoteProgress ?: book.latestProgress
            if (lp != null) {
                val (spine, ratio) = resolvePosition(lp, opened)
                chapterIndex = spine
                initialChapterRatio = ratio
            } else {
                chapterIndex = 0
                initialChapterRatio = 0.0
            }
            localBook = opened
        } catch (e: Exception) {
            loadError = e.localizedMessage ?: "Failed to open EPUB"
        }
    }

    // Sync when returning to foreground
    DisposableEffect(lifecycleOwner, localBook) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && localBook != null) {
                scope.launch { syncProgress(userTriggered = false) }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(theme.backgroundColor),
    ) {
        val opened = localBook
        if (opened != null) {
            val chapter = opened.chapters[chapterIndex.coerceIn(0, opened.chapters.lastIndex)]
            val overallPct = currentOverallPercentage()

            PaginatedReaderWebView(
                chapterFile = chapter.file,
                initialScrollRatio = initialChapterRatio,
                startAtLastPage = startAtLastPage,
                theme = theme,
                fontFamily = fontFamily,
                fontSize = fontSize,
                margin = margin,
                instantPageTurn = instantEInkEnabled,
                command = command,
                modifier = Modifier.fillMaxSize(),
                onPageStateChanged = { page, total, para, userInitiated ->
                    pageIndex = page
                    totalPages = total
                    lastParaIndex = para
                    startAtLastPage = false
                    initialChapterRatio = 0.0
                    if (userInitiated) {
                        val pct = currentOverallPercentage()
                        scope.launch {
                            store.recordProgress(
                                book = book,
                                percentage = pct,
                                spineIndex = chapterIndex,
                                pageIndex = page,
                                totalPages = total,
                                paraIndex = para,
                                baseURL = discovery.activeBaseURL.value,
                                force = false,
                            )
                        }
                    }
                },
                onRequestNextChapter = {
                    if (chapterIndex < opened.chapters.lastIndex) {
                        startAtLastPage = false
                        initialChapterRatio = 0.0
                        chapterIndex += 1
                    }
                },
                onRequestPrevChapter = {
                    if (chapterIndex > 0) {
                        startAtLastPage = true
                        initialChapterRatio = 1.0
                        chapterIndex -= 1
                    }
                },
                onToggleChrome = { showChrome = !showChrome },
            )

            // Top & Bottom Chrome
            val barBg = if (theme.isDark) Color(0xEE1E1E1C) else Color(0xEEFAF8F3)
            val barFg = theme.foregroundColor

            AnimatedVisibility(
                visible = showChrome,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
                Surface(
                    color = barBg,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .statusBarsPadding()
                                .padding(horizontal = 4.dp, vertical = 4.dp),
                        ) {
                            IconButton(onClick = onDismiss) {
                                Icon(Icons.Filled.Close, contentDescription = "Close", tint = barFg)
                            }
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(
                                    text = book.title,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = barFg,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = chapter.title,
                                    fontSize = 11.sp,
                                    color = barFg.copy(alpha = 0.65f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(
                                onClick = { scope.launch { syncProgress(userTriggered = true) } },
                                enabled = !isSyncing,
                            ) {
                                if (isSyncing) {
                                    CircularProgressIndicator(
                                        strokeWidth = 2.dp,
                                        color = barFg,
                                        modifier = Modifier.size(18.dp),
                                    )
                                } else {
                                    Icon(Icons.Filled.Sync, contentDescription = "Sync", tint = barFg)
                                }
                            }
                            IconButton(onClick = { showTOC = true }) {
                                Icon(
                                    Icons.AutoMirrored.Filled.FormatListBulleted,
                                    contentDescription = "Contents",
                                    tint = barFg,
                                )
                            }
                            TextButton(onClick = { showTypography = true }) {
                                Text(
                                    text = "Aa",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = barFg,
                                )
                            }
                        }
                        HorizontalDivider(color = barFg.copy(alpha = 0.12f))
                    }
                }
            }

            AnimatedVisibility(
                visible = showChrome,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                Surface(
                    color = barBg,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        LinearProgressIndicator(
                            progress = { overallPct.toFloat().coerceIn(0f, 1f) },
                            color = FolioAccent,
                            trackColor = barFg.copy(alpha = 0.18f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp)),
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "Page ${pageIndex + 1} of $totalPages",
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Medium,
                                color = barFg,
                            )
                            Text(
                                text = "Ch. ${chapterIndex + 1}/${opened.chapters.size} • ${(overallPct * 100).roundToInt()}%",
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                color = barFg.copy(alpha = 0.7f),
                            )
                        }
                    }
                }
            }

            // Toast notification pill
            AnimatedVisibility(
                visible = syncToast != null,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = if (showChrome) 78.dp else 28.dp),
            ) {
                Surface(
                    color = Color(0xDD1B1A18),
                    shape = RoundedCornerShape(50),
                ) {
                    Text(
                        text = syncToast.orEmpty(),
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
        } else if (!loadError.isNullOrBlank()) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
            ) {
                Icon(
                    Icons.Filled.Warning,
                    contentDescription = null,
                    tint = Color(0xFFEF6C00),
                    modifier = Modifier.size(40.dp),
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = loadError.orEmpty(),
                    color = theme.foregroundColor,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(16.dp))
                Button(
                    onClick = onDismiss,
                    colors = ButtonDefaults.buttonColors(containerColor = FolioAccent),
                ) {
                    Text("Close")
                }
            }
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.fillMaxSize(),
            ) {
                CircularProgressIndicator(color = FolioAccent)
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "Preparing offline EPUB...",
                    color = theme.foregroundColor.copy(alpha = 0.7f),
                    fontSize = 14.sp,
                )
            }
        }
    }

    // Sync Conflict Dialog
    remoteConflict?.let { remote ->
        val remotePct = (remote.percentage * 100).roundToInt()
        val currentPct = (currentOverallPercentage() * 100).roundToInt()
        val device = remote.device.ifBlank { "another device" }
        AlertDialog(
            onDismissRequest = { remoteConflict = null },
            title = { Text("Furthest Progress: $remotePct%") },
            text = {
                Text("Synced position on $device is further along than your current page ($currentPct%).")
            },
            confirmButton = {
                TextButton(onClick = {
                    jumpTo(remote)
                    remoteConflict = null
                }) {
                    Text("Jump to $remotePct%", color = FolioAccent, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        remoteConflict = null
                        scope.launch { pushCurrentPosition(force = true) }
                    }) {
                        Text("Override ($currentPct%)", color = Color(0xFFB71C1C))
                    }
                    TextButton(onClick = { remoteConflict = null }) {
                        Text("Stay")
                    }
                }
            },
        )
    }

    // Table of Contents Sheet
    if (showTOC && localBook != null) {
        val opened = localBook!!
        ModalBottomSheet(
            onDismissRequest = { showTOC = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Color(0xFFFAF8F3),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 24.dp),
            ) {
                Text(
                    text = "Contents",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF1B1A18),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                )
                HorizontalDivider(color = Color(0xFFE0DACD))
                LazyColumn(modifier = Modifier.fillMaxWidth()) {
                    items(opened.tocItems, key = { it.id }) { item ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    startAtLastPage = false
                                    initialChapterRatio = 0.0
                                    chapterIndex = item.spineIndex
                                    showTOC = false
                                }
                                .padding(horizontal = 20.dp, vertical = 14.dp),
                        ) {
                            Text(
                                text = item.title,
                                color = Color(0xFF1B1A18),
                                fontSize = 15.sp,
                                fontWeight = if (item.spineIndex == chapterIndex) FontWeight.SemiBold else FontWeight.Normal,
                                modifier = Modifier.weight(1f),
                            )
                            if (item.spineIndex == chapterIndex) {
                                Icon(
                                    Icons.Filled.Check,
                                    contentDescription = "Current chapter",
                                    tint = FolioAccent,
                                )
                            }
                        }
                        HorizontalDivider(color = Color(0xFFECE7DB))
                    }
                }
            }
        }
    }

    // Typography Sheet
    if (showTypography) {
        ModalBottomSheet(
            onDismissRequest = { showTypography = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Color(0xFFFAF8F3),
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 32.dp),
            ) {
                Text(
                    text = "Typography",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF1B1A18),
                )

                // Theme picker
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Surface Theme", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFF6E675E))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        ReaderTheme.entries.forEach { t ->
                            val selected = theme == t
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = t.backgroundColor,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(42.dp)
                                    .border(
                                        width = if (selected) 2.dp else 1.dp,
                                        color = if (selected) FolioAccent else Color(0xFFBDB6A8),
                                        shape = RoundedCornerShape(8.dp),
                                    )
                                    .clickable {
                                        theme = t
                                        prefs.edit().putString("folio.reader.theme", t.rawValue).apply()
                                    },
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = t.label,
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = t.foregroundColor,
                                    )
                                }
                            }
                        }
                    }
                }

                // Font family picker
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Typeface", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFF6E675E))
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        ReaderFontFamily.entries.forEach { f ->
                            val selected = fontFamily == f
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (selected) Color(0xFFEAE4D7) else Color.Transparent)
                                    .clickable {
                                        fontFamily = f
                                        prefs.edit().putString("folio.reader.fontFamily", f.rawValue).apply()
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                            ) {
                                Text(
                                    text = f.displayName,
                                    color = Color(0xFF1B1A18),
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    modifier = Modifier.weight(1f),
                                )
                                if (selected) {
                                    Icon(Icons.Filled.Check, contentDescription = null, tint = FolioAccent, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }

                // Font size slider
                Column {
                    Text(
                        text = "Font Size (${fontSize.roundToInt()} pt)",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF6E675E),
                    )
                    Slider(
                        value = fontSize.toFloat(),
                        onValueChange = { fontSize = it.roundToInt().toDouble() },
                        onValueChangeFinished = {
                            prefs.edit().putFloat("folio.reader.fontSize", fontSize.toFloat()).apply()
                        },
                        valueRange = 14f..32f,
                        steps = 17,
                        colors = SliderDefaults.colors(
                            thumbColor = FolioAccent,
                            activeTrackColor = FolioAccent,
                        ),
                    )
                }

                // Margins picker
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Margins", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFF6E675E))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        ReaderMargin.entries.forEach { m ->
                            val selected = margin == m
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (selected) Color(0xFF1B1A18) else Color.White,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp)
                                    .border(1.dp, if (selected) Color(0xFF1B1A18) else Color(0xFFD0C9BC), RoundedCornerShape(8.dp))
                                    .clickable {
                                        margin = m
                                        prefs.edit().putString("folio.reader.margin", m.rawValue).apply()
                                    },
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = m.label,
                                        fontSize = 13.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (selected) Color.White else Color(0xFF1B1A18),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
