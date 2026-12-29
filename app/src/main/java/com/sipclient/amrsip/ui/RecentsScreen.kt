package com.sipclient.amrsip.ui

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallMissed
import androidx.compose.material.icons.automirrored.filled.CallReceived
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sipclient.amrsip.ui.theme.AmrColors
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@Composable
fun RecentsScreen(
    callLogs: List<CallLogEntry>,
    contacts: List<ContactEntry>,
    hasCallLogPermission: Boolean,
    favoriteNumbers: Set<String>,
    onRefresh: () -> Unit,
    onCallNumber: (String) -> Unit,
    onEditInDialer: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onClearSipLogs: () -> Unit
) {
    val photoByDigits = remember(contacts) {
        buildMap<String, String> {
            contacts.forEach { c ->
                val key = normalizeDigits(c.number).takeLast(10)
                if (key.isNotEmpty() && c.photoUri.isNotBlank() && !containsKey(key)) {
                    put(key, c.photoUri)
                }
            }
        }
    }
    var filter by remember { mutableIntStateOf(0) } // 0=All, 1=SIP, 2=Missed
    var expandedId by remember { mutableStateOf<String?>(null) }
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val dateFmt = remember { SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()) }
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current

    val sipCount = remember(callLogs) { callLogs.count { it.source == "SIP" } }
    val missedCount = remember(callLogs) { callLogs.count { it.direction == "MISSED" } }

    val filtered = remember(callLogs, filter) {
        when (filter) {
            1 -> callLogs.filter { it.source == "SIP" }
            2 -> callLogs.filter { it.direction == "MISSED" }
            else -> callLogs
        }
    }

    val grouped = remember(filtered) {
        val today = Calendar.getInstance()
        val yesterday = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
        val sections = linkedMapOf<String, MutableList<CallLogEntry>>()
        filtered.forEach { entry ->
            val cal = Calendar.getInstance().apply { timeInMillis = entry.timestampMs }
            val bucket = when {
                isSameDay(cal, today) -> "Today"
                isSameDay(cal, yesterday) -> "Yesterday"
                else -> "Earlier"
            }
            sections.getOrPut(bucket) { mutableListOf() }.add(entry)
        }
        sections
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Filter Chips + Actions Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterPill(
                    label = "All",
                    selected = filter == 0,
                    activeColor = AmrColors.Teal,
                    onClick = { filter = 0 }
                )
                FilterPill(
                    label = if (sipCount > 0) "SIP · $sipCount" else "SIP",
                    selected = filter == 1,
                    activeColor = AmrColors.Emerald,
                    onClick = { filter = 1 }
                )
                FilterPill(
                    label = if (missedCount > 0) "Missed · $missedCount" else "Missed",
                    selected = filter == 2,
                    activeColor = AmrColors.Red,
                    onClick = { filter = 2 }
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onRefresh, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh logs", tint = AmrColors.TextSecondary, modifier = Modifier.size(20.dp))
                }
                if (sipCount > 0) {
                    IconButton(onClick = onClearSipLogs, modifier = Modifier.size(44.dp)) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = "Clear SIP logs", tint = AmrColors.TextSecondary, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }

        if (!hasCallLogPermission) {
            SectionCard {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    IconBadge(icon = Icons.Default.History, tint = AmrColors.Amber, size = 38.dp)
                    Text(
                        "Allow Call Log access to show device call history alongside SIP calls.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AmrColors.TextSecondary,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onRefresh) {
                        Text("Allow", color = AmrColors.EmeraldSoft, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        if (filtered.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.History, contentDescription = null, tint = AmrColors.TextTertiary, modifier = Modifier.size(42.dp))
                    Text("No calls in this view", style = MaterialTheme.typography.bodyMedium, color = AmrColors.TextSecondary)
                }
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                grouped.forEach { (bucket, entries) ->
                    item(key = "sec_$bucket") {
                        Text(
                            text = bucket.uppercase(Locale.getDefault()),
                            style = MaterialTheme.typography.labelSmall,
                            color = AmrColors.TextTertiary,
                            letterSpacing = 1.sp,
                            modifier = Modifier.padding(start = 6.dp, top = 6.dp, bottom = 2.dp)
                        )
                    }
                    items(entries, key = { it.id }) { entry ->
                        val isExpanded = expandedId == entry.id
                        val isFav = favoriteNumbers.contains(entry.number.replace("[\\s()-]+".toRegex(), "").trim())
                        val icon = when (entry.direction) {
                            "INCOMING" -> Icons.AutoMirrored.Filled.CallReceived
                            "MISSED" -> Icons.AutoMirrored.Filled.CallMissed
                            else -> Icons.AutoMirrored.Filled.CallMade
                        }
                        val tint = when (entry.direction) {
                            "INCOMING" -> AmrColors.Emerald
                            "MISSED" -> AmrColors.Red
                            else -> AmrColors.Teal
                        }
                        val whenStr = if (bucket == "Earlier") {
                            dateFmt.format(Date(entry.timestampMs))
                        } else {
                            timeFmt.format(Date(entry.timestampMs))
                        }

                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = if (isExpanded) AmrColors.SurfaceHigh else AmrColors.Surface,
                            border = BorderStroke(1.dp, if (isExpanded) AmrColors.BorderStrong else AmrColors.Border.copy(alpha = 0.7f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(18.dp))
                                .clickable { expandedId = if (isExpanded) null else entry.id }
                        ) {
                            Column {
                                Row(
                                    modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    val matchPhoto = photoByDigits[normalizeDigits(entry.number).takeLast(10)].orEmpty()
                                    if (matchPhoto.isNotBlank()) {
                                        Box(modifier = Modifier.size(42.dp)) {
                                            ContactAvatar(
                                                name = entry.displayName.ifBlank { entry.number },
                                                size = 40.dp,
                                                photoUri = matchPhoto
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.BottomEnd)
                                                    .size(16.dp)
                                                    .clip(CircleShape)
                                                    .background(AmrColors.Surface)
                                                    .padding(1.5.dp)
                                                    .clip(CircleShape)
                                                    .background(tint.copy(alpha = 0.25f)),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(icon, contentDescription = entry.direction, tint = tint, modifier = Modifier.size(10.dp))
                                            }
                                        }
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .size(40.dp)
                                                .clip(CircleShape)
                                                .background(tint.copy(alpha = 0.14f)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(icon, contentDescription = entry.direction, tint = tint, modifier = Modifier.size(19.dp))
                                        }
                                    }
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            entry.displayName.ifBlank { entry.number },
                                            style = MaterialTheme.typography.titleSmall,
                                            color = if (entry.direction == "MISSED") AmrColors.RedSoft else AmrColors.TextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                buildString {
                                                    append(whenStr)
                                                    if (entry.durationSec > 0) append(" • ${formatDuration(entry.durationSec)}")
                                                },
                                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                                color = AmrColors.TextSecondary,
                                                maxLines = 1
                                            )
                                            Surface(
                                                color = if (entry.source == "SIP") AmrColors.Emerald.copy(alpha = 0.14f) else AmrColors.SurfacePressed,
                                                shape = RoundedCornerShape(6.dp)
                                            ) {
                                                Text(
                                                    buildString {
                                                        append(entry.accountLabel)
                                                        if (entry.source == "SIP" && entry.codec.isNotBlank()) {
                                                            append(" · ${entry.codec.substringBefore("/")}")
                                                        }
                                                    },
                                                    color = if (entry.source == "SIP") AmrColors.EmeraldSoft else AmrColors.TextSecondary,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                    }
                                    IconButton(
                                        onClick = { onCallNumber(entry.number) },
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(34.dp)
                                                .clip(CircleShape)
                                                .background(AmrColors.Emerald.copy(alpha = 0.14f)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(Icons.Default.Call, contentDescription = "Call back", tint = AmrColors.EmeraldSoft, modifier = Modifier.size(18.dp))
                                        }
                                    }
                                }

                                AnimatedVisibility(
                                    visible = isExpanded,
                                    enter = fadeIn() + expandVertically(),
                                    exit = fadeOut() + shrinkVertically()
                                ) {
                                    Column {
                                        HorizontalDivider(color = AmrColors.Border, thickness = 0.5.dp)
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 8.dp, vertical = 6.dp),
                                            horizontalArrangement = Arrangement.SpaceEvenly
                                        ) {
                                            QuickLogAction(
                                                icon = Icons.Default.Dialpad,
                                                label = "Dialer",
                                                tint = AmrColors.TextPrimary,
                                                onClick = { onEditInDialer(entry.number) }
                                            )
                                            QuickLogAction(
                                                icon = if (isFav) Icons.Default.Star else Icons.Default.StarBorder,
                                                label = if (isFav) "Starred" else "Favorite",
                                                tint = if (isFav) AmrColors.Amber else AmrColors.TextPrimary,
                                                onClick = { onToggleFavorite(entry.number) }
                                            )
                                            QuickLogAction(
                                                icon = Icons.Default.ContentCopy,
                                                label = "Copy",
                                                tint = AmrColors.TextPrimary,
                                                onClick = {
                                                    clipboard.setText(AnnotatedString(entry.number))
                                                    Toast.makeText(context, "Copied ${entry.number}", Toast.LENGTH_SHORT).show()
                                                }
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
private fun FilterPill(
    label: String,
    selected: Boolean,
    activeColor: Color,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (selected) activeColor.copy(alpha = 0.16f) else AmrColors.Surface,
        border = BorderStroke(1.dp, if (selected) activeColor.copy(alpha = 0.55f) else AmrColors.Border),
        modifier = Modifier
            .heightIn(min = 38.dp)
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) AmrColors.TextPrimary else AmrColors.TextSecondary,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun QuickLogAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = tint)
    }
}

private fun isSameDay(a: Calendar, b: Calendar): Boolean =
    a.get(Calendar.YEAR) == b.get(Calendar.YEAR) &&
        a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
