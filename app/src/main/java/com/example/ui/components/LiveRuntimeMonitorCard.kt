package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.ExecutionStage
import com.example.model.RuntimeMonitorSnapshot
import com.example.model.StreamTransportMode
import com.example.ui.theme.LocalTradingColors
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun LiveRuntimeMonitorCard(
    snapshot: RuntimeMonitorSnapshot,
    streamTransport: StreamTransportMode,
    executionStage: ExecutionStage,
    onRefreshMonitor: () -> Unit,
    defaultExpanded: Boolean = false,
    modifier: Modifier = Modifier
) {
    val tradingColors = LocalTradingColors.current
    var expanded by remember { mutableStateOf(defaultExpanded) }
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(snapshot.lastHeartbeatMillis) {
        nowMillis = System.currentTimeMillis()
        while (true) {
            delay(1000L)
            nowMillis = System.currentTimeMillis()
        }
    }

    val ageSeconds = if (snapshot.lastHeartbeatMillis > 0L) {
        ((nowMillis - snapshot.lastHeartbeatMillis).coerceAtLeast(0L) / 1000L)
    } else {
        -1L
    }
    val isLiveHealthy = ageSeconds in 0L..12L && snapshot.roomDatabaseHealthy
    val statusColor by animateColorAsState(
        targetValue = when {
            ageSeconds < 0L -> tradingColors.cyan
            isLiveHealthy -> tradingColors.bullish
            ageSeconds <= 25L -> tradingColors.warning
            else -> tradingColors.bearish
        },
        animationSpec = tween(250),
        label = "runtime_monitor_status_color"
    )
    val statusBadgeLabel = when {
        ageSeconds < 0L -> "BOOTING"
        isLiveHealthy -> "RUNNING • ${ageSeconds}s"
        ageSeconds <= 25L -> "SLOW • ${ageSeconds}s"
        else -> "STALE • ${ageSeconds}s"
    }
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }

    Surface(
        color = tradingColors.surfaceElevated,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.48f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("live_runtime_monitor_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(statusColor)
                    )
                    Icon(
                        imageVector = Icons.Rounded.MonitorHeart,
                        contentDescription = "มอนิเตอร์สถานะการทำงานแอป",
                        tint = statusColor,
                        modifier = Modifier.size(18.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "App Runtime Monitor",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "${streamTransport.label} • Ticks #${snapshot.streamTickCount} • AI ${snapshot.analysisDurationMs}ms",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        color = statusColor.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.4f))
                    ) {
                        Text(
                            text = statusBadgeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = statusColor,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    IconButton(
                        onClick = { expanded = !expanded },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("toggle_runtime_monitor_button")
                    ) {
                        Icon(
                            imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = if (expanded) "ย่อ Runtime Monitor" else "ขยาย Runtime Monitor",
                            tint = tradingColors.cyan
                        )
                    }
                }
            }

            // Compact 3-cell always-visible live status summary
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                RuntimeMetricChip(
                    label = "Pipeline",
                    value = if (executionStage == ExecutionStage.IDLE) "พร้อม (${snapshot.executionStageLabel})" else executionStage.titleTh,
                    accent = if (executionStage == ExecutionStage.IDLE) tradingColors.cyan else tradingColors.bullish,
                    modifier = Modifier.weight(1f)
                )
                RuntimeMetricChip(
                    label = "Auto Cycle",
                    value = "#${snapshot.autoTradeCycleCount} • Pend ${snapshot.openPendingOrdersCount}",
                    accent = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                RuntimeMetricChip(
                    label = "RAM / Room",
                    value = "${snapshot.jvmHeapUsedMb}/${snapshot.jvmHeapMaxMb}MB",
                    accent = if (snapshot.roomDatabaseHealthy) tradingColors.bullish else tradingColors.bearish,
                    modifier = Modifier.weight(1f)
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    HorizontalDivider(color = tradingColors.cardBorder)

                    // Heap usage progress
                    val heapRatio = if (snapshot.jvmHeapMaxMb > 0) {
                        (snapshot.jvmHeapUsedMb.toFloat() / snapshot.jvmHeapMaxMb.toFloat()).coerceIn(0f, 1f)
                    } else 0f
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Memory,
                                contentDescription = "JVM Heap Memory",
                                tint = tradingColors.cyan,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "JVM Heap & Room SQLite",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = "${snapshot.jvmHeapUsedMb} / ${snapshot.jvmHeapMaxMb} MB • Candles ${snapshot.candlesBufferedCount} • Tick ${snapshot.lastTickIntervalMs}ms",
                            style = MaterialTheme.typography.labelSmall,
                            color = tradingColors.cyan
                        )
                    }
                    LinearProgressIndicator(
                        progress = { heapRatio },
                        color = if (heapRatio > 0.85f) tradingColors.warning else tradingColors.cyan,
                        trackColor = tradingColors.cardBorder,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(4.dp))
                    )

                    Surface(
                        color = tradingColors.surfaceCanvas,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, tradingColors.cardBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "สถานะ Auto-Trade Guard ล่าสุด:",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = snapshot.lastAutoDecisionReason,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "บันทึกการทำงานล่าสุด (${snapshot.recentEvents.size})",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = tradingColors.cyan
                        )
                        OutlinedButton(
                            onClick = onRefreshMonitor,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("refresh_runtime_monitor_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "อัปเดต Runtime Monitor",
                                tint = tradingColors.cyan,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "อัปเดต",
                                style = MaterialTheme.typography.labelSmall,
                                color = tradingColors.cyan,
                                maxLines = 1
                            )
                        }
                    }

                    Surface(
                        color = tradingColors.surfaceCanvas,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, tradingColors.cardBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("runtime_event_trace_box")
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (snapshot.recentEvents.isEmpty()) {
                                Text(
                                    text = "ยังไม่มีเหตุการณ์ทำงาน — กำลังรอสตรีมข้อมูลรอบถัดไป",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                snapshot.recentEvents.takeLast(7).asReversed().forEach { entry ->
                                    val timeStr = timeFormatter.format(Date(entry.timestampMillis))
                                    Text(
                                        text = "[$timeStr][${entry.source}] ${entry.message}",
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        color = if (entry.isAlert) tradingColors.warning else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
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

@Composable
private fun RuntimeMetricChip(
    label: String,
    value: String,
    accent: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    val tradingColors = LocalTradingColors.current
    Surface(
        color = tradingColors.surfaceCanvas,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, tradingColors.cardBorder),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
