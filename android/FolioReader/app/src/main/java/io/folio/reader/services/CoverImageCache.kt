package io.folio.reader.services

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import io.folio.reader.models.Book
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Two-tier (in-memory LRU + disk JPEG) downsampled cover image cache with in-flight deduplication.
 * Works offline from disk cache after first fetch.
 */
class CoverImageCache(context: Context) {
    private val diskDir: File = File(context.cacheDir, "FolioCovers").apply { mkdirs() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = ConcurrentHashMap<Long, Deferred<Bitmap?>>()

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val memoryCache = object : LruCache<Long, Bitmap>(64 * 1024 * 1024) {
        override fun sizeOf(key: Long, value: Bitmap): Int = value.byteCount
    }

    fun cachedBitmap(bookID: Long): Bitmap? = memoryCache.get(bookID)

    suspend fun loadCover(book: Book, url: String?): Bitmap? {
        memoryCache.get(book.id)?.let { return it }

        val existing = inFlight[book.id]
        if (existing != null) return existing.await()

        val deferred = scope.async {
            try {
                val diskFile = File(diskDir, "${book.id}.jpg")
                // 1. Check disk cache first (works offline)
                if (diskFile.exists()) {
                    val bytes = runCatching { diskFile.readBytes() }.getOrNull()
                    if (bytes != null) {
                        decodeDownsampled(bytes, 600)?.let { bmp ->
                            memoryCache.put(book.id, bmp)
                            return@async bmp
                        }
                    }
                }

                // 2. Fetch from server if URL available
                if (url.isNullOrBlank()) return@async null
                val request = Request.Builder()
                    .url(url)
                    .header("X-Folio-Client", "android")
                    .get()
                    .build()

                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@async null
                    val bytes = response.body?.bytes() ?: return@async null
                    val bmp = decodeDownsampled(bytes, 600) ?: return@async null
                    runCatching {
                        FileOutputStream(diskFile).use { out ->
                            bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
                        }
                    }
                    memoryCache.put(book.id, bmp)
                    bmp
                }
            } finally {
                inFlight.remove(book.id)
            }
        }
        inFlight[book.id] = deferred
        return withContext(Dispatchers.IO) { deferred.await() }
    }

    private fun decodeDownsampled(data: ByteArray, maxPixelSize: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        var sample = 1
        if (longest > maxPixelSize) {
            while (longest / sample > maxPixelSize) {
                sample *= 2
            }
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return runCatching {
            BitmapFactory.decodeByteArray(data, 0, data.size, opts)
        }.getOrNull()
    }
}
