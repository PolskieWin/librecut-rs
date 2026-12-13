package org.libre.cut.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.libre.cut.engine.ClipModel
import org.libre.cut.engine.ProjectModel
import org.libre.cut.engine.TrackKind
import org.libre.cut.engine.TrackModel
import org.libre.cut.ui.theme.CopperPrimary
import org.libre.cut.ui.theme.DangerRed
import org.libre.cut.ui.theme.TrackAudioColor
import org.libre.cut.ui.theme.TrackMainColor
import org.libre.cut.ui.theme.TrackOverlayColor
import org.libre.cut.ui.theme.TrackStickerColor
import org.libre.cut.ui.theme.TrackTextColor

/**
 * Pinch-to-zoom multi-track CapCut-inspired timeline canvas with ruler ticks,
 * Rust-detected beat markers, live audio waveform peaks, missing-media indicators,
 * and playhead scrubbing.
 */
@Composable
fun TimelineCanvas(
    project: ProjectModel?,
    selectedClipId: String?,
    playheadUs: Long,
    totalDurationUs: Long,
    zoomDpPerSec: Float,
    waveforms: Map<String, List<Float>>,
    onSeekUs: (Long) -> Unit,
    onZoomChange: (Float) -> Unit,
    onSelectClip: (String) -> Unit,
    onQuickAddMedia: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hScroll = rememberScrollState()
    val vScroll = rememberScrollState()
    val density = LocalDensity.current
    val currentPlayheadUs by rememberUpdatedState(playheadUs)
    val currentZoomDpPerSec by rememberUpdatedState(zoomDpPerSec)
    val currentOnSeekUs by rememberUpdatedState(onSeekUs)
    val currentOnZoomChange by rememberUpdatedState(onZoomChange)

    val timelineSec = ((totalDurationUs / 1_000_000f) + 6f).coerceAtLeast(12f)
    val contentWidthDp = (timelineSec * zoomDpPerSec).dp
    val leadPadDp = 120.dp

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        if (kotlin.math.abs(zoom - 1f) > 0.01f) {
                            currentOnZoomChange(currentZoomDpPerSec * zoom)
                        }
                        if (kotlin.math.abs(pan.x) > 1f) {
                            val pxPerSec = with(density) { currentZoomDpPerSec.dp.toPx() }
                            val deltaUs = ((-pan.x / pxPerSec) * 1_000_000f).toLong()
                            currentOnSeekUs(currentPlayheadUs + deltaUs)
                        }
                    }
                },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .horizontalScroll(hScroll)
                    .verticalScroll(vScroll)
                    .padding(horizontal = leadPadDp, vertical = 6.dp),
            ) {
                // Ruler + Beat Markers row
                Box(
                    modifier = Modifier
                        .width(contentWidthDp)
                        .height(22.dp),
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val pxPerSec = with(density) { zoomDpPerSec.dp.toPx() }
                        val maxSec = timelineSec.toInt()
                        for (s in 0..maxSec) {
                            val x = s * pxPerSec
                            drawLine(
                                color = Color(0xFF4B5166),
                                start = Offset(x, size.height * 0.45f),
                                end = Offset(x, size.height),
                                strokeWidth = 2f,
                            )
                        }
                        // Gold beat diamonds from Rust spectral-flux detector
                        project?.beatMarkersUs.orEmpty().forEach { beatUs ->
                            val bx = (beatUs / 1_000_000f) * pxPerSec
                            val p = Path().apply {
                                moveTo(bx, 2f)
                                lineTo(bx + 5f, 9f)
                                lineTo(bx, 16f)
                                lineTo(bx - 5f, 9f)
                                close()
                            }
                            drawPath(p, color = Color(0xFFFACC15))
                        }
                    }
                }

                Spacer(Modifier.height(4.dp))

                // Multi-track rows
                val tracks = project?.tracks.orEmpty()
                tracks.forEach { track ->
                    val shouldShow = track.kind == TrackKind.MAIN_VIDEO || track.clips.isNotEmpty()
                    if (shouldShow) {
                        TrackRow(
                            track = track,
                            widthDp = contentWidthDp,
                            zoomDpPerSec = zoomDpPerSec,
                            selectedClipId = selectedClipId,
                            waveforms = waveforms,
                            onSelectClip = onSelectClip,
                            onQuickAdd = if (track.kind == TrackKind.MAIN_VIDEO) onQuickAddMedia else null,
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                }
            }

            // Playhead vertical hairline
            val playheadX = leadPadDp + ((playheadUs / 1_000_000f) * zoomDpPerSec).dp - with(density) { hScroll.value.toDp() }
            Box(
                modifier = Modifier
                    .offset(x = playheadX)
                    .width(2.5.dp)
                    .fillMaxHeight()
                    .background(CopperPrimary),
            )
        }
    }
}

@Composable
private fun TrackRow(
    track: TrackModel,
    widthDp: androidx.compose.ui.unit.Dp,
    zoomDpPerSec: Float,
    selectedClipId: String?,
    waveforms: Map<String, List<Float>>,
    onSelectClip: (String) -> Unit,
    onQuickAdd: (() -> Unit)?,
) {
    val rowHeight = if (track.kind == TrackKind.MAIN_VIDEO) 52.dp else 36.dp
    val trackColor = when (track.kind) {
        TrackKind.MAIN_VIDEO -> TrackMainColor
        TrackKind.OVERLAY_VIDEO -> TrackOverlayColor
        TrackKind.TEXT -> TrackTextColor
        TrackKind.STICKER -> TrackStickerColor
        TrackKind.AUDIO -> TrackAudioColor
    }

    Box(
        modifier = Modifier
            .width(widthDp)
            .height(rowHeight)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        if (track.clips.isEmpty() && onQuickAdd != null) {
            Row(
                modifier = Modifier
                    .fillMaxHeight()
                    .clickable(onClick = onQuickAdd)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = "Add clip", tint = MaterialTheme.colorScheme.primary)
                Text(
                    "Tap to add video or photo clip",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        track.clips.forEach { clip ->
            val startDp = ((clip.timelineStartUs / 1_000_000f) * zoomDpPerSec).dp
            val clipWidthDp = (((clip.timelineDurationUs / 1_000_000f) * zoomDpPerSec).coerceAtLeast(28f)).dp
            val isSelected = clip.id == selectedClipId
            val peaks = clip.sourceUri?.let { waveforms[it] }.orEmpty()

            ClipBlock(
                clip = clip,
                baseColor = if (clip.missingMedia) DangerRed else trackColor,
                isSelected = isSelected,
                peaks = peaks,
                onClick = { onSelectClip(clip.id) },
                modifier = Modifier
                    .offset(x = startDp)
                    .width(clipWidthDp)
                    .fillMaxHeight()
                    .padding(vertical = 2.dp, horizontal = 1.dp),
            )
        }
    }
}

@Composable
private fun ClipBlock(
    clip: ClipModel,
    baseColor: Color,
    isSelected: Boolean,
    peaks: List<Float>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        color = baseColor.copy(alpha = if (isSelected) 0.92f else 0.58f),
        shape = RoundedCornerShape(9.dp),
        border = BorderStroke(
            width = if (isSelected) 2.dp else 1.dp,
            color = if (isSelected) Color.White else baseColor.copy(alpha = 0.85f),
        ),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Live waveform bars for audio / video clips
            if (peaks.isNotEmpty()) {
                Canvas(modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp, vertical = 4.dp)) {
                    val barW = (size.width / peaks.size.coerceAtLeast(1)).coerceAtLeast(1.5f)
                    peaks.forEachIndexed { idx, amp ->
                        val h = (size.height * amp.coerceIn(0.08f, 1f))
                        val x = idx * barW
                        drawLine(
                            color = Color.White.copy(alpha = 0.35f),
                            start = Offset(x, (size.height - h) / 2f),
                            end = Offset(x, (size.height + h) / 2f),
                            strokeWidth = (barW * 0.65f).coerceAtLeast(1.2f),
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (clip.missingMedia) {
                    Icon(
                        Icons.Rounded.Warning,
                        contentDescription = "Missing media",
                        tint = Color.White,
                        modifier = Modifier.size(14.dp),
                    )
                }
                Text(
                    text = buildString {
                        append(clip.displayName)
                        if (kotlin.math.abs(clip.speed - 1f) > 0.05f) append(" ${"%.1f".format(clip.speed)}x")
                        if (clip.reversed) append(" ↺")
                        if (clip.keyframes.isNotEmpty()) append(" ◆${clip.keyframes.size}")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
