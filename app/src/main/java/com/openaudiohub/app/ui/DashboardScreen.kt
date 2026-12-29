package com.openaudiohub.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openaudiohub.app.audio.AudioDspEngine
import com.openaudiohub.app.data.AncMode
import com.openaudiohub.app.data.BatteryTelemetry
import com.openaudiohub.app.drivers.CommandMaturity
import com.openaudiohub.app.drivers.DriverRegistry

@Composable
fun DashboardScreen(state: MainUiState, vm: MainViewModel, onBrowseDb: () -> Unit) {
    val active = state.activeDevice
    val model = active?.matchedModel

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Multi-device switcher row when > 1 BT/USB device is connected
        if (state.connectedDevices.size > 1) {
            item {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    state.connectedDevices.forEach { dev ->
                        FilterChip(
                            selected = dev.macAddress == active?.macAddress,
                            onClick = { vm.selectConnectedDevice(dev) },
                            label = { Text(dev.btName, maxLines = 1) }
                        )
                    }
                }
            }
        }

        // Active Device Header + L/R/Case Battery Rings
        item {
            Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = active?.btName ?: "No Headset Connected",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            if (active != null) {
                                val driver = DriverRegistry.resolve(model?.protocolFamily ?: "STANDARD_BLE_HFP")
                                Text(
                                    "Driver: ${driver.displayName}",
                                    color = MaterialTheme.colorScheme.primary,
                                    fontSize = 13.sp
                                )
                            }
                        }
                        if (active != null) {
                            OutlinedButton(
                                onClick = { vm.openRebindPicker(true) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text(if (active.isManualOverride) "Pinned" else "Rebind", fontSize = 11.sp)
                            }
                        }
                    }

                    if (active != null) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.horizontalScroll(rememberScrollState())
                        ) {
                            AssistChip(onClick = {}, label = { Text(active.activeCodec, fontSize = 11.sp) })
                            AssistChip(onClick = {}, label = { Text(active.transportType, fontSize = 11.sp) })
                            AssistChip(
                                onClick = {},
                                label = {
                                    Text(
                                        if (state.rustNativeLoaded) "Rust Core JNI" else "Kotlin Preview",
                                        fontSize = 11.sp,
                                        color = if (state.rustNativeLoaded) Color(0xFF34D399) else Color(0xFFFBBF24)
                                    )
                                }
                            )
                            if (active.isSimulated) {
                                AssistChip(
                                    onClick = {},
                                    label = { Text("Preview Mode", fontSize = 11.sp, color = Color(0xFFFBBF24)) }
                                )
                            }
                        }

                        // L / R / Case Circular Battery Rings
                        BatteryRingsRow(active.battery)
                    } else {
                        Text(
                            "Pair any Bluetooth headset, plug in a 2.4 GHz USB-C gaming dongle, or preview any of the 501 verified models from the Database tab.",
                            fontSize = 13.sp,
                            color = Color(0xFF9CA3AF)
                        )
                        Button(onClick = onBrowseDb) { Text("Browse 501 Models") }
                    }
                }
            }
        }

        if (model != null) {
            // ANC / Transparency Control Card
            item {
                val driver = DriverRegistry.resolve(model.protocolFamily)
                Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Noise Control (ANC / Ambient)", fontWeight = FontWeight.SemiBold)
                            if (driver.maturity == CommandMaturity.EXPERIMENTAL) {
                                Text(
                                    "EXPERIMENTAL",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFFFBBF24)
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            AncMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = state.currentAncMode == mode,
                                    onClick = { vm.setAncMode(mode) },
                                    label = { Text(mode.label, maxLines = 1, fontSize = 12.sp) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        if (state.currentAncMode == AncMode.TRANSPARENCY && model.hasTransparency) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Ambient Level", fontSize = 12.sp, modifier = Modifier.width(96.dp))
                                Slider(
                                    value = state.ambientLevel.toFloat(),
                                    onValueChange = { vm.setAmbientLevel(it.toInt()) },
                                    valueRange = 0f..20f,
                                    modifier = Modifier.weight(1f)
                                )
                                Text("${state.ambientLevel}/20", fontSize = 12.sp, modifier = Modifier.width(40.dp))
                            }
                        }
                        Text("Hardware ANC: ${model.anc}", fontSize = 12.sp, color = Color(0xFF9CA3AF))
                    }
                }
            }

            // 10-Band Parametric EQ Graph & DynamicsProcessing DSP Card
            item {
                Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column {
                                Text("10-Band Parametric EQ (DynamicsProcessing)", fontWeight = FontWeight.SemiBold)
                                Text(
                                    "${state.eqPresetLabel} • -1 dB Limiter • ${state.dspSessionLabel}",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Switch(checked = state.dspEnabled, onCheckedChange = { vm.setDspEnabled(it) })
                        }

                        // Live Frequency Response Curve Canvas
                        ParametricEqGraph(
                            bandsDb = state.eqBandsDb,
                            modifier = Modifier.fillMaxWidth().height(110.dp)
                        )

                        // AutoEQ & Classic Presets
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.horizontalScroll(rememberScrollState())
                        ) {
                            AssistChip(
                                onClick = { vm.applyAutoEqTarget("HARMAN") },
                                label = { Text("AutoEQ Harman 2019", fontSize = 11.sp) }
                            )
                            AssistChip(
                                onClick = { vm.applyAutoEqTarget("IEF") },
                                label = { Text("AutoEQ IEF Neutral", fontSize = 11.sp) }
                            )
                            AssistChip(
                                onClick = { vm.applyEqPreset(0, "Flat", List(10) { 0f }, 0f) },
                                label = { Text("Flat", fontSize = 11.sp) }
                            )
                            AssistChip(
                                onClick = {
                                    vm.applyEqPreset(1, "Bass Boost", listOf(5.5f, 4.5f, 3.0f, 1.5f, 0f, 0f, 0.5f, 1f, 1.5f, 1f))
                                },
                                label = { Text("Bass Boost", fontSize = 11.sp) }
                            )
                            AssistChip(
                                onClick = {
                                    vm.applyEqPreset(2, "Vocal", listOf(-2f, -1.5f, -0.5f, 1f, 2.5f, 3.5f, 3f, 2f, 0.5f, 0f))
                                },
                                label = { Text("Vocal", fontSize = 11.sp) }
                            )
                            AssistChip(
                                onClick = {
                                    vm.applyEqPreset(3, "V-Shape", listOf(4.5f, 3.5f, 1.5f, -0.5f, -2f, -1.5f, 0.5f, 2.5f, 3.5f, 4f))
                                },
                                label = { Text("V-Shape", fontSize = 11.sp) }
                            )
                        }

                        // Session 0 vs App-Attached Toggle
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Global Mix (Session 0)", fontSize = 12.sp, color = Color(0xFF9CA3AF))
                            Switch(
                                checked = state.dspGlobalSession0,
                                onCheckedChange = { vm.setDspGlobalSession0(it) }
                            )
                        }

                        // 10 ISO Band Sliders
                        AudioDspEngine.BAND_LABELS.forEachIndexed { idx, label ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("${label}Hz", modifier = Modifier.width(50.dp), fontSize = 11.sp)
                                Slider(
                                    value = state.eqBandsDb.getOrElse(idx) { 0f },
                                    onValueChange = { vm.updateEqBand(idx, it) },
                                    valueRange = -12f..12f,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    "%+.1f".format(state.eqBandsDb.getOrElse(idx) { 0f }),
                                    modifier = Modifier.width(42.dp),
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }
                }
            }

            // Hardware Gesture Cheat-Sheet
            item {
                Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("On-Device Control Cheat-Sheet", fontWeight = FontWeight.SemiBold)
                        Text("Hardware: ${model.controlHardware}", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
                        Text(model.controlMapping, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun BatteryRingsRow(battery: BatteryTelemetry) {
    val rings = buildList {
        if (battery.hasSplitBuds()) {
            battery.left?.let { add("Left" to it) }
            battery.right?.let { add("Right" to it) }
            battery.case?.let { add("Case" to it) }
        } else {
            battery.single?.let { add("Headset" to it) }
        }
    }
    if (rings.isEmpty()) return

    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.SpaceEvenly
    ) {
        rings.forEach { (label, pct) ->
            BatteryRing(label = label, percent = pct)
        }
    }
}

@Composable
private fun BatteryRing(label: String, percent: Int) {
    val ringColor = when {
        percent >= 50 -> Color(0xFF34D399)
        percent >= 20 -> Color(0xFFFBBF24)
        else -> Color(0xFFF87171)
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(58.dp)) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val stroke = 6.dp.toPx()
                val arcSize = Size(size.width - stroke, size.height - stroke)
                val topLeft = Offset(stroke / 2, stroke / 2)
                drawArc(
                    color = Color(0xFF2B3440),
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round)
                )
                drawArc(
                    color = ringColor,
                    startAngle = -90f,
                    sweepAngle = 360f * (percent.coerceIn(0, 100) / 100f),
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round)
                )
            }
            Text("$percent%", fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(2.dp))
        Text(label, fontSize = 11.sp, color = Color(0xFF9CA3AF))
    }
}

@Composable
private fun ParametricEqGraph(bandsDb: List<Float>, modifier: Modifier = Modifier) {
    val accent = MaterialTheme.colorScheme.primary
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val midY = h / 2f

        // Zero dB center line + +/-6 dB gridlines
        drawLine(Color(0xFF334155), Offset(0f, midY), Offset(w, midY), strokeWidth = 1.5f)
        drawLine(Color(0xFF1E293B), Offset(0f, h * 0.25f), Offset(w, h * 0.25f), strokeWidth = 1f)
        drawLine(Color(0xFF1E293B), Offset(0f, h * 0.75f), Offset(w, h * 0.75f), strokeWidth = 1f)

        if (bandsDb.isEmpty()) return@Canvas
        val stepX = w / (bandsDb.size - 1).coerceAtLeast(1)
        val pts = bandsDb.mapIndexed { i, db ->
            val x = i * stepX
            val y = midY - (db.coerceIn(-12f, 12f) / 12f) * (h * 0.44f)
            Offset(x, y)
        }

        val path = Path().apply {
            moveTo(pts.first().x, pts.first().y)
            for (i in 0 until pts.size - 1) {
                val p0 = pts[i]
                val p1 = pts[i + 1]
                val cx = (p0.x + p1.x) / 2f
                cubicTo(cx, p0.y, cx, p1.y, p1.x, p1.y)
            }
        }
        drawPath(path, color = accent, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round))
        pts.forEach { p ->
            drawCircle(color = accent, radius = 3.5.dp.toPx(), center = p)
        }
    }
}
