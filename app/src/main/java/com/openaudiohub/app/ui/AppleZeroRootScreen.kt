package com.openaudiohub.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openaudiohub.app.apple.AppleZeroRootUiState
import com.openaudiohub.app.apple.AuracastBroadcastEntry
import com.openaudiohub.app.apple.TrackedBleDevice
import kotlin.math.roundToInt

@Composable
fun AppleZeroRootScreen(state: MainUiState, vm: MainViewModel) {
    val hub = state.appleZeroRoot
    var subTab by remember { mutableIntStateOf(0) }
    val tabs = listOf("AirPods", "HID Remote", "Tap Drop", "Radar & Audio")

    Column(modifier = Modifier.fillMaxSize()) {
        // Header badge highlighting the exact zero-root/zero-cable/zero-Apple-app invariant
        Surface(
            color = Color(0xFF132230),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.VerifiedUser, null, tint = Color(0xFF34D399), modifier = Modifier.size(18.dp))
                Text(
                    "100% Stock Android • Zero Root • Zero ADB • Zero Cables • Zero App on Apple Side",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFFD1FAE5)
                )
            }
        }

        TabRow(selectedTabIndex = subTab, containerColor = Color(0xFF1A212B)) {
            tabs.forEachIndexed { idx, title ->
                Tab(
                    selected = subTab == idx,
                    onClick = { subTab = idx },
                    text = { Text(title, fontSize = 12.sp, maxLines = 1) }
                )
            }
        }

        when (subTab) {
            0 -> AirPodsZeroRootTab(hub, vm)
            1 -> AppleHidRemoteTab(hub, vm)
            2 -> TapDropLocalAirDropTab(hub, vm)
            3 -> TrackerAndAuracastTab(hub, vm)
        }
    }
}

@Composable
private fun AirPodsZeroRootTab(hub: AppleZeroRootUiState, vm: MainViewModel) {
    val ap = hub.airPods
    val apex = hub.apexVerdict

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Runtime /apex/com.android.bt Verdict Card
        if (apex != null) {
            item {
                val accent = if (apex.unrootedAapLikelySupported) Color(0xFF34D399) else Color(0xFFFBBF24)
                Card(
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1A212B)),
                    modifier = Modifier.fillMaxWidth().border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(apex.verdictTitle, fontWeight = FontWeight.Bold, color = accent, fontSize = 13.sp)
                        Text(apex.verdictDetail, fontSize = 11.sp, color = Color(0xFFCBD5E1))
                    }
                }
            }
        }

        // Controls Card
        item {
            Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(ap.modelName, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (ap.macAddress.isNotBlank()) "${ap.macAddress} • ${ap.rssiDbm} dBm • Model ${ap.modelIdHex}"
                        else hub.airPodsStatus,
                        fontSize = 12.sp,
                        color = Color(0xFF94A3B8)
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { if (hub.airPodsScanning) vm.stopAirPodsBleScan() else vm.startAirPodsBleScan() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(if (hub.airPodsScanning) Icons.Default.Stop else Icons.Default.BluetoothSearching, null)
                            Spacer(Modifier.width(6.dp))
                            Text(if (hub.airPodsScanning) "Stop BLE" else "Scan AirPods")
                        }
                        OutlinedButton(
                            onClick = { vm.connectAirPodsAap() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (ap.aapConnected) "AAP Live" else "Connect AAP")
                        }
                    }

                    TextButton(onClick = { vm.simulateAirPodsPro2UsbC() }) {
                        Text("Load Offline Preview (AirPods Pro 2 USB-C)")
                    }
                }
            }
        }

        // Split Battery & In-Ear Telemetry Card
        item {
            Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Live Telemetry (BLE 0x004C/0x07 + AAP)", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        BatteryMiniBox("Left", ap.leftPercent, ap.leftCharging, ap.leftInEar, Modifier.weight(1f))
                        if (!ap.isSingleHeadset) {
                            BatteryMiniBox("Right", ap.rightPercent, ap.rightCharging, ap.rightInEar, Modifier.weight(1f))
                            BatteryMiniBox("Case", ap.casePercent, ap.caseCharging, ap.lidOpen, Modifier.weight(1f), extraTag = if (ap.lidOpen) "Lid Open" else "Closed")
                        }
                    }
                }
            }
        }

        // Unrooted AAP Listening Mode & Conversation Awareness
        item {
            Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("AAP Listening Modes (PSM 0x1001)", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                    val modes = listOf(1 to "Off", 2 to "ANC", 3 to "Transparency", 4 to "Adaptive")
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        modes.forEach { (code, label) ->
                            val selected = ap.listeningMode.equals(label, ignoreCase = true)
                            FilterChip(
                                selected = selected,
                                onClick = { vm.setAirPodsListeningMode(code, label) },
                                label = { Text(label, fontSize = 11.sp) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("Conversation Awareness", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                            Text("Auto-lowers volume when you speak", fontSize = 11.sp, color = Color(0xFF94A3B8))
                        }
                        Switch(
                            checked = ap.conversationAwareness,
                            onCheckedChange = { vm.setAirPodsConversationAwareness(it) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BatteryMiniBox(
    label: String,
    pct: Int?,
    charging: Boolean,
    activeFlag: Boolean,
    modifier: Modifier,
    extraTag: String? = null
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF101720))
            .padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(label, fontSize = 12.sp, color = Color(0xFF94A3B8))
        Text(
            text = pct?.let { "$it%" } ?: "—",
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = if (charging) Color(0xFF34D399) else Color(0xFFE6EDF3)
        )
        val sub = extraTag ?: when {
            charging -> "Charging"
            activeFlag -> "In Ear"
            else -> "Idle"
        }
        Text(sub, fontSize = 11.sp, color = if (activeFlag || charging) Color(0xFF38BDF8) else Color(0xFF64748B))
    }
}

@Composable
private fun AppleHidRemoteTab(hub: AppleZeroRootUiState, vm: MainViewModel) {
    val clipboard = LocalClipboardManager.current

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // HID Registration & Host Picker
        item {
            Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Zero-App Apple HID Remote (API 28+)", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(hub.hidStatus, fontSize = 12.sp, color = Color(0xFF94A3B8))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { if (hub.hidRegistered) vm.stopAppleHid() else vm.startAppleHid() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(if (hub.hidRegistered) Icons.Default.Stop else Icons.Default.Keyboard, null)
                            Spacer(Modifier.width(6.dp))
                            Text(if (hub.hidRegistered) "Stop HID" else "Start HID Mode")
                        }
                        OutlinedButton(onClick = { vm.refreshHidBondedHosts() }) {
                            Text("Refresh Hosts")
                        }
                    }

                    if (hub.hidBondedHosts.isNotEmpty()) {
                        Text("Tap a paired iPhone / iPad / Mac / Apple TV to connect:", fontSize = 11.sp, color = Color(0xFF94A3B8))
                        hub.hidBondedHosts.take(6).forEach { host ->
                            OutlinedButton(
                                onClick = { vm.connectAppleHidHost(host.macAddress) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    if (host.isConnected) "● Connected: ${host.name}" else "Connect -> ${host.name} (${host.macAddress})",
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                }
            }
        }

        // Camera Shutter & Media Deck
        item {
            Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("iPhone Camera Shutter & Media Deck", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                    Button(
                        onClick = { vm.sendHidConsumer("SHUTTER") },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF38BDF8)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.CameraAlt, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Snap iPhone / Watch Camera (HID Vol+)", color = Color(0xFF081018), fontWeight = FontWeight.Bold)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { vm.sendHidConsumer("PREV") }, modifier = Modifier.weight(1f)) { Text("Prev") }
                        OutlinedButton(onClick = { vm.sendHidConsumer("PLAY_PAUSE") }, modifier = Modifier.weight(1f)) { Text("Play/Pause") }
                        OutlinedButton(onClick = { vm.sendHidConsumer("NEXT") }, modifier = Modifier.weight(1f)) { Text("Next") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { vm.sendHidConsumer("VOL_DOWN") }, modifier = Modifier.weight(1f)) { Text("Vol -") }
                        OutlinedButton(onClick = { vm.sendHidConsumer("MUTE") }, modifier = Modifier.weight(1f)) { Text("Mute") }
                        OutlinedButton(onClick = { vm.sendHidConsumer("SIRI") }, modifier = Modifier.weight(1f)) { Text("Siri") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { vm.sendHidShortcut("CMD_SPACE") }, modifier = Modifier.weight(1f)) { Text("⌘ Spotlight", fontSize = 11.sp) }
                        OutlinedButton(onClick = { vm.sendHidShortcut("CMD_H") }, modifier = Modifier.weight(1f)) { Text("⌘ Home", fontSize = 11.sp) }
                        OutlinedButton(onClick = { vm.sendHidShortcut("ENTER") }, modifier = Modifier.weight(1f)) { Text("Enter", fontSize = 11.sp) }
                    }
                }
            }
        }

        // Universal Clipboard -> Keystroke Push
        item {
            Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Push Clipboard / OTP / URL into iPhone or Mac", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                    OutlinedTextField(
                        value = hub.hidClipboardDraft,
                        onValueChange = { vm.setHidClipboardDraft(it) },
                        placeholder = { Text("Paste text, 2FA code, or URL to type into Apple device...") },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 3
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = {
                                val clip = clipboard.getText()?.text.orEmpty()
                                if (clip.isNotBlank()) vm.setHidClipboardDraft(clip)
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Paste Android Clip") }
                        Button(
                            onClick = { vm.pushHidClipboardText() },
                            modifier = Modifier.weight(1f)
                        ) { Text("Type to Apple") }
                    }
                }
            }
        }

        // Interactive Trackpad for iPad / Mac / Apple TV
        item {
            Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Trackpad (iPad / Mac / Apple TV)", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(145.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF0E151F))
                            .border(1.dp, Color(0xFF334155), RoundedCornerShape(12.dp))
                            .pointerInput(Unit) {
                                detectTapGestures(
                                    onTap = {
                                        vm.sendHidTrackpad(1, 0, 0)
                                        vm.sendHidTrackpad(0, 0, 0)
                                    }
                                )
                            }
                            .pointerInput(Unit) {
                                detectDragGestures { change, dragAmount ->
                                    change.consume()
                                    val dx = (dragAmount.x * 0.8f).roundToInt().coerceIn(-127, 127)
                                    val dy = (dragAmount.y * 0.8f).roundToInt().coerceIn(-127, 127)
                                    if (dx != 0 || dy != 0) vm.sendHidTrackpad(0, dx, dy)
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Drag to move cursor • Tap to click", color = Color(0xFF64748B), fontSize = 13.sp)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { vm.sendHidTrackpad(1, 0, 0); vm.sendHidTrackpad(0, 0, 0) }, modifier = Modifier.weight(1f)) { Text("Left Click") }
                        OutlinedButton(onClick = { vm.sendHidTrackpad(2, 0, 0); vm.sendHidTrackpad(0, 0, 0) }, modifier = Modifier.weight(1f)) { Text("Right Click") }
                    }
                }
            }
        }
    }
}

@Composable
private fun TapDropLocalAirDropTab(hub: AppleZeroRootUiState, vm: MainViewModel) {
    val clipboard = LocalClipboardManager.current
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.stageOutboundDropFile(uri)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Zero-App Local AirDrop & NameDrop", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(hub.dropStatus, fontSize = 12.sp, color = Color(0xFF94A3B8))

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { if (hub.dropServerRunning) vm.stopLocalDropServer() else vm.startLocalDropServer() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(if (hub.dropServerRunning) Icons.Default.Stop else Icons.Default.Wifi, null)
                            Spacer(Modifier.width(6.dp))
                            Text(if (hub.dropServerRunning) "Stop Drop" else "Start Local Drop")
                        }
                        OutlinedButton(
                            onClick = { filePicker.launch(arrayOf("*/*")) },
                            enabled = hub.dropServerRunning,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.AttachFile, null)
                            Spacer(Modifier.width(4.dp))
                            Text("Share File")
                        }
                    }

                    if (hub.dropServerRunning) {
                        Surface(
                            color = Color(0xFF0E1722),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Open on iPhone / iPad / Mac Safari (same Wi-Fi or Android Hotspot):", fontSize = 11.sp, color = Color(0xFF94A3B8))
                                Text(hub.dropSessionUrl, fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = Color(0xFF38BDF8))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("NFC Type 4 NDEF Tag (Tap iPhone back)", fontSize = 12.sp, modifier = Modifier.weight(1f))
                                    Switch(
                                        checked = hub.dropNfcHceActive,
                                        onCheckedChange = { vm.setDropNfcEnabled(it) }
                                    )
                                }
                                Text(
                                    "AID D2760000850101 • NFC Taps Served: ${hub.dropNfcTapCount}",
                                    fontSize = 11.sp,
                                    color = Color(0xFF34D399)
                                )
                                OutlinedButton(
                                    onClick = { clipboard.setText(AnnotatedString(hub.dropSessionUrl)) },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("Copy Session URL") }
                            }
                        }
                    }
                }
            }
        }

        // Bidirectional LAN Clipboard
        item {
            Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Bidirectional Safari Clipboard", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                    OutlinedTextField(
                        value = hub.dropSharedClipboard,
                        onValueChange = { vm.updateLocalDropClipboard(it) },
                        placeholder = { Text("Text here appears instantly in iPhone Safari; text pushed from iPhone appears here...") },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 3
                    )
                    OutlinedButton(
                        onClick = { clipboard.setText(AnnotatedString(hub.dropSharedClipboard)) },
                        enabled = hub.dropSharedClipboard.isNotBlank()
                    ) { Text("Copy to Android Clipboard") }
                }
            }
        }

        // Staged & Received Files
        if (hub.dropFiles.isNotEmpty()) {
            item {
                Text("Transfer History (${hub.dropFiles.size})", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = Color(0xFF94A3B8))
            }
            items(hub.dropFiles, key = { it.id }) { f ->
                Card(shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(f.name, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            Text(
                                "${if (f.direction == "INBOUND") "From iPhone" else "From Android"} • ${(f.sizeBytes / 1024).coerceAtLeast(1)} KB",
                                fontSize = 11.sp,
                                color = Color(0xFF94A3B8)
                            )
                        }
                        Icon(
                            if (f.direction == "INBOUND") Icons.Default.Download else Icons.Default.Upload,
                            null,
                            tint = if (f.direction == "INBOUND") Color(0xFF34D399) else Color(0xFF38BDF8)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackerAndAuracastTab(hub: AppleZeroRootUiState, vm: MainViewModel) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("AirTag 1/2 + IETF DULT + Auracast Radar", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(hub.radarStatus, fontSize = 12.sp, color = Color(0xFF94A3B8))
                    Text(
                        "Phone Motion Epochs: ${hub.phoneMotionEvents} • Trackers: ${hub.trackers.size} • Auracast: ${hub.auracastStreams.size}",
                        fontSize = 11.sp,
                        color = Color(0xFF38BDF8)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { if (hub.radarScanning) vm.stopRadarScan() else vm.startRadarScan() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(if (hub.radarScanning) Icons.Default.Stop else Icons.Default.Radar, null)
                            Spacer(Modifier.width(6.dp))
                            Text(if (hub.radarScanning) "Stop Radar" else "Start Radar")
                        }
                        OutlinedButton(onClick = { vm.loadRadarPreviewSamples() }) {
                            Text("Preview Samples")
                        }
                    }
                }
            }
        }

        if (hub.trackers.isNotEmpty()) {
            item {
                Text("Detected Trackers (AirTag / DULT 0xFCB2 / Find Hub / SmartTag / Tile)", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = Color(0xFFF87171))
            }
            items(hub.trackers, key = { it.key }) { t ->
                TrackerCard(t, onRing = { vm.ringSeparatedTracker(t) })
            }
        }

        if (hub.auracastStreams.isNotEmpty()) {
            item {
                Text("Auracast LE Audio Public Broadcasts (0x1856)", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = Color(0xFF34D399))
            }
            items(hub.auracastStreams, key = { it.macAddress }) { a ->
                AuracastCard(a)
            }
        }

        if (hub.continuityFeed.isNotEmpty()) {
            item {
                Text("Nearby Apple Continuity Feed (0x004C)", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = Color(0xFF94A3B8))
            }
            items(hub.continuityFeed.take(10), key = { it.macAddress }) { c ->
                Card(shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("${c.tlvLabel} • ${c.modelHint}", fontWeight = FontWeight.Medium, fontSize = 12.sp)
                            Text("${c.macAddress} • ${c.rawHex}", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = Color(0xFF94A3B8))
                        }
                        Text("${c.rssiDbm} dBm", fontSize = 12.sp, color = Color(0xFF38BDF8))
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackerCard(t: TrackedBleDevice, onRing: () -> Unit) {
    val alertColor = when {
        t.separatedFromOwner && t.seenAcrossMotion -> Color(0xFFEF4444)
        t.separatedFromOwner -> Color(0xFFF59E0B)
        else -> Color(0xFF38BDF8)
    }
    val warmth = ((t.smoothedRssiDbm + 95f) / 55f).coerceIn(0.05f, 1f)
    Card(
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().border(1.dp, alertColor.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(t.deviceKind, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = alertColor)
                Text(
                    if (t.separatedFromOwner) "SEPARATED (SEP)" else "Near Owner",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = alertColor
                )
            }
            Text("${t.ecosystemLabel} • Battery: ${t.batteryState} • Seen ${t.seenCount}x", fontSize = 11.sp, color = Color(0xFFCBD5E1))
            if (t.seenAcrossMotion) {
                Text("ALERT: Tracker remained close across phone movement!", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFCA5A5))
            }
            Text(
                "Hot/Cold RSSI: ${t.smoothedRssiDbm.roundToInt()} dBm • MAC ${t.macAddress}",
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = Color(0xFF94A3B8)
            )
            LinearProgressIndicator(
                progress = { warmth },
                color = alertColor,
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
            )
            if (t.ringStatus != null) {
                Text(t.ringStatus, fontSize = 11.sp, color = Color(0xFF34D399))
            }
            if (t.canNonOwnerRing) {
                OutlinedButton(onClick = onRing, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.NotificationsActive, null)
                    Spacer(Modifier.width(6.dp))
                    Text("Ring Separated Tracker (GATT 0xAF / DULT)")
                }
            }
        }
    }
}

@Composable
private fun AuracastCard(a: AuracastBroadcastEntry) {
    Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(a.broadcastName, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text("${a.rssiDbm} dBm", fontSize = 12.sp, color = Color(0xFF34D399))
            }
            val tags = buildList {
                add(if (a.encrypted) "Encrypted (Code Req)" else "Public Open Stream")
                if (a.highQuality) add("LC3 48kHz HQ")
                if (a.standardQuality) add("LC3 16/24kHz SQ")
            }.joinToString(" • ")
            Text(tags, fontSize = 11.sp, color = Color(0xFF94A3B8))
            Text("Source ${a.macAddress}", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = Color(0xFF64748B))
        }
    }
}
