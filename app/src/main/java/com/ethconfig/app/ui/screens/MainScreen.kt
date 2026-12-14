package com.ethconfig.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.http.SslError
import android.widget.Toast
import android.webkit.SslErrorHandler
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.ethconfig.app.net.EthernetHelper
import com.ethconfig.app.net.SshHelper
import com.ethconfig.app.ui.MainViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(viewModel: MainViewModel) {
    val state by viewModel.uiState.collectAsState()

    BackHandler(enabled = state.showWebView || state.showTools || state.showSsh) {
        if (state.showWebView) viewModel.setWebViewVisible(false)
        else if (state.showSsh) viewModel.setSshVisible(false)
        else if (state.showTools) viewModel.setToolsVisible(false)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when {
                            state.showWebView -> "🌍 Web Management"
                            state.showSsh -> "🔐 SSH Terminal"
                            state.showTools -> "🛠 Toolbox"
                            else -> "🌐 Ethernet Config"
                        },
                        fontWeight = FontWeight.Bold
                    )
                },
                navigationIcon = {
                    if (state.showWebView || state.showTools || state.showSsh) {
                        IconButton(onClick = {
                            if (state.showWebView) viewModel.setWebViewVisible(false)
                            else if (state.showSsh) viewModel.setSshVisible(false)
                            else viewModel.setToolsVisible(false)
                        }) {
                            Icon(Icons.Default.ArrowBack, "Back")
                        }
                    }
                },
                actions = {
                    if (!state.showWebView && !state.showTools && !state.showSsh) {
                        IconButton(onClick = { viewModel.refreshStatus() }) {
                            Icon(Icons.Default.Refresh, "Refresh")
                        }
                        IconButton(onClick = { viewModel.setToolsVisible(true) }) {
                            Icon(Icons.Default.Build, "Tools")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
            )
        }
    ) { padding ->
        Box(modifier = Modifier.padding(padding)) {
            when {
                state.showWebView -> {
                    WebViewScreen(
                        url = if (state.managementIp.startsWith("http")) state.managementIp else "http://${state.managementIp}"
                    )
                }
                state.showSsh -> {
                    SshScreen(viewModel, state.sshTargetHost)
                }
                state.showTools -> {
                    ToolsScreen(state, viewModel)
                }
                else -> {
                    MainContent(state, viewModel)
                }
            }
        }
    }
}

@Composable
private fun MainContent(state: MainViewModel.UiState, viewModel: MainViewModel) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item { StatusCard(state, viewModel) }
        item { InterfaceSelectionCard(state, viewModel) }
        item { ShizukuStatusCard(state, viewModel) }
        item { IpConfigCard(state, viewModel) }
        item { PresetsSection(state, viewModel) }
        item { Spacer(modifier = Modifier.height(16.dp)) }
    }
}

@Composable
private fun ToolsScreen(state: MainViewModel.UiState, viewModel: MainViewModel) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item { ContinuousPingCard(state, viewModel) }
        item { PortScanCard(state, viewModel) }
        item { IpScannerCard(state, viewModel) }
        item { Spacer(modifier = Modifier.height(16.dp)) }
    }
}

@Composable
private fun StatusCard(state: MainViewModel.UiState, viewModel: MainViewModel) {
    val status = state.networkStatus
    val isConnected = status?.connected == true

    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isConnected) Color(0xFF2E7D32) else Color(0xFFC62828)
        )
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color.White.copy(alpha = 0.2f),
                    modifier = Modifier.size(48.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(text = if (isConnected) "🟢" else "🔴", fontSize = 24.sp)
                    }
                }
                Spacer(Modifier.width(16.dp))
                Column {
                    Text(
                        text = if (isConnected) "Ethernet Active" else "No Ethernet Connection",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    Text(
                        text = if (isConnected) "Link Established" else "Check cable or interface",
                        fontSize = 12.sp,
                        color = Color.White.copy(alpha = 0.8f)
                    )
                }
            }
            if (isConnected && status != null) {
                Spacer(Modifier.height(16.dp))
                HorizontalDivider(color = Color.White.copy(alpha = 0.2f))
                Spacer(Modifier.height(12.dp))
                StatusRow("Interface", status.interfaceName ?: "—")
                StatusRow("Local IP", status.ipAddress ?: "—")
                StatusRow("Gateway", status.gateway ?: "—")
                StatusRow("DNS", status.dns.firstOrNull() ?: "—")
                StatusRow(
                    "Android network",
                    if (status.networkRegistered) "registered" else "not registered"
                )
            }
        }
    }
}

@Composable
private fun InterfaceSelectionCard(state: MainViewModel.UiState, viewModel: MainViewModel) {
    val interfaces = state.networkStatus?.allInterfaces ?: emptyList()
    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Filled.List, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("Select Interface", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
            Spacer(Modifier.height(12.dp))
            interfaces.forEach { iface ->
                val isSelected = state.selectedInterface == iface.name
                val icon = if (iface.type == EthernetHelper.InterfaceType.WIFI) "📶" else "🖥"

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .clickable { viewModel.setSelectedInterface(iface.name) },
                    shape = RoundedCornerShape(8.dp),
                    color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                    border = if (isSelected) null else androidx.compose.foundation.BorderStroke(1.dp, Color.LightGray.copy(alpha = 0.5f))
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = isSelected, onClick = { viewModel.setSelectedInterface(iface.name) })
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(
                                text = "$icon ${iface.name}",
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                            )
                            if (iface.addresses.isNotEmpty()) {
                                Text(
                                    text = iface.addresses.joinToString(),
                                    fontSize = 12.sp,
                                    color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f) else Color.Gray,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShizukuStatusCard(state: MainViewModel.UiState, viewModel: MainViewModel) {
    val isReady = state.shizukuAvailable && state.shizukuHasPermission
    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isReady) Color(0xFFE8F5E9) else Color(0xFFFFF3E0)
        )
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                if (isReady) Icons.Default.CheckCircle else Icons.Default.Warning,
                contentDescription = null,
                tint = if (isReady) Color(0xFF2E7D32) else Color(0xFFE65100),
                modifier = Modifier.size(32.dp)
            )
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("Shizuku Engine", fontWeight = FontWeight.Bold, color = Color.DarkGray)
                Text(
                    text = if (!state.shizukuAvailable) "Not running" else if (!state.shizukuHasPermission) "Waiting for authorization" else "Authorized & Running",
                    fontSize = 13.sp,
                    color = if (isReady) Color(0xFF2E7D32) else Color(0xFFE65100)
                )
            }
            if (state.shizukuAvailable && !state.shizukuHasPermission) {
                Button(
                    onClick = { viewModel.requestShizukuPermission() },
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text("Grant")
                }
            }
        }
    }
}

@Composable
private fun IpConfigCard(state: MainViewModel.UiState, viewModel: MainViewModel) {
    var ip by remember { mutableStateOf("") }
    var prefix by remember { mutableStateOf("24") }
    var gateway by remember { mutableStateOf("") }
    var dns by remember { mutableStateOf("") }

    val context = LocalContext.current

    LaunchedEffect(state.selectedProfile) {
        state.selectedProfile?.let {
            ip = it.ip
            prefix = it.prefixLength.toString()
            gateway = it.gateway
            dns = it.dns
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Text("⚙️ Static IP Configuration", fontWeight = FontWeight.ExtraBold, fontSize = 18.sp)
            Spacer(Modifier.height(16.dp))

            OutlinedTextField(
                value = ip,
                onValueChange = { ip = it },
                label = { Text("IP Address") },
                placeholder = { Text("e.g. 192.168.1.100") },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            )
            Spacer(Modifier.height(12.dp))

            Row {
                OutlinedTextField(
                    value = prefix,
                    onValueChange = { prefix = it },
                    label = { Text("Prefix") },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                )
                Spacer(Modifier.width(12.dp))
                OutlinedTextField(
                    value = gateway,
                    onValueChange = { gateway = it },
                    label = { Text("Gateway") },
                    modifier = Modifier.weight(2f),
                    shape = RoundedCornerShape(12.dp)
                )
            }
            Spacer(Modifier.height(12.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = {
                        val suggested = gatewayFromIp(ip.trim())
                        if (suggested != null) {
                            gateway = suggested
                        } else {
                            Toast.makeText(
                                context,
                                "Enter a valid IP address first",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                ) {
                    Text("⤵ Gateway = .1", fontSize = 12.sp)
                }
                Text(
                    text = "fills the gateway from the IP, still editable",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            OutlinedTextField(
                value = dns,
                onValueChange = { dns = it },
                label = { Text("DNS (optional)") },
                placeholder = { Text("e.g. 8.8.8.8") },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
            )

            Spacer(Modifier.height(20.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = {
                        viewModel.setStaticIp(
                            ip = ip.trim(),
                            prefixLength = prefix.trim().toIntOrNull() ?: 24,
                            gateway = gateway.trim(),
                            dns = dns.trim()
                        )
                    },
                    enabled = !state.configuring,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(12.dp)
                ) {
                    if (state.configuring) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp), color = Color.White, strokeWidth = 3.dp)
                    } else {
                        Text("Apply Config", fontWeight = FontWeight.Bold)
                    }
                }
                OutlinedButton(
                    onClick = { viewModel.resetIp() },
                    enabled = !state.configuring,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(12.dp)
                ) {
                    Text("Restore DHCP", fontWeight = FontWeight.Bold)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                TextButton(
                    onClick = { viewModel.runSystemCheck() },
                    enabled = !state.systemCheckRunning
                ) {
                    if (state.systemCheckRunning) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text("🩺 System check", fontSize = 12.sp)
                }
                TextButton(onClick = { viewModel.clearLogcat() }) {
                    Text("🧹 Clear logs", fontSize = 12.sp)
                }
                TextButton(
                    onClick = { viewModel.runDiagnostics() },
                    enabled = !state.diagnosticsRunning
                ) {
                    if (state.diagnosticsRunning) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text("🔬 API", fontSize = 12.sp)
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = { viewModel.pingGateway(gateway.trim()) },
                    enabled = !state.pingGatewayRunning
                ) {
                    if (state.pingGatewayRunning) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text("📡 Ping gateway", fontSize = 12.sp)
                }
            }

            state.pingGatewayResult?.let { result ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = Color(0xFF263238),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    SelectionContainer {
                        Text(
                            text = result,
                            color = Color(0xFFB0BEC5),
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                }
            }

            state.diagnosticsText?.let { diagnostics ->
                DumpPane(
                    title = "IEthernetManager reflection dump",
                    text = diagnostics,
                    onHide = { viewModel.clearDiagnostics() }
                )
            }

            state.systemCheckText?.let { snapshot ->
                DumpPane(
                    title = "System state (shell)",
                    text = snapshot,
                    onHide = { viewModel.clearSystemCheck() }
                )
            }

            state.configResult?.let { result ->
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                    color = if (result.success) Color(0xFFE8F5E9) else Color(0xFFFFEBEE),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text(
                            text = result.message,
                            color = if (result.success) Color(0xFF2E7D32) else Color(0xFFC62828),
                            fontSize = 13.sp
                        )
                        if (result.stages.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            result.stages.forEach { stage ->
                                Row(
                                    modifier = Modifier.padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Text(text = if (stage.ok) "✅" else "❌", fontSize = 12.sp)
                                    Spacer(Modifier.width(6.dp))
                                    Column {
                                        Text(
                                            text = stage.name,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (stage.ok) Color(0xFF2E7D32) else Color(0xFFC62828)
                                        )
                                        if (stage.detail.isNotBlank()) {
                                            Text(
                                                text = stage.detail,
                                                fontSize = 10.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = Color.DarkGray
                                            )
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

@Composable
private fun DumpPane(title: String, text: String, onHide: () -> Unit) {
    val context = LocalContext.current

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        color = Color(0xFF263238),
        shape = RoundedCornerShape(8.dp)
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText(title, text))
                }) {
                    Text("Copy", fontSize = 11.sp, color = Color(0xFF80CBC4))
                }
                TextButton(onClick = onHide) {
                    Text("Hide", fontSize = 11.sp, color = Color(0xFF80CBC4))
                }
            }
            Column(
                modifier = Modifier
                    .heightIn(max = 240.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                SelectionContainer {
                    Text(
                        text = text,
                        color = Color(0xFFB0BEC5),
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}

@Composable
private fun PresetsSection(state: MainViewModel.UiState, viewModel: MainViewModel) {
    Column {
        Text("📋 Quick Presets", fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.padding(start = 4.dp))
        Spacer(Modifier.height(8.dp))
        LazyRow(
            contentPadding = PaddingValues(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(state.profiles) { profile ->
                FilterChip(
                    selected = state.selectedProfile == profile,
                    onClick = { viewModel.selectProfile(profile) },
                    label = { Text(profile.name) },
                    shape = RoundedCornerShape(16.dp)
                )
            }
        }
    }
}

@Composable
private fun ContinuousPingCard(state: MainViewModel.UiState, viewModel: MainViewModel) {
    var host by remember { mutableStateOf("") }
    val currentGateway = state.networkStatus?.gateway ?: "Not available"
    val listState = rememberLazyListState()

    LaunchedEffect(state.pingLogs.size) {
        if (state.pingLogs.isNotEmpty()) {
            listState.animateScrollToItem(0)
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("📡 Continuous Diagnosis (Ping)", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Spacer(Modifier.height(12.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text("Target IP / Host") },
                    placeholder = { Text("e.g. 8.8.8.8") },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    singleLine = true,
                    enabled = !state.isContinuousPinging
                )
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = {
                        if (state.isContinuousPinging) viewModel.stopContinuousPing()
                        else viewModel.startContinuousPing(host)
                    },
                    enabled = host.isNotBlank() || (state.isContinuousPinging),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (state.isContinuousPinging) Color(0xFFC62828) else MaterialTheme.colorScheme.primary
                    )
                ) {
                    Text(if (state.isContinuousPinging) "Stop" else "Start")
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(
                    onClick = { host = currentGateway; viewModel.startContinuousPing(currentGateway) },
                    label = { Text("Ping Gateway") },
                    enabled = currentGateway != "Not available" && !state.isContinuousPinging
                )
                AssistChip(
                    onClick = { host = "8.8.8.8"; viewModel.startContinuousPing("8.8.8.8") },
                    label = { Text("Ping DNS (8.8.8.8)") },
                    enabled = !state.isContinuousPinging
                )
            }

            Spacer(Modifier.height(12.dp))
            Surface(
                color = Color.Black,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp)
            ) {
                if (state.pingLogs.isEmpty()) {
                    Box(contentAlignment = Alignment.Center) {
                        Text("Terminal Ready...", color = Color.Gray, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.padding(8.dp)
                    ) {
                        items(state.pingLogs) { log ->
                            Text(
                                text = log,
                                color = if (log.contains("out")) Color.Red else Color(0xFF00FF00),
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.padding(vertical = 1.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PortScanCard(state: MainViewModel.UiState, viewModel: MainViewModel) {
    var host by remember { mutableStateOf(state.lastScanHost) }
    var showPorts by remember { mutableStateOf(false) }
    var portInput by remember { mutableStateOf(state.scanPorts.joinToString(", ")) }

    LaunchedEffect(Unit) {
        if (host.isBlank()) {
            host = state.networkStatus?.gateway ?: ""
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("🔍 Port Scanner", fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { showPorts = !showPorts }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text(if (showPorts) "Hide Ports" else "Ports (${state.scanPorts.size})", fontSize = 12.sp)
                }
            }

            if (showPorts) {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = portInput,
                    onValueChange = { portInput = it },
                    label = { Text("Ports (comma separated)") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp),
                    singleLine = false,
                    textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                    placeholder = { Text("22, 80, 443, 8080, ...") }
                )
                Spacer(Modifier.height(4.dp))
                Row {
                    Spacer(Modifier.weight(1f))
                    Button(
                        onClick = {
                            val ports = portInput.split(",", " ", ";")
                                .map { it.trim().toIntOrNull() }
                                .filter { it != null && it in 1..65535 }
                                .map { it!! }
                                .distinct()
                            viewModel.saveScanPorts(ports)
                            portInput = ports.joinToString(", ")
                            showPorts = false
                        },
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) { Text("Save", fontSize = 12.sp) }
                }
                Spacer(Modifier.height(8.dp))
            }

            Spacer(Modifier.height(8.dp))

            OutlinedTextField(
                value = host,
                onValueChange = { host = it },
                label = { Text("Target IP Address") },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                singleLine = true
            )

            Spacer(Modifier.height(12.dp))

            Button(
                onClick = { viewModel.scanPorts(host) },
                modifier = Modifier.fillMaxWidth(),
                enabled = !state.scanning && host.isNotBlank(),
                shape = RoundedCornerShape(12.dp)
            ) {
                if (state.scanning) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Scanning...")
                } else {
                    Text("Scan ${state.scanPorts.size} Ports")
                }
            }

            if (state.openServices.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Text("Open Ports Found:", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                FlowRow(
                    modifier = Modifier.padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    state.openServices.forEach { svc ->
                        when (svc.type) {
                            "SSH" -> {
                                SuggestionChip(
                                    onClick = {
                                        viewModel.setSshVisible(true, host)
                                    },
                                    label = { Text("${svc.type}:${svc.port} 🔐") },
                                    icon = { Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(14.dp)) }
                                )
                            }
                            "HTTP", "HTTPS" -> {
                                val url = if (svc.type == "HTTPS" || svc.port == 443) "https://$host:${svc.port}" else "http://$host:${svc.port}"
                                SuggestionChip(
                                    onClick = {
                                        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                                        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                        viewModel.getContext()?.startActivity(intent)
                                    },
                                    label = { Text("${svc.type}:${svc.port}") },
                                    icon = { Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(14.dp)) }
                                )
                            }
                            else -> {
                                SuggestionChip(
                                    onClick = { },
                                    label = { Text("${svc.type}:${svc.port}") },
                                    icon = { Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(14.dp)) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowRow(
    modifier: Modifier = Modifier,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: @Composable () -> Unit
) {
    androidx.compose.foundation.layout.FlowRow(
        modifier = modifier,
        horizontalArrangement = horizontalArrangement,
        verticalArrangement = verticalArrangement,
        content = { content() }
    )
}

@Composable
private fun IpScannerCard(state: MainViewModel.UiState, viewModel: MainViewModel) {
    var subnet by remember { mutableStateOf(state.scanSubnet) }
    var scanMode by remember { mutableStateOf(EthernetHelper.ScanMode.QUICK) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("🌐 IP Scanner", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = subnet,
                    onValueChange = { subnet = it },
                    label = { Text("Subnet (x.x.x.0/24)") },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    singleLine = true,
                    textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace)
                )
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { viewModel.scanSubnet(subnet, scanMode) },
                    enabled = !state.scanningIp && subnet.isNotBlank(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    if (state.scanningIp) {
                        CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                    } else {
                        Text(when (scanMode) {
                            EthernetHelper.ScanMode.QUICK -> "Scan"
                            EthernetHelper.ScanMode.CUSTOM -> "🎯 Scan"
                        })
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Text("扫描模式", fontSize = 12.sp, color = Color.Gray)
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = scanMode == EthernetHelper.ScanMode.QUICK,
                    onClick = { scanMode = EthernetHelper.ScanMode.QUICK },
                    label = { Text("快速", fontSize = 12.sp) },
                    enabled = !state.scanningIp
                )
                FilterChip(
                    selected = scanMode == EthernetHelper.ScanMode.CUSTOM,
                    onClick = { scanMode = EthernetHelper.ScanMode.CUSTOM },
                    label = { Text("🎯 自定义端口 (${state.scanPorts.size})", fontSize = 12.sp) },
                    enabled = !state.scanningIp
                )
            }
            Text(
                text = when (scanMode) {
                    EthernetHelper.ScanMode.QUICK -> "扫描 ${EthernetHelper.COMMON_PORTS.size} 个常用端口（存活判定也用这些端口）"
                    EthernetHelper.ScanMode.CUSTOM -> "扫描自定义端口: ${state.scanPorts.joinToString(", ")}（存活判定也用这些端口）"
                },
                fontSize = 11.sp, color = Color.Gray, modifier = Modifier.padding(top = 4.dp)
            )

            if (state.scanningIp) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { state.scanProgress },
                    modifier = Modifier.fillMaxWidth()
                )
                Text("${state.scanProgressPercent}%", fontSize = 12.sp, color = Color.Gray)
            }

            if (state.discoveredHosts.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Text("${state.discoveredHosts.size} hosts found", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Spacer(Modifier.height(6.dp))
                LazyColumn(modifier = Modifier.heightIn(max = 300.dp)) {
                    items(state.discoveredHosts) { host ->
                        Surface(
                            color = Color(0xFFF5F5F5),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(host.ip, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    if (host.hostname != null) {
                                        Spacer(Modifier.width(8.dp))
                                        Text(host.hostname, fontSize = 11.sp, color = Color.Gray)
                                    }
                                    Spacer(Modifier.weight(1f))
                                    Text("RTT ${host.rttMs}ms", fontSize = 11.sp, color = Color.Gray)
                                }
                                if (host.services.isNotEmpty()) {
                                    Spacer(Modifier.height(4.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        host.services.forEach { svc ->
                                            val (label, color) = when (svc.type) {
                                                "SSH" -> "SSH:${svc.port}" to Color(0xFF2E7D32)
                                                "HTTP" -> "HTTP:${svc.port}" to Color(0xFF1565C0)
                                                "HTTPS" -> "HTTPS:${svc.port}" to Color(0xFF1565C0)
                                                else -> "${svc.type}:${svc.port}" to Color.Gray
                                            }
                                            Surface(color = color.copy(alpha = 0.15f), shape = RoundedCornerShape(4.dp)) {
                                                Text(
                                                    label,
                                                    fontSize = 10.sp,
                                                    color = color,
                                                    fontFamily = FontFamily.Monospace,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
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

@Composable
private fun WebViewScreen(url: String) {
    AndroidView(
        factory = { context ->
            WebView(context).apply {
                webViewClient = object : WebViewClient() {
                    override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                        handler?.proceed()
                    }
                }
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
                loadUrl(url)
            }
        },
        modifier = Modifier.fillMaxSize()
    )
}

@Composable
private fun StatusRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, color = Color.White.copy(alpha = 0.7f), fontSize = 13.sp, fontWeight = FontWeight.Medium)
        Text(value, color = Color.White, fontSize = 13.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
    }
}

/** Same address as the client IP, with the last octet replaced by 1. */
private fun gatewayFromIp(ip: String): String? {
    val parts = ip.split(".")
    if (parts.size != 4) return null

    val octets = parts.map { it.toIntOrNull() ?: return null }
    if (octets.any { it !in 0..255 }) return null

    return "${octets[0]}.${octets[1]}.${octets[2]}.1"
}
