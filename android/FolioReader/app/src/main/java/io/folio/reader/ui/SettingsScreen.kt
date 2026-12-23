package io.folio.reader.ui

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.folio.reader.models.FolioAccent
import io.folio.reader.services.ConnectionState
import io.folio.reader.services.OfflineLibraryStore
import io.folio.reader.services.ServerDiscoveryService
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    discovery: ServerDiscoveryService,
    store: OfflineLibraryStore,
    volumePagingEnabled: Boolean,
    instantEInkEnabled: Boolean,
    onVolumePagingChange: (Boolean) -> Unit,
    onInstantEInkChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val connectionState by discovery.connectionState.collectAsState()
    val serverInfo by discovery.serverInfo.collectAsState()
    val activeBaseURL by discovery.activeBaseURL.collectAsState()
    val downloadedIDs by store.downloadedBookIDs.collectAsState()
    val pendingOutbox by store.pendingSyncOutbox.collectAsState()

    var manualURL by remember(activeBaseURL) { mutableStateOf(activeBaseURL.orEmpty()) }
    var isConnecting by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Scaffold(
        containerColor = Color(0xFFFAF8F3),
        topBar = {
            TopAppBar(
                title = { Text("Settings", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFFFAF8F3),
                ),
            )
        },
    ) { innerPadding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            SettingsCard("Server Connection") {
                val (statusText, statusColor) = when (val s = connectionState) {
                    is ConnectionState.Connected -> {
                        val host = runCatching { Uri.parse(s.baseURL).host }.getOrNull().orEmpty()
                        "${s.via} ($host)" to Color(0xFF2E7D32)
                    }
                    ConnectionState.Discovering -> "Searching..." to Color(0xFF5A544C)
                    is ConnectionState.Unavailable -> s.message to Color(0xFFEF6C00)
                    ConnectionState.Idle -> "Idle" to Color(0xFF5A544C)
                }
                LabeledRow("Status", statusText, statusColor)

                serverInfo?.let { info ->
                    if (!info.user.isNullOrBlank()) {
                        HorizontalDivider(color = Color(0xFFE5DFD3))
                        LabeledRow("Tailscale User", info.user)
                    }
                    if (!info.tailnet.isNullOrBlank()) {
                        HorizontalDivider(color = Color(0xFFE5DFD3))
                        LabeledRow("Tailnet", info.tailnet)
                    }
                    HorizontalDivider(color = Color(0xFFE5DFD3))
                    LabeledRow("Sync Mode", info.authSource)
                }

                Spacer(modifier = Modifier.height(6.dp))
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            discovery.discoverAutomatically()
                            store.refreshLibrary(discovery.activeBaseURL.value)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Re-Scan Tailnet & Local Wi-Fi", color = Color(0xFF1B1A18))
                }
            }

            SettingsCard("Custom Server URL (Optional)") {
                OutlinedTextField(
                    value = manualURL,
                    onValueChange = { manualURL = it },
                    placeholder = { Text("https://folio or http://192.168.1.x:8080") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = {
                        scope.launch {
                            isConnecting = true
                            val ok = discovery.connectManually(manualURL)
                            if (ok) {
                                store.refreshLibrary(discovery.activeBaseURL.value)
                            }
                            isConnecting = false
                        }
                    },
                    enabled = manualURL.isNotBlank() && !isConnecting,
                    colors = ButtonDefaults.buttonColors(containerColor = FolioAccent),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (isConnecting) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = Color.White,
                            modifier = Modifier.size(18.dp),
                        )
                    } else {
                        Text("Connect")
                    }
                }
            }

            SettingsCard("E-Ink & Palma Controls") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Volume Button Page Turns",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color(0xFF1B1A18),
                        )
                        Text(
                            text = "Use side volume keys to turn pages",
                            fontSize = 12.sp,
                            color = Color(0xFF6E675E),
                        )
                    }
                    Switch(
                        checked = volumePagingEnabled,
                        onCheckedChange = onVolumePagingChange,
                        colors = SwitchDefaults.colors(checkedTrackColor = FolioAccent),
                    )
                }

                HorizontalDivider(color = Color(0xFFE5DFD3))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Instant Page Turns",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color(0xFF1B1A18),
                        )
                        Text(
                            text = "Disable slide animations to reduce e-ink ghosting",
                            fontSize = 12.sp,
                            color = Color(0xFF6E675E),
                        )
                    }
                    Switch(
                        checked = instantEInkEnabled,
                        onCheckedChange = onInstantEInkChange,
                        colors = SwitchDefaults.colors(checkedTrackColor = FolioAccent),
                    )
                }
            }

            SettingsCard("Offline Storage & Sync Queue") {
                LabeledRow("Downloaded Books", "${downloadedIDs.size}")
                HorizontalDivider(color = Color(0xFFE5DFD3))
                LabeledRow("Pending Sync Events", "${pendingOutbox.size}")

                if (pendingOutbox.isNotEmpty() && !activeBaseURL.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                activeBaseURL?.let { store.flushSyncOutbox(it) }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Flush Sync Queue Now", color = FolioAccent)
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = title.uppercase(),
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            color = Color(0xFF6E675E),
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = Color.White,
            tonalElevation = 0.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(14.dp),
            ) {
                content()
            }
        }
    }
}

@Composable
private fun LabeledRow(
    label: String,
    value: String,
    valueColor: Color = Color(0xFF1B1A18),
) {
    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = label,
            fontSize = 14.sp,
            color = Color(0xFF5A544C),
        )
        Spacer(modifier = Modifier.size(12.dp))
        Text(
            text = value,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = valueColor,
        )
    }
}
