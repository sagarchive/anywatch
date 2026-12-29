package com.openaudiohub.app.ui

import androidx.compose.foundation.clickable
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openaudiohub.app.data.HeadphoneModel

@Composable
fun DatabaseExplorerScreen(state: MainUiState, vm: MainViewModel) {
    val models = remember(
        state.searchQuery,
        state.selectedBrand,
        state.selectedFormFactor,
        state.selectedFilter,
        state.database
    ) {
        vm.filteredModels()
    }
    var showBrandDialog by remember { mutableStateOf(false) }

    val formFactors = listOf(
        "ALL" to "All Forms",
        "TWS" to "TWS",
        "OVER_EAR" to "Over-Ear",
        "ON_EAR" to "On-Ear",
        "WIRED_IEM" to "Wired IEM",
        "OPEN_EAR" to "Open-Ear",
        "GAMING" to "Gaming"
    )

    val filters = listOf(
        "ALL" to "All Features",
        "WIRELESS" to "Wireless",
        "WIRED" to "Wired",
        "USB_DONGLE" to "USB Dongle",
        "ANC" to "ANC",
        "TRANSPARENCY" to "Ambient",
        "SPATIAL" to "Spatial",
        "HEAD_TRACKING" to "Head Track",
        "LDAC" to "LDAC",
        "APTX_LOSSLESS" to "aptX Lossless",
        "LHDC" to "LHDC",
        "LC3" to "LC3"
    )

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        // Side-by-side comparison tray
        if (state.compareModelA != null) {
            Card(
                shape = RoundedCornerShape(10.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B)),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val a = state.compareModelA.modelName
                    val b = state.compareModelB?.modelName ?: "Select 2nd model"
                    Text(
                        "Compare: $a vs $b",
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (state.compareModelB != null) {
                            Button(
                                onClick = { vm.openCompareScreen(true) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                            ) {
                                Text("Compare", fontSize = 11.sp)
                            }
                        }
                        TextButton(onClick = { vm.clearCompare() }) {
                            Text("Clear", fontSize = 11.sp)
                        }
                    }
                }
            }
        }

        // Instant Search across canonical names, SKUs, and 1,224 expanded aliases
        OutlinedTextField(
            value = state.searchQuery,
            onValueChange = { vm.setSearchQuery(it) },
            placeholder = { Text("Search 65 brands, 501 models, aliases, codecs...") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = {
                if (state.searchQuery.isNotEmpty()) {
                    IconButton(onClick = { vm.setSearchQuery("") }) {
                        Icon(Icons.Default.Clear, "Clear")
                    }
                }
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
        )

        // Brand Picker + Form Factor Chips
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(
                selected = state.selectedBrand != null,
                onClick = { showBrandDialog = true },
                label = { Text(state.selectedBrand ?: "Brand: All (65)", fontSize = 12.sp) }
            )
            formFactors.forEach { (key, label) ->
                FilterChip(
                    selected = state.selectedFormFactor == key,
                    onClick = { vm.setSelectedFormFactor(key) },
                    label = { Text(label, fontSize = 12.sp) }
                )
            }
        }

        // Capability & Codec Chips
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            filters.forEach { (key, label) ->
                FilterChip(
                    selected = state.selectedFilter == key,
                    onClick = { vm.setSelectedFilter(key) },
                    label = { Text(label, fontSize = 12.sp) }
                )
            }
        }

        Text(
            "Showing ${models.size} models",
            fontSize = 12.sp,
            color = Color(0xFF9CA3AF),
            modifier = Modifier.padding(bottom = 6.dp)
        )

        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
            items(models, key = { it.id }) { m ->
                val isComparing = state.compareModelA?.id == m.id || state.compareModelB?.id == m.id
                Card(
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().clickable { vm.openModelDetail(m) }
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "${m.brand} — ${m.modelName}",
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(m.year, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                            IconButton(
                                onClick = { vm.toggleCompareModel(m) },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    Icons.Default.CompareArrows,
                                    contentDescription = "Compare",
                                    tint = if (isComparing) Color(0xFF34D399) else Color(0xFF6B7280),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        Text(m.formFactor, fontSize = 12.sp, color = Color(0xFF9CA3AF), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (m.hasAnc) Text("ANC", fontSize = 11.sp, color = Color(0xFF34D399))
                            if (m.hasSpatial) Text("Spatial", fontSize = 11.sp, color = Color(0xFFA78BFA))
                            if (m.hasHeadTracking) Text("HeadTrack", fontSize = 11.sp, color = Color(0xFFF472B6))
                            if (m.hasUsbDongle) Text("2.4GHz", fontSize = 11.sp, color = Color(0xFFFBBF24))
                            if (m.codecs.isNotEmpty()) {
                                Text(m.codecs.take(4).joinToString(" • "), fontSize = 11.sp, color = Color(0xFF38BDF8))
                            }
                        }
                    }
                }
            }
        }
    }

    if (showBrandDialog) {
        val brands = state.database?.brands.orEmpty()
        AlertDialog(
            onDismissRequest = { showBrandDialog = false },
            title = { Text("Filter by Brand (${brands.size})") },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                    item {
                        TextButton(
                            onClick = {
                                vm.setSelectedBrand(null)
                                showBrandDialog = false
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("All Brands", modifier = Modifier.fillMaxWidth())
                        }
                    }
                    items(brands, key = { it.id }) { b ->
                        TextButton(
                            onClick = {
                                vm.setSelectedBrand(b.name)
                                showBrandDialog = false
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("${b.name} (${b.modelCount})", modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showBrandDialog = false }) { Text("Close") }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelCompareScreen(
    modelA: HeadphoneModel,
    modelB: HeadphoneModel,
    onBack: () -> Unit
) {
    val rows = listOf(
        Triple("Brand & Year", "${modelA.brand} (${modelA.year})", "${modelB.brand} (${modelB.year})"),
        Triple("Form Factor", modelA.formFactor, modelB.formFactor),
        Triple("Protocol Driver", modelA.protocolFamily, modelB.protocolFamily),
        Triple("ANC", modelA.anc, modelB.anc),
        Triple("Transparency", modelA.transparency, modelB.transparency),
        Triple("Call NC / ENC", modelA.callNc, modelB.callNc),
        Triple("Spatial / Head Track", modelA.spatialAudio, modelB.spatialAudio),
        Triple("Codecs", modelA.codecs.joinToString(", ").ifBlank { "Wired / SBC" }, modelB.codecs.joinToString(", ").ifBlank { "Wired / SBC" }),
        Triple("Connectivity", modelA.connectivityCodecs, modelB.connectivityCodecs),
        Triple("Control Hardware", modelA.controlHardware, modelB.controlHardware),
        Triple("Control Mapping", modelA.controlMapping, modelB.controlMapping),
        Triple("Key Extras", modelA.keyExtras, modelB.keyExtras)
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Side-by-Side Comparison", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back") }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Card(modifier = Modifier.weight(1f)) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(modelA.brand, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                            Text(modelA.modelName, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        }
                    }
                    Card(modifier = Modifier.weight(1f)) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(modelB.brand, fontSize = 11.sp, color = MaterialTheme.colorScheme.secondary)
                            Text(modelB.modelName, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        }
                    }
                }
            }
            items(rows) { (label, valA, valB) ->
                Card(shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                            Text(valA.ifBlank { "—" }, fontSize = 12.sp, modifier = Modifier.weight(1f))
                            Text(valB.ifBlank { "—" }, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}
