package io.folio.reader.services

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import io.folio.reader.models.Book
import io.folio.reader.models.CompactPosition
import io.folio.reader.models.LocalEPUBBook
import io.folio.reader.models.PutProgressRequest
import io.folio.reader.models.ReadingProgress
import io.folio.reader.models.SyncMetadata
import io.folio.reader.models.SyncOutboxItem
import io.folio.reader.reader.EPUBParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

class OfflineLibraryStore(private val context: Context) {
    private val api = FolioAPIClient()
    private val gson = Gson()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = context.getSharedPreferences(ServerDiscoveryService.PREFS_NAME, Context.MODE_PRIVATE)

    private val rootDir: File = File(context.filesDir, "FolioOffline").apply { mkdirs() }
    private val booksDir: File = File(rootDir, "Books").apply { mkdirs() }
    private val catalogFile: File = File(rootDir, "catalog.json")
    private val outboxFile: File = File(rootDir, "sync_outbox.json")

    private val _books = MutableStateFlow<List<Book>>(emptyList())
    val books: StateFlow<List<Book>> = _books.asStateFlow()

    private val _downloadedBookIDs = MutableStateFlow<Set<Long>>(emptySet())
    val downloadedBookIDs: StateFlow<Set<Long>> = _downloadedBookIDs.asStateFlow()

    private val _activeDownloadIDs = MutableStateFlow<Set<Long>>(emptySet())
    val activeDownloadIDs: StateFlow<Set<Long>> = _activeDownloadIDs.asStateFlow()

    private val _pendingSyncOutbox = MutableStateFlow<List<SyncOutboxItem>>(emptyList())
    val pendingSyncOutbox: StateFlow<List<SyncOutboxItem>> = _pendingSyncOutbox.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _lastErrorMessage = MutableStateFlow<String?>(null)
    val lastErrorMessage: StateFlow<String?> = _lastErrorMessage.asStateFlow()

    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    init {
        loadCachedState()
        scanDownloadedBooks()
        registerNetworkMonitor()
    }

    fun localEPUBFile(bookID: Long): File = File(booksDir, "$bookID.epub")
    fun extractedDir(bookID: Long): File = File(booksDir, "${bookID}_extracted")
    fun isDownloaded(bookID: Long): Boolean = _downloadedBookIDs.value.contains(bookID)

    suspend fun refreshLibrary(baseURL: String?) {
        if (baseURL.isNullOrBlank()) return
        _isRefreshing.value = true
        try {
            flushSyncOutbox(baseURL)
            val fetched = api.fetchBooks(baseURL)
            _books.value = fetched
            _lastErrorMessage.value = null
            persistCatalogCache()
        } catch (e: Exception) {
            _lastErrorMessage.value = e.localizedMessage ?: "Failed to refresh library"
        } finally {
            _isRefreshing.value = false
        }
    }

    suspend fun downloadForOffline(book: Book, baseURL: String?) {
        if (baseURL.isNullOrBlank()) throw FolioAPIException("No Folio server connected.")
        _activeDownloadIDs.value = _activeDownloadIDs.value + book.id
        try {
            val destEPUB = localEPUBFile(book.id)
            api.downloadEPUB(baseURL, book.id, destEPUB)
            val extractDir = extractedDir(book.id)
            withContext(Dispatchers.IO) {
                EPUBParser.prepareExtractedEPUB(book.id, destEPUB, extractDir)
            }
            _downloadedBookIDs.value = _downloadedBookIDs.value + book.id
        } finally {
            _activeDownloadIDs.value = _activeDownloadIDs.value - book.id
        }
    }

    fun removeDownload(bookID: Long) {
        runCatching { localEPUBFile(bookID).delete() }
        runCatching { extractedDir(bookID).deleteRecursively() }
        _downloadedBookIDs.value = _downloadedBookIDs.value - bookID
    }

    suspend fun openLocalEPUB(book: Book, baseURL: String?): LocalEPUBBook {
        if (!isDownloaded(book.id)) {
            downloadForOffline(book, baseURL)
        }
        return withContext(Dispatchers.IO) {
            EPUBParser.prepareExtractedEPUB(
                book.id,
                localEPUBFile(book.id),
                extractedDir(book.id),
            )
        }
    }

    /**
     * Records reading progress locally and pushes to server.
     * By default (force = false), protects against overwriting a further-along synced position
     * from another device (CrossPoint / KOReader / iOS).
     */
    suspend fun recordProgress(
        book: Book,
        percentage: Double,
        spineIndex: Int,
        pageIndex: Int,
        totalPages: Int,
        paraIndex: Int,
        baseURL: String?,
        force: Boolean = false,
    ): Boolean {
        val clamped = max(0.001, min(1.0, percentage))

        if (!force) {
            val existing = _books.value.firstOrNull { it.id == book.id }?.latestProgress
                ?: book.latestProgress
            if (existing != null && existing.percentage > clamped + 0.002) {
                return false
            }
        }

        val docFrag = spineIndex + 1
        val xpath = "/body/DocFragment[$docFrag]/body/section[1]/p[${max(1, paraIndex)}]/text().0"

        val compact = CompactPosition(
            pctQ = (clamped * 1_000_000.0).roundToLong(),
            spine = max(0, spineIndex),
            page = max(1, pageIndex + 1),
            pages = max(1, totalPages),
            para = max(1, paraIndex),
        )

        val deviceName = FolioAPIClient.currentDeviceName()
        val deviceID = FolioAPIClient.currentDeviceID(context)

        val localProgress = ReadingProgress(
            id = null,
            document = book.koMD5Partial,
            bookID = book.id,
            bookTitle = book.title,
            device = deviceName,
            deviceID = deviceID,
            progress = xpath,
            percentage = clamped,
            position = compact,
            metadata = null,
            timestamp = System.currentTimeMillis() / 1000L,
        )

        updateBookProgress(book.id, localProgress)

        val payload = PutProgressRequest(
            document = book.koMD5Partial,
            bookID = book.id,
            progress = xpath,
            percentage = ((clamped * 10000.0).roundToInt()) / 10000.0,
            device = deviceName,
            deviceID = deviceID,
            position = compact,
            metadata = SyncMetadata(
                filename = book.fileName,
                title = book.title,
                authors = book.authors,
                language = book.language,
            ),
        )

        if (!baseURL.isNullOrBlank()) {
            val pushed = runCatching {
                api.pushProgress(baseURL, payload)
            }.isSuccess
            if (pushed) {
                _pendingSyncOutbox.value = _pendingSyncOutbox.value
                    .filterNot { it.payload.document == payload.document }
                persistOutbox()
                return true
            }
        }

        enqueueSyncOutbox(payload)
        return true
    }

    /**
     * Pulls remote progress FIRST so we never flush a stale offline outbox entry over
     * a further-along remote position. Returns the furthest-along progress.
     */
    suspend fun syncLatestProgress(book: Book, baseURL: String?): ReadingProgress? {
        val local = _books.value.firstOrNull { it.id == book.id }?.latestProgress
            ?: book.latestProgress
        if (baseURL.isNullOrBlank()) return local

        val remote = runCatching {
            api.pullProgress(baseURL, book.koMD5Partial)
        }.getOrNull()

        if (remote != null) {
            val filtered = _pendingSyncOutbox.value.filterNot { item ->
                item.payload.document == book.koMD5Partial &&
                    remote.percentage >= item.payload.percentage - 0.002
            }
            if (filtered.size != _pendingSyncOutbox.value.size) {
                _pendingSyncOutbox.value = filtered
                persistOutbox()
            }

            flushSyncOutbox(baseURL)

            val best = if (local != null && local.percentage > remote.percentage + 0.002) {
                local
            } else {
                remote
            }
            updateBookProgress(book.id, best)
            return best
        }

        flushSyncOutbox(baseURL)
        return local
    }

    suspend fun flushSyncOutbox(baseURL: String) {
        val current = _pendingSyncOutbox.value
        if (current.isEmpty()) return
        val remaining = mutableListOf<SyncOutboxItem>()

        for (item in current) {
            val remote = runCatching {
                api.pullProgress(baseURL, item.payload.document)
            }.getOrNull()
            if (remote != null && remote.percentage > item.payload.percentage + 0.002) {
                _books.value.firstOrNull { it.koMD5Partial == item.payload.document }?.let { match ->
                    updateBookProgress(match.id, remote)
                }
                continue
            }
            val pushed = runCatching {
                api.pushProgress(baseURL, item.payload)
            }.isSuccess
            if (!pushed) {
                remaining.add(item)
            }
        }
        _pendingSyncOutbox.value = remaining
        persistOutbox()
    }

    private fun updateBookProgress(bookID: Long, progress: ReadingProgress) {
        val updated = _books.value.map { b ->
            if (b.id == bookID) b.copy(latestProgress = progress) else b
        }
        _books.value = updated
        persistCatalogCache()
    }

    private fun enqueueSyncOutbox(payload: PutProgressRequest) {
        val deduped = _pendingSyncOutbox.value.filterNot { it.payload.document == payload.document }
        _pendingSyncOutbox.value = deduped + SyncOutboxItem(
            id = UUID.randomUUID().toString(),
            payload = payload,
            createdAtMs = System.currentTimeMillis(),
        )
        persistOutbox()
    }

    private fun scanDownloadedBooks() {
        val ids = booksDir.listFiles()
            ?.filter { it.isFile && it.extension.equals("epub", ignoreCase = true) }
            ?.mapNotNull { it.nameWithoutExtension.toLongOrNull() }
            ?.toSet()
            ?: emptySet()
        _downloadedBookIDs.value = ids
    }

    private fun loadCachedState() {
        runCatching {
            if (catalogFile.exists()) {
                val type = object : TypeToken<List<Book>>() {}.type
                val list: List<Book>? = gson.fromJson(catalogFile.readText(), type)
                if (list != null) _books.value = list
            }
        }
        runCatching {
            if (outboxFile.exists()) {
                val type = object : TypeToken<List<SyncOutboxItem>>() {}.type
                val list: List<SyncOutboxItem>? = gson.fromJson(outboxFile.readText(), type)
                if (list != null) _pendingSyncOutbox.value = list
            }
        }
    }

    private fun persistCatalogCache() {
        scope.launch {
            runCatching {
                val tmp = File(rootDir, "catalog.json.tmp")
                tmp.writeText(gson.toJson(_books.value))
                tmp.renameTo(catalogFile)
            }
        }
    }

    private fun persistOutbox() {
        scope.launch {
            runCatching {
                val tmp = File(rootDir, "sync_outbox.json.tmp")
                tmp.writeText(gson.toJson(_pendingSyncOutbox.value))
                tmp.renameTo(outboxFile)
            }
        }
    }

    private fun registerNetworkMonitor() {
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val caps = cm.getNetworkCapabilities(network)
                    if (caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                        val saved = prefs.getString(ServerDiscoveryService.KEY_SAVED_URL, null)
                        if (!saved.isNullOrBlank()) {
                            scope.launch { flushSyncOutbox(saved) }
                        }
                    }
                }
            }
            networkCallback = callback
            cm.registerDefaultNetworkCallback(callback)
        }
    }

    fun stop() {
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            networkCallback?.let { cm?.unregisterNetworkCallback(it) }
        }
    }
}
