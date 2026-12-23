package io.folio.reader.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowCircleDown
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.folio.reader.models.Book
import io.folio.reader.models.FolioAccent
import io.folio.reader.services.CoverImageCache
import io.folio.reader.services.FolioAPIClient
import io.folio.reader.services.OfflineLibraryStore
import io.folio.reader.services.ServerDiscoveryService
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookDetailSheet(
    book: Book,
    discovery: ServerDiscoveryService,
    store: OfflineLibraryStore,
    coverCache: CoverImageCache,
    onDismiss: () -> Unit,
    onOpenReader: (Book) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val downloadedIDs by store.downloadedBookIDs.collectAsState()
    val activeBaseURL by discovery.activeBaseURL.collectAsState()
    val isDownloaded = downloadedIDs.contains(book.id)

    var isDownloading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val scope = rememberCoroutineScope()
    val api = remember { FolioAPIClient() }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFFFAF8F3),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                modifier = Modifier.fillMaxWidth(),
            ) {
                CachedCoverImage(
                    book = book,
                    coverURL = api.coverURL(activeBaseURL, book),
                    coverCache = coverCache,
                    modifier = Modifier
                        .width(110.dp)
                        .height(165.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .border(0.5.dp, Color(0xFFD0C9BC), RoundedCornerShape(8.dp)),
                ) {
                    CoverPlaceholder(book = book)
                }

                Spacer(modifier = Modifier.width(16.dp))

                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    if (!book.series.isNullOrBlank()) {
                        Text(
                            text = book.series.uppercase(),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = FolioAccent,
                        )
                    }
                    Text(
                        text = book.title,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF1B1A18),
                    )
                    Text(
                        text = book.displayAuthors,
                        fontSize = 14.sp,
                        color = Color(0xFF5A544C),
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = buildString {
                            append(book.formattedFileSize)
                            if (book.chapterCount > 0) append(" • ${book.chapterCount} ch")
                        },
                        fontSize = 12.sp,
                        color = Color(0xFF6E675E),
                    )

                    if (book.progressPercentage > 0.0) {
                        Spacer(modifier = Modifier.height(4.dp))
                        LinearProgressIndicator(
                            progress = { book.progressPercentage.toFloat().coerceIn(0f, 1f) },
                            color = FolioAccent,
                            trackColor = Color(0xFFD8D2C5),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp)),
                        )
                        Text(
                            text = "${(book.progressPercentage * 100).roundToInt()}% completed",
                            fontSize = 11.sp,
                            color = Color(0xFF6E675E),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            Button(
                onClick = { onOpenReader(book) },
                colors = ButtonDefaults.buttonColors(containerColor = FolioAccent),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                Icon(Icons.Filled.MenuBook, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (book.progressPercentage > 0.0) "Continue Reading" else "Read Now",
                    fontWeight = FontWeight.SemiBold,
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            if (isDownloaded) {
                OutlinedButton(
                    onClick = { store.removeDownload(book.id) },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                ) {
                    Icon(
                        Icons.Filled.Delete,
                        contentDescription = null,
                        tint = Color(0xFFB71C1C),
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Remove Offline Copy", color = Color(0xFFB71C1C))
                }
            } else {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            isDownloading = true
                            errorMessage = null
                            try {
                                store.downloadForOffline(book, activeBaseURL)
                            } catch (e: Exception) {
                                errorMessage = e.localizedMessage ?: "Download failed"
                            } finally {
                                isDownloading = false
                            }
                        }
                    },
                    enabled = !isDownloading && activeBaseURL != null,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                ) {
                    if (isDownloading) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                    } else {
                        Icon(Icons.Filled.ArrowCircleDown, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Download for Offline Reading")
                    }
                }
            }

            if (!errorMessage.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = errorMessage.orEmpty(),
                    fontSize = 12.sp,
                    color = Color(0xFFB71C1C),
                )
            }

            val cleanSynopsis = book.description
                ?.replace(Regex("<[^>]+>"), "")
                ?.trim()
                .orEmpty()
            if (cleanSynopsis.isNotEmpty()) {
                Spacer(modifier = Modifier.height(20.dp))
                Text(
                    text = "Synopsis",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF1B1A18),
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = cleanSynopsis,
                    fontSize = 14.sp,
                    color = Color(0xFF4A443D),
                    lineHeight = 20.sp,
                )
            }
        }
    }
}
