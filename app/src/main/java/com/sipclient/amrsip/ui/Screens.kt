package com.sipclient.amrsip.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallMissed
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sipclient.amrsip.sip.SipCallState
import com.sipclient.amrsip.sip.SipNative
import com.sipclient.amrsip.sip.SipRegState
import com.sipclient.amrsip.tailscale.TailscaleManager
import com.sipclient.amrsip.tailscale.TailscaleUiState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private val BgCanvas = Color(0xFF0A0E14)
private val BgBar = Color(0xFF11161F)
private val BgCard = Color(0xFF151C27)
private val BgKey = Color(0xFF1A2230)
private val BorderSubtle = Color(0xFF253041)
private val AccentBlue = Color(0xFF3B82F6)
private val AccentGreen = Color(0xFF22C55E)
private val AccentGold = Color(0xFFFACC15)
private val AccentRed = Color(0xFFEF4444)
private val TextPrimary = Color(0xFFF8FAFC)
private val TextSecondary = Color(0xFF94A3B8)

private val AvatarPalette = listOf(
    Color(0xFF2563EB),
    Color(0xFF0D9488),
    Color(0xFF7C3AED),
    Color(0xFFD97706),
    Color(0xFFDB2777),
    Color(0xFF059669)
)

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
    val hasContactsPerm by controller.hasContactsPermission.collectAsState()
    val hasCallLogPerm by controller.hasCallLogPermission.collectAsState()
    val callLogs by controller.callLogs.collectAsState()
    val muted by controller.muted.collectAsState()
    val speaker by controller.speaker.collectAsState()
    val systemCallMode by controller.systemCallMode.collectAsState()
    val autoFailover by controller.autoFailover.collectAsState()
    val keepAliveService by controller.keepAliveService.collectAsState()

    var selectedTab by rememberSaveable { mutableIntStateOf(2) } // 0=Contacts, 1=Recents, 2=Dialer
    var settingsSection by rememberSaveable { mutableStateOf<Int?>(null) } // null=closed, 0=Accounts, 1=Tailscale, 2=Logs
    var dialerNumber by rememberSaveable { mutableStateOf("") }
    var editingAccount by remember { mutableStateOf<SipAccount?>(null) }

    if (callState.callId >= 0) {
        val callAcc = accounts.find { it.pjsipAccId == callState.accId }
        val cleanNum = extractCleanNumber(callState.remoteUri)
        val matchedName = contacts.firstOrNull {
            val a = it.number.filter { c -> c.isDigit() }.takeLast(10)
            val b = cleanNum.filter { c -> c.isDigit() }.takeLast(10)
            a.isNotEmpty() && a == b
        }?.name ?: ""
        ActiveCallScreen(
            accountLabel = callAcc?.label ?: "SIP",
            displayTitle = matchedName.ifBlank { cleanNum.ifBlank { "Unknown" } },
            displaySubtitle = if (matchedName.isNotBlank()) cleanNum else "",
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
            onAddAccount = { editingAccount = SipAccount(label = "Account ${accounts.size + 1}", priority = accounts.size + 1) },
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
            StatusHeader(
                accounts = accounts,
                regStates = regStates,
                tsState = tsState,
                onOpenTailscale = { settingsSection = 1 },
                onOpenAccounts = { settingsSection = 0 },
                onOpenSettings = { settingsSection = 0 }
            )
        },
        bottomBar = {
            NavigationBar(
                containerColor = BgBar,
                tonalElevation = 0.dp
            ) {
                val navColors = NavigationBarItemDefaults.colors(
                    selectedIconColor = AccentBlue,
                    selectedTextColor = TextPrimary,
                    indicatorColor = AccentBlue.copy(alpha = 0.16f),
                    unselectedIconColor = TextSecondary,
                    unselectedTextColor = TextSecondary
                )
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = {
                        selectedTab = 0
                        controller.loadContacts()
                    },
                    icon = { Icon(Icons.Default.Contacts, contentDescription = "Contacts") },
                    label = { Text("Contacts", fontWeight = FontWeight.Medium) },
                    colors = navColors
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = {
                        selectedTab = 1
                        controller.loadPhoneCallLogs()
                    },
                    icon = { Icon(Icons.Default.History, contentDescription = "Recents") },
                    label = { Text("Recents", fontWeight = FontWeight.Medium) },
                    colors = navColors
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.Dialpad, contentDescription = "Dialer") },
                    label = { Text("Dialer", fontWeight = FontWeight.Medium) },
                    colors = navColors
                )
            }
        },
        containerColor = BgCanvas
    ) { padding ->
        Box(modifier = Modifier.padding(padding).fillMaxSize()) {
            when (selectedTab) {
                0 -> ContactsTab(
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
                1 -> RecentsTab(
                    callLogs = callLogs,
                    hasCallLogPermission = hasCallLogPerm,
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
                    onClearSipLogs = { controller.clearCallLogs() }
                )
                2 -> DialerTab(
                    number = dialerNumber,
                    onNumberChange = { dialerNumber = it },
                    contacts = contacts,
                    accounts = accounts,
                    activeAccountId = activeAccountId,
                    regStates = regStates,
                    controller = controller,
                    onOpenSettings = { settingsSection = 0 }
                )
            }
        }
    }
}

@Composable
private fun StatusHeader(
    accounts: List<SipAccount>,
    regStates: Map<Int, SipRegState>,
    tsState: TailscaleUiState,
    onOpenTailscale: () -> Unit,
    onOpenAccounts: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val enabledCount = accounts.count { it.enabled && it.serverHost.isNotBlank() }
    val okCount = accounts.count { it.pjsipAccId >= 0 && regStates[it.pjsipAccId]?.registered == true }

    Column(modifier = Modifier.fillMaxWidth().background(BgBar)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(AccentBlue.copy(alpha = 0.2f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.PhoneInTalk, contentDescription = null, tint = AccentBlue, modifier = Modifier.size(16.dp))
                }
                Text(
                    text = "AMR SIP",
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatusPill(
                    label = if (tsState.isConnected) tsState.ip else "TS Off",
                    active = tsState.isConnected,
                    activeColor = AccentBlue,
                    onClick = onOpenTailscale
                )
                StatusPill(
                    label = if (enabledCount > 0) "SIP $okCount/$enabledCount" else "SIP Off",
                    active = okCount > 0,
                    activeColor = AccentGreen,
                    onClick = onOpenAccounts
                )
                IconButton(onClick = onOpenSettings, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.Settings, contentDescription = "Settings", tint = TextPrimary)
                }
            }
        }
        HorizontalDivider(color = BorderSubtle, thickness = 0.5.dp)
    }
}

@Composable
private fun StatusPill(
    label: String,
    active: Boolean,
    activeColor: Color,
    onClick: (() -> Unit)? = null
) {
    Surface(
        color = if (active) activeColor.copy(alpha = 0.18f) else BgKey,
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, if (active) activeColor.copy(alpha = 0.45f) else BorderSubtle),
        modifier = if (onClick != null) Modifier.clip(RoundedCornerShape(999.dp)).clickable(onClick = onClick) else Modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(if (active) activeColor else TextSecondary)
            )
            Text(
                text = label,
                color = if (active) TextPrimary else TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ContactAvatar(name: String, sizeDp: Int = 40) {
    val initial = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
    val bg = AvatarPalette[abs(name.hashCode()) % AvatarPalette.size]
    Box(
        modifier = Modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .background(bg.copy(alpha = 0.22f)),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = initial,
            color = bg,
            fontWeight = FontWeight.Bold,
            fontSize = (sizeDp * 0.42f).sp
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DialerTab(
    number: String,
    onNumberChange: (String) -> Unit,
    contacts: List<ContactEntry>,
    accounts: List<SipAccount>,
    activeAccountId: String,
    regStates: Map<Int, SipRegState>,
    controller: SipController,
    onOpenSettings: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    var dropdownExpanded by remember { mutableStateOf(false) }

    val activeAcc = accounts.find { it.id == activeAccountId } ?: accounts.firstOrNull()
    val activeReg = activeAcc?.let { if (it.pjsipAccId >= 0) regStates[it.pjsipAccId] else null }
    val isRegistered = activeReg?.registered == true

    val favorites = remember(contacts) { contacts.filter { it.starred } }
    val matches = remember(number, contacts) {
        if (number.isBlank()) emptyList()
        else contacts.filter {
            it.number.contains(number) || matchesT9(it.name, number)
        }.take(2)
    }

    val keys = listOf(
        listOf("1" to "", "2" to "ABC", "3" to "DEF"),
        listOf("4" to "GHI", "5" to "JKL", "6" to "MNO"),
        listOf("7" to "PQRS", "8" to "TUV", "9" to "WXYZ"),
        listOf("*" to "", "0" to "+", "#" to "")
    )

    BoxWithConstraints(modifier = Modifier.fillMaxSize().imePadding()) {
        val minH = maxHeight
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = minH)
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Compact Active Parallel Account Switcher
            Box(modifier = Modifier.fillMaxWidth()) {
                Surface(
                    color = BgCard,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { dropdownExpanded = true }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = activeAcc?.label ?: "No Account",
                                color = TextPrimary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp
                            )
                            Text(
                                text = if (activeAcc != null && activeAcc.serverHost.isNotBlank())
                                    "${activeAcc.username}@${activeAcc.serverHost}" +
                                        if (activeAcc.useTailscale) " • Tailscale" else " • Direct LAN"
                                else "Tap to configure account",
                                color = TextSecondary,
                                fontSize = 11.sp
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (!isRegistered && !activeAcc?.serverHost.isNullOrBlank()) {
                                Surface(
                                    color = AccentBlue.copy(alpha = 0.2f),
                                    shape = RoundedCornerShape(999.dp),
                                    modifier = Modifier.clip(RoundedCornerShape(999.dp)).clickable { controller.connectAllEnabled() }
                                ) {
                                    Text(
                                        "Connect",
                                        color = AccentBlue,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                }
                            } else {
                                StatusPill(
                                    label = if (isRegistered) "Ready" else "Offline",
                                    active = isRegistered,
                                    activeColor = AccentGreen
                                )
                            }
                            Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Switch", tint = TextSecondary)
                        }
                    }
                }

                DropdownMenu(
                    expanded = dropdownExpanded,
                    onDismissRequest = { dropdownExpanded = false }
                ) {
                    accounts.forEach { acc ->
                        val reg = if (acc.pjsipAccId >= 0) regStates[acc.pjsipAccId]?.registered == true else false
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text(
                                        "${acc.label} (${if (reg) "OK" else "Off"})",
                                        fontWeight = if (acc.id == activeAccountId) FontWeight.Bold else FontWeight.Normal
                                    )
                                    Text(
                                        "${acc.username}@${acc.serverHost.ifBlank { "unconfigured" }}",
                                        fontSize = 11.sp,
                                        color = TextSecondary
                                    )
                                }
                            },
                            onClick = {
                                controller.setActiveAccount(acc.id)
                                dropdownExpanded = false
                            },
                            leadingIcon = {
                                if (acc.id == activeAccountId) Icon(Icons.Default.Check, contentDescription = null, tint = AccentBlue)
                            }
                        )
                    }
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Manage Accounts & Tailscale") },
                        leadingIcon = { Icon(Icons.Default.Settings, contentDescription = null) },
                        onClick = {
                            dropdownExpanded = false
                            onOpenSettings()
                        }
                    )
                }
            }

            // Favorites Quick-Dial Bar (hidden when typing T9 matches so layout never jumps/cramps)
            if (favorites.isNotEmpty() && number.isBlank()) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 2.dp)
                ) {
                    items(favorites) { fav ->
                        Surface(
                            color = BgCard,
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .clickable {
                                    onNumberChange(fav.number)
                                    controller.makeCall(fav.number)
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 6.dp, end = 12.dp, top = 5.dp, bottom = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp)
                            ) {
                                ContactAvatar(fav.name, sizeDp = 24)
                                Text(
                                    fav.name,
                                    color = TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            // Live T9 / Number Match (single clean row so dialpad never shifts)
            if (matches.isNotEmpty()) {
                val m = matches.first()
                Surface(
                    color = BgCard,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { onNumberChange(m.number) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            ContactAvatar(m.name, sizeDp = 30)
                            Column {
                                Text(m.name, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                Text(m.number, color = TextSecondary, fontSize = 11.sp)
                            }
                        }
                        IconButton(
                            onClick = { controller.makeCall(m.number) },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(Icons.Default.Call, contentDescription = "Call", tint = AccentGreen, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
        // Borderless Large Number Display
        Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Spacer(Modifier.width(40.dp))
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    if (number.isEmpty()) {
                        Text(
                            "Enter number",
                            color = TextSecondary.copy(alpha = 0.45f),
                            fontSize = 26.sp,
                            fontWeight = FontWeight.Normal
                        )
                    }
                    BasicTextField(
                        value = number,
                        onValueChange = onNumberChange,
                        readOnly = true,
                        singleLine = true,
                        cursorBrush = SolidColor(AccentBlue),
                        textStyle = TextStyle(
                            color = TextPrimary,
                            fontSize = when {
                                number.length > 15 -> 22.sp
                                number.length > 11 -> 28.sp
                                else -> 34.sp
                            },
                            fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.Center,
                            letterSpacing = 1.sp
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Box(modifier = Modifier.width(40.dp), contentAlignment = Alignment.Center) {
                    if (number.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .combinedClickable(
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onNumberChange(number.dropLast(1))
                                    },
                                    onLongClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onNumberChange("")
                                    }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.Backspace,
                                contentDescription = "Backspace",
                                tint = TextSecondary,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            HorizontalDivider(color = BorderSubtle.copy(alpha = 0.7f), thickness = 1.dp, modifier = Modifier.padding(horizontal = 24.dp))
        }

        Spacer(Modifier.height(18.dp))

        // Tactile Dialpad
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            keys.forEach { row ->
                Row(
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    row.forEach { (digit, letters) ->
                        Surface(
                            modifier = Modifier
                                .size(74.dp)
                                .clip(CircleShape)
                                .combinedClickable(
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onNumberChange(number + digit)
                                    },
                                    onLongClick = {
                                        if (digit == "0") {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            onNumberChange("$number+")
                                        }
                                    }
                                ),
                            shape = CircleShape,
                            color = BgKey
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Text(digit, fontSize = 26.sp, color = TextPrimary, fontWeight = FontWeight.Medium)
                                if (letters.isNotEmpty()) {
                                    Text(letters, fontSize = 9.sp, color = TextSecondary, letterSpacing = 1.sp)
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // Emerald Call Button
        Surface(
            modifier = Modifier
                .size(68.dp)
                .clip(CircleShape)
                .clickable(enabled = number.isNotBlank()) {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    controller.makeCall(number)
                },
            shape = CircleShape,
            color = if (number.isNotBlank() && isRegistered) AccentGreen else if (number.isNotBlank()) AccentBlue else BgKey
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Default.Call,
                    contentDescription = "Call",
                    tint = if (number.isNotBlank()) Color.White else TextSecondary,
                    modifier = Modifier.size(28.dp)
                )
            }
        }
        }
        }
    }
}

@Composable
private fun RecentsTab(
    callLogs: List<CallLogEntry>,
    hasCallLogPermission: Boolean,
    onRefresh: () -> Unit,
    onCallNumber: (String) -> Unit,
    onClearSipLogs: () -> Unit
) {
    var filter by remember { mutableIntStateOf(0) } // 0=All, 1=SIP, 2=Missed
    val fmt = remember { SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()) }

    val filtered = remember(callLogs, filter) {
        when (filter) {
            1 -> callLogs.filter { it.source == "SIP" }
            2 -> callLogs.filter { it.direction == "MISSED" }
            else -> callLogs
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = filter == 0, onClick = { filter = 0 }, label = { Text("All") })
                FilterChip(selected = filter == 1, onClick = { filter = 1 }, label = { Text("SIP") })
                FilterChip(selected = filter == 2, onClick = { filter = 2 }, label = { Text("Missed") })
            }
            Row {
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh", tint = TextSecondary)
                }
                if (callLogs.any { it.source == "SIP" }) {
                    TextButton(onClick = onClearSipLogs) { Text("Clear SIP") }
                }
            }
        }

        if (!hasCallLogPermission) {
            Surface(
                color = BgCard,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, BorderSubtle)
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Allow Call Log permission to view phone call history.",
                        color = TextSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onRefresh) { Text("Allow") }
                }
            }
        }

        if (filtered.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No calls in this view", color = TextSecondary)
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(filtered, key = { it.id }) { entry ->
                    val icon = when (entry.direction) {
                        "INCOMING" -> Icons.AutoMirrored.Filled.CallReceived
                        "MISSED" -> Icons.AutoMirrored.Filled.CallMissed
                        else -> Icons.AutoMirrored.Filled.CallMade
                    }
                    val tint = when (entry.direction) {
                        "INCOMING" -> AccentGreen
                        "MISSED" -> AccentRed
                        else -> AccentBlue
                    }
                    Surface(
                        color = BgCard,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, BorderSubtle),
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { onCallNumber(entry.number) }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(CircleShape)
                                        .background(tint.copy(alpha = 0.16f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(icon, contentDescription = entry.direction, tint = tint, modifier = Modifier.size(18.dp))
                                }
                                Column {
                                    Text(
                                        entry.displayName.ifBlank { entry.number },
                                        color = if (entry.direction == "MISSED") AccentRed else TextPrimary,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        buildString {
                                            if (entry.displayName.isNotBlank()) append("${entry.number} • ")
                                            append(fmt.format(Date(entry.timestampMs)))
                                            if (entry.durationSec > 0) append(" • ${entry.durationSec}s")
                                        },
                                        color = TextSecondary,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Surface(
                                    color = if (entry.source == "SIP") AccentBlue.copy(alpha = 0.18f) else BgKey,
                                    shape = RoundedCornerShape(6.dp)
                                ) {
                                    Text(
                                        entry.accountLabel,
                                        color = if (entry.source == "SIP") AccentBlue else TextSecondary,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                                IconButton(onClick = { onCallNumber(entry.number) }, modifier = Modifier.size(36.dp)) {
                                    Icon(Icons.Default.Call, contentDescription = "Call", tint = AccentGreen, modifier = Modifier.size(20.dp))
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
private fun ContactsTab(
    contacts: List<ContactEntry>,
    hasPermission: Boolean,
    onRefresh: () -> Unit,
    onToggleFavorite: (String) -> Unit,
    onSelectNumber: (String) -> Unit,
    onCallNumber: (String) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var activeLetter by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    val filtered = remember(contacts, query) {
        if (query.isBlank()) contacts
        else contacts.filter {
            it.name.contains(query, ignoreCase = true) || it.number.contains(query)
        }
    }

    val favorites = remember(filtered) { filtered.filter { it.starred } }
    val alphabet = remember { listOf("★") + ('A'..'Z').map { it.toString() } + listOf("#") }

    val letterIndexMap = remember(filtered, favorites) {
        val map = mutableMapOf<String, Int>()
        var idx = 0
        if (favorites.isNotEmpty()) {
            map["★"] = 0
            // +1 for "fav_header", +favorites.size rows, +1 for "all_header"
            idx += 1 + favorites.size + 1
        }
        filtered.forEach { c ->
            val ch = c.name.firstOrNull()?.uppercaseChar()
            val key = if (ch != null && ch in 'A'..'Z') ch.toString() else "#"
            if (!map.containsKey(key)) {
                map[key] = idx
            }
            idx++
        }
        map
    }

    Column(modifier = Modifier.fillMaxSize().padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 6.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("Search ${contacts.size} contacts...") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) {
                        Icon(Icons.Default.Close, contentDescription = "Clear")
                    }
                }
            },
            shape = RoundedCornerShape(28.dp),
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(end = 8.dp)
        )
        Spacer(Modifier.height(10.dp))

        if (!hasPermission) {
            Surface(
                color = BgCard,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, BorderSubtle),
                modifier = Modifier.padding(end = 8.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Contacts permission not granted", color = TextPrimary, fontWeight = FontWeight.SemiBold)
                    Text("Allow Contacts access to view your contacts list.", color = TextSecondary, fontSize = 12.sp)
                    Button(onClick = onRefresh) { Text("Allow Contacts") }
                }
            }
            return
        }

        if (filtered.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No contacts found", color = TextSecondary)
            }
            return
        }

        Box(modifier = Modifier.fillMaxSize()) {
            Row(modifier = Modifier.fillMaxSize()) {
                LazyColumn(
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f).padding(end = 4.dp)
                ) {
                    if (favorites.isNotEmpty()) {
                        item(key = "fav_header") {
                            Text(
                                "★ Favorites",
                                color = AccentGold,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(vertical = 2.dp, horizontal = 4.dp)
                            )
                        }
                        items(favorites, key = { "fav_${it.name}_${it.number}" }) { contact ->
                            ContactRow(contact, onToggleFavorite, onSelectNumber, onCallNumber)
                        }
                        item(key = "all_header") {
                            Text(
                                "All Contacts",
                                color = TextSecondary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(top = 6.dp, bottom = 2.dp, start = 4.dp)
                            )
                        }
                    }
                    items(filtered, key = { "all_${it.name}_${it.number}" }) { contact ->
                        ContactRow(contact, onToggleFavorite, onSelectNumber, onCallNumber)
                    }
                }

                // Floating A-Z Fast-Scroll Pill
                var barHeight by remember { mutableIntStateOf(1) }
                Surface(
                    color = BgBar.copy(alpha = 0.85f),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(0.5.dp, BorderSubtle),
                    modifier = Modifier
                        .width(24.dp)
                        .fillMaxHeight()
                        .padding(vertical = 4.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .onSizeChanged { barHeight = it.height.coerceAtLeast(1) }
                            .pointerInput(letterIndexMap) {
                                detectVerticalDragGestures(
                                    onDragEnd = { activeLetter = null },
                                    onDragCancel = { activeLetter = null }
                                ) { change, _ ->
                                    val frac = (change.position.y / barHeight).coerceIn(0f, 0.999f)
                                    val letter = alphabet[(frac * alphabet.size).toInt()]
                                    activeLetter = letter
                                    letterIndexMap[letter]?.let { targetIdx ->
                                        scope.launch { listState.scrollToItem(targetIdx) }
                                    }
                                }
                            },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.SpaceEvenly
                    ) {
                        alphabet.forEach { letter ->
                            val available = letterIndexMap.containsKey(letter)
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .clickable(enabled = available) {
                                        letterIndexMap[letter]?.let { targetIdx ->
                                            scope.launch { listState.scrollToItem(targetIdx) }
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = letter,
                                    fontSize = 9.sp,
                                    lineHeight = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (available) AccentBlue else TextSecondary.copy(alpha = 0.35f)
                                )
                            }
                        }
                    }
                }
            }

            // Floating Letter Bubble when dragging A-Z
            activeLetter?.let { letter ->
                Surface(
                    color = AccentBlue,
                    shape = CircleShape,
                    shadowElevation = 6.dp,
                    modifier = Modifier.align(Alignment.Center).size(64.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(letter, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun ContactRow(
    contact: ContactEntry,
    onToggleFavorite: (String) -> Unit,
    onSelectNumber: (String) -> Unit,
    onCallNumber: (String) -> Unit
) {
    Surface(
        color = BgCard,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, BorderSubtle),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { onSelectNumber(contact.number) }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f)
            ) {
                ContactAvatar(contact.name, sizeDp = 38)
                Column {
                    Text(contact.name, color = TextPrimary, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(contact.number, color = TextSecondary, fontSize = 12.sp)
                }
            }
            Row {
                IconButton(onClick = { onToggleFavorite(contact.number) }, modifier = Modifier.size(36.dp)) {
                    Icon(
                        if (contact.starred) Icons.Default.Star else Icons.Default.StarBorder,
                        contentDescription = "Favorite",
                        tint = if (contact.starred) AccentGold else TextSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(onClick = { onCallNumber(contact.number) }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Call, contentDescription = "Call", tint = AccentGreen, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

@Composable
private fun SettingsHubScreen(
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
            Column(modifier = Modifier.fillMaxWidth().background(BgBar)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
                    }
                    Text("Settings & Configs", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                }
                TabRow(selectedTabIndex = section, containerColor = BgBar) {
                    Tab(selected = section == 0, onClick = { section = 0 }, text = { Text("Accounts") })
                    Tab(selected = section == 1, onClick = { section = 1 }, text = { Text("Tailscale") })
                    Tab(selected = section == 2, onClick = { section = 2 }, text = { Text("SIP/TS Logs") })
                }
            }
        },
        containerColor = BgCanvas
    ) { padding ->
        Box(modifier = Modifier.padding(padding).navigationBarsPadding().fillMaxSize()) {
            when (section) {
                0 -> AccountsSection(accounts, activeAccountId, regStates, systemCallMode, autoFailover, keepAliveService, controller, onAddAccount, onEditAccount)
                1 -> TailscaleSection(tsState, tsConfig, controller) { host, ip ->
                    onAddPeerAsAccount(host, ip)
                    section = 0
                }
                2 -> {
                    val clipboard = LocalClipboardManager.current
                    val ctx = LocalContext.current
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                enabled = systemLogs.isNotEmpty(),
                                onClick = {
                                    clipboard.setText(AnnotatedString(systemLogs.joinToString("\n")))
                                    Toast.makeText(ctx, "Logs copied", Toast.LENGTH_SHORT).show()
                                }
                            ) { Text("Copy") }
                            TextButton(
                                enabled = systemLogs.isNotEmpty(),
                                onClick = { SipNative.clearLogs() }
                            ) { Text("Clear") }
                        }
                        LazyColumn(
                            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
                            reverseLayout = true
                        ) {
                            items(systemLogs.reversed()) { line ->
                                Text(
                                    text = line,
                                    color = Color(0xFFCBD5E1),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(vertical = 2.dp)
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
    var confirmReset by remember { mutableStateOf(false) }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Reset Tailscale Device?") },
            text = { Text("This logs out this device and clears its saved Tailscale identity. You will need to sign in again.") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmReset = false
                        controller.resetTailscaleDevice()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AccentRed)
                ) { Text("Reset") }
            },
            dismissButton = {
                TextButton(onClick = { confirmReset = false }) { Text("Cancel") }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Surface(
            color = BgCard,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, BorderSubtle)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Built-in Tailscale (tsnet)", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text(
                    "Status: ${tsState.backendState}" + if (tsState.ip.isNotEmpty()) " • IP: ${tsState.ip}" else "",
                    color = TextSecondary,
                    fontSize = 13.sp
                )
                OutlinedTextField(
                    value = hostname,
                    onValueChange = {
                        hostname = it
                        controller.updateTailscaleConfig(
                            TailscaleConfig(hostname = it, authMode = authMode, authKey = authKey)
                        )
                    },
                    label = { Text("Device Hostname") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Connection Mode", color = TextSecondary, fontSize = 12.sp)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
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
                        "Registers this app as a Tailscale device via interactive browser login (no auth key needed).",
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                    if ((tsState.backendState == "Starting" || tsState.backendState == "NeedsLogin") && tsState.authUrl.isEmpty()) {
                        Text(
                            "Waiting for Tailscale login URL...",
                            color = AccentBlue,
                            fontSize = 12.sp
                        )
                    }
                } else {
                    OutlinedTextField(
                        value = authKey,
                        onValueChange = {
                            authKey = it
                            controller.updateTailscaleConfig(
                                TailscaleConfig(hostname = hostname, authMode = authMode, authKey = it)
                            )
                        },
                        label = { Text("Auth Key (tskey-auth-...)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = {
                            controller.updateTailscaleConfig(
                                TailscaleConfig(
                                    hostname = hostname,
                                    authMode = authMode,
                                    authKey = authKey
                                )
                            )
                            controller.startTailscale()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (tsState.isConnected) "Reconnect" else "Start Tailscale")
                    }
                    OutlinedButton(
                        onClick = { controller.stopTailscale() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Stop")
                    }
                }
                TextButton(
                    onClick = { confirmReset = true },
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text("Reset / Logout Device", color = TextSecondary, fontSize = 12.sp)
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
                        colors = ButtonDefaults.buttonColors(containerColor = AccentBlue),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.OpenInBrowser, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Open Tailscale Login")
                    }
                }
            }
        }

        Text("Tailnet Peers (tap to add as SIP Account)", color = TextSecondary, fontSize = 13.sp)
        tsState.peers.forEach { peer ->
            Surface(
                color = BgCard,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, BorderSubtle),
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onSelectPeer(peer.hostname, peer.ip) }
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(peer.hostname, color = TextPrimary, fontWeight = FontWeight.Medium)
                        Text(peer.ip, color = TextSecondary, fontSize = 12.sp)
                    }
                    StatusPill(
                        label = if (peer.online) "Online" else "Offline",
                        active = peer.online,
                        activeColor = AccentGreen
                    )
                }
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
    val sortedAccounts = remember(accounts) { accounts.sortedBy { it.priority } }
    var pendingDelete by remember { mutableStateOf<SipAccount?>(null) }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete Account?") },
            text = { Text("Remove '${target.label}' (${target.username}@${target.serverHost.ifBlank { "not set" }})?") },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDelete = null
                        controller.deleteAccount(target.id)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AccentRed)
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Cancel") }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Surface(
            color = BgCard,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, BorderSubtle)
        ) {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("System Call Mode", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Text(
                            "Pause music on call, ringtone, Bluetooth buttons & CallStyle notification",
                            color = TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                    Switch(
                        checked = systemCallMode,
                        onCheckedChange = { controller.setSystemCallMode(it) }
                    )
                }
                HorizontalDivider(color = BorderSubtle, thickness = 0.5.dp)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Priority Auto-Failover", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Text(
                            "Use #1 first; if unreachable, automatically switch to #2, #3...",
                            color = TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                    Switch(
                        checked = autoFailover,
                        onCheckedChange = { controller.setAutoFailover(it) }
                    )
                }
                HorizontalDivider(color = BorderSubtle, thickness = 0.5.dp)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Background Notification", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Text(
                            "Keep persistent notification when idle for 24/7 background calls",
                            color = TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                    Switch(
                        checked = keepAliveService,
                        onCheckedChange = { controller.setKeepAliveService(it) }
                    )
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(onClick = { controller.connectAllEnabled() }, modifier = Modifier.weight(1f)) {
                Text("Connect All")
            }
            OutlinedButton(onClick = { controller.disconnectAll() }, modifier = Modifier.weight(1f)) {
                Text("Disconnect All")
            }
        }

        FilledTonalButton(onClick = onAdd, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.Add, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text("Add SIP Account")
        }

        sortedAccounts.forEachIndexed { idx, acc ->
            val reg = if (acc.pjsipAccId >= 0) regStates[acc.pjsipAccId] else null
            val isReg = reg?.registered == true
            val isActive = acc.id == activeAccountId

            Surface(
                color = BgCard,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, if (isActive) AccentBlue.copy(alpha = 0.6f) else BorderSubtle)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Surface(
                                color = AccentBlue.copy(alpha = 0.2f),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text(
                                    "#${acc.priority}",
                                    color = AccentBlue,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                            Column {
                                Text(acc.label, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                Text(
                                    "${acc.username}@${acc.serverHost.ifBlank { "not set" }}:${acc.serverPort}",
                                    color = TextSecondary,
                                    fontSize = 12.sp
                                )
                            }
                        }
                        Switch(
                            checked = acc.enabled,
                            onCheckedChange = { controller.toggleAccountEnabled(acc.id, it) }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StatusPill(
                            label = if (isReg) "OK (${reg?.code})" else (reg?.reason ?: if (acc.enabled) "Offline" else "Disabled"),
                            active = isReg,
                            activeColor = AccentGreen
                        )
                        StatusPill(
                            label = if (acc.useTailscale) "Tailscale ON" else "Tailscale OFF",
                            active = acc.useTailscale,
                            activeColor = AccentBlue
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(onClick = { controller.setActiveAccount(acc.id) }) {
                            Icon(
                                if (isActive) Icons.Default.RadioButtonChecked else Icons.Default.RadioButtonUnchecked,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(if (isActive) "Active for Dialing" else "Set Active")
                        }
                        Row {
                            IconButton(
                                onClick = { controller.moveAccountPriority(acc.id, -1) },
                                enabled = idx > 0
                            ) {
                                Icon(
                                    Icons.Default.ArrowUpward,
                                    contentDescription = "Higher Priority",
                                    tint = if (idx > 0) TextPrimary else TextSecondary.copy(alpha = 0.3f)
                                )
                            }
                            IconButton(
                                onClick = { controller.moveAccountPriority(acc.id, 1) },
                                enabled = idx < sortedAccounts.lastIndex
                            ) {
                                Icon(
                                    Icons.Default.ArrowDownward,
                                    contentDescription = "Lower Priority",
                                    tint = if (idx < sortedAccounts.lastIndex) TextPrimary else TextSecondary.copy(alpha = 0.3f)
                                )
                            }
                            IconButton(onClick = { onEdit(acc) }) {
                                Icon(Icons.Default.Edit, contentDescription = "Edit", tint = TextPrimary)
                            }
                            if (accounts.size > 1) {
                                IconButton(onClick = { pendingDelete = acc }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete", tint = AccentRed)
                                }
                            }
                        }
                    }
                }
            }
        }

        Surface(
            color = BgCard,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, BorderSubtle)
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Codec Configuration", color = TextPrimary, fontWeight = FontWeight.SemiBold)
                Text(
                    "1. AMR/8000 (OpenCORE AMR-NB Mode 7 octet-aligned)\n2. PCMA/8000\n3. PCMU/8000",
                    color = TextSecondary,
                    fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
private fun AccountEditorDialog(
    initial: SipAccount,
    onDismiss: () -> Unit,
    onSave: (SipAccount) -> Unit
) {
    var label by remember { mutableStateOf(initial.label) }
    var host by remember { mutableStateOf(initial.serverHost) }
    var port by remember { mutableStateOf(initial.serverPort.toString()) }
    var user by remember { mutableStateOf(initial.username) }
    var pass by remember { mutableStateOf(initial.password) }
    var priority by remember { mutableStateOf(initial.priority.toString()) }
    var useTs by remember { mutableStateOf(initial.useTailscale) }

    val parsedPort = port.toIntOrNull()
    val portError = parsedPort == null || parsedPort !in 1..65535
    val hostError = host.trim().isEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("SIP Account") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(value = label, onValueChange = { label = it }, label = { Text("Account Name") }, singleLine = true)
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text("Server IP / Host") },
                    isError = hostError,
                    supportingText = if (hostError) { { Text("Required") } } else null,
                    singleLine = true
                )
                OutlinedTextField(
                    value = port,
                    onValueChange = { port = it.filter { c -> c.isDigit() } },
                    label = { Text("UDP Port (1-65535)") },
                    isError = portError,
                    supportingText = if (portError) { { Text("Enter a port from 1 to 65535") } } else null,
                    singleLine = true
                )
                OutlinedTextField(value = user, onValueChange = { user = it }, label = { Text("Username") }, singleLine = true)
                OutlinedTextField(
                    value = pass,
                    onValueChange = { pass = it },
                    label = { Text("Password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation()
                )
                OutlinedTextField(
                    value = priority,
                    onValueChange = { priority = it.filter { c -> c.isDigit() } },
                    label = { Text("Priority (1 = Primary, 2, 3...)") },
                    singleLine = true
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Tailscale (ON / OFF)")
                    Switch(checked = useTs, onCheckedChange = { useTs = it })
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !portError && !hostError,
                onClick = {
                    onSave(
                        initial.copy(
                            label = label.ifBlank { "Account" },
                            serverHost = host.trim(),
                            serverPort = (parsedPort ?: 5061).coerceIn(1, 65535),
                            username = user.trim(),
                            password = pass,
                            priority = (priority.toIntOrNull() ?: 1).coerceAtLeast(1),
                            useTailscale = useTs
                        )
                    )
                }
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun ActiveCallScreen(
    accountLabel: String,
    displayTitle: String,
    displaySubtitle: String,
    callState: SipCallState,
    muted: Boolean,
    speaker: Boolean,
    onAnswer: () -> Unit,
    onHangup: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onDtmf: (String) -> Unit
) {
    var seconds by remember(callState.callId) { mutableIntStateOf(0) }
    var showDtmf by remember { mutableStateOf(false) }

    LaunchedEffect(callState.callId, callState.stateCode) {
        if (callState.stateCode == 5) {
            while (true) {
                delay(1000)
                seconds++
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgCanvas)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(32.dp))
            Text(accountLabel, color = AccentBlue, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Text(
                displayTitle,
                color = TextPrimary,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
            if (displaySubtitle.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(displaySubtitle, color = TextSecondary, fontSize = 14.sp)
            }
            Spacer(Modifier.height(8.dp))
            Text(
                if (callState.stateCode == 5) String.format(Locale.US, "%02d:%02d", seconds / 60, seconds % 60)
                else callState.stateText,
                color = TextSecondary,
                fontSize = 16.sp
            )
            if (callState.codec.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                StatusPill(label = callState.codec, active = true, activeColor = AccentBlue)
            }
        }

        if (showDtmf) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("*", "0", "#")).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        row.forEach { d ->
                            FilledTonalButton(
                                onClick = { onDtmf(d) },
                                modifier = Modifier.size(56.dp),
                                contentPadding = PaddingValues(0.dp)
                            ) {
                                Text(d, fontSize = 18.sp)
                            }
                        }
                    }
                }
            }
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(24.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                IconButton(onClick = onToggleMute) {
                    Icon(
                        if (muted) Icons.Default.MicOff else Icons.Default.Mic,
                        contentDescription = "Mute",
                        tint = if (muted) AccentRed else TextPrimary
                    )
                }
                IconButton(onClick = { showDtmf = !showDtmf }) {
                    Icon(Icons.Default.Dialpad, contentDescription = "DTMF", tint = TextPrimary)
                }
                IconButton(onClick = onToggleSpeaker) {
                    Icon(
                        Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = "Speaker",
                        tint = if (speaker) AccentBlue else TextPrimary
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                if (callState.stateCode == 2) {
                    Button(
                        onClick = onAnswer,
                        colors = ButtonDefaults.buttonColors(containerColor = AccentGreen),
                        shape = CircleShape,
                        modifier = Modifier.size(72.dp),
                        contentPadding = PaddingValues(0.dp)
                    ) {
                        Icon(Icons.Default.Call, contentDescription = "Answer", tint = Color.White)
                    }
                }
                Button(
                    onClick = onHangup,
                    colors = ButtonDefaults.buttonColors(containerColor = AccentRed),
                    shape = CircleShape,
                    modifier = Modifier.size(72.dp),
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Icon(Icons.Default.CallEnd, contentDescription = "Hangup", tint = Color.White)
                }
            }
        }
    }
}

private fun extractCleanNumber(uri: String): String {
    val m = Regex("sip:([^@>;\\s]+)").find(uri)
    return (m?.groupValues?.getOrNull(1) ?: uri)
        .replace(Regex("^sip:", RegexOption.IGNORE_CASE), "")
        .substringBefore("@")
        .trim('<', '>', '"', ' ')
}

private fun matchesT9(name: String, digits: String): Boolean {
    val cleanDigits = digits.filter { it.isDigit() || it == '*' || it == '#' }
    if (cleanDigits.isBlank()) return false
    val t9 = buildString {
        name.lowercase().forEach { c ->
            when (c) {
                'a', 'b', 'c' -> append('2')
                'd', 'e', 'f' -> append('3')
                'g', 'h', 'i' -> append('4')
                'j', 'k', 'l' -> append('5')
                'm', 'n', 'o' -> append('6')
                'p', 'q', 'r', 's' -> append('7')
                't', 'u', 'v' -> append('8')
                'w', 'x', 'y', 'z' -> append('9')
                in '0'..'9', '*', '#' -> append(c)
                else -> {} // ignore spaces/punctuation so "Mom Home" matches "6664663"
            }
        }
    }
    return t9.contains(cleanDigits)
}
