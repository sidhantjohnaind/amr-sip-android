package com.sipclient.amrsip.ui

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sipclient.amrsip.sip.SipRegState
import com.sipclient.amrsip.tailscale.TailscaleUiState
import com.sipclient.amrsip.ui.theme.AmrColors

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DialerScreen(
    number: String,
    onNumberChange: (String) -> Unit,
    contacts: List<ContactEntry>,
    accounts: List<SipAccount>,
    activeAccountId: String,
    regStates: Map<Int, SipRegState>,
    tsState: TailscaleUiState,
    lastDialedNumber: String,
    controller: SipController,
    onOpenQuickStatus: () -> Unit,
    onOpenTailscale: () -> Unit,
    onOpenAccounts: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current

    val activeAcc = accounts.find { it.id == activeAccountId } ?: accounts.firstOrNull()
    val activeReg = activeAcc?.let { if (it.pjsipAccId >= 0) regStates[it.pjsipAccId] else null }
    val isRegistered = activeReg?.registered == true
    val needsTailscale = activeAcc?.useTailscale == true && !tsState.isConnected
    val tsBusy = tsState.backendState == "Starting" || tsState.backendState == "NeedsLogin"

    val favorites = remember(contacts) { contacts.filter { it.starred } }
    val topMatch = remember(number, contacts) {
        if (number.isBlank()) null
        else contacts.firstOrNull {
            normalizeDigits(it.number).contains(normalizeDigits(number).ifEmpty { number }) ||
                it.number.contains(number, ignoreCase = true) ||
                matchesT9(it.name, number)
        }
    }

    val keys = remember {
        listOf(
            listOf("1" to "·", "2" to "ABC", "3" to "DEF"),
            listOf("4" to "GHI", "5" to "JKL", "6" to "MNO"),
            listOf("7" to "PQRS", "8" to "TUV", "9" to "WXYZ"),
            listOf("*" to "", "0" to "+", "#" to "")
        )
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize().imePadding()) {
        val minHeight = maxHeight
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = minHeight)
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Top zone: Smart Line & Tailscale Action Card + Favorites Speed Dial
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                SmartLineBanner(
                    account = activeAcc,
                    isRegistered = isRegistered,
                    tsState = tsState,
                    needsTailscale = needsTailscale,
                    tsBusy = tsBusy,
                    onCardClick = onOpenQuickStatus,
                    onSmartAction = {
                        when {
                            activeAcc == null || activeAcc.serverHost.isBlank() -> onOpenAccounts()
                            needsTailscale && tsState.authUrl.isNotEmpty() -> onOpenTailscale()
                            needsTailscale && !tsBusy -> controller.startTailscale()
                            needsTailscale && tsBusy -> onOpenTailscale()
                            else -> controller.connectAllEnabled()
                        }
                    }
                )

                // Speed-Dial Favorites Carousel (hidden when typing to keep focus on number)
                AnimatedVisibility(
                    visible = favorites.isNotEmpty() && number.isBlank(),
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "SPEED DIAL",
                            style = MaterialTheme.typography.labelSmall,
                            color = AmrColors.TextTertiary,
                            letterSpacing = 1.sp,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            contentPadding = PaddingValues(horizontal = 2.dp, vertical = 2.dp)
                        ) {
                            items(favorites, key = { "${it.name}_${it.number}" }) { fav ->
                                val shortName = fav.name.trim().substringBefore(" ").ifBlank { fav.name }
                                Column(
                                    modifier = Modifier
                                        .width(64.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                        .clickable {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            onNumberChange(fav.number)
                                            controller.makeCall(fav.number)
                                        }
                                        .padding(vertical = 2.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    ContactAvatar(name = fav.name, size = 46.dp, photoUri = fav.photoUri)
                                    Text(
                                        text = shortName,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = AmrColors.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Middle-bottom zone: Display + Tactile Keypad + Primary Call Row (Thumb Arc)
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Live T9 / Number Match Suggestion (collapses to 0dp when empty so keypad sits comfortably)
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = topMatch != null,
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically()
                    ) {
                        topMatch?.let { m ->
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = AmrColors.Surface,
                                border = BorderStroke(1.dp, AmrColors.Border),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable { onNumberChange(m.number) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    ContactAvatar(m.name, size = 34.dp, photoUri = m.photoUri)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            m.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = AmrColors.TextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            m.number,
                                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                            color = AmrColors.TextSecondary,
                                            maxLines = 1
                                        )
                                    }
                                    FilledIconButton(
                                        onClick = { controller.makeCall(m.number) },
                                        colors = IconButtonDefaults.filledIconButtonColors(
                                            containerColor = AmrColors.Emerald.copy(alpha = 0.18f),
                                            contentColor = AmrColors.EmeraldSoft
                                        ),
                                        modifier = Modifier.size(40.dp)
                                    ) {
                                        Icon(Icons.Default.Call, contentDescription = "Call ${m.name}", modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }

                // Sculpted Borderless Number Display
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 60.dp)
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    if (number.isEmpty()) {
                        Text(
                            text = "Enter number",
                            style = MaterialTheme.typography.headlineMedium,
                            color = AmrColors.TextTertiary.copy(alpha = 0.6f),
                            textAlign = TextAlign.Center
                        )
                    } else {
                        Text(
                            text = number,
                            style = TextStyle(
                                color = AmrColors.TextPrimary,
                                fontSize = when {
                                    number.length > 16 -> 24.sp
                                    number.length > 12 -> 30.sp
                                    else -> 38.sp
                                },
                                fontWeight = FontWeight.Medium,
                                letterSpacing = 1.2.sp,
                                fontFeatureSettings = "tnum",
                                textAlign = TextAlign.Center
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                HorizontalDivider(
                    color = if (number.isNotEmpty()) AmrColors.Emerald.copy(alpha = 0.4f) else AmrColors.Border,
                    thickness = 1.dp,
                    modifier = Modifier.padding(horizontal = 28.dp)
                )

                Spacer(Modifier.height(12.dp))

                // Tactile Sculpted Pill Keypad
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    keys.forEach { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            row.forEach { (digit, letters) ->
                                DialKey(
                                    digit = digit,
                                    letters = letters,
                                    modifier = Modifier.weight(1f).height(58.dp),
                                    onTap = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onNumberChange(number + digit)
                                    },
                                    onLongTap = if (digit == "0") {
                                        {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            onNumberChange("$number+")
                                        }
                                    } else null
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))

                // Thumb-Arc Action Row: Paste (explicit tap only!) | Primary Call Pill | Backspace
                val canCall = number.isNotBlank()
                val canRecall = !canCall && lastDialedNumber.isNotBlank()
                val callBtnBg by animateColorAsState(
                    targetValue = when {
                        canCall && isRegistered -> AmrColors.Emerald
                        canCall -> AmrColors.Teal
                        else -> AmrColors.SurfaceHigh
                    },
                    label = "callBtnBg"
                )
                val callBtnFg = if (canCall) Color(0xFF041F10) else AmrColors.TextSecondary

                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    // Left slot: Explicit Paste button when number empty, Clear when typing
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        if (number.isEmpty()) {
                            IconButton(
                                onClick = {
                                    val pasted = clipboard.getText()?.text
                                        ?.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
                                        .orEmpty()
                                    if (pasted.isNotEmpty()) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onNumberChange(pasted)
                                    } else {
                                        Toast.makeText(context, "No phone number in clipboard", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                modifier = Modifier.size(56.dp)
                            ) {
                                Icon(
                                    Icons.Default.ContentPaste,
                                    contentDescription = "Paste number",
                                    tint = AmrColors.TextSecondary,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        } else {
                            IconButton(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onNumberChange("")
                                },
                                modifier = Modifier.size(56.dp)
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "Clear number",
                                    tint = AmrColors.TextSecondary,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }

                    // Center slot: Bold Primary Call Pill
                    Surface(
                        shape = RoundedCornerShape(32.dp),
                        color = callBtnBg,
                        border = if (!canCall) BorderStroke(1.dp, AmrColors.BorderStrong) else null,
                        modifier = Modifier
                            .width(124.dp)
                            .height(56.dp)
                            .clip(RoundedCornerShape(28.dp))
                            .semantics {
                                contentDescription = if (canCall) "Call $number" else if (canRecall) "Recall last number" else "Enter number to call"
                            }
                            .clickable(enabled = canCall || canRecall) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                if (canCall) {
                                    controller.makeCall(number)
                                } else {
                                    onNumberChange(lastDialedNumber)
                                }
                            }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
                        ) {
                            Icon(
                                Icons.Default.Call,
                                contentDescription = null,
                                tint = callBtnFg,
                                modifier = Modifier.size(26.dp)
                            )
                            Text(
                                text = if (canCall) "Call" else if (canRecall) "Last" else "Call",
                                style = MaterialTheme.typography.titleMedium,
                                color = callBtnFg,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    // Right slot: Backspace (long press clears all)
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        if (number.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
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
                                    tint = AmrColors.TextPrimary,
                                    modifier = Modifier.size(24.dp)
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
private fun SmartLineBanner(
    account: SipAccount?,
    isRegistered: Boolean,
    tsState: TailscaleUiState,
    needsTailscale: Boolean,
    tsBusy: Boolean,
    onCardClick: () -> Unit,
    onSmartAction: () -> Unit
) {
    val dotColor = when {
        isRegistered -> AmrColors.Emerald
        tsBusy -> AmrColors.Amber
        needsTailscale -> AmrColors.Teal
        else -> AmrColors.TextTertiary
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = AmrColors.Surface,
        border = BorderStroke(
            1.dp,
            when {
                isRegistered -> AmrColors.Emerald.copy(alpha = 0.28f)
                needsTailscale && tsState.authUrl.isNotEmpty() -> AmrColors.Amber.copy(alpha = 0.4f)
                else -> AmrColors.Border
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onCardClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(dotColor.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = when {
                        isRegistered -> Icons.Default.VerifiedUser
                        needsTailscale -> Icons.Default.Hub
                        else -> Icons.Default.SimCard
                    },
                    contentDescription = null,
                    tint = dotColor,
                    modifier = Modifier.size(20.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = account?.label ?: "No SIP Line",
                        style = MaterialTheme.typography.titleSmall,
                        color = AmrColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Icon(
                        Icons.Default.KeyboardArrowDown,
                        contentDescription = "Switch line",
                        tint = AmrColors.TextTertiary,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Text(
                    text = when {
                        account == null || account.serverHost.isBlank() -> "Tap to configure a SIP server"
                        isRegistered -> "${account.username}@${account.serverHost} • AMR-NB"
                        needsTailscale && tsState.authUrl.isNotEmpty() -> "Tailscale login needed"
                        needsTailscale && tsBusy -> "Connecting Tailscale…"
                        needsTailscale -> "Tailscale off • ${account.serverHost}"
                        else -> "${account.username}@${account.serverHost} • Offline"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isRegistered) AmrColors.EmeraldSoft else AmrColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (isRegistered) {
                StatusBadge(label = "Ready", active = true, color = AmrColors.Emerald)
            } else {
                val (ctaLabel, ctaBg, ctaFg) = when {
                    account == null || account.serverHost.isBlank() ->
                        Triple("Setup", AmrColors.SurfacePressed, AmrColors.TextPrimary)
                    needsTailscale && tsState.authUrl.isNotEmpty() ->
                        Triple("Sign In", AmrColors.Amber, Color(0xFF451A03))
                    needsTailscale && tsBusy ->
                        Triple("Wait…", AmrColors.SurfacePressed, AmrColors.AmberSoft)
                    needsTailscale ->
                        Triple("Start TS", AmrColors.Teal, Color(0xFF042F2E))
                    else ->
                        Triple("Connect", AmrColors.Emerald, Color(0xFF052E16))
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = ctaBg,
                    modifier = Modifier
                        .heightIn(min = 38.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(onClick = onSmartAction)
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = ctaLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = ctaFg,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DialKey(
    digit: String,
    letters: String,
    modifier: Modifier = Modifier,
    onTap: () -> Unit,
    onLongTap: (() -> Unit)? = null
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.93f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessHigh),
        label = "keyScale"
    )
    val bgColor by animateColorAsState(
        targetValue = if (pressed) AmrColors.SurfacePressed else AmrColors.Surface,
        label = "keyBg"
    )

    Surface(
        modifier = modifier
            .scale(scale)
            .clip(RoundedCornerShape(28.dp))
            .combinedClickable(
                interactionSource = interactionSource,
                indication = ripple(color = AmrColors.Emerald.copy(alpha = 0.25f)),
                onClick = onTap,
                onLongClick = onLongTap
            ),
        shape = RoundedCornerShape(28.dp),
        color = bgColor,
        border = BorderStroke(1.dp, if (pressed) AmrColors.BorderStrong else AmrColors.Border.copy(alpha = 0.7f))
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = digit,
                style = TextStyle(
                    color = AmrColors.TextPrimary,
                    fontSize = 27.sp,
                    fontWeight = FontWeight.Medium,
                    fontFeatureSettings = "tnum"
                )
            )
            if (letters.isNotEmpty()) {
                Text(
                    text = letters,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 1.4.sp,
                    color = AmrColors.TextSecondary
                )
            }
        }
    }
}
