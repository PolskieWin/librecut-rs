package org.libre.cut.ui.editor

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.view.Surface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import org.libre.cut.LibreCutApp
import org.libre.cut.engine.*
import org.libre.cut.engine.ai.ModelCatalog
import org.libre.cut.engine.ai.ModelDownloader
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

enum class ToolCategory(val label: String) {
    EDIT("Edit"),
    AUDIO("Audio"),
    TEXT("Text"),
    EFFECTS("Effects"),
    COLOR("Color"),
    TRANSITIONS("Transitions"),
    CUTOUT("Cutout"),
    CANVAS("Canvas"),
}

data class LutPresetItem(val id: String, val title: String, val assetPath: String)
data class SfxPresetItem(val id: String, val title: String, val assetPath: String)

data class EditorUiState(
    val snapshot: EngineSnapshot? = null,
    val selectedClipId: String? = null,
    val playheadUs: Long = 0L,
    val isPlaying: Boolean = false,
    val activeCategory: ToolCategory = ToolCategory.EDIT,
    val timelineZoomPxPerSec: Float = 88f,
    val activeBackend: GraphicsBackend = GraphicsBackend.CPU_FALLBACK,
    val activeDeviceSummary: String = "Probing GPU...",
    val gpuSelection: GpuSelectionResult? = null,
    val waveforms: Map<String, List<Float>> = emptyMap(),
    val busyMessage: String? = null,
    val busyProgress: Float? = null,
    val snackbarMessage: String? = null,
    val isRecordingVoice: Boolean = false,
    val voiceLevel: Float = 0f,
    val lutPresets: List<LutPresetItem> = emptyList(),
    val sfxPresets: List<SfxPresetItem> = emptyList(),
) {
    val selectedClip: ClipModel?
        get() {
            val id = selectedClipId ?: return null
            val proj = snapshot?.project ?: return null
            for (t in proj.tracks) {
                t.clips.firstOrNull { it.id == id }?.let { return it }
            }
            return null
        }

    val totalDurationUs: Long
        get() = snapshot?.totalDurationUs?.coerceAtLeast(1_000_000L) ?: 1_000_000L
}

class EditorController(
    private val app: LibreCutApp,
    val projectId: String,
    private val projectFilePath: String,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @OptIn(ExperimentalCoroutinesApi::class)
    private val surfaceDispatcher = Dispatchers.Default.limitedParallelism(1)
    private val surfaceGeneration = AtomicLong(0L)
    private val rendererHost = VideoRendererHost(app)
    private val voiceRecorder = AudioRecorderEngine(app)

    private val _state = MutableStateFlow(
        EditorUiState(
            lutPresets = discoverLutPresets(app),
            sfxPresets = discoverSfxPresets(app),
        )
    )
    val state: StateFlow<EditorUiState> = _state.asStateFlow()

    @Volatile
    var engineHandle: Long = 0L
        private set

    private var playbackJob: Job? = null
    private var renderJob: Job? = null
    private var voiceJob: Job? = null
    @Volatile
    private var activeSurface: Surface? = null
    @Volatile
    private var activeSurfaceW: Int = 0
    @Volatile
    private var activeSurfaceH: Int = 0
    private val loadedLutSizes = ConcurrentHashMap<String, Int>()
    private val cachedMattes = ConcurrentHashMap<String, Pair<Int, Pair<Int, ByteArray>>>()

    init {
        scope.launch {
            voiceRecorder.isRecording.collect { rec ->
                _state.update { it.copy(isRecordingVoice = rec) }
            }
        }
        scope.launch {
            voiceRecorder.level.collect { lvl ->
                _state.update { it.copy(voiceLevel = lvl) }
            }
        }
        openProject()
    }

    private fun openProject() {
        scope.launch {
            val handle = withContext(Dispatchers.IO) {
                NativeEngine.openProject(projectFilePath)
            }
            engineHandle = handle
            if (handle > 0L) {
                val snap = withContext(Dispatchers.IO) { NativeEngine.getSnapshot(handle).getOrNull() }
                if (snap != null) {
                    withContext(Dispatchers.IO) {
                        preloadProjectLuts(handle, snap.project)
                    }
                    _state.update {
                        it.copy(
                            snapshot = snap,
                            selectedClipId = snap.project.tracks.firstOrNull()?.clips?.firstOrNull()?.id,
                        )
                    }
                    verifySourceUris(snap.project)
                }
            }
            val sel = GpuDriverProbe.probeAndSelect(app)
            _state.update {
                it.copy(
                    gpuSelection = sel,
                    activeBackend = sel.selectedBackend,
                    activeDeviceSummary = sel.decisionReason,
                )
            }
            // If SurfaceView created its surface before openProject() obtained engineHandle,
            // re-attach now with the valid handle and trigger initial frame presentation.
            val surf = activeSurface
            val w = activeSurfaceW
            val h = activeSurfaceH
            if (handle > 0L && surf != null && surf.isValid && w > 0 && h > 0) {
                onSurfaceCreated(surf, w, h)
            }
        }
    }

    private fun preloadProjectLuts(handle: Long, project: ProjectModel) {
        val lutPresetById = _state.value.lutPresets.associateBy { it.id }
        val referencedIds = project.tracks
            .flatMap { it.clips }
            .mapNotNull { it.color.lutId }
            .distinct()
        for (lutId in referencedIds) {
            if (loadedLutSizes.containsKey(lutId)) continue
            val assetPath = lutPresetById[lutId]?.assetPath ?: "luts/$lutId.cube"
            try {
                val text = app.assets.open(assetPath).bufferedReader().use { it.readText() }
                val size = NativeEngine.loadLutCube(handle, lutId, text).getOrDefault(17)
                loadedLutSizes[lutId] = size
            } catch (_: Throwable) {
                // Skip unavailable LUT asset gracefully
            }
        }
    }

    fun updateGpuSelection(selection: GpuSelectionResult) {
        _state.update { it.copy(gpuSelection = selection) }
        val surf = activeSurface
        val w = activeSurfaceW
        val h = activeSurfaceH
        if (surf != null && surf.isValid && w > 0 && h > 0) {
            onSurfaceCreated(surf, w, h)
        }
    }

    fun onSurfaceCreated(surface: Surface, width: Int, height: Int) {
        activeSurface = surface
        activeSurfaceW = width
        activeSurfaceH = height
        val gen = surfaceGeneration.incrementAndGet()
        scope.launch(surfaceDispatcher) {
            if (surfaceGeneration.get() != gen || !surface.isValid) return@launch
            val sel = _state.value.gpuSelection ?: GpuDriverProbe.probeAndSelect(app)
            if (surfaceGeneration.get() != gen || !surface.isValid) return@launch
            val backend = rendererHost.attachSurface(engineHandle, surface, width, height, sel)
            _state.update {
                it.copy(
                    gpuSelection = sel,
                    activeBackend = backend,
                    activeDeviceSummary = rendererHost.activeDeviceSummary,
                )
            }
            requestRenderAt(_state.value.playheadUs)
        }
    }

    fun onSurfaceChanged(width: Int, height: Int) {
        activeSurfaceW = width
        activeSurfaceH = height
        val gen = surfaceGeneration.get()
        scope.launch(surfaceDispatcher) {
            if (surfaceGeneration.get() != gen) return@launch
            rendererHost.resizeSurface(width, height)
            requestRenderAt(_state.value.playheadUs)
        }
    }

    fun onSurfaceDestroyed() {
        surfaceGeneration.incrementAndGet()
        activeSurface = null
        activeSurfaceW = 0
        activeSurfaceH = 0
        playbackJob?.cancel()
        renderJob?.cancel()
        // Synchronous teardown guarantees ANativeWindow is never used after Android destroys it
        rendererHost.detachSurface()
    }

    fun clearSnackbar() {
        _state.update { it.copy(snackbarMessage = null) }
    }

    fun selectCategory(cat: ToolCategory) {
        _state.update { it.copy(activeCategory = cat) }
    }

    fun selectClip(clipId: String?) {
        _state.update { it.copy(selectedClipId = clipId) }
    }

    fun setZoom(pxPerSec: Float) {
        _state.update { it.copy(timelineZoomPxPerSec = pxPerSec.coerceIn(32f, 320f)) }
    }

    fun seekTo(timeUs: Long) {
        val maxDur = _state.value.totalDurationUs
        val clamped = timeUs.coerceIn(0L, maxDur)
        _state.update { it.copy(playheadUs = clamped) }
        requestRenderAt(clamped)
    }

    fun stepFrame(deltaFrames: Int) {
        val fps = _state.value.snapshot?.project?.fps?.coerceIn(24, 60) ?: 30
        val stepUs = 1_000_000L / fps
        seekTo(_state.value.playheadUs + deltaFrames * stepUs)
    }

    fun togglePlayback() {
        if (_state.value.isPlaying) {
            playbackJob?.cancel()
            _state.update { it.copy(isPlaying = false) }
            return
        }
        val fps = _state.value.snapshot?.project?.fps?.coerceIn(24, 60) ?: 30
        val frameMs = (1000L / fps).coerceAtLeast(16L)
        _state.update { it.copy(isPlaying = true) }
        playbackJob?.cancel()
        playbackJob = scope.launch {
            var lastWall = System.currentTimeMillis()
            while (isActive) {
                delay(frameMs)
                val now = System.currentTimeMillis()
                val deltaUs = (now - lastWall) * 1000L
                lastWall = now
                val maxDur = _state.value.totalDurationUs
                var next = _state.value.playheadUs + deltaUs
                if (next >= maxDur) {
                    next = 0L
                }
                _state.update { it.copy(playheadUs = next) }
                renderFrameInternal(next)
            }
        }
    }

    fun applyCommand(cmd: JsonObject, autoSelectNewest: Boolean = false) {
        if (engineHandle <= 0L) return
        scope.launch {
            val prevIds = _state.value.snapshot?.project?.tracks?.flatMap { it.clips }?.map { it.id }?.toSet().orEmpty()
            val res = withContext(Dispatchers.IO) { NativeEngine.applyCommand(engineHandle, cmd) }
            res.onSuccess { snap ->
                val newestId = if (autoSelectNewest) {
                    snap.project.tracks.flatMap { it.clips }.firstOrNull { it.id !in prevIds }?.id
                } else null
                val stillExists = snap.project.tracks.flatMap { it.clips }.any { it.id == _state.value.selectedClipId }
                _state.update {
                    it.copy(
                        snapshot = snap,
                        selectedClipId = newestId ?: if (stillExists) it.selectedClipId else snap.project.tracks.firstOrNull()?.clips?.firstOrNull()?.id,
                    )
                }
                withContext(Dispatchers.IO) {
                    app.uriGrantManager.syncProjectUris(projectId, snap.referencedUris)
                }
                requestRenderAt(_state.value.playheadUs)
            }.onFailure { err ->
                _state.update { it.copy(snackbarMessage = err.message ?: "Edit rejected") }
            }
        }
    }

    fun undo() {
        if (engineHandle <= 0L) return
        scope.launch {
            val res = withContext(Dispatchers.IO) { NativeEngine.undo(engineHandle) }
            res.onSuccess { snap ->
                _state.update { it.copy(snapshot = snap) }
                requestRenderAt(_state.value.playheadUs)
            }
        }
    }

    fun redo() {
        if (engineHandle <= 0L) return
        scope.launch {
            val res = withContext(Dispatchers.IO) { NativeEngine.redo(engineHandle) }
            res.onSuccess { snap ->
                _state.update { it.copy(snapshot = snap) }
                requestRenderAt(_state.value.playheadUs)
            }
        }
    }

    fun importMediaUri(uri: Uri, targetTrackId: String, kind: ClipMediaKind) {
        scope.launch {
            _state.update { it.copy(busyMessage = "Importing media...") }
            val readable = withContext(Dispatchers.IO) {
                app.uriGrantManager.takeGrantForProject(projectId, uri)
            }
            if (!readable) {
                _state.update { it.copy(busyMessage = null, snackbarMessage = "Could not open selected media URI") }
                return@launch
            }
            val displayName = withContext(Dispatchers.IO) { app.uriGrantManager.queryDisplayName(uri) }
            val meta = app.mediaDecoder.probeMedia(uri, kind)
            val startUs = if (targetTrackId == "track_main") null else _state.value.playheadUs

            applyCommand(
                NativeEngine.cmdAddClip(
                    trackId = targetTrackId,
                    mediaKind = kind,
                    sourceUri = uri.toString(),
                    displayName = displayName,
                    timelineStartUs = startUs,
                    durationUs = meta.durationUs,
                    hdrTransfer = meta.hdrTransfer,
                ),
                autoSelectNewest = true,
            )
            _state.update { it.copy(busyMessage = null) }

            // Extract waveform asynchronously for audio/video clips
            if (meta.hasAudio || kind == ClipMediaKind.AUDIO) {
                extractWaveformAsync(uri.toString())
            }
        }
    }

    fun relinkClip(clipId: String, newUri: Uri) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) { app.uriGrantManager.takeGrantForProject(projectId, newUri) }
            if (!ok) {
                _state.update { it.copy(snackbarMessage = "Cannot read relinked file") }
                return@launch
            }
            val name = withContext(Dispatchers.IO) { app.uriGrantManager.queryDisplayName(newUri) }
            applyCommand(NativeEngine.cmdRelinkClip(clipId, newUri.toString(), name))
            _state.update { it.copy(snackbarMessage = "Clip relinked: $name") }
        }
    }

    fun addBundledSfx(sfx: SfxPresetItem) {
        scope.launch {
            val file = withContext(Dispatchers.IO) {
                val dst = File(File(app.filesDir, "sfx_cache").apply { mkdirs() }, "${sfx.id}.wav")
                if (!dst.exists()) {
                    app.assets.open(sfx.assetPath).use { inp ->
                        dst.outputStream().use { out -> inp.copyTo(out) }
                    }
                }
                dst
            }
            val meta = app.mediaDecoder.probeMedia(Uri.fromFile(file), ClipMediaKind.AUDIO)
            applyCommand(
                NativeEngine.cmdAddClip(
                    trackId = "track_audio",
                    mediaKind = ClipMediaKind.AUDIO,
                    sourceUri = file.absolutePath,
                    displayName = sfx.title,
                    timelineStartUs = _state.value.playheadUs,
                    durationUs = meta.durationUs,
                ),
                autoSelectNewest = true,
            )
            extractWaveformAsync(file.absolutePath)
        }
    }

    fun extractAudioFromSelectedClip() {
        val clip = _state.value.selectedClip ?: return
        val uri = clip.sourceUri ?: return
        applyCommand(
            NativeEngine.cmdAddClip(
                trackId = "track_audio",
                mediaKind = ClipMediaKind.AUDIO,
                sourceUri = uri,
                displayName = "${clip.displayName} (Audio)",
                timelineStartUs = clip.timelineStartUs,
                durationUs = clip.timelineDurationUs,
            ),
            autoSelectNewest = true,
        )
        applyCommand(NativeEngine.cmdSetAudio(clip.id, clip.audio.copy(muted = true)))
        extractWaveformAsync(uri)
    }

    fun toggleVoiceoverRecording() {
        if (voiceRecorder.isRecording.value) {
            voiceRecorder.requestStop()
            return
        }
        voiceJob?.cancel()
        voiceJob = scope.launch {
            val res = voiceRecorder.recordVoiceover()
            res.onSuccess { (file, durationUs) ->
                applyCommand(
                    NativeEngine.cmdAddClip(
                        trackId = "track_audio",
                        mediaKind = ClipMediaKind.AUDIO,
                        sourceUri = file.absolutePath,
                        displayName = "Voiceover",
                        timelineStartUs = _state.value.playheadUs,
                        durationUs = durationUs,
                    ),
                    autoSelectNewest = true,
                )
                extractWaveformAsync(file.absolutePath)
                _state.update { it.copy(snackbarMessage = "Voiceover added to Audio track") }
            }.onFailure { err ->
                _state.update { it.copy(snackbarMessage = err.message ?: "Voiceover failed (check mic permission)") }
            }
        }
    }

    fun toggleReverseSelectedClip() {
        val clip = _state.value.selectedClip ?: return
        if (clip.reversed) {
            applyCommand(NativeEngine.cmdSetReverse(clip.id, false, null))
            return
        }
        scope.launch {
            _state.update { it.copy(busyMessage = "Reversing clip to local cache...", busyProgress = 0f) }
            val res = app.mediaDecoder.preTranscodeReversedClip(clip) { p ->
                _state.update { it.copy(busyProgress = p) }
            }
            _state.update { it.copy(busyMessage = null, busyProgress = null) }
            res.onSuccess { path ->
                applyCommand(NativeEngine.cmdSetReverse(clip.id, true, path))
                _state.update { it.copy(snackbarMessage = "Clip reversed cleanly") }
            }.onFailure { err ->
                _state.update { it.copy(snackbarMessage = err.message ?: "Reverse failed") }
            }
        }
    }

    fun runAutoBeatDetection() {
        val clip = _state.value.selectedClip
            ?: _state.value.snapshot?.project?.tracks?.flatMap { it.clips }?.firstOrNull { it.sourceUri != null }
            ?: run {
                _state.update { it.copy(snackbarMessage = "Add an audio or video clip first") }
                return
            }
        val uri = clip.sourceUri ?: return
        scope.launch {
            _state.update { it.copy(busyMessage = "Detecting beat markers in Rust DSP...") }
            val pcm = app.mediaDecoder.extractMonoPcm(uri, targetSampleRate = 16_000)
            val beats = withContext(Dispatchers.Default) {
                NativeEngine.detectBeats(pcm, 16_000, 0.65f)
                    .map { it + clip.timelineStartUs }
            }
            _state.update { it.copy(busyMessage = null) }
            if (beats.isEmpty()) {
                _state.update { it.copy(snackbarMessage = "No strong rhythmic beats found") }
            } else {
                applyCommand(NativeEngine.cmdSetBeatMarkers(beats))
                _state.update { it.copy(snackbarMessage = "Placed ${beats.size} snap beat markers") }
            }
        }
    }

    fun runOfflineAutoCaptions(language: String = "auto") {
        val clip = _state.value.selectedClip?.takeIf { it.sourceUri != null }
            ?: _state.value.snapshot?.project?.tracks?.flatMap { it.clips }?.firstOrNull { it.sourceUri != null }
            ?: run {
                _state.update { it.copy(snackbarMessage = "Add a video or audio clip first") }
                return
            }
        val uri = clip.sourceUri ?: return
        scope.launch {
            if (!app.autoCaptionEngine.isModelInstalled) {
                _state.update {
                    it.copy(
                        snackbarMessage = if (ModelDownloader.supportsDownloads) {
                            "Download the Offline Whisper model in Hub -> AI Models first."
                        } else {
                            "Offline Whisper model unavailable."
                        }
                    )
                }
                return@launch
            }
            _state.update { it.copy(busyMessage = "Extracting 16 kHz audio & running offline Whisper...") }
            val pcm = app.mediaDecoder.extractMonoPcm(uri, targetSampleRate = 16_000)
            val res = app.autoCaptionEngine.transcribe(pcm, language)
            _state.update { it.copy(busyMessage = null) }
            res.onSuccess { segments ->
                if (segments.isEmpty()) {
                    _state.update { it.copy(snackbarMessage = "No speech detected in clip audio") }
                } else {
                    val shifted = segments.map {
                        it.copy(
                            startUs = it.startUs + clip.timelineStartUs,
                            endUs = it.endUs + clip.timelineStartUs,
                        )
                    }
                    applyCommand(NativeEngine.cmdReplaceCaptions(shifted))
                    _state.update { it.copy(snackbarMessage = "Generated ${shifted.size} offline captions") }
                }
            }.onFailure { err ->
                _state.update { it.copy(snackbarMessage = err.message ?: "Auto-Captions failed") }
            }
        }
    }

    fun toggleAiPersonCutout(enabled: Boolean, feather: Float) {
        val clip = _state.value.selectedClip ?: return
        if (enabled && !app.personCutoutEngine.isModelInstalled) {
            _state.update {
                it.copy(
                    snackbarMessage = if (ModelDownloader.supportsDownloads) {
                        "Download Offline AI Person Cutout (7 MB) from AI Models first."
                    } else {
                        "Person Cutout model not found."
                    }
                )
            }
            return
        }
        applyCommand(
            NativeEngine.cmdSetCompositing(
                clipId = clip.id,
                blendMode = clip.blendMode,
                chromaKey = clip.chromaKey,
                mask = clip.mask,
                aiCutoutEnabled = enabled,
                aiCutoutFeather = feather,
            )
        )
    }

    fun selectLutForSelectedClip(lut: LutPresetItem?, intensity: Float) {
        val clip = _state.value.selectedClip ?: return
        scope.launch {
            if (lut != null && !loadedLutSizes.containsKey(lut.id) && engineHandle > 0L) {
                val size = withContext(Dispatchers.IO) {
                    val text = app.assets.open(lut.assetPath).bufferedReader().use { it.readText() }
                    NativeEngine.loadLutCube(engineHandle, lut.id, text).getOrDefault(17)
                }
                loadedLutSizes[lut.id] = size
            }
            applyCommand(
                NativeEngine.cmdSetColor(
                    clip.id,
                    clip.color.copy(lutId = lut?.id, lutIntensity = intensity)
                )
            )
        }
    }

    fun addTextOverlay(content: String = "LibreCut Studio") {
        val spec = TextOverlaySpec(content = content)
        applyCommand(
            NativeEngine.cmdAddClip(
                trackId = "track_text",
                mediaKind = ClipMediaKind.TEXT,
                sourceUri = null,
                displayName = content.take(20),
                timelineStartUs = _state.value.playheadUs,
                durationUs = 3_000_000L,
                text = spec,
            ),
            autoSelectNewest = true,
        )
    }

    fun addSticker(sticker: StickerPreset) {
        applyCommand(
            NativeEngine.cmdAddClip(
                trackId = "track_sticker",
                mediaKind = ClipMediaKind.STICKER,
                sourceUri = null,
                displayName = sticker.label,
                timelineStartUs = _state.value.playheadUs,
                durationUs = 3_000_000L,
                stickerId = sticker.id,
            ),
            autoSelectNewest = true,
        )
    }

    fun toggleKeyframeAtPlayhead() {
        val clip = _state.value.selectedClip ?: return
        val localUs = (_state.value.playheadUs - clip.timelineStartUs).coerceIn(0L, clip.timelineDurationUs)
        val existing = clip.keyframes.firstOrNull { kotlin.math.abs(it.timeUs - localUs) < 30_000L }
        if (existing != null) {
            applyCommand(NativeEngine.cmdRemoveKeyframe(clip.id, existing.timeUs))
            _state.update { it.copy(snackbarMessage = "Removed keyframe") }
        } else {
            val t = clip.transform
            applyCommand(
                NativeEngine.cmdUpsertKeyframe(
                    clip.id,
                    Keyframe(
                        timeUs = localUs,
                        x = t.x,
                        y = t.y,
                        scaleX = t.scaleX,
                        scaleY = t.scaleY,
                        rotationDeg = t.rotationDeg,
                        opacity = t.opacity,
                        easing = EasingKind.EASE_IN_OUT,
                    )
                )
            )
            _state.update { it.copy(snackbarMessage = "Added keyframe at ${formatUs(localUs)}") }
        }
    }

    fun startBackgroundExport(config: ExportConfig) {
        val proj = _state.value.snapshot?.project ?: return
        val sel = _state.value.gpuSelection ?: return
        val handle = engineHandle
        if (handle <= 0L) return
        scope.launch {
            val saveRes = withContext(Dispatchers.IO) {
                NativeEngine.unwrap<Boolean>(NativeEngine.nativeSaveAtomic(handle, projectFilePath))
            }
            if (saveRes.isFailure) {
                _state.update {
                    it.copy(snackbarMessage = saveRes.exceptionOrNull()?.message ?: "Failed to save project before export")
                }
                return@launch
            }
            ExportForegroundService.startExport(
                app,
                ExportForegroundService.PendingExportRequest(
                    projectFilePath = projectFilePath,
                    project = proj,
                    config = config,
                    gpuSelection = sel,
                )
            )
        }
    }

    fun cancelBackgroundExport() {
        ExportForegroundService.cancelExport(app)
    }

    fun requestRenderAt(timeUs: Long) {
        renderJob?.cancel()
        renderJob = scope.launch(Dispatchers.Default) {
            renderFrameInternal(timeUs)
        }
    }

    private suspend fun renderFrameInternal(timeUs: Long) {
        if (engineHandle <= 0L) return
        val proj = _state.value.snapshot?.project ?: return
        val plan = NativeEngine.evaluateDrawPlan(engineHandle, timeUs).getOrNull() ?: return

        val layerBitmaps = HashMap<String, Bitmap>()
        val outgoingBitmaps = HashMap<String, Bitmap>()
        val matteMaps = HashMap<String, Pair<Int, Pair<Int, ByteArray>>>()

        for (layer in plan.layers) {
            if (layer.missingMedia) continue
            val clip = findClipIn(proj, layer.clipId) ?: continue
            val bmp = when (clip.mediaKind) {
                ClipMediaKind.TEXT -> clip.text?.let {
                    TextTextureRenderer.renderTextBitmap(app, it, 720, 1280, layer.effectParams.getOrElse(3) { 0f })
                }
                ClipMediaKind.STICKER -> clip.stickerId?.let {
                    TextTextureRenderer.renderStickerBitmap(it, 720, 720)
                }
                ClipMediaKind.VIDEO, ClipMediaKind.PHOTO, ClipMediaKind.FREEZE_FRAME -> {
                    layer.sourceUri?.let { uri ->
                        app.mediaDecoder.decodeFrameBitmap(clip.id, uri, clip.mediaKind, layer.sourceTimeUs, 720, 1280)
                    }
                }
                ClipMediaKind.AUDIO -> null
            }
            if (bmp != null) {
                layerBitmaps[layer.clipId] = bmp
                if (clip.aiCutoutEnabled && app.personCutoutEngine.isModelInstalled) {
                    val matteKey = "${clip.id}_${layer.sourceTimeUs / 100_000L}"
                    val matte = cachedMattes[matteKey] ?: app.personCutoutEngine.computeAlphaMatte(bmp).getOrNull()?.also {
                        if (cachedMattes.size > 16) cachedMattes.clear()
                        cachedMattes[matteKey] = it
                    }
                    if (matte != null) matteMaps[layer.clipId] = matte
                }
            }

            // Optional outgoing clip frame for transitions
            val outId = layer.outgoingClipId
            if (outId != null && layer.outgoingSourceUri != null) {
                val outClip = findClipIn(proj, outId)
                if (outClip != null) {
                    app.mediaDecoder.decodeFrameBitmap(
                        outId,
                        layer.outgoingSourceUri,
                        outClip.mediaKind,
                        layer.outgoingSourceTimeUs,
                        720,
                        1280,
                    )?.let { outgoingBitmaps[outId] = it }
                }
            }
        }

        rendererHost.renderFrame(
            engineHandle = engineHandle,
            timeUs = timeUs,
            plan = plan,
            layerBitmaps = layerBitmaps,
            outgoingBitmaps = outgoingBitmaps,
            matteAlphaMaps = matteMaps,
            lutResolver = { lutId ->
                val size = loadedLutSizes[lutId] ?: 17
                NativeEngine.nativePackLutStrip(engineHandle, lutId)?.let { size to it }
            },
        )
    }

    private fun verifySourceUris(project: ProjectModel) {
        scope.launch(Dispatchers.IO) {
            for (track in project.tracks) {
                for (clip in track.clips) {
                    val uriStr = clip.sourceUri ?: continue
                    val uri = if (uriStr.startsWith("/")) Uri.fromFile(File(uriStr)) else Uri.parse(uriStr)
                    val readable = app.uriGrantManager.isUriReadable(uri)
                    if (!readable && !clip.missingMedia) {
                        NativeEngine.applyCommand(engineHandle, NativeEngine.cmdMarkMissingMedia(clip.id, true))
                    }
                }
            }
            NativeEngine.getSnapshot(engineHandle).getOrNull()?.let { snap ->
                _state.update { it.copy(snapshot = snap) }
            }
        }
    }

    private fun extractWaveformAsync(sourceUri: String) {
        scope.launch(Dispatchers.IO) {
            val pcm = app.mediaDecoder.extractMonoPcm(sourceUri, targetSampleRate = 8_000, maxDurationSec = 90)
            val peaks = NativeEngine.computeWaveform(pcm, 72)
            if (peaks.isNotEmpty()) {
                _state.update { it.copy(waveforms = it.waveforms + (sourceUri to peaks)) }
            }
        }
    }

    fun close() {
        playbackJob?.cancel()
        renderJob?.cancel()
        voiceRecorder.requestStop()
        rendererHost.detachSurface()
        if (engineHandle > 0L) {
            NativeEngine.destroyProject(engineHandle)
            engineHandle = 0L
        }
        scope.cancel()
    }

    private fun findClipIn(project: ProjectModel, clipId: String): ClipModel? {
        for (t in project.tracks) {
            t.clips.firstOrNull { it.id == clipId }?.let { return it }
        }
        return null
    }

    companion object {
        fun formatUs(us: Long): String {
            val totalSec = (us / 1_000_000L).coerceAtLeast(0L)
            val mins = totalSec / 60L
            val secs = totalSec % 60L
            val tenths = ((us % 1_000_000L) / 100_000L).coerceIn(0L, 9L)
            return "%02d:%02d.%d".format(mins, secs, tenths)
        }

        private fun discoverLutPresets(context: Context): List<LutPresetItem> = try {
            context.assets.list("luts").orEmpty()
                .filter { it.endsWith(".cube") }
                .sorted()
                .map { fname ->
                    val id = fname.removeSuffix(".cube")
                    val title = id.substringAfter("_").replace("_", " ")
                        .split(" ")
                        .joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
                    LutPresetItem(id = id, title = title, assetPath = "luts/$fname")
                }
        } catch (_: Throwable) {
            emptyList()
        }

        private fun discoverSfxPresets(context: Context): List<SfxPresetItem> = try {
            context.assets.list("sfx").orEmpty()
                .filter { it.endsWith(".wav") }
                .sorted()
                .map { fname ->
                    val id = fname.removeSuffix(".wav")
                    val title = id.replace("_", " ")
                        .split(" ")
                        .joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
                    SfxPresetItem(id = id, title = title, assetPath = "sfx/$fname")
                }
        } catch (_: Throwable) {
            emptyList()
        }
    }
}
