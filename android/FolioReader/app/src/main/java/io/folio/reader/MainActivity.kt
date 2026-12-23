package io.folio.reader

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.lifecycleScope
import io.folio.reader.models.Book
import io.folio.reader.models.FolioAccent
import io.folio.reader.services.CoverImageCache
import io.folio.reader.services.OfflineLibraryStore
import io.folio.reader.services.ServerDiscoveryService
import io.folio.reader.ui.BookDetailSheet
import io.folio.reader.ui.LibraryScreen
import io.folio.reader.ui.ReaderScreen
import io.folio.reader.ui.SettingsScreen
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var discovery: ServerDiscoveryService
    private lateinit var store: OfflineLibraryStore
    private lateinit var coverCache: CoverImageCache

    private val pageTurnEvents = MutableSharedFlow<Int>(extraBufferCapacity = 8)
    private var isReaderActive = false
    private var volumePagingEnabled = true
    private var instantEInkEnabled = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences(ServerDiscoveryService.PREFS_NAME, Context.MODE_PRIVATE)
        volumePagingEnabled = prefs.getBoolean(KEY_VOLUME_PAGING, true)
        instantEInkEnabled = prefs.getBoolean(KEY_INSTANT_EINK, true)

        discovery = ServerDiscoveryService(applicationContext)
        store = OfflineLibraryStore(applicationContext)
        coverCache = CoverImageCache(applicationContext)

        handleIncomingIntent(intent)

        setContent {
            val colors = lightColorScheme(
                primary = FolioAccent,
                background = Color(0xFFFAF8F3),
                surface = Color(0xFFFAF8F3),
                onBackground = Color(0xFF1B1A18),
                onSurface = Color(0xFF1B1A18),
            )

            MaterialTheme(colorScheme = colors) {
                var selectedBook by remember { mutableStateOf<Book?>(null) }
                var activeReaderBook by remember { mutableStateOf<Book?>(null) }
                var showSettings by remember { mutableStateOf(false) }
                var volPaging by remember { mutableStateOf(volumePagingEnabled) }
                var instantEInk by remember { mutableStateOf(instantEInkEnabled) }

                LaunchedEffect(activeReaderBook) {
                    isReaderActive = activeReaderBook != null
                }

                LaunchedEffect(Unit) {
                    discovery.discoverAutomatically()
                    store.refreshLibrary(discovery.activeBaseURL.value)
                }

                val readerTarget = activeReaderBook
                when {
                    readerTarget != null -> {
                        BackHandler { activeReaderBook = null }
                        ReaderScreen(
                            book = readerTarget,
                            discovery = discovery,
                            store = store,
                            instantEInkEnabled = instantEInk,
                            pageTurnEvents = pageTurnEvents,
                            onDismiss = { activeReaderBook = null },
                        )
                    }
                    showSettings -> {
                        BackHandler { showSettings = false }
                        SettingsScreen(
                            discovery = discovery,
                            store = store,
                            volumePagingEnabled = volPaging,
                            instantEInkEnabled = instantEInk,
                            onVolumePagingChange = {
                                volPaging = it
                                volumePagingEnabled = it
                                prefs.edit().putBoolean(KEY_VOLUME_PAGING, it).apply()
                            },
                            onInstantEInkChange = {
                                instantEInk = it
                                instantEInkEnabled = it
                                prefs.edit().putBoolean(KEY_INSTANT_EINK, it).apply()
                            },
                            onDismiss = { showSettings = false },
                        )
                    }
                    else -> {
                        LibraryScreen(
                            discovery = discovery,
                            store = store,
                            coverCache = coverCache,
                            onSelectBook = { selectedBook = it },
                            onOpenSettings = { showSettings = true },
                        )
                        selectedBook?.let { book ->
                            BookDetailSheet(
                                book = book,
                                discovery = discovery,
                                store = store,
                                coverCache = coverCache,
                                onDismiss = { selectedBook = null },
                                onOpenReader = { target ->
                                    selectedBook = null
                                    activeReaderBook = target
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isReaderActive && volumePagingEnabled) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_VOLUME_DOWN -> {
                        pageTurnEvents.tryEmit(1)
                        return true
                    }
                    KeyEvent.KEYCODE_VOLUME_UP -> {
                        pageTurnEvents.tryEmit(-1)
                        return true
                    }
                }
            } else if (event.action == KeyEvent.ACTION_UP) {
                if (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
                    event.keyCode == KeyEvent.KEYCODE_VOLUME_UP
                ) {
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme?.lowercase() == "folio") {
            lifecycleScope.launch {
                discovery.handleDeepLink(data)
                store.refreshLibrary(discovery.activeBaseURL.value)
            }
        }
    }

    override fun onDestroy() {
        discovery.stop()
        store.stop()
        super.onDestroy()
    }

    companion object {
        private const val KEY_VOLUME_PAGING = "folio.reader.volumePaging"
        private const val KEY_INSTANT_EINK = "folio.reader.instantEInk"
    }
}
