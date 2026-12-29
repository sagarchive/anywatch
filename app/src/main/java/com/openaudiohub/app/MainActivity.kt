package com.openaudiohub.app

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.openaudiohub.app.data.HeadphoneModel
import com.openaudiohub.app.ui.AppleWatchScreen
import com.openaudiohub.app.ui.DashboardScreen
import com.openaudiohub.app.ui.DatabaseExplorerScreen
import com.openaudiohub.app.ui.MainViewModel
import com.openaudiohub.app.ui.ModelCompareScreen
import com.openaudiohub.app.ui.PacketLabScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val colorScheme = darkColorScheme(
                primary = Color(0xFF38BDF8),
                secondary = Color(0xFF818CF8),
                background = Color(0xFF0F1419),
                surface = Color(0xFF1A212B),
                onBackground = Color(0xFFE6EDF3),
                onSurface = Color(0xFFE6EDF3)
            )
            MaterialTheme(colorScheme = colorScheme) {
                OpenAudioHubApp()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpenAudioHubApp(vm: MainViewModel = viewModel()) {
    val state by vm.uiState.collectAsState()
    var activeTab by remember { mutableIntStateOf(0) }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { vm.refreshHardwareDevices() }

    LaunchedEffect(Unit) {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !vm.btManager.hasBluetoothPermission()) {
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (perms.isNotEmpty()) {
            permLauncher.launch(perms.toTypedArray())
        }
    }

    if (state.showCompareScreen && state.compareModelA != null && state.compareModelB != null) {
        ModelCompareScreen(
            modelA = state.compareModelA!!,
            modelB = state.compareModelB!!,
            onBack = { vm.openCompareScreen(false) }
        )
        return
    }

    if (state.selectedModelDetail != null) {
        ModelDetailScreen(
            model = state.selectedModelDetail!!,
            onBack = { vm.openModelDetail(null) },
            onLoadInDashboard = {
                vm.simulateConnectModel(it)
                vm.openModelDetail(null)
                activeTab = 0
            },
            onCompare = {
                vm.toggleCompareModel(it)
                vm.openModelDetail(null)
            }
        )
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("OpenAudioHub", fontWeight = FontWeight.Bold)
                        val count = state.database?.let {
                            "${it.brandCount} Brands • ${it.modelCount} Models • Offline"
                        } ?: "Loading DB..."
                        Text(count, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                    }
                },
                actions = {
                    IconButton(onClick = { vm.refreshHardwareDevices() }) {
                        Icon(Icons.Default.BluetoothSearching, contentDescription = "Scan BT & USB")
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = activeTab == 0,
                    onClick = { activeTab = 0 },
                    icon = { Icon(Icons.Default.Headphones, null) },
                    label = { Text("Audio", fontSize = 10.sp) }
                )
                NavigationBarItem(
                    selected = activeTab == 1,
                    onClick = { activeTab = 1 },
                    icon = { Icon(Icons.Default.Storage, null) },
                    label = { Text("Database", fontSize = 10.sp) }
                )
                NavigationBarItem(
                    selected = activeTab == 2,
                    onClick = { activeTab = 2 },
                    icon = { Icon(Icons.Default.DevicesOther, null) },
                    label = { Text("Apple Hub", fontSize = 10.sp) }
                )
                NavigationBarItem(
                    selected = activeTab == 3,
                    onClick = { activeTab = 3 },
                    icon = { Icon(Icons.Default.Watch, null) },
                    label = { Text("Watch", fontSize = 10.sp) }
                )
                NavigationBarItem(
                    selected = activeTab == 4,
                    onClick = { activeTab = 4 },
                    icon = { Icon(Icons.Default.Terminal, null) },
                    label = { Text("Lab", fontSize = 10.sp) }
                )
            }
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (state.isLoading) {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            } else {
                when (activeTab) {
                    0 -> DashboardScreen(state, vm, onBrowseDb = { activeTab = 1 })
                    1 -> DatabaseExplorerScreen(state, vm)
                    2 -> com.openaudiohub.app.ui.AppleZeroRootScreen(state, vm)
                    3 -> AppleWatchScreen(state, vm)
                    4 -> PacketLabScreen(state, vm)
                }
            }
        }
    }

    // Manual MAC / VID:PID -> Model ID Override Picker
    if (state.showRebindPicker) {
        var filter by remember { mutableStateOf("") }
        val allModels = state.database?.models.orEmpty()
        val matches = remember(filter, allModels) {
            val q = filter.trim().lowercase()
            if (q.isEmpty()) allModels.take(40)
            else allModels.filter {
                it.brand.lowercase().contains(q) ||
                    it.modelName.lowercase().contains(q) ||
                    it.aliases.any { a -> a.lowercase().contains(q) }
            }.take(40)
        }
        AlertDialog(
            onDismissRequest = { vm.openRebindPicker(false) },
            title = { Text("Pin Device to Model ID") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = filter,
                        onValueChange = { filter = it },
                        placeholder = { Text("Search brand or model...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    LazyColumn(modifier = Modifier.heightIn(max = 300.dp)) {
                        items(matches, key = { it.id }) { m ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { vm.bindActiveDeviceToModel(m) }
                                    .padding(vertical = 8.dp)
                            ) {
                                Text("${m.brand} — ${m.modelName}", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                Text("${m.id} • ${m.protocolFamily}", fontSize = 11.sp, color = Color(0xFF9CA3AF))
                            }
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { vm.clearActiveDeviceBinding() }) { Text("Reset Auto-Match") }
            },
            confirmButton = {
                TextButton(onClick = { vm.openRebindPicker(false) }) { Text("Close") }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelDetailScreen(
    model: HeadphoneModel,
    onBack: () -> Unit,
    onLoadInDashboard: (HeadphoneModel) -> Unit,
    onCompare: (HeadphoneModel) -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("${model.brand} ${model.modelName}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back") }
                },
                actions = {
                    IconButton(onClick = { onCompare(model) }) {
                        Icon(Icons.Default.CompareArrows, "Compare")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Button(onClick = { onLoadInDashboard(model) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.PlayArrow, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Load in Live Dashboard & Packet Lab")
                }
            }
            val rows = listOf(
                "Model / SKU" to model.modelNumber,
                "Searchable Aliases" to model.aliases.joinToString(" • "),
                "Form Factor" to model.formFactor,
                "Launch Year" to model.year,
                "Driver Protocol" to model.protocolFamily,
                "ANC" to model.anc,
                "Call NC / ENC" to model.callNc,
                "Transparency / Ambient" to model.transparency,
                "Control Hardware" to model.controlHardware,
                "Exact Control Mapping" to model.controlMapping,
                "Spatial / Head Tracking" to model.spatialAudio,
                "Connectivity & Codecs" to model.connectivityCodecs,
                "Key Extra Features" to model.keyExtras
            )
            items(rows) { (k, v) ->
                Card(shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(k, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(2.dp))
                        Text(v.ifBlank { "—" }, fontSize = 14.sp)
                    }
                }
            }
        }
    }
}
