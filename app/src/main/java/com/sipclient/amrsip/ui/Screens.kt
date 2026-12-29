package com.sipclient.amrsip.ui

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.Dialpad
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sipclient.amrsip.sip.SipNative
import com.sipclient.amrsip.sip.SipRegState
import com.sipclient.amrsip.tailscale.TailscaleManager
import com.sipclient.amrsip.tailscale.TailscaleUiState
import com.sipclient.amrsip.ui.theme.AmrColors

@Composable
fun AmrSipApp(
    controller: SipController,
    onRequestPermission: (String) -> Unit = {}
) {
    val regStates by SipNative.regStates.collectAsState()
    val callState by SipNative.callState.collectAsState()
    val logs by SipNative.logs.collectAsState()
    val tsState by TailscaleManager.state.collectAsState()
    val tsConfig by controller.tsConfig.collectAsState()
    val accounts by controller.accounts.collectAsState()
    val activeAccountId by controller.activeAccountId.collectAsState()
    val contacts by controller.contacts.collectAsState()
    val favoriteNumbers by controller.favoriteNumbers.collectAsState()
    val hasContactsPerm by controller.hasContactsPermission.collectAsState()
    val hasCallLogPerm by controller.hasCallLogPermission.collectAsState()
    val callLogs by controller.callLogs.collectAsState()
    val muted by controller.muted.collectAsState()
    val speaker by controller.speaker.collectAsState()
    val systemCallMode by controller.systemCallMode.collectAsState()
    val autoFailover by controller.autoFailover.collectAsState()
    val keepAliveService by controller.keepAliveService.collectAsState()

    var selectedTab by rememberSaveable { mutableIntStateOf(2) } // 0=Contacts, 1=Recents, 2=Dialer
    var settingsSection by rememberSaveable { mutableStateOf<Int?>(null) } // null=closed, 0=Lines, 1=Tailscale, 2=Logs
    var dialerNumber by rememberSaveable { mutableStateOf("") }
    var editingAccount by remember { mutableStateOf<SipAccount?>(null) }
    var showQuickStatus by remember { mutableStateOf(false) }

    val lastDialedNumber = remember(callLogs) {
        callLogs.firstOrNull { it.direction == "OUTGOING" }?.number.orEmpty()
    }

    // Active / Incoming Call Takeover
    if (callState.callId >= 0) {
        val callAcc = accounts.find { it.pjsipAccId == callState.accId }
        val cleanNum = extractCleanNumber(callState.remoteUri)
        val matchedContact = contacts.firstOrNull {
            val a = normalizeDigits(it.number).takeLast(10)
            val b = normalizeDigits(cleanNum).takeLast(10)
            a.isNotEmpty() && a == b
        }
        val matchedName = matchedContact?.name.orEmpty()
        ActiveCallScreen(
            accountLabel = callAcc?.label ?: "SIP",
            transportLabel = if (callAcc?.useTailscale == true) "Tailscale" else "Direct",
            displayTitle = matchedName.ifBlank { cleanNum.ifBlank { "Unknown" } },
            displaySubtitle = if (matchedName.isNotBlank()) cleanNum else "",
            photoUri = matchedContact?.photoUri.orEmpty(),
            callState = callState,
            muted = muted,
            speaker = speaker,
            onAnswer = { controller.answerCall(callState.callId) },
            onHangup = { controller.hangupCall(callState.callId) },
            onToggleMute = { controller.toggleMute() },
            onToggleSpeaker = { controller.toggleSpeaker() },
            onDtmf = { d -> controller.sendDtmf(callState.callId, d) }
        )
        return
    }

    editingAccount?.let { acc ->
        AccountEditorDialog(
            initial = acc,
            onDismiss = { editingAccount = null },
            onSave = { updated ->
                controller.addOrUpdateAccount(updated)
                editingAccount = null
            }
        )
    }

    if (showQuickStatus) {
        QuickStatusSheet(
            accounts = accounts,
            activeAccountId = activeAccountId,
            regStates = regStates,
            tsState = tsState,
            onDismiss = { showQuickStatus = false },
            onStartTailscale = { controller.startTailscale() },
            onStopTailscale = { controller.stopTailscale() },
            onConnectAll = { controller.connectAllEnabled() },
            onSelectAccount = { controller.setActiveAccount(it) },
            onOpenTailscaleSettings = { settingsSection = 1 },
            onOpenAccountsSettings = { settingsSection = 0 }
        )
    }

    settingsSection?.let { initialSec ->
        BackHandler { settingsSection = null }
        SettingsHubScreen(
            initialSection = initialSec,
            accounts = accounts,
            activeAccountId = activeAccountId,
            regStates = regStates,
            tsState = tsState,
            tsConfig = tsConfig,
            systemCallMode = systemCallMode,
            autoFailover = autoFailover,
            keepAliveService = keepAliveService,
            systemLogs = logs,
            controller = controller,
            onBack = { settingsSection = null },
            onAddAccount = {
                editingAccount = SipAccount(
                    label = "Account ${accounts.size + 1}",
                    priority = accounts.size + 1
                )
            },
            onEditAccount = { editingAccount = it },
            onAddPeerAsAccount = { peerHost, peerIp ->
                editingAccount = SipAccount(
                    label = peerHost,
                    serverHost = peerIp,
                    useTailscale = true,
                    priority = accounts.size + 1
                )
            }
        )
        return
    }

    Scaffold(
        topBar = {
            AppTopBar(
                accounts = accounts,
                regStates = regStates,
                tsState = tsState,
                onOpenQuickStatus = { showQuickStatus = true },
                onOpenSettings = { settingsSection = 0 }
            )
        },
        bottomBar = {
            NavigationBar(
                containerColor = AmrColors.Bar,
                tonalElevation = 0.dp
            ) {
                val navColors = NavigationBarItemDefaults.colors(
                    selectedIconColor = AmrColors.EmeraldSoft,
                    selectedTextColor = AmrColors.TextPrimary,
                    indicatorColor = AmrColors.Emerald.copy(alpha = 0.16f),
                    unselectedIconColor = AmrColors.TextSecondary,
                    unselectedTextColor = AmrColors.TextSecondary
                )
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = {
                        selectedTab = 0
                        controller.loadContacts()
                    },
                    icon = {
                        Icon(
                            if (selectedTab == 0) Icons.Default.Contacts else Icons.Outlined.Contacts,
                            contentDescription = "Contacts"
                        )
                    },
                    label = { Text("Contacts", style = MaterialTheme.typography.labelMedium) },
                    colors = navColors
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = {
                        selectedTab = 1
                        controller.loadPhoneCallLogs()
                    },
                    icon = {
                        Icon(
                            if (selectedTab == 1) Icons.Default.History else Icons.Outlined.History,
                            contentDescription = "Recents"
                        )
                    },
                    label = { Text("Recents", style = MaterialTheme.typography.labelMedium) },
                    colors = navColors
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = {
                        Icon(
                            if (selectedTab == 2) Icons.Default.Dialpad else Icons.Outlined.Dialpad,
                            contentDescription = "Dialer"
                        )
                    },
                    label = { Text("Dialer", style = MaterialTheme.typography.labelMedium) },
                    colors = navColors
                )
            }
        },
        containerColor = AmrColors.Canvas
    ) { padding ->
        Box(modifier = Modifier.padding(padding).fillMaxSize()) {
            Crossfade(
                targetState = selectedTab,
                animationSpec = tween(durationMillis = 160),
                label = "tabTransition"
            ) { tab ->
                when (tab) {
                    0 -> ContactsScreen(
                        contacts = contacts,
                        hasPermission = hasContactsPerm,
                        onRefresh = {
                            if (hasContactsPerm) controller.loadContacts()
                            else onRequestPermission(Manifest.permission.READ_CONTACTS)
                        },
                        onToggleFavorite = { num -> controller.toggleFavorite(num) },
                        onSelectNumber = { num ->
                            dialerNumber = num
                            selectedTab = 2
                        },
                        onCallNumber = { num ->
                            if (!controller.makeCall(num)) {
                                dialerNumber = num
                                selectedTab = 2
                            }
                        }
                    )
                    1 -> RecentsScreen(
                        callLogs = callLogs,
                        contacts = contacts,
                        hasCallLogPermission = hasCallLogPerm,
                        favoriteNumbers = favoriteNumbers,
                        onRefresh = {
                            if (hasCallLogPerm) controller.loadPhoneCallLogs()
                            else onRequestPermission(Manifest.permission.READ_CALL_LOG)
                        },
                        onCallNumber = { num ->
                            if (!controller.makeCall(num)) {
                                dialerNumber = num
                                selectedTab = 2
                            }
                        },
                        onEditInDialer = { num ->
                            dialerNumber = num
                            selectedTab = 2
                        },
                        onToggleFavorite = { num -> controller.toggleFavorite(num) },
                        onClearSipLogs = { controller.clearCallLogs() }
                    )
                    2 -> DialerScreen(
                        number = dialerNumber,
                        onNumberChange = { dialerNumber = it },
                        contacts = contacts,
                        accounts = accounts,
                        activeAccountId = activeAccountId,
                        regStates = regStates,
                        tsState = tsState,
                        lastDialedNumber = lastDialedNumber,
                        controller = controller,
                        onOpenQuickStatus = { showQuickStatus = true },
                        onOpenTailscale = { settingsSection = 1 },
                        onOpenAccounts = { settingsSection = 0 }
                    )
                }
            }
        }
    }
}

@Composable
private fun AppTopBar(
    accounts: List<SipAccount>,
    regStates: Map<Int, SipRegState>,
    tsState: TailscaleUiState,
    onOpenQuickStatus: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val enabledCount = accounts.count { it.enabled && it.serverHost.isNotBlank() }
    val okCount = accounts.count { it.pjsipAccId >= 0 && regStates[it.pjsipAccId]?.registered == true }
    val tsDot = when {
        tsState.isConnected -> AmrColors.Teal
        tsState.backendState == "Starting" || tsState.backendState == "NeedsLogin" -> AmrColors.Amber
        else -> AmrColors.TextTertiary
    }
    val sipDot = if (okCount > 0) AmrColors.Emerald else AmrColors.TextTertiary

    Column(modifier = Modifier.fillMaxWidth().background(AmrColors.Bar)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(AmrColors.Emerald.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.GraphicEq,
                        contentDescription = null,
                        tint = AmrColors.EmeraldSoft,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Column {
                    Text(
                        text = "AMR SIP",
                        style = MaterialTheme.typography.titleMedium,
                        color = AmrColors.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (tsState.isConnected) tsState.ip else "AMR-NB Softphone",
                        fontSize = 10.sp,
                        color = if (tsState.isConnected) AmrColors.TealSoft else AmrColors.TextTertiary,
                        maxLines = 1
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // Single Interactive Dual-Status Dock
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = AmrColors.SurfaceHigh,
                    border = BorderStroke(1.dp, AmrColors.Border),
                    modifier = Modifier
                        .heightIn(min = 38.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(onClick = onOpenQuickStatus)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            StatusDot(color = tsDot, size = 7.dp)
                            Text(
                                "TS",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (tsState.isConnected) AmrColors.TextPrimary else AmrColors.TextSecondary
                            )
                        }
                        Box(modifier = Modifier.width(1.dp).height(12.dp).background(AmrColors.BorderStrong))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            StatusDot(color = sipDot, size = 7.dp)
                            Text(
                                if (enabledCount > 0) "$okCount/$enabledCount" else "Off",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (okCount > 0) AmrColors.TextPrimary else AmrColors.TextSecondary
                            )
                        }
                    }
                }

                IconButton(onClick = onOpenSettings, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Default.Settings, contentDescription = "Settings", tint = AmrColors.TextPrimary, modifier = Modifier.size(22.dp))
                }
            }
        }
        HorizontalDivider(color = AmrColors.Border, thickness = 0.5.dp)
    }
}
