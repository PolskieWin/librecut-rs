package org.libre.cut.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.libre.cut.engine.BackendPreference
import org.libre.cut.engine.GpuSelectionResult
import org.libre.cut.engine.GraphicsBackend
import org.libre.cut.ui.theme.MintTertiary

/**
 * Interactive GPU Driver Diagnostics & Graphics Backend Selector sheet.
 * Displays real probed Vulkan 1.1+ and OpenGL ES 3.x device capabilities, Rust driver scores,
 * active fallback chain, dynamic Material You color toggle, and manual backend override.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DriverSettingsSheet(
    selection: GpuSelectionResult?,
    activeBackend: GraphicsBackend,
    preference: BackendPreference,
    useDynamicColor: Boolean,
    onSelectPreference: (BackendPreference) -> Unit,
    onToggleDynamicColor: (Boolean) -> Unit,
    onReprobe: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Rounded.Memory,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(26.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text("GPU Driver & Graphics Engine", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "Auto-probed Vulkan 1.1 & OpenGL ES 3.x",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                OutlinedButton(onClick = onReprobe, shape = RoundedCornerShape(14.dp)) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Re-probe", modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Probe")
                }
            }

            if (selection != null) {
                // Active decision summary card
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
                ) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = MintTertiary, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "Active Backend: ${activeBackend.displayName}",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Text(
                            selection.decisionReason,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            "Fallback Chain: ${selection.fallbackChain.joinToString(" -> ") { it.displayName }}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }
                }

                // Side-by-side Vulkan vs OpenGL ES driver cards
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    DriverProbeCard(
                        title = "Vulkan",
                        score = selection.vulkanScore,
                        usable = selection.vulkanUsable,
                        isWinner = selection.selectedBackend == GraphicsBackend.VULKAN,
                        lines = listOf(
                            selection.vulkan.deviceName.ifBlank { "Not detected" },
                            if (selection.vulkan.available) {
                                "API ${selection.vulkan.apiMajor}.${selection.vulkan.apiMinor}.${selection.vulkan.apiPatch}"
                            } else {
                                selection.vulkan.error ?: "Unavailable"
                            },
                            "Max Tex: ${selection.vulkan.maxImageDimension2d}px",
                            "Compute: ${if (selection.vulkan.hasComputeQueue) "Yes" else "No"} · ${if (selection.vulkan.isSoftwareRenderer) "Software" else "Hardware"}",
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    DriverProbeCard(
                        title = "OpenGL ES",
                        score = selection.glesScore,
                        usable = selection.glesUsable,
                        isWinner = selection.selectedBackend == GraphicsBackend.OPENGL_ES,
                        lines = listOf(
                            selection.gles.renderer.ifBlank { "Not detected" },
                            if (selection.gles.available) {
                                "GLES ${selection.gles.majorVersion}.${selection.gles.minorVersion}"
                            } else {
                                selection.gles.error ?: "Unavailable"
                            },
                            "Max Tex: ${selection.gles.maxTextureSize}px",
                            "Compute: ${if (selection.gles.hasComputeShaders) "Yes" else "No"} · ${if (selection.gles.isSoftwareRenderer) "Software" else "Hardware"}",
                        ),
                        modifier = Modifier.weight(1f),
                    )
                }

                if (selection.driverWarnings.isNotEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            selection.driverWarnings.forEach { warn ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Rounded.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(warn, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Text("Backend Mode", style = MaterialTheme.typography.titleMedium)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BackendPreference.entries.forEach { mode ->
                    FilterChip(
                        selected = preference == mode,
                        onClick = { onSelectPreference(mode) },
                        label = { Text(mode.label) },
                        shape = RoundedCornerShape(14.dp),
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Material You Dynamic Color", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Blend Android wallpaper tones with Studio Dark",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = useDynamicColor, onCheckedChange = onToggleDynamicColor)
            }

            Spacer(Modifier.height(4.dp))
            Button(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
            ) {
                Text("Done")
            }
        }
    }
}

@Composable
private fun DriverProbeCard(
    title: String,
    score: Int,
    usable: Boolean,
    isWinner: Boolean,
    lines: List<String>,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        border = BorderStroke(
            width = if (isWinner) 1.5.dp else 1.dp,
            color = if (isWinner) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        ),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Surface(
                    color = if (usable) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.error.copy(alpha = 0.2f),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text(
                        text = if (usable) "Score $score" else "N/A",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (usable) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                    )
                }
            }
            lines.forEachIndexed { idx, line ->
                Text(
                    text = line,
                    style = if (idx == 0) MaterialTheme.typography.labelLarge else MaterialTheme.typography.labelSmall,
                    color = if (idx == 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                )
            }
        }
    }
}
