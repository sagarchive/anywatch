package com.openaudiohub.app.ui

import android.Manifest
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openaudiohub.app.watch.WatchLinkStage
import com.openaudiohub.app.watch.WatchPairingMode
import com.openaudiohub.app.watch.WatchTransportMode

@Composable
fun AppleWatchScreen(state: MainUiState, vm: MainViewModel) {
    val ws = state.appleWatch
    val ctx = LocalContext.current
    var subTab by remember { mutableIntStateOf(0) }

    val cameraPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) vm.startOpticalCloudCapture()
    }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Sub-tabs: Native Link & HCI | Optical Cloud | Wire Dissectors
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            listOf("Native HCI", "Optical Cloud", "Dissectors").forEachIndexed { idx, title ->
                FilterChip(
                    selected = subTab == idx,
                    onClick = { subTab = idx },
                    label = { Text(title, fontSize = 12.sp) },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        when (subTab) {
            0 -> WatchNativeLinkTab(state, vm, ctx)
            1 -> WatchOpticalCloudTab(
                state = state,
                vm = vm,
                onRequestCameraStart = {
                    if (vm.opticalAnalyzer.hasCameraPermission()) {
                        vm.startOpticalCloudCapture()
                    } else {
                        cameraPermLauncher.launch(Manifest.permission.CAMERA)
                    }
                }
            )
            2 -> WatchDissectorsTab(state, vm)
        }
    }
}

@Composable
private fun WatchNativeLinkTab(state: MainUiState, vm: MainViewModel, ctx: android.content.Context) {
    val ws = state.appleWatch

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Transport Mode Selector (Zero-Root USB-OTG HCI, Pocket H4-TCP, Stock BLE, Root HAL)
        item {
            Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Apple Watch Native Link", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                            Text(
                                "Zero-Root USB-OTG HCI • Pocket H4-TCP • BLE 0x004C",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        val zeroRootReady = ws.usbHciConnected || ws.tcpBridgeConnected
                        AssistChip(
                            onClick = { vm.refreshAppleWatchDiagnostics() },
                            label = {
                                Text(
                                    when {
                                        ws.usbHciConnected -> "USB HCI Live"
                                        ws.tcpBridgeConnected -> "H4-TCP Live"
                                        ws.diagnostics?.hasCustomBtHalSocket == true -> "Root HAL"
                                        else -> "Stock BLE"
                                    },
                                    fontSize = 11.sp,
                                    color = if (zeroRootReady) Color(0xFF34D399) else Color(0xFFFBBF24)
                                )
                            }
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    ) {
                        WatchTransportMode.entries.forEach { mode ->
                            FilterChip(
                                selected = ws.transportMode == mode,
                                onClick = { vm.setWatchTransportMode(mode) },
                                label = { Text(mode.label, fontSize = 11.sp) }
                            )
                        }
                    }

                    ws.diagnostics?.let { diag ->
                        Text(diag.summary, fontSize = 11.sp, color = Color(0xFF9CA3AF))
                    }
                }
            }
        }

        // 2. Active Transport Panel (USB-OTG HCI or Pocket H4-TCP or BLE 0x004C Radar)
        when (ws.transportMode) {
            WatchTransportMode.USB_OTG_HCI -> item {
                Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Zero-Root USB-OTG Raw Bluetooth HCI", fontWeight = FontWeight.SemiBold)
                        Text(
                            "Plug in a TP-Link UB500 (RTL8761BU, 2357:0604) or CSR8510 USB-C dongle. Uses Android UsbManager directly—no root required.",
                            fontSize = 12.sp,
                            color = Color(0xFF9CA3AF)
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(
                                onClick = { vm.scanUsbOtgBtDongles() },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Scan USB-OTG", fontSize = 12.sp)
                            }
                            if (ws.usbHciConnected) {
                                OutlinedButton(
                                    onClick = { vm.disconnectUsbOtgHci() },
                                    modifier = Modifier.weight(1f)
                                ) { Text("Disconnect", fontSize = 12.sp) }
                            }
                        }
                        Text(ws.usbHciControllerInfo, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                        ws.usbDongles.forEach { d ->
                            Card(
                                shape = RoundedCornerShape(10.dp),
                                colors = CardDefaults.cardColors(containerColor = Color(0xFF111827)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(d.chipsetHint, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                        Text(
                                            "%04X:%04X • %s".format(d.vendorId, d.productId, d.deviceName),
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp,
                                            color = Color(0xFF9CA3AF)
                                        )
                                    }
                                    Button(
                                        onClick = { vm.connectUsbOtgDongle(d.vendorId, d.productId) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                    ) {
                                        Text(if (d.hasPermission) "Open HCI" else "Grant USB", fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                        if (ws.usbHciConnected) {
                            OutlinedButton(
                                onClick = { vm.sendMagnet003aProbeOverActiveHci() },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Send L2CAP Magnet (CID 0x003A) Probe", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            WatchTransportMode.POCKET_H4_TCP -> item {
                Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Wireless Pocket HCI Bridge (H4-over-TCP)", fontWeight = FontWeight.SemiBold)
                        Text(
                            "Zero root, zero cables: connects to a Raspberry Pi Zero 2 W / Linux host running google/bumble H4-TCP or google/rootcanal (port 6402).",
                            fontSize = 12.sp,
                            color = Color(0xFF9CA3AF)
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = ws.tcpBridgeHost,
                                onValueChange = { vm.setTcpBridgeHost(it) },
                                label = { Text("Host / IP") },
                                singleLine = true,
                                modifier = Modifier.weight(2f)
                            )
                            OutlinedTextField(
                                value = ws.tcpBridgePort,
                                onValueChange = { vm.setTcpBridgePort(it) },
                                label = { Text("Port") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(
                                onClick = {
                                    if (ws.tcpBridgeConnected) vm.disconnectTcpHciBridge()
                                    else vm.connectTcpHciBridge()
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(if (ws.tcpBridgeConnected) "Disconnect TCP" else "Connect H4-TCP", fontSize = 12.sp)
                            }
                            if (ws.tcpBridgeConnected) {
                                OutlinedButton(
                                    onClick = { vm.sendMagnet003aProbeOverActiveHci() },
                                    modifier = Modifier.weight(1f)
                                ) { Text("Send CID 0x003A", fontSize = 12.sp) }
                            }
                        }
                        Text(ws.tcpBridgeStatus, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }

            else -> {}
        }

        // 3. Apple BLE 0x004C Continuity Radar & Preview Ultra 2
        item {
            Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Apple Watch BLE Radar (Company ID 0x004C)", fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                if (ws.isScanning) vm.stopAppleWatchScan() else vm.startAppleWatchScan()
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                if (ws.isScanning) Icons.Default.Stop else Icons.Default.Radar,
                                null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(if (ws.isScanning) "Stop Scan" else "Scan Nearby", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = { vm.simulateAppleWatchUltra2() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Preview Ultra 2", fontSize = 12.sp)
                        }
                    }

                    Text(ws.statusBanner, fontSize = 12.sp, color = Color(0xFF9CA3AF))

                    ws.discoveredWatches.forEach { w ->
                        val isSelected = ws.selectedWatch?.macAddress == w.macAddress
                        Card(
                            shape = RoundedCornerShape(10.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = if (isSelected) Color(0xFF1E3A5F) else Color(0xFF111827)
                            ),
                            modifier = Modifier.fillMaxWidth().clickable { vm.selectAppleWatch(w) }
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                    Text(w.displayName, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    Text("${w.rssiDbm} dBm", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(w.macAddress, fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = Color(0xFF9CA3AF))
                                    Text(
                                        if (w.inPairingSetupMode) "SETUP MODE" else w.tlvLabel,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (w.inPairingSetupMode) Color(0xFF34D399) else Color(0xFFA78BFA)
                                    )
                                }
                                Text(
                                    w.rawContinuityHex,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    color = Color(0xFF34D399),
                                    modifier = Modifier
                                        .background(Color(0xFF0B0F14), RoundedCornerShape(4.dp))
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // 4. Pairing Authentication & Pipeline
        if (ws.selectedWatch != null) {
            item {
                Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Native Pairing & Handshake", fontWeight = FontWeight.SemiBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            WatchPairingMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = ws.pairingMode == mode,
                                    onClick = { vm.setWatchPairingMode(mode) },
                                    label = { Text(mode.label, fontSize = 11.sp) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }

                        if (ws.pairingMode == WatchPairingMode.MANUAL_PIN) {
                            OutlinedTextField(
                                value = ws.manualPinInput,
                                onValueChange = { vm.setWatchManualPin(it) },
                                label = { Text("6-Digit Watch Pairing PIN") },
                                placeholder = { Text("Tap 'Pair Manually' on Apple Watch") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            Text(
                                "Use the 'Optical Cloud' tab above to run our clean-room Camera2 temporal-chrominance demodulator (11–36 frames, zero proprietary blobs).",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }

                        Button(
                            onClick = { vm.startNativeWatchHandshake() },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.Link, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Run L2CAP 0x003A / NetworkRelay Handshake")
                        }
                    }
                }
            }
        }

        // 5. 6-Stage Protocol Stack Pipeline
        item {
            Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Native Protocol Stack Pipeline", fontWeight = FontWeight.SemiBold)
                    WatchLinkStage.entries.filter { it != WatchLinkStage.IDLE }.forEach { stage ->
                        val reached = ws.linkStage.index >= stage.index
                        val isCurrent = ws.linkStage == stage
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                imageVector = when {
                                    isCurrent -> Icons.Default.RadioButtonChecked
                                    reached -> Icons.Default.CheckCircle
                                    else -> Icons.Default.RadioButtonUnchecked
                                },
                                contentDescription = null,
                                tint = if (reached) Color(0xFF34D399) else Color(0xFF4B5563),
                                modifier = Modifier.size(18.dp).padding(top = 2.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "${stage.index}. ${stage.title}",
                                    fontSize = 13.sp,
                                    fontWeight = if (reached) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (reached) Color(0xFFE6EDF3) else Color(0xFF9CA3AF)
                                )
                                Text(stage.detail, fontSize = 11.sp, color = Color(0xFF9CA3AF))
                            }
                        }
                    }
                }
            }
        }

        // 6. Watch Telemetry & Pairing Record Backup
        item {
            Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Watch Telemetry & Pairing Backup", fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            "Battery: ${ws.watchBatteryPercent?.let { "$it%" } ?: "—"}",
                            fontSize = 13.sp,
                            color = Color(0xFF34D399),
                            fontWeight = FontWeight.Bold
                        )
                        Text("OS: ${ws.watchOsHint}", fontSize = 12.sp, color = Color(0xFF9CA3AF))
                    }
                    Text("Watch Face: ${ws.activeWatchFace}", fontSize = 12.sp)
                    OutlinedButton(
                        onClick = {
                            val share = vm.exportWatchPairingBackupIntent()
                            if (share != null) {
                                runCatching { ctx.startActivity(Intent.createChooser(share, "Backup Watch Pairing Record")) }
                            }
                        },
                        enabled = ws.hasSavedPairingRecord,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Save, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Export Saved Pairing Record (JSON)", fontSize = 12.sp)
                    }
                    ws.lastBackupMessage?.let { msg ->
                        Text(msg, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}

@Composable
private fun WatchOpticalCloudTab(
    state: MainUiState,
    vm: MainViewModel,
    onRequestCameraStart: () -> Unit
) {
    val opt = state.appleWatch.optical
    LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Clean-Room Optical Cloud Demodulator", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(
                        "Camera2 locks AE & AWB with <= 1/240s shutter, drops Y luminance (white particles), and accumulates pilot-aligned ΔCb/ΔCr opponent chrominance deltas over 11–36 frames in Rust.",
                        fontSize = 12.sp,
                        color = Color(0xFF9CA3AF)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                if (opt.isCameraActive) vm.stopOpticalCloudCapture() else onRequestCameraStart()
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                if (opt.isCameraActive) Icons.Default.Stop else Icons.Default.CameraAlt,
                                null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(if (opt.isCameraActive) "Stop Camera" else "Start Camera2", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = { vm.runOpticalSelfTest() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Synthetic Test", fontSize = 12.sp)
                        }
                    }

                    Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text("Frames: ${opt.framesCaptured}/${opt.targetFrames}", fontSize = 12.sp)
                        Text(
                            "SNR: ${opt.snrScore}% • ${if (opt.locked) "LOCKED" else "ACQUIRING"}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (opt.locked) Color(0xFF34D399) else Color(0xFFFBBF24)
                        )
                    }
                    Text(opt.statusText, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)

                    // Live 16x16 Demodulated Chrominance Matrix Heatmap Canvas
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp)
                            .background(Color(0xFF0B0F14), RoundedCornerShape(12.dp))
                            .padding(10.dp)
                    ) {
                        if (opt.heatmap.size >= opt.gridSize * opt.gridSize) {
                            Canvas(modifier = Modifier.size(200.dp)) {
                                val g = opt.gridSize
                                val cellW = size.width / g
                                val cellH = size.height / g
                                for (y in 0 until g) {
                                    for (x in 0 until g) {
                                        val v = opt.heatmap[y * g + x].coerceIn(0, 255)
                                        // Opponent blue-cyan <-> amber-magenta heatmap
                                        val c = if (v >= 128) {
                                            val t = (v - 128) / 127f
                                            Color(red = 0.1f, green = 0.55f + 0.4f * t, blue = 0.7f + 0.3f * t)
                                        } else {
                                            val t = (127 - v) / 127f
                                            Color(red = 0.25f + 0.7f * t, green = 0.15f, blue = 0.35f + 0.35f * t)
                                        }
                                        drawRect(
                                            color = c,
                                            topLeft = Offset(x * cellW, y * cellH),
                                            size = Size(cellW - 1f, cellH - 1f)
                                        )
                                    }
                                }
                            }
                        } else {
                            Text(
                                "Demodulated 16×16 ΔCb/ΔCr Matrix Preview\n(Tap Start Camera2 or Synthetic Test)",
                                fontSize = 12.sp,
                                color = Color(0xFF6B7280)
                            )
                        }
                    }

                    if (opt.recoveredHex.isNotBlank()) {
                        Text("Recovered 256-bit Chrominance Matrix (Hex):", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            opt.recoveredHex,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = Color(0xFF34D399),
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF0B0F14), RoundedCornerShape(6.dp))
                                .padding(8.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WatchDissectorsTab(state: MainUiState, vm: MainViewModel) {
    val ws = state.appleWatch
    val layers = listOf("MAGNET", "NRLP", "ESP", "ALLOY", "SHOES", "H4")

    LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Rust WatchWitch Wire Dissectors", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(
                        "Inspect & craft canonical Magnet (CID 0x003A), NRLP, NetworkRelay/ESP, Alloy (TCP 61314/61315), Shoes (TCP 62742), and H4 HCI frames in zero-panic Rust.",
                        fontSize = 12.sp,
                        color = Color(0xFF9CA3AF)
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    ) {
                        layers.forEach { layer ->
                            FilterChip(
                                selected = ws.dissectorLayer == layer,
                                onClick = { vm.setWatchDissectorLayer(layer) },
                                label = { Text(layer, fontSize = 11.sp) }
                            )
                        }
                    }

                    OutlinedTextField(
                        value = ws.dissectorHexInput,
                        onValueChange = { vm.setWatchDissectorHex(it) },
                        label = { Text("Wire Frame Hex (${ws.dissectorLayer})") },
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = { vm.loadSampleWatchLayerPacket(ws.dissectorLayer) },
                            modifier = Modifier.weight(1f)
                        ) { Text("Load Sample", fontSize = 12.sp) }
                        Button(
                            onClick = { vm.dissectCurrentWatchPacket() },
                            modifier = Modifier.weight(1f)
                        ) { Text("Dissect via Rust", fontSize = 12.sp) }
                    }

                    Text(
                        ws.dissectorOutput,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = Color(0xFF34D399),
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF0B0F14), RoundedCornerShape(8.dp))
                            .padding(10.dp)
                    )
                }
            }
        }
    }
}
