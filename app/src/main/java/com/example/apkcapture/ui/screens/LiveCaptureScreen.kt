package com.example.apkcapture.ui.screens

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Label
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.apkcapture.data.Formatters
import com.example.apkcapture.model.CaptureEvent
import com.example.apkcapture.model.CaptureEventType
import com.example.apkcapture.model.LiveCaptureState
import com.example.apkcapture.service.CaptureSessionManager
import com.example.apkcapture.ui.components.CaptureEventCard
import com.example.apkcapture.ui.components.EventDetailBottomSheet
import com.example.apkcapture.ui.components.LivePulseDot
import com.example.apkcapture.ui.components.TelemetryKpiTile
import com.example.apkcapture.ui.components.ZeroScreenCapturePill
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.LocalTelemetryColors
import kotlinx.coroutines.delay

private enum class LiveEventFilter(val label: String) {
    ALL("All"),
    CREATE("CREATE"),
    MODIFY("MODIFY"),
    MOVED_TO("MOVED_TO"),
    DELETE("DELETE"),
    ACTIVITY("Activity")
}

private val QuickTags = listOf(
    "Install / Update",
    "Config Edit",
    "Asset Swap",
    "Rebuild Push",
    "Cache Clear"
)

@Composable
fun LiveCaptureScreen(
    state: LiveCaptureState,
    onStopCapture: () -> Unit,
    onVerifyNow: () -> Unit,
    onAddTag: (String) -> Unit,
    onGoToBrowser: () -> Unit,
    onOpenSavedSession: (String) -> Unit,
    onCopyMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val tc = LocalTelemetryColors.current
    var filter by remember { mutableStateOf(LiveEventFilter.ALL) }
    var tagInput by remember { mutableStateOf("") }
    var inspectedEvent by remember { mutableStateOf<CaptureEvent?>(null) }

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var activeFgMs by remember { mutableLongStateOf(state.activeForegroundMs) }

    LaunchedEffect(state.isRunning) {
        while (state.isRunning) {
            nowMs = System.currentTimeMillis()
            activeFgMs = CaptureSessionManager.currentActiveForegroundMs()
            delay(1000L)
        }
        nowMs = System.currentTimeMillis()
        activeFgMs = state.activeForegroundMs
    }

    val pulseTransition = rememberInfiniteTransition(label = "live_pulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.25f,
        animationSpec = infiniteRepeatable(
            animation = tween(900),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_alpha"
    )

    val filteredEvents = remember(state.events, filter) {
        state.events.asReversed().filter { event ->
            when (filter) {
                LiveEventFilter.ALL -> true
                LiveEventFilter.CREATE -> event.type == CaptureEventType.CREATE
                LiveEventFilter.MODIFY -> event.type == CaptureEventType.MODIFY || event.type == CaptureEventType.VERIFY
                LiveEventFilter.MOVED_TO -> event.type == CaptureEventType.MOVED_TO
                LiveEventFilter.DELETE -> event.type == CaptureEventType.DELETE
                LiveEventFilter.ACTIVITY -> !event.type.isFileEvent
            }
        }
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        if (state.sessionMeta == null && state.events.isEmpty()) {
            Column(
                modifier = Modifier
                    .widthIn(max = 520.dp)
                    .fillMaxSize()
                    .padding(horizontal = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(22.dp),
                    modifier = Modifier.size(76.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Radar,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(38.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "No Active Capture",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Select any file (.apk, .txt, .py, .json, …) or tap Watch on any folder in the Browser tab to monitor changes with FileObserver, SHA-256 delta checks, and activity correlation.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(18.dp))
                Button(
                    onClick = onGoToBrowser,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("go_to_browser_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FolderOpen,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Browse Storage")
                }
            }
            return@Box
        }

        val meta = state.sessionMeta
        val elapsedMs = meta?.let {
            val end = if (state.isRunning) nowMs else (it.endedAtMs ?: nowMs)
            (end - it.startedAtMs).coerceAtLeast(0L)
        } ?: 0L

        LazyColumn(
            modifier = Modifier
                .widthIn(max = 840.dp)
                .fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (state.isRunning) {
                            LivePulseDot(
                                color = tc.create,
                                modifier = Modifier.alpha(pulseAlpha)
                            )
                        }
                        Text(
                            text = if (state.isRunning) "Live Capture" else "Last Capture",
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                    }
                    ZeroScreenCapturePill()
                }
            }

            if (meta != null) {
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(
                            1.dp,
                            if (state.isRunning) tc.create.copy(alpha = 0.4f) else MaterialTheme.colorScheme.outlineVariant
                        )
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = meta.apkName,
                                        style = MaterialTheme.typography.titleMedium.copy(
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontWeight = FontWeight.Bold
                                        ),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = Formatters.compactPath(meta.watchDir),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Surface(
                                    color = if (state.isRunning) {
                                        tc.create.copy(alpha = 0.16f)
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerHigh
                                    },
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Text(
                                        text = if (state.isRunning) "DATASYNC ON" else "SAVED",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = if (state.isRunning) tc.create else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "Elapsed: ${Formatters.formatDuration(elapsedMs)}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Active FG: ${Formatters.formatDuration(activeFgMs)}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }

                            if (meta.finalSha256 != null) {
                                Text(
                                    text = "SHA-256: ${Formatters.shortHash(meta.finalSha256, 12, 8)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (state.isRunning) {
                                    OutlinedButton(
                                        onClick = onVerifyNow,
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp)
                                            .testTag("verify_hash_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.VerifiedUser,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Verify Hash")
                                    }
                                    Button(
                                        onClick = onStopCapture,
                                        shape = RoundedCornerShape(12.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = MaterialTheme.colorScheme.error,
                                            contentColor = MaterialTheme.colorScheme.onError
                                        ),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp)
                                            .testTag("stop_capture_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Stop,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Stop")
                                    }
                                } else {
                                    OutlinedButton(
                                        onClick = { onOpenSavedSession(meta.sessionId) },
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp)
                                            .testTag("open_last_session_button")
                                    ) {
                                        Text("Read JSONL Log")
                                    }
                                    Button(
                                        onClick = onGoToBrowser,
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp)
                                    ) {
                                        Text("New Capture")
                                    }
                                }
                            }
                        }
                    }
                }

                // KPI Strip
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TelemetryKpiTile(
                            label = "Events",
                            value = meta.eventCount.toString(),
                            accent = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        TelemetryKpiTile(
                            label = "Hash Δ",
                            value = meta.hashChangeCount.toString(),
                            accent = tc.modify,
                            modifier = Modifier.weight(1f)
                        )
                        TelemetryKpiTile(
                            label = "Net Size Δ",
                            value = Formatters.formatByteDelta(state.netSizeDelta),
                            accent = when {
                                state.netSizeDelta > 0 -> tc.create
                                state.netSizeDelta < 0 -> tc.delete
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.weight(1.25f)
                        )
                        TelemetryKpiTile(
                            label = "Tags",
                            value = meta.tagCount.toString(),
                            accent = tc.tag,
                            modifier = Modifier.weight(0.85f)
                        )
                    }
                }
            }

            // Action tag composer while live
            if (state.isRunning) {
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.Label,
                                    contentDescription = null,
                                    tint = tc.tag,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Activity Correlation Tag",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = tagInput,
                                    onValueChange = { tagInput = it },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("action_tag_input"),
                                    placeholder = {
                                        Text(
                                            text = "Describe action (e.g. Updated config)…",
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    singleLine = true,
                                    shape = RoundedCornerShape(12.dp),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = tc.tag,
                                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
                                    )
                                )
                                IconButton(
                                    onClick = {
                                        val clean = tagInput.trim()
                                        if (clean.isNotEmpty()) {
                                            onAddTag(clean)
                                            tagInput = ""
                                        }
                                    },
                                    modifier = Modifier.testTag("send_action_tag_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.Send,
                                        contentDescription = "Log action tag",
                                        tint = tc.tag
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                QuickTags.forEach { preset ->
                                    AssistChip(
                                        onClick = { onAddTag(preset) },
                                        label = { Text(preset) }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Event type filters
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    LiveEventFilter.entries.forEach { candidate ->
                        FilterChip(
                            selected = filter == candidate,
                            onClick = { filter = candidate },
                            label = { Text(candidate.label) }
                        )
                    }
                }
            }

            if (filteredEvents.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 28.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "No events match this filter yet.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                items(filteredEvents, key = { it.id }) { event ->
                    CaptureEventCard(
                        event = event,
                        onClick = { inspectedEvent = event }
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }

    inspectedEvent?.let { ev ->
        EventDetailBottomSheet(
            event = ev,
            onDismiss = { inspectedEvent = null },
            onCopied = onCopyMessage
        )
    }
}
