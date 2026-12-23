package io.folio.reader.services

import android.content.Context
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.google.gson.Gson
import io.folio.reader.models.DiscoverResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

sealed class ConnectionState {
    data object Idle : ConnectionState()
    data object Discovering : ConnectionState()
    data class Connected(val baseURL: String, val via: String) : ConnectionState()
    data class Unavailable(val message: String) : ConnectionState()
}

class ServerDiscoveryService(private val context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()
    private val probeClient = OkHttpClient.Builder()
        .connectTimeout(1800, TimeUnit.MILLISECONDS)
        .readTimeout(1800, TimeUnit.MILLISECONDS)
        .callTimeout(2200, TimeUnit.MILLISECONDS)
        .build()

    private val manualProbeClient = OkHttpClient.Builder()
        .connectTimeout(3500, TimeUnit.MILLISECONDS)
        .readTimeout(3500, TimeUnit.MILLISECONDS)
        .callTimeout(4000, TimeUnit.MILLISECONDS)
        .build()

    private val defaultCandidates = listOf(
        "https://folio",
        "http://folio:8080",
        "http://folio:3000",
        "http://folio.local:8080",
        "http://localhost:8080",
    )

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _activeBaseURL = MutableStateFlow<String?>(prefs.getString(KEY_SAVED_URL, null))
    val activeBaseURL: StateFlow<String?> = _activeBaseURL.asStateFlow()

    private val _serverInfo = MutableStateFlow<DiscoverResponse?>(null)
    val serverInfo: StateFlow<DiscoverResponse?> = _serverInfo.asStateFlow()

    private val discoveredCandidates = CopyOnWriteArrayList<String>()
    private var nsdManager: NsdManager? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private val isBrowsing = AtomicBoolean(false)

    suspend fun discoverAutomatically() {
        _connectionState.value = ConnectionState.Discovering

        val candidates = linkedSetOf<String>()
        prefs.getString(KEY_SAVED_URL, null)?.takeIf { it.isNotBlank() }?.let { candidates.add(it) }
        candidates.addAll(defaultCandidates)
        candidates.addAll(discoveredCandidates)

        startNsdBrowsing()

        raceProbe(candidates.toList())?.let { hit ->
            setActiveServer(hit.url, hit.info, hit.via)
            return
        }

        // Brief wait in case NSD/mDNS resolves a local LAN server
        delay(1500)
        val nsdOnly = discoveredCandidates.filter { it !in candidates }
        if (nsdOnly.isNotEmpty()) {
            raceProbe(nsdOnly)?.let { hit ->
                setActiveServer(hit.url, hit.info, "LAN mDNS")
                return
            }
        }

        val existing = _activeBaseURL.value
        if (!existing.isNullOrBlank()) {
            val host = runCatching { Uri.parse(existing).host }.getOrNull() ?: "cached library"
            _connectionState.value = ConnectionState.Unavailable(
                "Server unreachable (Offline mode using $host)"
            )
        } else {
            _connectionState.value = ConnectionState.Unavailable(
                "Could not find Folio on your Tailnet (folio) or LAN."
            )
        }
    }

    suspend fun connectManually(urlString: String): Boolean {
        var trimmed = urlString.trim()
        if (trimmed.isEmpty()) return false
        if (!trimmed.contains("://")) {
            trimmed = "https://$trimmed"
        }
        trimmed = trimmed.trimEnd('/')
        val uri = runCatching { Uri.parse(trimmed) }.getOrNull()
        if (uri == null || uri.host.isNullOrBlank()) {
            _connectionState.value = ConnectionState.Unavailable("Invalid server URL")
            return false
        }

        _connectionState.value = ConnectionState.Discovering
        val info = probe(trimmed, manualProbeClient)
        return if (info != null) {
            setActiveServer(trimmed, info, "Manual")
            true
        } else {
            _connectionState.value = ConnectionState.Unavailable("No Folio server responded at $trimmed")
            false
        }
    }

    suspend fun handleDeepLink(uri: Uri) {
        if (uri.scheme?.lowercase() != "folio") return
        val target = uri.getQueryParameter("url") ?: return
        connectManually(target)
    }

    private fun setActiveServer(url: String, info: DiscoverResponse, via: String) {
        _activeBaseURL.value = url
        _serverInfo.value = info
        prefs.edit().putString(KEY_SAVED_URL, url).apply()
        val label = if (info.authSource == "tailscale-serve" || info.authSource == "tailscaled-whois") {
            "Tailscale (${info.user ?: "Authenticated"})"
        } else {
            via
        }
        _connectionState.value = ConnectionState.Connected(baseURL = url, via = label)
    }

    private data class ProbeResult(val url: String, val info: DiscoverResponse, val via: String)

    private suspend fun raceProbe(candidates: List<String>): ProbeResult? = coroutineScope {
        if (candidates.isEmpty()) return@coroutineScope null
        val winner = CompletableDeferred<ProbeResult?>()
        val jobs = candidates.map { url ->
            async(Dispatchers.IO) {
                val info = probe(url, probeClient)
                if (info != null && !winner.isCompleted) {
                    val host = runCatching { Uri.parse(url).host.orEmpty() }.getOrDefault("")
                    val via = if (host.contains("folio", ignoreCase = true)) {
                        "Tailscale MagicDNS"
                    } else {
                        "Saved Server"
                    }
                    winner.complete(ProbeResult(url, info, via))
                }
            }
        }
        val monitor = async(Dispatchers.IO) {
            jobs.awaitAll()
            if (!winner.isCompleted) winner.complete(null)
        }
        val result = winner.await()
        jobs.forEach { it.cancel() }
        monitor.cancel()
        result
    }

    private suspend fun probe(baseURL: String, client: OkHttpClient): DiscoverResponse? =
        withContext(Dispatchers.IO) {
            val endpoint = "${baseURL.trimEnd('/')}/api/discover"
            runCatching {
                val request = Request.Builder()
                    .url(endpoint)
                    .header("X-Folio-Client", "android")
                    .get()
                    .build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use null
                    val body = response.body?.string() ?: return@use null
                    val decoded = gson.fromJson(body, DiscoverResponse::class.java)
                    if (decoded?.service == "folio") decoded else null
                }
            }.getOrNull()
        }

    private fun startNsdBrowsing() {
        if (!isBrowsing.compareAndSet(false, true)) return
        runCatching {
            val manager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
            nsdManager = manager
            val listener = object : NsdManager.DiscoveryListener {
                override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
                    isBrowsing.set(false)
                }

                override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {
                    isBrowsing.set(false)
                }

                override fun onDiscoveryStarted(serviceType: String?) {}
                override fun onDiscoveryStopped(serviceType: String?) {
                    isBrowsing.set(false)
                }

                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    if (serviceInfo.serviceType?.contains("_folio._tcp") == true) {
                        @Suppress("DEPRECATION")
                        manager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(info: NsdServiceInfo?, errorCode: Int) {}
                            override fun onServiceResolved(info: NsdServiceInfo) {
                                @Suppress("DEPRECATION")
                                val hostAddr = info.host?.hostAddress ?: return
                                val port = info.port
                                if (port > 0) {
                                    val formattedHost = if (hostAddr.contains(":")) "[$hostAddr]" else hostAddr
                                    val candidate = "http://$formattedHost:$port"
                                    if (!discoveredCandidates.contains(candidate)) {
                                        discoveredCandidates.add(candidate)
                                    }
                                }
                            }
                        })
                    }
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo?) {}
            }
            discoveryListener = listener
            manager.discoverServices("_folio._tcp.", NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure {
            isBrowsing.set(false)
        }
    }

    fun stop() {
        runCatching {
            discoveryListener?.let { nsdManager?.stopServiceDiscovery(it) }
        }
        isBrowsing.set(false)
    }

    companion object {
        const val PREFS_NAME = "folio_prefs"
        const val KEY_SAVED_URL = "folio.savedBaseURL"
    }
}
