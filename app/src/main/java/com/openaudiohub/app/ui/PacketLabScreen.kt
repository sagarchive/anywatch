package com.openaudiohub.app.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openaudiohub.app.drivers.DriverRegistry

@Composable
fun PacketLabScreen(state: MainUiState, vm: MainViewModel) {
    var subTab by remember { mutableIntStateOf(0) }
    var hexInput by remember { mutableStateOf("AA 11 01 01") }
    var selectedTransport by remember { mutableStateOf("GATT") }
    var selectedProtocol by remember {
        mutableStateOf(state.activeDevice?.matchedModel?.protocolFamily ?: "HARMAN_JBL_GATT")
    }
    var dirFilter by remember { mutableStateOf("ALL") }
    val ctx = LocalContext.current

    Column(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Reverse-Engineering Packet Lab", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text(
                    "Transport: ${state.transportState} • Rust Core: ${if (state.rustNativeLoaded) "ACTIVE" else "FALLBACK"}",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            OutlinedButton(
                onClick = {
                    val shareIntent = vm.exportPcapNgIntent()
                    if (shareIntent != null) {
                        runCatching { ctx.startActivity(Intent.createChooser(shareIntent, "Export .pcapng Capture")) }
                    }
                },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Icon(Icons.Default.FileDownload, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("PCAPNG", fontSize = 11.sp)
            }
        }

        // Sub-tabs: Hex Console | Frame Injector | GATT Walker
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            listOf("Hex Console", "Injector", "GATT Walker").forEachIndexed { idx, title ->
                FilterChip(
                    selected = subTab == idx,
                    onClick = { subTab = idx },
                    label = { Text(title, fontSize = 12.sp) },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        when (subTab) {
            0 -> {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    listOf("ALL", "TX", "RX", "INFO", "WARN").forEach { d ->
                        FilterChip(
                            selected = dirFilter == d,
                            onClick = { dirFilter = d },
                            label = { Text(d, fontSize = 11.sp) }
                        )
                    }
                }
                val filteredLogs = remember(state.packetLogs, dirFilter) {
                    if (dirFilter == "ALL") state.packetLogs else state.packetLogs.filter { it.direction == dirFilter }
                }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                    items(filteredLogs) { log ->
                        val dirColor = when (log.direction) {
                            "TX" -> Color(0xFF38BDF8)
                            "RX" -> Color(0xFF34D399)
                            "WARN" -> Color(0xFFFBBF24)
                            else -> Color(0xFFA78BFA)
                        }
                        Card(shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(
                                    "[${log.direction}] ${log.protocol}",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    color = dirColor
                                )
                                Text(log.summary, fontSize = 13.sp)
                                if (log.hexPayload.isNotBlank()) {
                                    Text(
                                        log.hexPayload,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        color = Color(0xFF34D399),
                                        modifier = Modifier
                                            .padding(top = 4.dp)
                                            .background(Color(0xFF0B0F14), RoundedCornerShape(4.dp))
                                            .padding(6.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            1 -> {
                // Raw Hex Frame Injector + Rust Decoder + Experimental TX Safety Gate
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.weight(1f)) {
                    item {
                        Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Raw Frame Injector & Rust Decoder", fontWeight = FontWeight.SemiBold)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    listOf("RFCOMM", "GATT").forEach { tr ->
                                        FilterChip(
                                            selected = selectedTransport == tr,
                                            onClick = { selectedTransport = tr },
                                            label = { Text(tr) }
                                        )
                                    }
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.horizontalScroll(rememberScrollState())
                                ) {
                                    DriverRegistry.allFamilies().forEach { fam ->
                                        FilterChip(
                                            selected = selectedProtocol == fam,
                                            onClick = { selectedProtocol = fam },
                                            label = { Text(fam, fontSize = 10.sp) }
                                        )
                                    }
                                }
                                OutlinedTextField(
                                    value = hexInput,
                                    onValueChange = { hexInput = it },
                                    label = { Text("Hex Bytes (space-separated)") },
                                    singleLine = false,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    OutlinedButton(
                                        onClick = { vm.validateRawHexWithRust(selectedProtocol, hexInput) },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Decode via Rust", fontSize = 12.sp)
                                    }
                                    Button(
                                        onClick = { vm.sendRawPacketLabHex(selectedTransport, selectedProtocol, hexInput) },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Inject Frame", fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }

                    item {
                        Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Allow Live Experimental Protocol TX", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                    Text(
                                        "Enables live radio writes for unverified Tier 2 protocols (Nothing, Oplus, Huawei, Xiaomi). Keep off for dry-run logging.",
                                        fontSize = 11.sp,
                                        color = Color(0xFF9CA3AF)
                                    )
                                }
                                Switch(
                                    checked = state.allowExperimentalTx,
                                    onCheckedChange = { vm.setExperimentalTxEnabled(it) }
                                )
                            }
                        }
                    }
                }
            }

            2 -> {
                // Live GATT Service & Characteristic Walker
                Button(
                    onClick = { vm.discoverGattServicesForActive() },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.BluetoothSearching, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Discover Live GATT Services & Characteristics")
                }

                if (state.gattServices.isEmpty()) {
                    Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(
                            "No GATT table loaded yet. Connect a physical BLE/Dual-Mode headset and tap Discover to walk its services, read characteristics, and subscribe to CCCD (0x2902) notifications.",
                            fontSize = 12.sp,
                            color = Color(0xFF9CA3AF),
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                        items(state.gattServices, key = { it.uuid }) { svc ->
                            Card(shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(svc.label, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
                                    Text(svc.uuid, fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = Color(0xFF9CA3AF))
                                    svc.characteristics.forEach { ch ->
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(Color(0xFF0B0F14), RoundedCornerShape(6.dp))
                                                .padding(8.dp)
                                        ) {
                                            Text(ch.uuid, fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                                            Text("Props: ${ch.propertiesLabel}", fontSize = 10.sp, color = Color(0xFF9CA3AF))
                                            if (ch.lastValueHex.isNotBlank()) {
                                                Text(
                                                    "RX: ${ch.lastValueHex}",
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 10.sp,
                                                    color = Color(0xFF34D399)
                                                )
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                                                if (ch.canRead) {
                                                    OutlinedButton(
                                                        onClick = { vm.readGattCharacteristic(svc.uuid, ch.uuid) },
                                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                                    ) { Text("READ", fontSize = 10.sp) }
                                                }
                                                if (ch.canNotify) {
                                                    OutlinedButton(
                                                        onClick = { vm.notifyGattCharacteristic(svc.uuid, ch.uuid) },
                                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                                    ) { Text("NOTIFY", fontSize = 10.sp) }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
