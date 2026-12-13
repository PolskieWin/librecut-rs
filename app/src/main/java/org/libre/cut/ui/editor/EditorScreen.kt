package org.libre.cut.ui.editor

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import org.libre.cut.LibreCutApp
import org.libre.cut.engine.AspectRatio
import org.libre.cut.engine.ClipMediaKind
import org.libre.cut.engine.ExportForegroundService
import org.libre.cut.engine.GpuSelectionResult
import org.libre.cut.engine.NativeEngine

@Composable
fun EditorScreen(
    projectId: String,
    projectFilePath: String,
    gpuSelection: GpuSelectionResult?,
    onBack: () -> Unit,
    onOpenDriverSettings: () -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as LibreCutApp
    val controller = remember(projectId) { EditorController(app, projectId, projectFilePath) }
    val state by controller.state.collectAsState()
    val exportProgress by ExportForegroundService.progress.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    var showExportSheet by remember { mutableStateOf(false) }
    var pendingTargetTrack by remember { mutableStateOf("track_main") }
    var pendingRelinkClipId by remember { mutableStateOf<String?>(null) }

    DisposableEffect(controller) {
        onDispose { controller.close() }
    }

    LaunchedEffect(gpuSelection) {
        if (gpuSelection != null) {
            controller.updateGpuSelection(gpuSelection)
        }
    }

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        controller.clearSnackbar()
    }

    // SAF OpenDocument launchers (zero broad storage permissions!)
    val mediaPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val mime = context.contentResolver.getType(uri).orEmpty()
            val kind = when {
                mime.startsWith("image/") -> ClipMediaKind.PHOTO
                mime.startsWith("audio/") -> ClipMediaKind.AUDIO
                else -> ClipMediaKind.VIDEO
            }
            val relinkId = pendingRelinkClipId
            if (relinkId != null) {
                pendingRelinkClipId = null
                controller.relinkClip(relinkId, uri)
            } else {
                controller.importMediaUri(uri, pendingTargetTrack, kind)
            }
        } else {
            pendingRelinkClipId = null
        }
    }

    val micPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) controller.toggleVoiceoverRecording()
    }

    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        showExportSheet = true
    }

    val project = state.snapshot?.project

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back to projects")
                    }
                },
                title = {
                    Text(
                        project?.name ?: "LibreCut Studio",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                actions = {
                    IconButton(
                        onClick = { controller.undo() },
                        enabled = state.snapshot?.canUndo == true,
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = "Undo")
                    }
                    IconButton(
                        onClick = { controller.redo() },
                        enabled = state.snapshot?.canRedo == true,
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Redo, contentDescription = "Redo")
                    }
                    IconButton(onClick = onOpenDriverSettings) {
                        Icon(
                            Icons.Rounded.Memory,
                            contentDescription = "GPU Driver Diagnostics",
                            tint = MaterialTheme.colorScheme.secondary,
                        )
                    }
                    Button(
                        onClick = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                                != PackageManager.PERMISSION_GRANTED
                            ) {
                                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                showExportSheet = true
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.padding(end = 8.dp),
                    ) {
                        Icon(Icons.Rounded.FileUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Export", style = MaterialTheme.typography.labelLarge)
                    }
                },
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Top: Preview Player
                PreviewViewport(
                    aspectRatio = project?.aspectRatio ?: AspectRatio.PORTRAIT_9X16,
                    selectedClip = state.selectedClip,
                    playheadUs = state.playheadUs,
                    totalDurationUs = state.totalDurationUs,
                    isPlaying = state.isPlaying,
                    activeBackend = state.activeBackend,
                    onSurfaceAvailable = { surf, w, h -> controller.onSurfaceCreated(surf, w, h) },
                    onSurfaceResized = { w, h -> controller.onSurfaceChanged(w, h) },
                    onSurfaceDestroyed = { controller.onSurfaceDestroyed() },
                    onDragTransform = { dx, dy, zoom, rot ->
                        val c = state.selectedClip ?: return@PreviewViewport
                        val next = c.transform.copy(
                            x = (c.transform.x + dx).coerceIn(-1.5f, 1.5f),
                            y = (c.transform.y + dy).coerceIn(-1.5f, 1.5f),
                            scaleX = (c.transform.scaleX * zoom).coerceIn(0.1f, 6f),
                            scaleY = (c.transform.scaleY * zoom).coerceIn(0.1f, 6f),
                            rotationDeg = c.transform.rotationDeg + rot,
                        )
                        controller.applyCommand(NativeEngine.cmdSetTransform(c.id, next))
                    },
                    onTogglePlay = { controller.togglePlayback() },
                    onStepBack = { controller.stepFrame(-1) },
                    onStepForward = { controller.stepFrame(1) },
                    onToggleKeyframe = { controller.toggleKeyframeAtPlayhead() },
                    onRelinkClip = { cid ->
                        pendingRelinkClipId = cid
                        mediaPickerLauncher.launch(arrayOf("video/*", "image/*", "audio/*"))
                    },
                    modifier = Modifier.weight(0.42f),
                )

                // Middle: Multi-Track Pinch-to-Zoom Timeline
                TimelineCanvas(
                    project = project,
                    selectedClipId = state.selectedClipId,
                    playheadUs = state.playheadUs,
                    totalDurationUs = state.totalDurationUs,
                    zoomDpPerSec = state.timelineZoomPxPerSec,
                    waveforms = state.waveforms,
                    onSeekUs = { controller.seekTo(it) },
                    onZoomChange = { controller.setZoom(it) },
                    onSelectClip = { controller.selectClip(it) },
                    onQuickAddMedia = {
                        pendingTargetTrack = "track_main"
                        mediaPickerLauncher.launch(arrayOf("video/*", "image/*"))
                    },
                    modifier = Modifier.weight(0.27f),
                )

                // Bottom: Contextual Material 3 Expressive Tool Dock
                ContextualToolDock(
                    state = state,
                    controller = controller,
                    onPickMainVideo = {
                        pendingTargetTrack = "track_main"
                        mediaPickerLauncher.launch(arrayOf("video/*", "image/*"))
                    },
                    onPickOverlayMedia = {
                        val overlayTrack = if (project?.tracks?.firstOrNull { it.id == "track_overlay_1" }?.clips.orEmpty().isEmpty()) {
                            "track_overlay_1"
                        } else {
                            "track_overlay_2"
                        }
                        pendingTargetTrack = overlayTrack
                        mediaPickerLauncher.launch(arrayOf("video/*", "image/*"))
                    },
                    onPickAudioFile = {
                        pendingTargetTrack = "track_audio"
                        mediaPickerLauncher.launch(arrayOf("audio/*"))
                    },
                    onRequestVoiceover = {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                            == PackageManager.PERMISSION_GRANTED
                        ) {
                            controller.toggleVoiceoverRecording()
                        } else {
                            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                )
            }

            // Busy progress overlay (Reverse transcode, Whisper Auto-Captions, Beat Detection)
            state.busyMessage?.let { msg ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator()
                        Text(msg, style = MaterialTheme.typography.titleMedium)
                        state.busyProgress?.let { p ->
                            LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth(0.7f))
                        }
                    }
                }
            }
        }
    }

    if (showExportSheet) {
        ExportSheet(
            projectName = project?.name ?: "LibreCut",
            progress = exportProgress,
            onStartExport = { cfg -> controller.startBackgroundExport(cfg) },
            onCancelExport = { controller.cancelBackgroundExport() },
            onDismiss = { showExportSheet = false },
        )
    }
}
