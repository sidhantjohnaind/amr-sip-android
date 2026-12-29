package com.sipclient.amrsip.ui

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sipclient.amrsip.sip.SipCallState
import com.sipclient.amrsip.ui.theme.AmrColors
import kotlinx.coroutines.delay

@Composable
fun ActiveCallScreen(
    accountLabel: String,
    transportLabel: String,
    displayTitle: String,
    displaySubtitle: String,
    photoUri: String = "",
    callState: SipCallState,
    muted: Boolean,
    speaker: Boolean,
    onAnswer: () -> Unit,
    onHangup: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onDtmf: (String) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    var seconds by remember(callState.callId) { mutableIntStateOf(0) }
    var showDtmf by remember { mutableStateOf(false) }

    val isIncoming = callState.stateCode == 2
    val isConfirmed = callState.stateCode == 5
    val isRingingOrCalling = !isConfirmed

    LaunchedEffect(callState.callId, isConfirmed) {
        if (isConfirmed) {
            val startedAt = SystemClock.elapsedRealtime()
            while (true) {
                seconds = ((SystemClock.elapsedRealtime() - startedAt) / 1000L).toInt()
                delay(500)
            }
        }
    }

    val accentGlow = when {
        isIncoming -> AmrColors.Emerald
        isConfirmed -> AmrColors.Teal
        else -> AmrColors.Amber
    }

    val pulseTransition = rememberInfiniteTransition(label = "callPulse")
    val ringScale by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.48f,
        animationSpec = infiniteRepeatable(
            animation = tween(1600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "ringScale"
    )
    val ringAlpha by pulseTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(1600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "ringAlpha"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        accentGlow.copy(alpha = 0.14f),
                        AmrColors.Canvas,
                        AmrColors.Canvas
                    )
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Top Line & Encryption/Codec Status Pill
            StatusBadge(
                label = buildString {
                    append(accountLabel)
                    if (transportLabel.isNotBlank()) append(" • $transportLabel")
                    if (callState.codec.isNotBlank()) append(" • ${callState.codec}")
                },
                active = isConfirmed,
                color = accentGlow,
                icon = Icons.Default.GraphicEq
            )

            // Hero Caller Identity & Live Pulse Avatar
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.size(168.dp)) {
                    if (isRingingOrCalling) {
                        Box(
                            modifier = Modifier
                                .size(116.dp)
                                .scale(ringScale)
                                .alpha(ringAlpha)
                                .clip(CircleShape)
                                .background(accentGlow)
                        )
                    }
                    Surface(
                        shape = CircleShape,
                        color = AmrColors.Surface,
                        border = BorderStroke(2.dp, accentGlow.copy(alpha = if (isConfirmed) 0.55f else 0.7f)),
                        modifier = Modifier.size(120.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            ContactAvatar(displayTitle, size = 104.dp, photoUri = photoUri)
                        }
                    }
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = displayTitle,
                        style = MaterialTheme.typography.headlineMedium,
                        color = AmrColors.TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                    if (displaySubtitle.isNotEmpty()) {
                        Text(
                            text = displaySubtitle,
                            style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum"),
                            color = AmrColors.TextSecondary
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = if (isConfirmed) formatTimer(seconds) else callState.stateText,
                        style = TextStyle(
                            color = if (isConfirmed) AmrColors.EmeraldSoft else accentGlow,
                            fontSize = if (isConfirmed) 22.sp else 17.sp,
                            fontWeight = FontWeight.Medium,
                            fontFeatureSettings = "tnum"
                        )
                    )
                }
            }

            // Bottom Thumb-Arc Controls
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                AnimatedVisibility(
                    visible = showDtmf && !isIncoming,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = AmrColors.Surface,
                        border = BorderStroke(1.dp, AmrColors.Border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            listOf(
                                listOf("1", "2", "3"),
                                listOf("4", "5", "6"),
                                listOf("7", "8", "9"),
                                listOf("*", "0", "#")
                            ).forEach { row ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    row.forEach { d ->
                                        Surface(
                                            shape = RoundedCornerShape(20.dp),
                                            color = AmrColors.SurfaceHigh,
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(50.dp)
                                                .clip(RoundedCornerShape(20.dp))
                                                .clickable {
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    onDtmf(d)
                                                }
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text(
                                                    d,
                                                    fontSize = 20.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = AmrColors.TextPrimary
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (isIncoming) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        LabeledRoundAction(
                            icon = Icons.Default.CallEnd,
                            label = "Decline",
                            containerColor = AmrColors.Red,
                            contentColor = Color.White,
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onHangup()
                            }
                        )
                        LabeledRoundAction(
                            icon = Icons.Default.Call,
                            label = "Answer",
                            containerColor = AmrColors.Emerald,
                            contentColor = Color(0xFF052E16),
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onAnswer()
                            }
                        )
                    }
                } else {
                    // Labeled Control Dock
                    Surface(
                        shape = RoundedCornerShape(28.dp),
                        color = AmrColors.Surface,
                        border = BorderStroke(1.dp, AmrColors.Border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly
                        ) {
                            CallDockButton(
                                icon = if (muted) Icons.Default.MicOff else Icons.Default.Mic,
                                label = if (muted) "Muted" else "Mute",
                                active = muted,
                                activeColor = AmrColors.Red,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onToggleMute()
                                }
                            )
                            CallDockButton(
                                icon = Icons.Default.Dialpad,
                                label = "Keypad",
                                active = showDtmf,
                                activeColor = AmrColors.Teal,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    showDtmf = !showDtmf
                                }
                            )
                            CallDockButton(
                                icon = Icons.AutoMirrored.Filled.VolumeUp,
                                label = "Speaker",
                                active = speaker,
                                activeColor = AmrColors.Emerald,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onToggleSpeaker()
                                }
                            )
                        }
                    }

                    // Bold End Call Pill
                    Surface(
                        shape = RoundedCornerShape(34.dp),
                        color = AmrColors.Red,
                        modifier = Modifier
                            .width(148.dp)
                            .height(66.dp)
                            .clip(RoundedCornerShape(34.dp))
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onHangup()
                            }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)
                        ) {
                            Icon(Icons.Default.CallEnd, contentDescription = "End call", tint = Color.White, modifier = Modifier.size(26.dp))
                            Text("End", style = MaterialTheme.typography.titleMedium, color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CallDockButton(
    icon: ImageVector,
    label: String,
    active: Boolean,
    activeColor: Color,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Surface(
            shape = CircleShape,
            color = if (active) activeColor.copy(alpha = 0.22f) else AmrColors.SurfaceHigh,
            border = BorderStroke(1.dp, if (active) activeColor.copy(alpha = 0.6f) else AmrColors.BorderStrong),
            modifier = Modifier.size(56.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    icon,
                    contentDescription = label,
                    tint = if (active) activeColor else AmrColors.TextPrimary,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (active) activeColor else AmrColors.TextSecondary
        )
    }
}

@Composable
private fun LabeledRoundAction(
    icon: ImageVector,
    label: String,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Surface(
            shape = CircleShape,
            color = containerColor,
            modifier = Modifier
                .size(76.dp)
                .clip(CircleShape)
                .clickable(onClick = onClick)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = label, tint = contentColor, modifier = Modifier.size(32.dp))
            }
        }
        Text(label, style = MaterialTheme.typography.titleSmall, color = AmrColors.TextPrimary)
    }
}
