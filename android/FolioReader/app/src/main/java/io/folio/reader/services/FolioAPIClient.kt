package io.folio.reader.services

import android.content.Context
import android.os.Build
import android.provider.Settings
import com.google.gson.Gson
import io.folio.reader.models.Book
import io.folio.reader.models.BookDetailResponse
import io.folio.reader.models.BookmarkItem
import io.folio.reader.models.BooksResponse
import io.folio.reader.models.PutProgressRequest
import io.folio.reader.models.ReadingProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

class FolioAPIException(message: String, val statusCode: Int = 0) : IOException(message)

class FolioAPIClient {
    private val gson = Gson()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private val downloadClient: OkHttpClient = httpClient.newBuilder()
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    private fun joinUrl(baseURL: String, path: String): String {
        val cleanBase = baseURL.trimEnd('/')
        val cleanPath = if (path.startsWith("/")) path else "/$path"
        return "$cleanBase$cleanPath"
    }

    private fun newRequest(
        baseURL: String,
        path: String,
        method: String = "GET",
        jsonBody: String? = null,
    ): Request {
        val builder = Request.Builder()
            .url(joinUrl(baseURL, path))
            .header("X-Folio-Client", "android")
        when (method) {
            "GET" -> builder.get()
            "PUT" -> builder.put((jsonBody ?: "{}").toRequestBody(jsonMediaType))
            "POST" -> builder.post((jsonBody ?: "{}").toRequestBody(jsonMediaType))
            else -> builder.method(method, jsonBody?.toRequestBody(jsonMediaType))
        }
        return builder.build()
    }

    suspend fun fetchBooks(
        baseURL: String,
        query: String = "",
        status: String = "all",
    ): List<Book> = withContext(Dispatchers.IO) {
        val urlBuilder = joinUrl(baseURL, "/api/books").toHttpUrlOrNull()?.newBuilder()
            ?: throw FolioAPIException("Invalid server URL: $baseURL")
        urlBuilder.addQueryParameter("sort", "updated")
        if (query.isNotBlank()) urlBuilder.addQueryParameter("q", query)
        if (status != "all") urlBuilder.addQueryParameter("status", status)

        val request = Request.Builder()
            .url(urlBuilder.build())
            .header("X-Folio-Client", "android")
            .get()
            .build()

        httpClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw FolioAPIException("Server error (${response.code}): $body", response.code)
            }
            gson.fromJson(body, BooksResponse::class.java)?.books ?: emptyList()
        }
    }

    suspend fun fetchBookDetail(baseURL: String, bookID: Long): BookDetailResponse =
        withContext(Dispatchers.IO) {
            val request = newRequest(baseURL, "/api/books/$bookID")
            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw FolioAPIException("Server error (${response.code}): $body", response.code)
                }
                gson.fromJson(body, BookDetailResponse::class.java)
            }
        }

    suspend fun downloadEPUB(baseURL: String, bookID: Long, destFile: File): Unit =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(joinUrl(baseURL, "/api/books/$bookID/download"))
                .header("X-Folio-Client", "android")
                .get()
                .build()

            val tempFile = File(destFile.parentFile, "${destFile.name}.part")
            downloadClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw FolioAPIException("Download failed (${response.code})", response.code)
                }
                val stream = response.body?.byteStream()
                    ?: throw FolioAPIException("Empty response body")
                tempFile.outputStream().use { out ->
                    stream.copyTo(out)
                }
                if (destFile.exists()) destFile.delete()
                if (!tempFile.renameTo(destFile)) {
                    tempFile.copyTo(destFile, overwrite = true)
                    tempFile.delete()
                }
            }
        }

    fun coverURL(baseURL: String?, book: Book): String? {
        if (baseURL.isNullOrBlank()) return null
        val raw = book.coverURL
        return if (!raw.isNullOrBlank()) {
            if (raw.startsWith("http://") || raw.startsWith("https://")) raw
            else joinUrl(baseURL, raw)
        } else {
            joinUrl(baseURL, "/api/books/${book.id}/cover")
        }
    }

    suspend fun pullProgress(baseURL: String, documentHash: String): ReadingProgress? =
        withContext(Dispatchers.IO) {
            val request = newRequest(baseURL, "/syncs/progress/$documentHash")
            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw FolioAPIException("Server error (${response.code}): $body", response.code)
                }
                val trimmed = body.trim()
                if (trimmed.isEmpty() || trimmed == "{}") return@withContext null
                val obj = runCatching { JSONObject(trimmed) }.getOrNull()
                if (obj == null || obj.length() == 0) return@withContext null
                gson.fromJson(trimmed, ReadingProgress::class.java)
            }
        }

    suspend fun pushProgress(baseURL: String, payload: PutProgressRequest): Unit =
        withContext(Dispatchers.IO) {
            val encoded = gson.toJson(payload)
            val request = newRequest(baseURL, "/syncs/progress", method = "PUT", jsonBody = encoded)
            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw FolioAPIException("Server error (${response.code}): $body", response.code)
                }
            }
        }

    suspend fun saveBookmark(
        baseURL: String,
        documentHash: String,
        bookmark: BookmarkItem,
    ): Unit = withContext(Dispatchers.IO) {
        val wrapper = mapOf("items" to listOf(bookmark))
        val encoded = gson.toJson(wrapper)
        val request = newRequest(
            baseURL,
            "/api/v1/bookmarks/$documentHash",
            method = "PUT",
            jsonBody = encoded,
        )
        httpClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw FolioAPIException("Server error (${response.code}): $body", response.code)
            }
        }
    }

    companion object {
        fun currentDeviceName(): String {
            val model = Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android"
            return "Folio Android ($model)"
        }

        fun currentDeviceID(context: Context): String {
            val androidId = runCatching {
                Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
            }.getOrNull()
            return androidId?.takeIf { it.isNotBlank() } ?: "folio-android-device"
        }
    }
}
