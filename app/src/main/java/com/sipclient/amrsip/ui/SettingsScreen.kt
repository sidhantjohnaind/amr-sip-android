package com.sipclient.amrsip.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sipclient.amrsip.sip.SipNative
import com.sipclient.amrsip.sip.SipRegState
import com.sipclient.amrsip.tailscale.TailscaleUiState
import com.sipclient.amrsip.ui.theme.AmrColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun SettingsHubScreen(
    initialSection: Int,
    accounts: List<SipAccount>,
    activeAccountId: String,
    regStates: Map<Int, SipRegState>,
    tsState: TailscaleUiState,
    tsConfig: TailscaleConfig,
    systemCallMode: Boolean,
    autoFailover: Boolean,
    keepAliveService: Boolean,
    systemLogs: List<String>,
    controller: SipController,
    onBack: () -> Unit,
    onAddAccount: () -> Unit,
    onEditAccount: (SipAccount) -> Unit,
    onAddPeerAsAccount: (String, String) -> Unit
) {
    var section by remember(initialSection) { mutableIntStateOf(initialSection) }

    Scaffold(
        topBar = {
            Column(modifier = Modifier.fillMaxWidth().background(AmrColors.Bar)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = AmrColors.TextPrimary)
                    }
                    Text("Settings", style = MaterialTheme.typography.titleLarge, color = AmrColors.TextPrimary)
                }

                // Modern Segmented Pill Switcher
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = AmrColors.Surface,
                    border = BorderStroke(1.dp, AmrColors.Border),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 12.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf("Lines", "Tailscale", "Logs").forEachIndexed { idx, label ->
                            val selected = section == idx
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (selected) AmrColors.SurfacePressed else Color.Transparent,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 42.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { section = idx }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = if (selected) AmrColors.TextPrimary else AmrColors.TextSecondary,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }
                }
                HorizontalDivider(color = AmrColors.Border, thickness = 0.5.dp)
            }
        },
        containerColor = AmrColors.Canvas
    ) { padding ->
        Box(modifier = Modifier.padding(padding).navigationBarsPadding().fillMaxSize()) {
            when (section) {
                0 -> AccountsSection(
                    accounts = accounts,
                    activeAccountId = activeAccountId,
                    regStates = regStates,
                    systemCallMode = systemCallMode,
                    autoFailover = autoFailover,
                    keepAliveService = keepAliveService,
                    controller = controller,
                    onAdd = onAddAccount,
                    onEdit = onEditAccount
                )
                1 -> TailscaleSection(tsState, tsConfig, controller) { host, ip ->
                    onAddPeerAsAccount(host, ip)
                    section = 0
                }
                2 -> LogsConsoleSection(systemLogs)
            }
        }
    }
}

@Composable
private fun AccountsSection(
    accounts: List<SipAccount>,
    activeAccountId: String,
    regStates: Map<Int, SipRegState>,
    systemCallMode: Boolean,
    autoFailover: Boolean,
    keepAliveService: Boolean,
    controller: SipController,
    onAdd: () -> Unit,
    onEdit: (SipAccount) -> Unit
) {
    val context = LocalContext.current
    val sortedAccounts = remember(accounts) { accounts.sortedBy { it.priority } }
    var pendingDelete by remember { mutableStateOf<SipAccount?>(null) }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = AmrColors.SurfaceHigh,
            title = { Text("Delete Account?", color = AmrColors.TextPrimary) },
            text = {
                Text(
                    "Remove '${target.label}' (${target.username}@${target.serverHost.ifBlank { "not set" }})?",
                    color = AmrColors.TextSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDelete = null
                        controller.deleteAccount(target.id)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AmrColors.Red, contentColor = Color.White)
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("Cancel", color = AmrColors.TextSecondary)
                }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Calling & Background Preferences
        Text(
            "CALLING & RELIABILITY",
            style = MaterialTheme.typography.labelSmall,
            color = AmrColors.TextTertiary,
            letterSpacing = 1.sp,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        SectionCard {
            SettingsToggleRow(
                icon = Icons.Default.PhoneInTalk,
                iconTint = AmrColors.Emerald,
                title = "System Call Mode",
                subtitle = "Native Telecom routing, Bluetooth controls & CallStyle alert",
                checked = systemCallMode,
                onCheckedChange = { controller.setSystemCallMode(it) }
            )
            HorizontalDivider(color = AmrColors.Border, thickness = 0.5.dp, modifier = Modifier.padding(start = 68.dp))
            SettingsToggleRow(
                icon = Icons.Default.SwapVert,
                iconTint = AmrColors.Teal,
                title = "Priority Auto-Failover",
                subtitle = "Dial via #1 first and switch automatically if offline",
                checked = autoFailover,
                onCheckedChange = { controller.setAutoFailover(it) }
            )
            HorizontalDivider(color = AmrColors.Border, thickness = 0.5.dp, modifier = Modifier.padding(start = 68.dp))
            SettingsToggleRow(
                icon = Icons.Default.NotificationsActive,
                iconTint = AmrColors.Amber,
                title = "Background Keep-Alive",
                subtitle = "Persistent low-priority alert & wake lock for 24/7 calls",
                checked = keepAliveService,
                onCheckedChange = { controller.setKeepAliveService(it) }
            )
            HorizontalDivider(color = AmrColors.Border, thickness = 0.5.dp, modifier = Modifier.padding(start = 68.dp))
            SettingsActionRow(
                icon = Icons.Default.BatterySaver,
                iconTint = AmrColors.EmeraldSoft,
                title = "Battery Optimization",
                subtitle = "Allow Unrestricted so Doze won't drop SIP or Tailscale",
                onClick = {
                    try {
                        context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    } catch (_: Exception) {
                        try {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", context.packageName, null)
                                )
                            )
                        } catch (_: Exception) {
                            Toast.makeText(context, "Open App Info > Battery > Unrestricted", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            )
        }

        // SIP Accounts Header + Actions
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "SIP ACCOUNTS",
                style = MaterialTheme.typography.labelSmall,
                color = AmrColors.TextTertiary,
                letterSpacing = 1.sp
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { controller.connectAllEnabled() }) {
                    Text("Connect All", color = AmrColors.EmeraldSoft, fontWeight = FontWeight.SemiBold)
                }
                TextButton(onClick = { controller.disconnectAll() }) {
                    Text("Disconnect", color = AmrColors.TextSecondary)
                }
            }
        }

        sortedAccounts.forEachIndexed { idx, acc ->
            val reg = if (acc.pjsipAccId >= 0) regStates[acc.pjsipAccId] else null
            val isReg = reg?.registered == true
            val isActive = acc.id == activeAccountId

            Surface(
                shape = RoundedCornerShape(20.dp),
                color = AmrColors.Surface,
                border = BorderStroke(1.dp, if (isActive) AmrColors.Emerald.copy(alpha = 0.55f) else AmrColors.Border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isActive) AmrColors.Emerald.copy(alpha = 0.16f) else AmrColors.SurfaceHigh),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                "#${acc.priority}",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (isActive) AmrColors.EmeraldSoft else AmrColors.TextSecondary
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(acc.label, style = MaterialTheme.typography.titleMedium, color = AmrColors.TextPrimary)
                            Text(
                                "${acc.username}@${acc.serverHost.ifBlank { "not set" }}:${acc.serverPort}",
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                color = AmrColors.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Switch(
                            checked = acc.enabled,
                            onCheckedChange = { controller.toggleAccountEnabled(acc.id, it) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = AmrColors.Emerald,
                                uncheckedThumbColor = AmrColors.TextSecondary,
                                uncheckedTrackColor = AmrColors.SurfacePressed,
                                uncheckedBorderColor = AmrColors.BorderStrong
                            )
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StatusBadge(
                            label = if (isReg) "Registered (${reg?.code})" else (reg?.reason?.ifBlank { null } ?: if (acc.enabled) "Offline" else "Disabled"),
                            active = isReg,
                            color = AmrColors.Emerald
                        )
                        StatusBadge(
                            label = if (acc.useTailscale) "Tailscale" else "Direct LAN",
                            active = acc.useTailscale,
                            color = AmrColors.Teal,
                            icon = if (acc.useTailscale) Icons.Default.Hub else Icons.Default.Wifi
                        )
                    }

                    HorizontalDivider(color = AmrColors.Border, thickness = 0.5.dp)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(onClick = { controller.setActiveAccount(acc.id) }) {
                            Icon(
                                if (isActive) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                contentDescription = null,
                                tint = if (isActive) AmrColors.Emerald else AmrColors.TextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (isActive) "Active Line" else "Set Active",
                                color = if (isActive) AmrColors.EmeraldSoft else AmrColors.TextSecondary
                            )
                        }
                        Row {
                            IconButton(
                                onClick = { controller.moveAccountPriority(acc.id, -1) },
                                enabled = idx > 0,
                                modifier = Modifier.size(40.dp)
                            ) {
                                Icon(
                                    Icons.Default.ArrowUpward,
                                    contentDescription = "Raise priority",
                                    tint = if (idx > 0) AmrColors.TextPrimary else AmrColors.TextTertiary.copy(alpha = 0.3f),
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                            IconButton(
                                onClick = { controller.moveAccountPriority(acc.id, 1) },
                                enabled = idx < sortedAccounts.lastIndex,
                                modifier = Modifier.size(40.dp)
                            ) {
                                Icon(
                                    Icons.Default.ArrowDownward,
                                    contentDescription = "Lower priority",
                                    tint = if (idx < sortedAccounts.lastIndex) AmrColors.TextPrimary else AmrColors.TextTertiary.copy(alpha = 0.3f),
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                            IconButton(onClick = { onEdit(acc) }, modifier = Modifier.size(40.dp)) {
                                Icon(Icons.Default.Edit, contentDescription = "Edit account", tint = AmrColors.TextPrimary, modifier = Modifier.size(19.dp))
                            }
                            if (accounts.size > 1) {
                                IconButton(onClick = { pendingDelete = acc }, modifier = Modifier.size(40.dp)) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete account", tint = AmrColors.RedSoft, modifier = Modifier.size(19.dp))
                                }
                            }
                        }
                    }
                }
            }
        }

        Button(
            onClick = onAdd,
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = AmrColors.SurfaceHigh, contentColor = AmrColors.TextPrimary),
            border = BorderStroke(1.dp, AmrColors.BorderStrong),
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
        ) {
            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text("Add SIP Account", fontWeight = FontWeight.SemiBold)
        }

        // Codec Info Card
        SectionCard {
            Row(
                modifier = Modifier.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                IconBadge(icon = Icons.Default.GraphicEq, tint = AmrColors.Teal)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Audio Codec Priority", style = MaterialTheme.typography.titleSmall, color = AmrColors.TextPrimary)
                    Text(
                        "1. AMR/8000 (OpenCORE AMR-NB Mode 7)\n2. PCMA/8000   3. PCMU/8000",
                        style = MaterialTheme.typography.bodySmall,
                        color = AmrColors.TextSecondary
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TailscaleSection(
    tsState: TailscaleUiState,
    tsConfig: TailscaleConfig,
    controller: SipController,
    onSelectPeer: (String, String) -> Unit
) {
    val context = LocalContext.current
    var hostname by remember(tsConfig.hostname) { mutableStateOf(tsConfig.hostname) }
    var authMode by remember(tsConfig.authMode) { mutableStateOf(tsConfig.authMode) }
    var authKey by remember(tsConfig.authKey) { mutableStateOf(tsConfig.authKey) }
    var showAuthKey by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    val latestAuthMode by rememberUpdatedState(authMode)

    LaunchedEffect(hostname, authKey) {
        if (hostname == tsConfig.hostname && authKey == tsConfig.authKey) return@LaunchedEffect
        delay(400)
        withContext(Dispatchers.IO) {
            controller.updateTailscaleConfig(
                TailscaleConfig(hostname = hostname, authMode = latestAuthMode, authKey = authKey)
            )
        }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            containerColor = AmrColors.SurfaceHigh,
            title = { Text("Reset Tailscale Device?", color = AmrColors.TextPrimary) },
            text = {
                Text(
                    "This logs out this device and clears its saved Tailscale identity. You will need to sign in again.",
                    color = AmrColors.TextSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmReset = false
                        controller.resetTailscaleDevice()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AmrColors.Red, contentColor = Color.White)
                ) { Text("Reset") }
            },
            dismissButton = {
                TextButton(onClick = { confirmReset = false }) {
                    Text("Cancel", color = AmrColors.TextSecondary)
                }
            }
        )
    }

    val heroColor = when {
        tsState.isConnected -> AmrColors.Teal
        tsState.backendState == "Starting" || tsState.backendState == "NeedsLogin" -> AmrColors.Amber
        else -> AmrColors.TextTertiary
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Status Hero Card
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = AmrColors.Surface,
            border = BorderStroke(1.dp, heroColor.copy(alpha = if (tsState.isConnected) 0.45f else 0.25f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    IconBadge(icon = Icons.Default.Hub, tint = heroColor, size = 48.dp, iconSize = 24.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            when {
                                tsState.isConnected -> "Connected"
                                tsState.backendState == "NeedsLogin" -> "Login Required"
                                else -> tsState.backendState
                            },
                            style = MaterialTheme.typography.titleLarge,
                            color = AmrColors.TextPrimary
                        )
                        Text(
                            if (tsState.ip.isNotEmpty()) tsState.ip else "Embedded Tailscale (tsnet)",
                            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                            color = if (tsState.isConnected) AmrColors.TealSoft else AmrColors.TextSecondary
                        )
                    }
                    StatusDot(color = heroColor, size = 12.dp)
                }

                if (tsState.authUrl.isNotEmpty()) {
                    Button(
                        onClick = {
                            val rawUrl = tsState.authUrl.trim()
                            if (!rawUrl.startsWith("https://", ignoreCase = true) &&
                                !rawUrl.startsWith("http://", ignoreCase = true)
                            ) {
                                Toast.makeText(context, "Invalid login URL", Toast.LENGTH_SHORT).show()
                                return@Button
                            }
                            val parsed = Uri.parse(rawUrl)
                            try {
                                CustomTabsIntent.Builder().build().launchUrl(context, parsed)
                            } catch (_: Exception) {
                                try {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, parsed))
                                } catch (_: Exception) {
                                    Toast.makeText(context, "No browser app found to open Tailscale login", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AmrColors.Amber, contentColor = Color(0xFF451A03)),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)
                    ) {
                        Icon(Icons.Default.OpenInBrowser, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Open Tailscale Login", fontWeight = FontWeight.Bold)
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = {
                            controller.updateTailscaleConfig(
                                TailscaleConfig(hostname = hostname, authMode = authMode, authKey = authKey)
                            )
                            controller.startTailscale()
                        },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AmrColors.Teal, contentColor = Color(0xFF042F2E)),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) {
                        Text(if (tsState.isConnected) "Reconnect" else "Start Tailscale", fontWeight = FontWeight.Bold)
                    }
                    val tsActive = tsState.isConnected || tsState.backendState == "Starting" || tsState.backendState == "NeedsLogin"
                    OutlinedButton(
                        onClick = { controller.stopTailscale() },
                        enabled = tsActive,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, if (tsActive) AmrColors.BorderStrong else AmrColors.Border),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) {
                        Text("Stop", color = if (tsActive) AmrColors.TextPrimary else AmrColors.TextTertiary)
                    }
                }
            }
        }

        // Configuration Card
        SectionCard {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Device Configuration", style = MaterialTheme.typography.titleSmall, color = AmrColors.TextPrimary)
                OutlinedTextField(
                    value = hostname,
                    onValueChange = { hostname = it },
                    label = { Text("Device Hostname") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Authentication Mode", style = MaterialTheme.typography.labelMedium, color = AmrColors.TextSecondary)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = authMode == TailscaleAuthMode.DEVICE_LOGIN,
                        onClick = {
                            authMode = TailscaleAuthMode.DEVICE_LOGIN
                            controller.updateTailscaleConfig(
                                TailscaleConfig(hostname = hostname, authMode = TailscaleAuthMode.DEVICE_LOGIN, authKey = authKey)
                            )
                        },
                        label = { Text("Device Login (Browser)") }
                    )
                    FilterChip(
                        selected = authMode == TailscaleAuthMode.AUTH_KEY,
                        onClick = {
                            authMode = TailscaleAuthMode.AUTH_KEY
                            controller.updateTailscaleConfig(
                                TailscaleConfig(hostname = hostname, authMode = TailscaleAuthMode.AUTH_KEY, authKey = authKey)
                            )
                        },
                        label = { Text("Auth Key") }
                    )
                }

                if (authMode == TailscaleAuthMode.DEVICE_LOGIN) {
                    Text(
                        "Registers this phone as a permanent Tailscale device via interactive browser login — no expiring auth key required.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AmrColors.TextSecondary
                    )
                    if ((tsState.backendState == "Starting" || tsState.backendState == "NeedsLogin") && tsState.authUrl.isEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = AmrColors.Amber)
                            Text("Waiting for Tailscale login URL…", style = MaterialTheme.typography.bodySmall, color = AmrColors.AmberSoft)
                        }
                    }
                } else {
                    OutlinedTextField(
                        value = authKey,
                        onValueChange = { authKey = it },
                        label = { Text("Auth Key (tskey-auth-…)") },
                        singleLine = true,
                        visualTransformation = if (showAuthKey) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showAuthKey = !showAuthKey }) {
                                Icon(
                                    if (showAuthKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (showAuthKey) "Hide key" else "Show key"
                                )
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                TextButton(
                    onClick = { confirmReset = true },
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null, tint = AmrColors.RedSoft, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Reset / Logout Device", color = AmrColors.RedSoft, style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        // Peers Section
        if (tsState.peers.isNotEmpty()) {
            Text(
                "TAILNET PEERS · TAP TO ADD LINE",
                style = MaterialTheme.typography.labelSmall,
                color = AmrColors.TextTertiary,
                letterSpacing = 1.sp,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
            tsState.peers.forEach { peer ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = AmrColors.Surface,
                    border = BorderStroke(1.dp, AmrColors.Border),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .clickable { onSelectPeer(peer.hostname, peer.ip) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(peer.hostname, style = MaterialTheme.typography.titleSmall, color = AmrColors.TextPrimary)
                            Text(
                                peer.ip,
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                color = AmrColors.TextSecondary
                            )
                        }
                        StatusBadge(
                            label = if (peer.online) "Online" else "Offline",
                            active = peer.online,
                            color = AmrColors.Emerald
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LogsConsoleSection(systemLogs: List<String>) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var filter by remember { mutableIntStateOf(0) } // 0=All, 1=SIP, 2=RTP/Audio, 3=TS, 4=Errors

    val filteredLogs = remember(systemLogs, filter) {
        val list = when (filter) {
            1 -> systemLogs.filter { it.contains("[sip]", true) || it.contains("SDP", true) || it.contains("registration", true) }
            2 -> systemLogs.filter { it.contains("RTP", true) || it.contains("STATS", true) || it.contains("Media", true) || it.contains("[audio]", true) || it.contains("audioState", true) }
            3 -> systemLogs.filter { it.contains("[tsnet]", true) || it.contains("Tailscale", true) }
            4 -> systemLogs.filter { it.contains("error", true) || it.contains("fail", true) || it.contains("panic", true) || it.contains("denied", true) }
            else -> systemLogs
        }
        list.reversed()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(listOf("All", "SIP", "RTP", "TS", "Err").withIndex().toList()) { (idx, name) ->
                    FilterChip(
                        selected = filter == idx,
                        onClick = { filter = idx },
                        label = { Text(name, fontSize = 12.sp) }
                    )
                }
            }
            Row {
                IconButton(
                    enabled = filteredLogs.isNotEmpty(),
                    onClick = {
                        clipboard.setText(AnnotatedString(filteredLogs.reversed().joinToString("\n")))
                        Toast.makeText(context, "Copied ${filteredLogs.size} lines", Toast.LENGTH_SHORT).show()
                    }
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = "Copy logs", tint = AmrColors.TextPrimary, modifier = Modifier.size(19.dp))
                }
                IconButton(
                    enabled = systemLogs.isNotEmpty(),
                    onClick = { SipNative.clearLogs() }
                ) {
                    Icon(Icons.Default.DeleteSweep, contentDescription = "Clear logs", tint = AmrColors.TextSecondary, modifier = Modifier.size(20.dp))
                }
            }
        }

        Surface(
            color = Color(0xFF060709),
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(1.dp, AmrColors.Border),
            modifier = Modifier.weight(1f).fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
        ) {
            if (filteredLogs.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("No matching logs yet", style = MaterialTheme.typography.bodySmall, color = AmrColors.TextTertiary)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp),
                    reverseLayout = true
                ) {
                    items(filteredLogs) { line ->
                        val lineColor = when {
                            line.contains("error", true) || line.contains("fail", true) || line.contains("panic", true) -> AmrColors.RedSoft
                            line.contains("STATS", true) || line.contains("RTP ", true) -> AmrColors.EmeraldSoft
                            line.contains("[tsnet]", true) -> AmrColors.TealSoft
                            line.contains("SDP", true) -> AmrColors.AmberSoft
                            else -> Color(0xFFC7CDD6)
                        }
                        Text(
                            text = line,
                            color = lineColor,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            modifier = Modifier.padding(vertical = 2.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun AccountEditorDialog(
    initial: SipAccount,
    onDismiss: () -> Unit,
    onSave: (SipAccount) -> Unit
) {
    var label by remember { mutableStateOf(initial.label) }
    var host by remember { mutableStateOf(initial.serverHost) }
    var port by remember { mutableStateOf(initial.serverPort.toString()) }
    var user by remember { mutableStateOf(initial.username) }
    var pass by remember { mutableStateOf(initial.password) }
    var showPass by remember { mutableStateOf(false) }
    var priority by remember { mutableStateOf(initial.priority.toString()) }
    var useTs by remember { mutableStateOf(initial.useTailscale) }

    val parsedPort = port.toIntOrNull()
    val portError = parsedPort == null || parsedPort !in 1..65535
    val hostError = host.trim().isEmpty()
    val userError = user.trim().isEmpty()
    val parsedPriority = priority.toIntOrNull()
    val prioError = parsedPriority == null || parsedPriority < 1

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AmrColors.SurfaceHigh,
        shape = RoundedCornerShape(24.dp),
        title = {
            Text(
                if (initial.serverHost.isBlank()) "Add SIP Account" else "Edit SIP Account",
                color = AmrColors.TextPrimary,
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Account Name") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text("Server IP / Host") },
                    isError = hostError,
                    supportingText = if (hostError) { { Text("Required") } } else null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = port,
                        onValueChange = { port = it.filter { c -> c.isDigit() } },
                        label = { Text("UDP Port") },
                        isError = portError,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = priority,
                        onValueChange = { priority = it.filter { c -> c.isDigit() } },
                        label = { Text("Priority") },
                        isError = prioError,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    )
                }
                OutlinedTextField(
                    value = user,
                    onValueChange = { user = it },
                    label = { Text("Username / Extension") },
                    isError = userError,
                    supportingText = if (userError) { { Text("Required") } } else null,
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = pass,
                    onValueChange = { pass = it },
                    label = { Text("Password") },
                    singleLine = true,
                    visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPass = !showPass }) {
                            Icon(
                                if (showPass) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = if (showPass) "Hide password" else "Show password"
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = AmrColors.Surface,
                    border = BorderStroke(1.dp, AmrColors.Border),
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { useTs = !useTs }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Route via Tailscale", style = MaterialTheme.typography.titleSmall, color = AmrColors.TextPrimary)
                            Text("Use built-in tsnet mesh", style = MaterialTheme.typography.bodySmall, color = AmrColors.TextSecondary)
                        }
                        Switch(
                            checked = useTs,
                            onCheckedChange = { useTs = it },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = AmrColors.Teal
                            )
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !portError && !hostError && !userError && !prioError,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = AmrColors.Emerald, contentColor = Color(0xFF052E16)),
                onClick = {
                    onSave(
                        initial.copy(
                            label = label.trim().ifBlank { "Account" },
                            serverHost = host.trim(),
                            serverPort = (parsedPort ?: 5061).coerceIn(1, 65535),
                            username = user.trim(),
                            password = pass,
                            priority = (parsedPriority ?: 1).coerceAtLeast(1),
                            useTailscale = useTs
                        )
                    )
                }
            ) { Text("Save", fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = AmrColors.TextSecondary)
            }
        }
    )
}
