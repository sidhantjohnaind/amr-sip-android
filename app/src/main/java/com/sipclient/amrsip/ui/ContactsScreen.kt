package com.sipclient.amrsip.ui

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sipclient.amrsip.ui.theme.AmrColors
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactsScreen(
    contacts: List<ContactEntry>,
    hasPermission: Boolean,
    onRefresh: () -> Unit,
    onToggleFavorite: (String) -> Unit,
    onSelectNumber: (String) -> Unit,
    onCallNumber: (String) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var activeLetter by remember { mutableStateOf<String?>(null) }
    var selectedContact by remember { mutableStateOf<ContactEntry?>(null) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current

    val filtered = remember(contacts, query) {
        if (query.isBlank()) contacts
        else contacts.filter {
            it.name.contains(query, ignoreCase = true) ||
                it.number.contains(query, ignoreCase = true)
        }
    }

    val favorites = remember(contacts, query) {
        if (query.isBlank()) contacts.filter { it.starred } else emptyList()
    }

    val grouped = remember(filtered) {
        filtered.groupBy { c ->
            val ch = c.name.trim().firstOrNull()?.uppercaseChar()
            if (ch != null && ch in 'A'..'Z') ch.toString() else "#"
        }.toSortedMap(compareBy { if (it == "#") "ZZ" else it })
    }

    val alphabet = remember { ('A'..'Z').map { it.toString() } + listOf("#") }

    val letterIndexMap = remember(grouped, favorites) {
        val map = mutableMapOf<String, Int>()
        var idx = 0
        if (favorites.isNotEmpty()) {
            idx += 1 // favorites strip item
        }
        grouped.forEach { (letter, list) ->
            map[letter] = idx
            idx += 1 + list.size // header + rows
        }
        map
    }

    selectedContact?.let { contact ->
        // Keep star state synced with live list
        val liveContact = contacts.find { it.number == contact.number && it.name == contact.name } ?: contact
        ModalBottomSheet(
            onDismissRequest = { selectedContact = null },
            containerColor = AmrColors.Surface,
            contentColor = AmrColors.TextPrimary,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            dragHandle = { BottomSheetDefaults.DragHandle(color = AmrColors.BorderStrong) },
            contentWindowInsets = { WindowInsets.navigationBars }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                ContactAvatar(liveContact.name, size = 76.dp, photoUri = liveContact.photoUri)
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        liveContact.name,
                        style = MaterialTheme.typography.headlineSmall,
                        color = AmrColors.TextPrimary,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        liveContact.number,
                        style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum"),
                        color = AmrColors.TextSecondary
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            selectedContact = null
                            onCallNumber(liveContact.number)
                        },
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AmrColors.Emerald,
                            contentColor = Color(0xFF052E16)
                        ),
                        modifier = Modifier.weight(1f).heightIn(min = 52.dp)
                    ) {
                        Icon(Icons.Default.Call, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Call SIP", fontWeight = FontWeight.Bold)
                    }
                    FilledTonalButton(
                        onClick = {
                            selectedContact = null
                            onSelectNumber(liveContact.number)
                        },
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = AmrColors.SurfaceHigh,
                            contentColor = AmrColors.TextPrimary
                        ),
                        modifier = Modifier.weight(1f).heightIn(min = 52.dp)
                    ) {
                        Icon(Icons.Default.Dialpad, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Dialer")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = { onToggleFavorite(liveContact.number) },
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, AmrColors.BorderStrong),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) {
                        Icon(
                            if (liveContact.starred) Icons.Default.Star else Icons.Default.StarBorder,
                            contentDescription = null,
                            tint = if (liveContact.starred) AmrColors.Amber else AmrColors.TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (liveContact.starred) "Starred" else "Favorite", color = AmrColors.TextPrimary)
                    }
                    OutlinedButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(liveContact.number))
                            Toast.makeText(context, "Number copied", Toast.LENGTH_SHORT).show()
                        },
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, AmrColors.BorderStrong),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, tint = AmrColors.TextSecondary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Copy", color = AmrColors.TextPrimary)
                    }
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 16.dp, end = 8.dp, top = 10.dp)
    ) {
        // Pill Search Field
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = {
                Text(
                    if (contacts.isNotEmpty()) "Search ${contacts.size} contacts" else "Search contacts",
                    color = AmrColors.TextTertiary
                )
            },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = AmrColors.TextSecondary) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) {
                        Icon(Icons.Default.Close, contentDescription = "Clear search", tint = AmrColors.TextSecondary)
                    }
                }
            },
            shape = RoundedCornerShape(28.dp),
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = AmrColors.Surface,
                unfocusedContainerColor = AmrColors.Surface,
                focusedBorderColor = AmrColors.Teal.copy(alpha = 0.7f),
                unfocusedBorderColor = AmrColors.Border,
                focusedTextColor = AmrColors.TextPrimary,
                unfocusedTextColor = AmrColors.TextPrimary
            ),
            modifier = Modifier.fillMaxWidth().padding(end = 8.dp)
        )

        Spacer(Modifier.height(12.dp))

        if (!hasPermission) {
            SectionCard(modifier = Modifier.padding(end = 8.dp)) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    IconBadge(icon = Icons.Default.Contacts, tint = AmrColors.Teal, size = 44.dp)
                    Text("Access your contacts", style = MaterialTheme.typography.titleMedium, color = AmrColors.TextPrimary)
                    Text(
                        "Grant Contacts permission to search, star speed-dial favorites, and call directly over SIP.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AmrColors.TextSecondary
                    )
                    Button(
                        onClick = onRefresh,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AmrColors.Emerald, contentColor = Color(0xFF052E16)),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text("Allow Contacts", fontWeight = FontWeight.Bold)
                    }
                }
            }
            return
        }

        if (filtered.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.PersonSearch, contentDescription = null, tint = AmrColors.TextTertiary, modifier = Modifier.size(40.dp))
                    Text(
                        if (query.isBlank()) "No contacts found" else "No matches for \"$query\"",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AmrColors.TextSecondary
                    )
                }
            }
            return
        }

        Box(modifier = Modifier.fillMaxSize()) {
            Row(modifier = Modifier.fillMaxSize()) {
                LazyColumn(
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    modifier = Modifier.weight(1f).padding(end = 6.dp)
                ) {
                    if (favorites.isNotEmpty()) {
                        item(key = "fav_strip") {
                            Column(
                                modifier = Modifier.padding(bottom = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    "FAVORITES",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AmrColors.AmberSoft,
                                    letterSpacing = 1.sp,
                                    modifier = Modifier.padding(horizontal = 4.dp)
                                )
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    contentPadding = PaddingValues(end = 12.dp)
                                ) {
                                    items(favorites, key = { "fav_${it.name}_${it.number}" }) { fav ->
                                        val firstName = fav.name.trim().substringBefore(" ").ifBlank { fav.name }
                                        Column(
                                            modifier = Modifier
                                                .width(68.dp)
                                                .clip(RoundedCornerShape(16.dp))
                                                .clickable { selectedContact = fav }
                                                .padding(vertical = 4.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            ContactAvatar(
                                                name = fav.name,
                                                size = 52.dp,
                                                photoUri = fav.photoUri,
                                                ringColor = AmrColors.Amber.copy(alpha = 0.6f)
                                            )
                                            Text(
                                                firstName,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = AmrColors.TextPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    grouped.forEach { (letter, list) ->
                        item(key = "hdr_$letter") {
                            Text(
                                text = letter,
                                style = MaterialTheme.typography.labelLarge,
                                color = AmrColors.TealSoft,
                                modifier = Modifier.padding(start = 6.dp, top = 8.dp, bottom = 2.dp)
                            )
                        }
                        items(list, key = { "c_${it.name}_${it.number}" }) { contact ->
                            ContactListRow(
                                contact = contact,
                                onToggleFavorite = onToggleFavorite,
                                onClick = { selectedContact = contact },
                                onCall = { onCallNumber(contact.number) }
                            )
                        }
                    }
                }

                // Floating A–Z Haptic Scrubber
                var barHeight by remember { mutableIntStateOf(1) }
                Surface(
                    color = AmrColors.Surface.copy(alpha = 0.9f),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(0.5.dp, AmrColors.Border),
                    modifier = Modifier
                        .width(24.dp)
                        .fillMaxHeight()
                        .padding(vertical = 8.dp)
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
                                    if (letter != activeLetter) {
                                        activeLetter = letter
                                        letterIndexMap[letter]?.let { idx ->
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            scope.launch { listState.scrollToItem(idx) }
                                        }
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
                                        letterIndexMap[letter]?.let { idx ->
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            scope.launch { listState.scrollToItem(idx) }
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = letter,
                                    fontSize = 9.sp,
                                    lineHeight = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (available) AmrColors.TealSoft else AmrColors.TextTertiary.copy(alpha = 0.35f)
                                )
                            }
                        }
                    }
                }
            }

            // Floating Letter Bubble while scrubbing
            activeLetter?.let { letter ->
                Surface(
                    color = AmrColors.Teal,
                    shape = CircleShape,
                    shadowElevation = 8.dp,
                    modifier = Modifier.align(Alignment.Center).size(68.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(letter, color = Color(0xFF042F2E), fontSize = 28.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun ContactListRow(
    contact: ContactEntry,
    onToggleFavorite: (String) -> Unit,
    onClick: () -> Unit,
    onCall: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = AmrColors.Surface,
        border = BorderStroke(1.dp, AmrColors.Border.copy(alpha = 0.65f)),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ContactAvatar(contact.name, size = 42.dp, photoUri = contact.photoUri)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    contact.name,
                    style = MaterialTheme.typography.titleSmall,
                    color = AmrColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    contact.number,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = AmrColors.TextSecondary,
                    maxLines = 1
                )
            }
            IconButton(
                onClick = { onToggleFavorite(contact.number) },
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    if (contact.starred) Icons.Default.Star else Icons.Default.StarBorder,
                    contentDescription = if (contact.starred) "Remove favorite" else "Add favorite",
                    tint = if (contact.starred) AmrColors.Amber else AmrColors.TextTertiary,
                    modifier = Modifier.size(20.dp)
                )
            }
            IconButton(
                onClick = onCall,
                modifier = Modifier.size(48.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(AmrColors.Emerald.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Call,
                        contentDescription = "Call ${contact.name}",
                        tint = AmrColors.EmeraldSoft,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}
