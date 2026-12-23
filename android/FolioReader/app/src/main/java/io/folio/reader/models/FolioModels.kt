package io.folio.reader.models

import androidx.compose.ui.graphics.Color
import com.google.gson.annotations.SerializedName
import java.io.File
import java.util.UUID

// MARK: - Server Discovery & Identity

data class DiscoverResponse(
    val service: String = "",
    @SerializedName("app_name") val appName: String? = null,
    val version: String? = null,
    val name: String? = null,
    @SerializedName("base_url") val baseURL: String? = null,
    val authenticated: Boolean = false,
    @SerializedName("auth_mode") val authMode: String = "",
    @SerializedName("auth_source") val authSource: String = "",
    val user: String? = null,
    @SerializedName("display_name") val displayName: String? = null,
    @SerializedName("sync_username") val syncUsername: String? = null,
    val tailnet: String? = null,
    @SerializedName("node_name") val nodeName: String? = null,
    @SerializedName("mdns_enabled") val mdnsEnabled: Boolean? = null,
    @SerializedName("book_count") val bookCount: Int? = null,
    val capabilities: List<String>? = null,
    @SerializedName("server_time") val serverTime: Long? = null,
)

// MARK: - Library Models

data class BooksResponse(
    val books: List<Book> = emptyList(),
    val total: Int = 0,
    @SerializedName("server_time") val serverTime: Long? = null,
)

data class BookDetailResponse(
    val book: Book,
    val bookmarks: List<BookmarkItem>? = null,
)

data class Book(
    val id: Long,
    val uuid: String = "",
    val title: String = "",
    val subtitle: String? = null,
    val authors: String = "",
    @SerializedName("author_list") val authorList: List<String>? = null,
    val series: String? = null,
    @SerializedName("series_index") val seriesIndex: Double? = null,
    val tags: String? = null,
    @SerializedName("tag_list") val tagList: List<String>? = null,
    val description: String? = null,
    val publisher: String? = null,
    @SerializedName("published_date") val publishedDate: String? = null,
    val language: String? = null,
    val isbn: String? = null,
    @SerializedName("file_name") val fileName: String = "",
    @SerializedName("file_size") val fileSize: Long = 0,
    @SerializedName("has_cover") val hasCover: Boolean = false,
    @SerializedName("cover_url") val coverURL: String? = null,
    @SerializedName("ko_md5_partial") val koMD5Partial: String = "",
    @SerializedName("ko_md5_alt") val koMD5Alt: String? = null,
    @SerializedName("ko_md5_filename") val koMD5Filename: String? = null,
    @SerializedName("chapter_count") val chapterCount: Int = 0,
    @SerializedName("page_count") val pageCount: Int = 0,
    @SerializedName("reading_status") val readingStatus: String = "",
    @SerializedName("added_at") val addedAt: Long = 0,
    @SerializedName("updated_at") val updatedAt: Long = 0,
    @SerializedName("latest_progress") val latestProgress: ReadingProgress? = null,
) {
    val displayAuthors: String
        get() = authors.ifBlank { "Unknown Author" }

    val formattedFileSize: String
        get() = when {
            fileSize < 1024 -> "$fileSize B"
            fileSize < 1024 * 1024 -> "${(fileSize / 1024.0).let { "%.0f KB".format(it) }}"
            else -> "${(fileSize / (1024.0 * 1024.0)).let { "%.1f MB".format(it) }}"
        }

    val progressPercentage: Double
        get() = latestProgress?.percentage ?: 0.0
}

// MARK: - Progress & Sync Models

data class CompactPosition(
    val pctQ: Long,
    val spine: Int,
    val page: Int,
    val pages: Int,
    val para: Int? = null,
    val li: Int? = null,
    val anchor: String? = null,
    val xpath: String? = null,
)

data class SyncMetadata(
    val filename: String? = null,
    val title: String? = null,
    val authors: String? = null,
    val language: String? = null,
)

data class ReadingProgress(
    val id: Long? = null,
    val document: String = "",
    @SerializedName("book_id") val bookID: Long? = null,
    @SerializedName("book_title") val bookTitle: String? = null,
    val device: String = "",
    @SerializedName("device_id") val deviceID: String = "",
    val progress: String = "",
    val percentage: Double = 0.0,
    val position: CompactPosition? = null,
    val metadata: SyncMetadata? = null,
    val timestamp: Long = 0,
)

data class PutProgressRequest(
    val document: String,
    @SerializedName("book_id") val bookID: Long?,
    val progress: String,
    val percentage: Double,
    val device: String,
    @SerializedName("device_id") val deviceID: String,
    val position: CompactPosition?,
    val metadata: SyncMetadata?,
)

data class BookmarkItem(
    val xpath: String = "",
    val percentage: Double = 0.0,
    val summary: String = "",
    val si: Int = 0,
    val pp: Int = 0,
    val pc: Int = 0,
    val deleted: Int? = null,
    @SerializedName("updated_at") val updatedAt: Long? = null,
) {
    val stableId: String
        get() = "$si-$xpath-${updatedAt ?: 0}"
}

data class SyncOutboxItem(
    val id: String = UUID.randomUUID().toString(),
    val payload: PutProgressRequest,
    val createdAtMs: Long = System.currentTimeMillis(),
)

// MARK: - Local EPUB & Reader Preferences

data class LocalEPUBBook(
    val bookID: Long,
    val extractedRootDir: File,
    val opfBaseDir: File,
    val chapters: List<LocalEPUBChapter>,
    val tocItems: List<LocalTOCItem>,
)

data class LocalEPUBChapter(
    val id: Int,
    val href: String,
    val file: File,
    val title: String,
    val startPct: Double,
    val endPct: Double,
)

data class LocalTOCItem(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val spineIndex: Int,
    val href: String,
)

enum class ReaderTheme(
    val rawValue: String,
    val label: String,
    val backgroundColor: Color,
    val foregroundColor: Color,
    val cssBackgroundHex: String,
    val cssTextHex: String,
    val isDark: Boolean,
) {
    PAPER(
        rawValue = "paper",
        label = "Paper",
        backgroundColor = Color(0xFFFAF8F3),
        foregroundColor = Color(0xFF1B1A18),
        cssBackgroundHex = "#FAF8F3",
        cssTextHex = "#1B1A18",
        isDark = false,
    ),
    SEPIA(
        rawValue = "sepia",
        label = "Sepia",
        backgroundColor = Color(0xFFF3EAD8),
        foregroundColor = Color(0xFF2B2318),
        cssBackgroundHex = "#F3EAD8",
        cssTextHex = "#2B2318",
        isDark = false,
    ),
    EINK(
        rawValue = "eink",
        label = "E-Ink",
        backgroundColor = Color(0xFFFFFFFF),
        foregroundColor = Color(0xFF000000),
        cssBackgroundHex = "#FFFFFF",
        cssTextHex = "#000000",
        isDark = false,
    ),
    NIGHT(
        rawValue = "night",
        label = "Night",
        backgroundColor = Color(0xFF141413),
        foregroundColor = Color(0xFFE4E0D8),
        cssBackgroundHex = "#141413",
        cssTextHex = "#E4E0D8",
        isDark = true,
    );

    companion object {
        fun fromRaw(raw: String?): ReaderTheme =
            entries.firstOrNull { it.rawValue == raw } ?: EINK
    }
}

enum class ReaderFontFamily(
    val rawValue: String,
    val displayName: String,
) {
    BOOK_SERIF("Georgia, 'Noto Serif', serif", "Book Serif"),
    GEORGIA("Georgia, serif", "Georgia"),
    PALATINO("'Palatino Linotype', 'Book Antiqua', serif", "Palatino"),
    SANS("'Noto Sans', sans-serif", "System Sans"),
    MONO("'Noto Sans Mono', monospace", "Monospace");

    companion object {
        fun fromRaw(raw: String?): ReaderFontFamily =
            entries.firstOrNull { it.rawValue == raw } ?: BOOK_SERIF
    }
}

enum class ReaderMargin(
    val rawValue: String,
    val label: String,
    val horizontalPx: Int,
) {
    COMPACT("compact", "Compact", 18),
    STANDARD("standard", "Standard", 28),
    WIDE("wide", "Wide", 40);

    companion object {
        fun fromRaw(raw: String?): ReaderMargin =
            entries.firstOrNull { it.rawValue == raw } ?: STANDARD
    }
}

val FolioAccent = Color(0xFFC74A30)
