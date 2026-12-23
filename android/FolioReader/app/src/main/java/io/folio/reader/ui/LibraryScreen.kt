package io.folio.reader.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowCircleDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.folio.reader.models.Book
import io.folio.reader.models.FolioAccent
import io.folio.reader.services.ConnectionState
import io.folio.reader.services.CoverImageCache
import io.folio.reader.services.FolioAPIClient
import io.folio.reader.services.OfflineLibraryStore
import io.folio.reader.services.ServerDiscoveryService
import kotlinx.coroutines.launch

enum class LibraryFilter(val label: String) {
    ALL("All"),
    OFFLINE("Downloaded"),
    READING("Reading"),
    UNREAD("Unread"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    discovery: ServerDiscoveryService,
    store: OfflineLibraryStore,
    coverCache: CoverImageCache,
    onSelectBook: (Book) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val books by store.books.collectAsState()
    val downloadedIDs by store.downloadedBookIDs.collectAsState()
    val activeDownloadIDs by store.activeDownloadIDs.collectAsState()
    val pendingOutbox by store.pendingSyncOutbox.collectAsState()
    val isRefreshing by store.isRefreshing.collectAsState()
    val connectionState by discovery.connectionState.collectAsState()
    val activeBaseURL by discovery.activeBaseURL.collectAsState()

    var searchQuery by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf(LibraryFilter.ALL) }
    val scope = rememberCoroutineScope()
    val api = remember { FolioAPIClient() }

    val filteredBooks = remember(books, downloadedIDs, searchQuery, selectedFilter) {
        books.filter { book ->
            val q = searchQuery.trim()
            val matchesSearch = q.isEmpty() ||
                book.title.contains(q, ignoreCase = true) ||
                book.authors.contains(q, ignoreCase = true) ||
                (book.series?.contains(q, ignoreCase = true) == true)

            if (!matchesSearch) return@filter false

            when (selectedFilter) {
                LibraryFilter.ALL -> true
                LibraryFilter.OFFLINE -> downloadedIDs.contains(book.id)
                LibraryFilter.READING -> book.readingStatus == "reading"
                LibraryFilter.UNREAD -> book.readingStatus == "unread" || book.readingStatus.isEmpty()
            }
        }
    }

    Scaffold(
        containerColor = Color(0xFFFAF8F3),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Folio",
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF1B1A18),
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFFFAF8F3),
                    scrolledContainerColor = Color(0xFFF3EFE6),
                ),
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            imageVector = Icons.Filled.Settings,
                            contentDescription = "Settings",
                            tint = Color(0xFF1B1A18),
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = {
                scope.launch {
                    if (activeBaseURL == null) {
                        discovery.discoverAutomatically()
                    }
                    store.refreshLibrary(discovery.activeBaseURL.value)
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 148.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    ConnectionBanner(
                        state = connectionState,
                        pendingCount = pendingOutbox.size,
                        onRetry = {
                            scope.launch {
                                discovery.discoverAutomatically()
                                store.refreshLibrary(discovery.activeBaseURL.value)
                            }
                        },
                    )
                }

                item(span = { GridItemSpan(maxLineSpan) }) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Title, author, or series") },
                        singleLine = true,
                        leadingIcon = {
                            Icon(Icons.Filled.Search, contentDescription = null)
                        },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Filled.Close, contentDescription = "Clear search")
                                }
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = FolioAccent,
                            unfocusedBorderColor = Color(0xFFD8D2C5),
                            focusedContainerColor = Color.White,
                            unfocusedContainerColor = Color.White,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                item(span = { GridItemSpan(maxLineSpan) }) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        LibraryFilter.entries.forEach { filter ->
                            val selected = selectedFilter == filter
                            FilterChip(
                                selected = selected,
                                onClick = { selectedFilter = filter },
                                label = {
                                    Text(
                                        text = filter.label,
                                        maxLines = 1,
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = Color(0xFF1B1A18),
                                    selectedLabelColor = Color.White,
                                ),
                            )
                        }
                    }
                }

                if (filteredBooks.isEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 64.dp, horizontal = 24.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.MenuBook,
                                contentDescription = null,
                                tint = Color(0xFF8C857B),
                                modifier = Modifier.size(48.dp),
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = if (books.isEmpty()) "No Books Yet" else "No Matching Books",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF1B1A18),
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = if (books.isEmpty()) {
                                    "Connect to your Folio server on Tailscale or pull down to refresh."
                                } else {
                                    "Try clearing your search or switching filters."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF6E675E),
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                } else {
                    items(filteredBooks, key = { it.id }) { book ->
                        BookGridCard(
                            book = book,
                            coverURL = api.coverURL(activeBaseURL, book),
                            coverCache = coverCache,
                            isDownloaded = downloadedIDs.contains(book.id),
                            isDownloading = activeDownloadIDs.contains(book.id),
                            onClick = { onSelectBook(book) },
                        )
                    }
                }

                item(span = { GridItemSpan(maxLineSpan) }) {
                    Spacer(modifier = Modifier.height(16.dp))
                }
            }
        }
    }
}

@Composable
private fun ConnectionBanner(
    state: ConnectionState,
    pendingCount: Int,
    onRetry: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Color(0xFFF0ECE2),
        modifier = Modifier
            .fillMaxWidth()
            .border(0.5.dp, Color(0xFFDCD6C9), RoundedCornerShape(12.dp)),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            when (state) {
                ConnectionState.Idle, ConnectionState.Discovering -> {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = FolioAccent,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Searching Tailnet (folio) & local Wi-Fi...",
                        fontSize = 12.sp,
                        color = Color(0xFF5A544C),
                    )
                }
                is ConnectionState.Connected -> {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .background(Color(0xFF2E7D32), CircleShape)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Connected via ${state.via}",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color(0xFF1B1A18),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (pendingCount > 0) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "$pendingCount syncing",
                            fontSize = 11.sp,
                            color = Color(0xFFE65100),
                            modifier = Modifier
                                .background(Color(0x22E65100), RoundedCornerShape(50))
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
                is ConnectionState.Unavailable -> {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .background(Color(0xFFEF6C00), CircleShape)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = state.message,
                        fontSize = 12.sp,
                        color = Color(0xFF5A544C),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onRetry) {
                        Text(
                            text = "Retry",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = FolioAccent,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun CachedCoverImage(
    book: Book,
    coverURL: String?,
    coverCache: CoverImageCache,
    modifier: Modifier = Modifier,
    placeholder: @Composable () -> Unit,
) {
    var bitmap by remember(book.id, coverURL) {
        mutableStateOf<Bitmap?>(coverCache.cachedBitmap(book.id))
    }

    LaunchedEffect(book.id, coverURL, book.hasCover) {
        if (!book.hasCover) return@LaunchedEffect
        val hit = coverCache.cachedBitmap(book.id)
        if (hit != null) {
            bitmap = hit
            return@LaunchedEffect
        }
        bitmap = coverCache.loadCover(book, coverURL)
    }

    Box(modifier = modifier) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = book.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            placeholder()
        }
    }
}

@Composable
private fun BookGridCard(
    book: Book,
    coverURL: String?,
    coverCache: CoverImageCache,
    isDownloaded: Boolean,
    isDownloading: Boolean,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.67f)
                .clip(RoundedCornerShape(8.dp))
                .border(0.5.dp, Color(0xFFD0C9BC), RoundedCornerShape(8.dp)),
        ) {
            CachedCoverImage(
                book = book,
                coverURL = coverURL,
                coverCache = coverCache,
                modifier = Modifier.fillMaxSize(),
            ) {
                CoverPlaceholder(book = book)
            }

            if (isDownloading) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .background(Color(0xCCFFFFFF), CircleShape)
                        .padding(5.dp),
                ) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = FolioAccent,
                        modifier = Modifier.size(16.dp),
                    )
                }
            } else if (isDownloaded) {
                Icon(
                    imageVector = Icons.Filled.ArrowCircleDown,
                    contentDescription = "Downloaded",
                    tint = FolioAccent,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .background(Color.White, CircleShape)
                        .size(22.dp),
                )
            }

            val pct = book.progressPercentage
            if (pct > 0.0) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(4.dp)
                        .background(Color(0x66000000)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(pct.toFloat().coerceIn(0f, 1f))
                            .height(4.dp)
                            .background(FolioAccent),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        if (!book.series.isNullOrBlank()) {
            Text(
                text = book.series.uppercase(),
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = FolioAccent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Text(
            text = book.title,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color(0xFF1B1A18),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            lineHeight = 18.sp,
        )

        Text(
            text = book.displayAuthors,
            fontSize = 12.sp,
            color = Color(0xFF6E675E),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun CoverPlaceholder(book: Book) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(0xFF2E2926), Color(0xFF473D35))
                )
            )
            .padding(12.dp),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = book.title,
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                textAlign = TextAlign.Center,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = book.displayAuthors,
                color = Color(0xCCFFFFFF),
                fontSize = 11.sp,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
