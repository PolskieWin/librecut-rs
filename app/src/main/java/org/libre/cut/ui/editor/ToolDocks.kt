package org.libre.cut.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.ColorLens
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FaceRetouchingNatural
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Flip
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material.icons.rounded.RotateRight
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Transform
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import org.libre.cut.engine.*

/**
 * CapCut-inspired contextual bottom studio dock built with Material 3 Expressive pills.
 * Every button is wired directly to Rust `CommandEngine` or native Android/AI pipelines.
 */
@Composable
fun ContextualToolDock(
    state: EditorUiState,
    controller: EditorController,
    onPickMainVideo: () -> Unit,
    onPickOverlayMedia: () -> Unit,
    onPickAudioFile: () -> Unit,
    onRequestVoiceover: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val clip = state.selectedClip
    val project = state.snapshot?.project

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Active tool control tray (scrollable)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(178.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (state.activeCategory) {
                    ToolCategory.EDIT -> EditToolPanel(
                        clip = clip,
                        project = project,
                        playheadUs = state.playheadUs,
                        controller = controller,
                        onPickMainVideo = onPickMainVideo,
                        onPickOverlayMedia = onPickOverlayMedia,
                    )
                    ToolCategory.AUDIO -> AudioToolPanel(
                        clip = clip,
                        state = state,
                        controller = controller,
                        onPickAudioFile = onPickAudioFile,
                        onRequestVoiceover = onRequestVoiceover,
                    )
                    ToolCategory.TEXT -> TextAndStickerPanel(clip = clip, controller = controller)
                    ToolCategory.EFFECTS -> EffectsToolPanel(clip = clip, controller = controller)
                    ToolCategory.COLOR -> ColorAndLutPanel(
                        clip = clip,
                        luts = state.lutPresets,
                        controller = controller,
                    )
                    ToolCategory.TRANSITIONS -> TransitionsToolPanel(clip = clip, controller = controller)
                    ToolCategory.CUTOUT -> CutoutMaskBlendPanel(clip = clip, controller = controller)
                    ToolCategory.CANVAS -> CanvasToolPanel(project = project, controller = controller)
                }
            }

            // Expressive bottom category pill dock
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ToolCategory.entries.forEach { cat ->
                    val selected = state.activeCategory == cat
                    Surface(
                        onClick = { controller.selectCategory(cat) },
                        color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                imageVector = categoryIcon(cat),
                                contentDescription = cat.label,
                                tint = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                cat.label,
                                style = MaterialTheme.typography.labelLarge,
                                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun categoryIcon(cat: ToolCategory): ImageVector = when (cat) {
    ToolCategory.EDIT -> Icons.Rounded.ContentCut
    ToolCategory.AUDIO -> Icons.Rounded.MusicNote
    ToolCategory.TEXT -> Icons.Rounded.TextFields
    ToolCategory.EFFECTS -> Icons.Rounded.AutoAwesome
    ToolCategory.COLOR -> Icons.Rounded.ColorLens
    ToolCategory.TRANSITIONS -> Icons.Rounded.Transform
    ToolCategory.CUTOUT -> Icons.Rounded.FaceRetouchingNatural
    ToolCategory.CANVAS -> Icons.Rounded.AspectRatio
}

@Composable
private fun EditToolPanel(
    clip: ClipModel?,
    project: ProjectModel?,
    playheadUs: Long,
    controller: EditorController,
    onPickMainVideo: () -> Unit,
    onPickOverlayMedia: () -> Unit,
) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ActionPill(Icons.Rounded.VideoLibrary, "Add Clip", onClick = onPickMainVideo)
        ActionPill(Icons.Rounded.Layers, "Add Overlay", onClick = onPickOverlayMedia)
        if (clip != null) {
            ActionPill(Icons.Rounded.ContentCut, "Split") {
                controller.applyCommand(NativeEngine.cmdSplitClip(clip.id, playheadUs))
            }
            ActionPill(Icons.Rounded.ContentCopy, "Duplicate") {
                controller.applyCommand(NativeEngine.cmdDuplicateClip(clip.id), autoSelectNewest = true)
            }
            ActionPill(Icons.Rounded.PauseCircle, "Freeze") {
                controller.applyCommand(NativeEngine.cmdFreezeFrame(clip.id, playheadUs), autoSelectNewest = true)
            }
            ActionPill(Icons.Rounded.FastRewind, if (clip.reversed) "Un-Reverse" else "Reverse") {
                controller.toggleReverseSelectedClip()
            }
            ActionPill(Icons.Rounded.Flip, "Flip H") {
                controller.applyCommand(NativeEngine.cmdSetTransform(clip.id, clip.transform.copy(flipH = !clip.transform.flipH)))
            }
            ActionPill(Icons.Rounded.RotateRight, "Rotate 90°") {
                val nextRot = (clip.transform.rotationDeg + 90f) % 360f
                controller.applyCommand(NativeEngine.cmdSetTransform(clip.id, clip.transform.copy(rotationDeg = nextRot)))
            }
            ActionPill(Icons.Rounded.Delete, "Delete", isDanger = true) {
                controller.applyCommand(NativeEngine.cmdDeleteClip(clip.id))
            }
        }
    }

    if (clip != null) {
        // Speed + Speed Curve selector
        CompactSlider(
            label = "Speed (${"%.1f".format(clip.speed)}x)",
            value = clip.speed,
            range = 0.1f..10f,
            onChange = { s -> controller.applyCommand(NativeEngine.cmdSetSpeed(clip.id, s, clip.speedCurve)) },
        )
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SpeedCurvePreset.entries.forEach { preset ->
                FilterChip(
                    selected = clip.speedCurve == preset,
                    onClick = { controller.applyCommand(NativeEngine.cmdSetSpeed(clip.id, clip.speed, preset)) },
                    label = { Text(preset.label, style = MaterialTheme.typography.labelMedium) },
                )
            }
        }
        // Trim + Ripple row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = {
                    controller.applyCommand(
                        NativeEngine.cmdTrimClip(clip.id, clip.sourceInUs + 250_000L, clip.sourceOutUs)
                    )
                },
                shape = RoundedCornerShape(12.dp),
            ) { Text("Trim In +0.25s", style = MaterialTheme.typography.labelMedium) }

            OutlinedButton(
                onClick = {
                    controller.applyCommand(
                        NativeEngine.cmdTrimClip(clip.id, clip.sourceInUs, clip.sourceOutUs - 250_000L)
                    )
                },
                shape = RoundedCornerShape(12.dp),
            ) { Text("Trim Out -0.25s", style = MaterialTheme.typography.labelMedium) }

            if (project != null) {
                FilterChip(
                    selected = project.rippleEnabled,
                    onClick = {
                        controller.applyCommand(NativeEngine.cmdSetProjectMeta(rippleEnabled = !project.rippleEnabled))
                    },
                    label = { Text("Ripple") },
                )
            }
        }
    }
}

@Composable
private fun AudioToolPanel(
    clip: ClipModel?,
    state: EditorUiState,
    controller: EditorController,
    onPickAudioFile: () -> Unit,
    onRequestVoiceover: () -> Unit,
) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ActionPill(Icons.Rounded.MusicNote, "Import Audio", onClick = onPickAudioFile)
        ActionPill(
            icon = if (state.isRecordingVoice) Icons.Rounded.Stop else Icons.Rounded.Mic,
            label = if (state.isRecordingVoice) "Stop Rec" else "Voiceover",
            isDanger = state.isRecordingVoice,
            onClick = onRequestVoiceover,
        )
        ActionPill(Icons.Rounded.GraphicEq, "Auto Beats") { controller.runAutoBeatDetection() }
        if (clip != null && clip.sourceUri != null && clip.mediaKind == ClipMediaKind.VIDEO) {
            ActionPill(Icons.Rounded.ContentCut, "Extract Audio") { controller.extractAudioFromSelectedClip() }
        }
    }

    if (state.isRecordingVoice) {
        LinearProgressIndicator(
            progress = { state.voiceLevel },
            modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
        )
    }

    // 10 CC0 Bundled Sound Effects
    Text("Bundled CC0 SFX", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        state.sfxPresets.forEach { sfx ->
            AssistChip(
                onClick = { controller.addBundledSfx(sfx) },
                label = { Text(sfx.title, style = MaterialTheme.typography.labelMedium) },
            )
        }
    }

    if (clip != null) {
        CompactSlider(
            label = "Volume ${(clip.audio.volume * 100).toInt()}%",
            value = clip.audio.volume,
            range = 0f..2f,
            onChange = { v -> controller.applyCommand(NativeEngine.cmdSetAudio(clip.id, clip.audio.copy(volume = v))) },
        )
        CompactSlider(
            label = "Fade In ${"%.1f".format(clip.audio.fadeInUs / 1_000_000f)}s",
            value = clip.audio.fadeInUs / 1_000_000f,
            range = 0f..3f,
            onChange = { s -> controller.applyCommand(NativeEngine.cmdSetAudio(clip.id, clip.audio.copy(fadeInUs = (s * 1_000_000f).toLong()))) },
        )
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            VoicePreset.entries.forEach { vp ->
                FilterChip(
                    selected = clip.audio.voicePreset == vp,
                    onClick = { controller.applyCommand(NativeEngine.cmdSetAudio(clip.id, clip.audio.copy(voicePreset = vp))) },
                    label = { Text(vp.label) },
                )
            }
        }
        CompactSlider(
            label = "EQ Bass ${"%.0f".format(clip.audio.eqLowDb)}dB",
            value = clip.audio.eqLowDb,
            range = -12f..12f,
            onChange = { db -> controller.applyCommand(NativeEngine.cmdSetAudio(clip.id, clip.audio.copy(eqLowDb = db))) },
        )
    }
}

@Composable
private fun TextAndStickerPanel(clip: ClipModel?, controller: EditorController) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ActionPill(Icons.Rounded.TextFields, "Add Text") { controller.addTextOverlay() }
        ActionPill(Icons.Rounded.ClosedCaption, "Auto-Captions") { controller.runOfflineAutoCaptions() }
    }

    val textSpec = clip?.text
    if (clip != null && textSpec != null) {
        var draft by remember(clip.id, textSpec.content) { mutableStateOf(textSpec.content) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = draft,
                onValueChange = {
                    draft = it
                    controller.applyCommand(NativeEngine.cmdSetText(clip.id, textSpec.copy(content = it)))
                },
                label = { Text("Caption / Text") },
                singleLine = true,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
            )
        }
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            TextTextureRenderer.fontPresets.forEach { fp ->
                FilterChip(
                    selected = textSpec.fontId == fp.id,
                    onClick = { controller.applyCommand(NativeEngine.cmdSetText(clip.id, textSpec.copy(fontId = fp.id))) },
                    label = { Text(fp.label, style = MaterialTheme.typography.labelSmall) },
                )
            }
        }
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            TextAnimationKind.entries.forEach { anim ->
                FilterChip(
                    selected = textSpec.animation == anim,
                    onClick = { controller.applyCommand(NativeEngine.cmdSetText(clip.id, textSpec.copy(animation = anim))) },
                    label = { Text(anim.label, style = MaterialTheme.typography.labelSmall) },
                )
            }
        }
    }

    Text("Stickers & Shapes", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        TextTextureRenderer.stickerPresets.forEach { st ->
            AssistChip(
                onClick = { controller.addSticker(st) },
                label = { Text(st.label, style = MaterialTheme.typography.labelSmall) },
            )
        }
    }
}

@Composable
private fun EffectsToolPanel(clip: ClipModel?, controller: EditorController) {
    if (clip == null) {
        Text("Select a video or photo clip to apply GPU shaders.", style = MaterialTheme.typography.bodySmall)
        return
    }
    val activeFx = clip.effects.firstOrNull()
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FilterChip(
            selected = activeFx == null,
            onClick = { controller.applyCommand(NativeEngine.cmdSetEffects(clip.id, emptyList())) },
            label = { Text("None") },
        )
        VideoEffectKind.entries.forEach { kind ->
            FilterChip(
                selected = activeFx?.kind == kind,
                onClick = {
                    controller.applyCommand(
                        NativeEngine.cmdSetEffects(clip.id, listOf(VideoEffect(kind, intensity = 0.7f, speed = 1.0f)))
                    )
                },
                label = { Text(kind.label) },
            )
        }
    }
    if (activeFx != null) {
        CompactSlider(
            label = "Intensity ${(activeFx.intensity * 100).toInt()}%",
            value = activeFx.intensity,
            range = 0f..1f,
            onChange = { v ->
                controller.applyCommand(NativeEngine.cmdSetEffects(clip.id, listOf(activeFx.copy(intensity = v))))
            },
        )
        CompactSlider(
            label = "Effect Speed ${"%.1f".format(activeFx.speed)}x",
            value = activeFx.speed,
            range = 0.2f..3f,
            onChange = { v ->
                controller.applyCommand(NativeEngine.cmdSetEffects(clip.id, listOf(activeFx.copy(speed = v))))
            },
        )
    }
}

@Composable
private fun ColorAndLutPanel(
    clip: ClipModel?,
    luts: List<LutPresetItem>,
    controller: EditorController,
) {
    if (clip == null) {
        Text("Select a clip to grade colors or apply a 3D .cube LUT.", style = MaterialTheme.typography.bodySmall)
        return
    }
    val c = clip.color
    Text("16 Film 3D LUTs (.cube)", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FilterChip(
            selected = c.lutId == null,
            onClick = { controller.selectLutForSelectedClip(null, c.lutIntensity) },
            label = { Text("Original") },
        )
        luts.forEach { lut ->
            FilterChip(
                selected = c.lutId == lut.id,
                onClick = { controller.selectLutForSelectedClip(lut, c.lutIntensity) },
                label = { Text(lut.title, style = MaterialTheme.typography.labelSmall) },
            )
        }
    }
    if (c.lutId != null) {
        CompactSlider("LUT Strength ${(c.lutIntensity * 100).toInt()}%", c.lutIntensity, 0f..1f) {
            controller.applyCommand(NativeEngine.cmdSetColor(clip.id, c.copy(lutIntensity = it)))
        }
    }
    CompactSlider("Brightness", c.brightness, -1f..1f) { controller.applyCommand(NativeEngine.cmdSetColor(clip.id, c.copy(brightness = it))) }
    CompactSlider("Contrast", c.contrast, -1f..1f) { controller.applyCommand(NativeEngine.cmdSetColor(clip.id, c.copy(contrast = it))) }
    CompactSlider("Saturation", c.saturation, -1f..1f) { controller.applyCommand(NativeEngine.cmdSetColor(clip.id, c.copy(saturation = it))) }
    CompactSlider("Exposure", c.exposure, -2f..2f) { controller.applyCommand(NativeEngine.cmdSetColor(clip.id, c.copy(exposure = it))) }
    CompactSlider("Temperature", c.temperature, -1f..1f) { controller.applyCommand(NativeEngine.cmdSetColor(clip.id, c.copy(temperature = it))) }
    CompactSlider("Vignette", c.vignette, 0f..1f) { controller.applyCommand(NativeEngine.cmdSetColor(clip.id, c.copy(vignette = it))) }
    CompactSlider("Sharpen", c.sharpen, 0f..1f) { controller.applyCommand(NativeEngine.cmdSetColor(clip.id, c.copy(sharpen = it))) }
    CompactSlider("Grain", c.grain, 0f..1f) { controller.applyCommand(NativeEngine.cmdSetColor(clip.id, c.copy(grain = it))) }
    OutlinedButton(
        onClick = { controller.applyCommand(NativeEngine.cmdSetColor(clip.id, ColorAdjust())) },
        shape = RoundedCornerShape(12.dp),
    ) { Text("Reset Grade") }
}

@Composable
private fun TransitionsToolPanel(clip: ClipModel?, controller: EditorController) {
    if (clip == null) {
        Text("Select the second adjacent clip to add an incoming GPU transition.", style = MaterialTheme.typography.bodySmall)
        return
    }
    val tr = clip.transitionIn
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FilterChip(
            selected = tr == null,
            onClick = { controller.applyCommand(NativeEngine.cmdSetTransitionIn(clip.id, null)) },
            label = { Text("None") },
        )
        TransitionKind.entries.forEach { kind ->
            FilterChip(
                selected = tr?.kind == kind,
                onClick = {
                    controller.applyCommand(
                        NativeEngine.cmdSetTransitionIn(clip.id, TransitionSpec(kind, tr?.durationUs ?: 500_000L))
                    )
                },
                label = { Text(kind.label) },
            )
        }
    }
    if (tr != null) {
        CompactSlider(
            label = "Transition Duration ${"%.2f".format(tr.durationUs / 1_000_000f)}s",
            value = tr.durationUs / 1_000_000f,
            range = 0.1f..2.0f,
            onChange = { sec ->
                controller.applyCommand(
                    NativeEngine.cmdSetTransitionIn(clip.id, tr.copy(durationUs = (sec * 1_000_000f).toLong()))
                )
            },
        )
    }
}

@Composable
private fun CutoutMaskBlendPanel(clip: ClipModel?, controller: EditorController) {
    if (clip == null) {
        Text("Select a clip to use Offline AI Person Cutout, Chroma Key, Masks, or Blend Modes.", style = MaterialTheme.typography.bodySmall)
        return
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Offline AI Person Cutout (ONNX)", style = MaterialTheme.typography.labelLarge)
        Switch(
            checked = clip.aiCutoutEnabled,
            onCheckedChange = { controller.toggleAiPersonCutout(it, clip.aiCutoutFeather) },
        )
    }

    val ck = clip.chromaKey ?: ChromaKeySpec()
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Chroma Key (Green Screen)", style = MaterialTheme.typography.labelLarge)
        Switch(
            checked = ck.enabled,
            onCheckedChange = { en ->
                controller.applyCommand(
                    NativeEngine.cmdSetCompositing(clip.id, clip.blendMode, ck.copy(enabled = en), clip.mask, clip.aiCutoutEnabled, clip.aiCutoutFeather)
                )
            },
        )
    }
    if (ck.enabled) {
        CompactSlider("Key Similarity", ck.similarity, 0.05f..0.75f) { sim ->
            controller.applyCommand(
                NativeEngine.cmdSetCompositing(clip.id, clip.blendMode, ck.copy(similarity = sim), clip.mask, clip.aiCutoutEnabled, clip.aiCutoutFeather)
            )
        }
    }

    Text("Mask", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val mask = clip.mask ?: MaskSpec()
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        MaskKind.entries.forEach { mk ->
            FilterChip(
                selected = mask.kind == mk,
                onClick = {
                    controller.applyCommand(
                        NativeEngine.cmdSetCompositing(clip.id, clip.blendMode, clip.chromaKey, mask.copy(kind = mk), clip.aiCutoutEnabled, clip.aiCutoutFeather)
                    )
                },
                label = { Text(mk.label) },
            )
        }
    }

    Text("Blend Mode", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        BlendMode.entries.forEach { bm ->
            FilterChip(
                selected = clip.blendMode == bm,
                onClick = {
                    controller.applyCommand(
                        NativeEngine.cmdSetCompositing(clip.id, bm, clip.chromaKey, clip.mask, clip.aiCutoutEnabled, clip.aiCutoutFeather)
                    )
                },
                label = { Text(bm.label) },
            )
        }
    }
}

@Composable
private fun CanvasToolPanel(project: ProjectModel?, controller: EditorController) {
    if (project == null) return
    Text("Aspect Ratio", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        AspectRatio.entries.forEach { ar ->
            FilterChip(
                selected = project.aspectRatio == ar,
                onClick = { controller.applyCommand(NativeEngine.cmdSetProjectMeta(aspectRatio = ar)) },
                label = { Text(ar.label) },
            )
        }
    }
    Text("Timeline FPS", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(24, 30, 60).forEach { fps ->
            FilterChip(
                selected = project.fps == fps,
                onClick = { controller.applyCommand(NativeEngine.cmdSetProjectMeta(fps = fps)) },
                label = { Text("${fps}fps") },
            )
        }
    }
    Text("Canvas Background", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val swatches = listOf(0xFF0A0A0DL, 0xFF000000L, 0xFF181B28L, 0xFF2B1914L, 0xFF0F2622L, 0xFFFFFFFFL)
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        swatches.forEach { argb ->
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(Color(argb.toInt()))
                    .clickable {
                        controller.applyCommand(NativeEngine.cmdSetProjectMeta(backgroundColorArgb = argb))
                    },
            )
        }
    }
}

@Composable
private fun ActionPill(
    icon: ImageVector,
    label: String,
    isDanger: Boolean = false,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (isDanger) MaterialTheme.colorScheme.error.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = if (isDanger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        ),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(5.dp))
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun CompactSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            modifier = Modifier.height(28.dp),
        )
    }
}
