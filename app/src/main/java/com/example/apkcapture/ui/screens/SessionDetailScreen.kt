package com.example.apkcapture.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.apkcapture.data.Formatters
import com.example.apkcapture.model.CaptureEvent
import com.example.apkcapture.model.CaptureSessionMeta
import com.example.apkcapture.ui.components.CaptureEventCard
import com.example.apkcapture.ui.components.EventDetailBottomSheet
import com.example.apkcapture.ui.components.TelemetryKpiTile
import com.example.apkcapture.ui.components.copyText
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.LocalTelemetryColors

@Composable
fun SessionDetailScreen(
    session: CaptureSessionMeta?,
    events: List<CaptureEvent>,
    rawLines: List<String>,
    isLoading: Boolean,
    onBack: () -> Unit,
    onShare: (CaptureSessionMeta) -> Unit,
    onMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val tc = LocalTelemetryColors.current
    var selectedTab by remember { mutableIntStateOf(0) } // 0 = Timeline, 1 = Raw JSONL
    var fileEventsOnly by remember { mutableStateOf(false) }
    var inspectedEvent by remember { mutableStateOf<CaptureEvent?>(null) }

    val displayedEvents = remember(events, fileEventsOnly) {
        if (fileEventsOnly) events.filter { it.type.isFileEvent } else events
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 840.dp)
                .fillMaxSize()
        ) {
            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("session_detail_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back to saved sessions"
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = session?.apkName ?: "Session Log",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    session?.let {
                        Text(
                            text = it.sessionId,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (rawLines.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            copyText(context, "events.jsonl", rawLines.joinToString("\n"))
                            onMessage("Copied ${rawLines.size} JSONL lines")
                        },
                        modifier = Modifier.testTag("copy_jsonl_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = "Copy raw JSONL log"
                        )
                    }
                }
                session?.let { s ->
                    IconButton(
                        onClick = { onShare(s) },
                        modifier = Modifier.testTag("share_detail_jsonl_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Share,
                            contentDescription = "Share events.jsonl",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            if (isLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            session?.let { s ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TelemetryKpiTile(
                        label = "Events",
                        value = s.eventCount.toString(),
                        accent = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    TelemetryKpiTile(
                        label = "SHA Δ",
                        value = s.hashChangeCount.toString(),
                        accent = tc.modify,
                        modifier = Modifier.weight(1f)
                    )
                    TelemetryKpiTile(
                        label = "Active FG",
                        value = Formatters.formatDuration(s.activeForegroundMs),
                        accent = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1.2f)
                    )
                    TelemetryKpiTile(
                        label = "Log Size",
                        value = Formatters.formatBytes(s.logFileSizeBytes),
                        accent = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.weight(1.1f)
                    )
                }
            }

            SingleChoiceSegmentedButtonRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                listOf("Timeline (${events.size})", "Raw JSONL (${rawLines.size})").forEachIndexed { idx, label ->
                    SegmentedButton(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        shape = SegmentedButtonDefaults.itemShape(index = idx, count = 2),
                        modifier = Modifier.testTag("detail_tab_$idx")
                    ) {
                        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            if (selectedTab == 0) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = !fileEventsOnly,
                        onClick = { fileEventsOnly = false },
                        label = { Text("All Events") }
                    )
                    FilterChip(
                        selected = fileEventsOnly,
                        onClick = { fileEventsOnly = true },
                        label = { Text("File Events Only") }
                    )
                }

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(displayedEvents, key = { "${it.id}_${it.timestampMs}" }) { event ->
                        CaptureEventCard(
                            event = event,
                            onClick = { inspectedEvent = event }
                        )
                    }
                }
            } else {
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    LazyColumn(
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        itemsIndexed(rawLines) { index, line ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                verticalAlignment = Alignment.Top
                            ) {
                                Text(
                                    text = "${index + 1}".padStart(3, ' '),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                                    modifier = Modifier.width(30.dp)
                                )
                                Text(
                                    text = line,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = JetBrainsMonoFontFamily
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                        }
                    }
                }
            }
        }
    }

    inspectedEvent?.let { ev ->
        EventDetailBottomSheet(
            event = ev,
            onDismiss = { inspectedEvent = null },
            onCopied = onMessage
        )
    }
}
