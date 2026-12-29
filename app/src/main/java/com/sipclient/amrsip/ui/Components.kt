package com.sipclient.amrsip.ui

import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sipclient.amrsip.sip.SipRegState
import com.sipclient.amrsip.tailscale.TailscaleUiState
import com.sipclient.amrsip.ui.theme.AmrColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs

private object ContactPhotoCache {
    private val cache = LruCache<String, ImageBitmap>(120)
    fun get(uri: String): ImageBitmap? = synchronized(cache) { cache.get(uri) }
    fun put(uri: String, bmp: ImageBitmap) = synchronized(cache) { cache.put(uri, bmp) }
}

@Composable
fun StatusDot(
    color: Color,
    size: Dp = 8.dp,
    modifier: Modifier = Modifier
) {
    val animatedColor by animateColorAsState(color, label = "statusDot")
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(animatedColor)
    )
}

@Composable
fun StatusBadge(
    label: String,
    active: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    onClick: (() -> Unit)? = null
) {
    val containerColor = if (active) color.copy(alpha = 0.14f) else AmrColors.SurfaceHigh
    val borderColor = if (active) color.copy(alpha = 0.4f) else AmrColors.Border
    val contentColor = if (active) color else AmrColors.TextSecondary

    Surface(
        color = containerColor,
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier
            .then(
                if (onClick != null) Modifier.clip(RoundedCornerShape(999.dp)).clickable(onClick = onClick)
                else Modifier
            )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(13.dp))
            } else {
                StatusDot(color = if (active) color else AmrColors.TextTertiary, size = 7.dp)
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (active) AmrColors.TextPrimary else AmrColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun ContactAvatar(
    name: String,
    size: Dp = 42.dp,
    photoUri: String = "",
    ringColor: Color? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val initials = rememberInitials(name)
    val baseColor = AmrColors.AvatarPalette[abs(name.hashCode()) % AmrColors.AvatarPalette.size]
    val fontSize = (size.value * 0.36f).sp

    val photoBitmap by produceState<ImageBitmap?>(
        initialValue = if (photoUri.isNotBlank()) ContactPhotoCache.get(photoUri) else null,
        key1 = photoUri
    ) {
        if (photoUri.isBlank()) {
            value = null
            return@produceState
        }
        ContactPhotoCache.get(photoUri)?.let {
            value = it
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            try {
                context.contentResolver.openInputStream(Uri.parse(photoUri))?.use { stream ->
                    BitmapFactory.decodeStream(stream)?.asImageBitmap()?.also { bmp ->
                        ContactPhotoCache.put(photoUri, bmp)
                    }
                }
            } catch (_: Throwable) {
                null
            }
        }
    }

    Surface(
        modifier = modifier.size(size),
        shape = CircleShape,
        color = baseColor.copy(alpha = 0.18f),
        border = if (ringColor != null) BorderStroke(1.5.dp, ringColor) else BorderStroke(1.dp, baseColor.copy(alpha = 0.32f))
    ) {
        val bmp = photoBitmap
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().clip(CircleShape)
            )
        } else {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = initials,
                    color = baseColor,
                    fontSize = fontSize,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
        }
    }
}

private fun rememberInitials(name: String): String {
    val parts = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return when {
        parts.isEmpty() -> "?"
        parts.size == 1 -> parts[0].take(1).uppercase(Locale.getDefault())
        else -> (parts[0].take(1) + parts[1].take(1)).uppercase(Locale.getDefault())
    }
}

@Composable
fun IconBadge(
    icon: ImageVector,
    tint: Color,
    size: Dp = 38.dp,
    iconSize: Dp = 20.dp
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(12.dp))
            .background(tint.copy(alpha = 0.15f)),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(iconSize))
    }
}

@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = AmrColors.Surface,
        border = BorderStroke(1.dp, AmrColors.Border)
    ) {
        Column(content = content)
    }
}

@Composable
fun SettingsToggleRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        IconBadge(icon = icon, tint = iconTint)
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = AmrColors.TextPrimary)
            Spacer(Modifier.height(2.dp))
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = AmrColors.TextSecondary)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = AmrColors.Emerald,
                uncheckedThumbColor = AmrColors.TextSecondary,
                uncheckedTrackColor = AmrColors.SurfacePressed,
                uncheckedBorderColor = AmrColors.BorderStrong
            )
        )
    }
}

@Composable
fun SettingsActionRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    trailingIcon: ImageVector = Icons.AutoMirrored.Filled.OpenInNew,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        IconBadge(icon = icon, tint = iconTint)
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = AmrColors.TextPrimary)
            Spacer(Modifier.height(2.dp))
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = AmrColors.TextSecondary)
        }
        Icon(
            trailingIcon,
            contentDescription = title,
            tint = AmrColors.TextSecondary,
            modifier = Modifier.size(20.dp)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickStatusSheet(
    accounts: List<SipAccount>,
    activeAccountId: String,
    regStates: Map<Int, SipRegState>,
    tsState: TailscaleUiState,
    onDismiss: () -> Unit,
    onStartTailscale: () -> Unit,
    onStopTailscale: () -> Unit,
    onConnectAll: () -> Unit,
    onSelectAccount: (String) -> Unit,
    onOpenTailscaleSettings: () -> Unit,
    onOpenAccountsSettings: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = AmrColors.Surface,
        contentColor = AmrColors.TextPrimary,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = { BottomSheetDefaults.DragHandle(color = AmrColors.BorderStrong) },
        contentWindowInsets = { WindowInsets.navigationBars }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("Network & Lines", style = MaterialTheme.typography.titleLarge, color = AmrColors.TextPrimary)

            // Tailscale quick control card
            val tsColor = when {
                tsState.isConnected -> AmrColors.Teal
                tsState.backendState == "Starting" || tsState.backendState == "NeedsLogin" -> AmrColors.Amber
                else -> AmrColors.TextTertiary
            }
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = AmrColors.SurfaceHigh,
                border = BorderStroke(1.dp, if (tsState.isConnected) AmrColors.Teal.copy(alpha = 0.35f) else AmrColors.Border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    IconBadge(icon = Icons.Default.Hub, tint = tsColor, size = 42.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Tailscale Mesh", style = MaterialTheme.typography.titleSmall, color = AmrColors.TextPrimary)
                        Text(
                            when {
                                tsState.isConnected -> "Connected • ${tsState.ip}"
                                tsState.authUrl.isNotEmpty() -> "Login required — open Tailscale"
                                tsState.backendState == "Starting" -> "Connecting…"
                                else -> tsState.backendState
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (tsState.isConnected) AmrColors.TealSoft else AmrColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (tsState.isConnected || tsState.backendState == "Starting" || tsState.backendState == "NeedsLogin") {
                        OutlinedButton(
                            onClick = { onStopTailscale() },
                            shape = RoundedCornerShape(999.dp),
                            border = BorderStroke(1.dp, AmrColors.BorderStrong),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            modifier = Modifier.heightIn(min = 40.dp)
                        ) {
                            Text("Stop", color = AmrColors.TextPrimary, style = MaterialTheme.typography.labelMedium)
                        }
                    } else {
                        Button(
                            onClick = { onStartTailscale() },
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = AmrColors.Teal, contentColor = Color(0xFF042F2E)),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                            modifier = Modifier.heightIn(min = 40.dp)
                        ) {
                            Text("Start", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // Accounts list
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("SIP Accounts", style = MaterialTheme.typography.labelLarge, color = AmrColors.TextSecondary)
                    TextButton(onClick = onConnectAll) {
                        Text("Register All", color = AmrColors.EmeraldSoft)
                    }
                }
                accounts.sortedBy { it.priority }.forEach { acc ->
                    val reg = if (acc.pjsipAccId >= 0) regStates[acc.pjsipAccId] else null
                    val isReg = reg?.registered == true
                    val isSelected = acc.id == activeAccountId
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (isSelected) AmrColors.SurfacePressed else AmrColors.SurfaceHigh,
                        border = BorderStroke(1.dp, if (isSelected) AmrColors.Emerald.copy(alpha = 0.5f) else AmrColors.Border),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable {
                                onSelectAccount(acc.id)
                                onDismiss()
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            StatusDot(
                                color = when {
                                    isReg -> AmrColors.Emerald
                                    !acc.enabled -> AmrColors.TextTertiary
                                    else -> AmrColors.Amber
                                },
                                size = 9.dp
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(acc.label, style = MaterialTheme.typography.titleSmall, color = AmrColors.TextPrimary)
                                    if (acc.useTailscale) {
                                        Text(
                                            "TS",
                                            color = AmrColors.TealSoft,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(AmrColors.Teal.copy(alpha = 0.16f))
                                                .padding(horizontal = 5.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                                Text(
                                    "${acc.username}@${acc.serverHost.ifBlank { "not set" }}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AmrColors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (isSelected) {
                                Icon(Icons.Default.CheckCircle, contentDescription = "Active", tint = AmrColors.Emerald, modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = {
                        onDismiss()
                        onOpenTailscaleSettings()
                    },
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, AmrColors.BorderStrong),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                ) {
                    Text("Tailscale Setup", color = AmrColors.TextPrimary, maxLines = 1)
                }
                FilledTonalButton(
                    onClick = {
                        onDismiss()
                        onOpenAccountsSettings()
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = AmrColors.SurfacePressed,
                        contentColor = AmrColors.TextPrimary
                    ),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                ) {
                    Text("Manage Lines", maxLines = 1)
                }
            }
        }
    }
}

fun extractCleanNumber(uri: String): String {
    val m = Regex("sips?:([^@>;\\s]+)", RegexOption.IGNORE_CASE).find(uri)
    return (m?.groupValues?.getOrNull(1) ?: uri)
        .replace(Regex("^sips?:", RegexOption.IGNORE_CASE), "")
        .substringBefore("@")
        .trim('<', '>', '"', ' ')
}

fun formatDuration(seconds: Int): String {
    val m = seconds / 60
    val s = seconds % 60
    return if (m > 0) "${m}m ${s}s" else "${s}s"
}

fun formatTimer(seconds: Int): String {
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return if (h > 0) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%02d:%02d", m, s)
    }
}

fun normalizeDigits(raw: String): String = raw.filter { it.isDigit() }

fun matchesT9(name: String, digits: String): Boolean {
    val cleanDigits = digits.filter { it.isDigit() || it == '*' || it == '#' }
    if (cleanDigits.isBlank()) return false
    val t9 = buildString {
        name.lowercase(Locale.getDefault()).forEach { c ->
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
                else -> {}
            }
        }
    }
    return t9.contains(cleanDigits)
}
