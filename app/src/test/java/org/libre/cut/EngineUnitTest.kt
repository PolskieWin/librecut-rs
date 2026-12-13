package org.libre.cut

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libre.cut.engine.*

class EngineUnitTest {

    @Test
    fun exportDimensionsAlignToMacroblockMultipleOf16() {
        val (w916, h916) = HardwareExporter.computeExportDimensions(
            AspectRatio.PORTRAIT_9X16,
            ExportResolution.FHD_1080P,
        )
        assertEquals(0, w916 % 16)
        assertEquals(0, h916 % 16)
        assertTrue(h916 > w916)

        val (w169, h169) = HardwareExporter.computeExportDimensions(
            AspectRatio.LANDSCAPE_16X9,
            ExportResolution.UHD_4K,
        )
        assertEquals(0, w169 % 16)
        assertEquals(0, h169 % 16)
        assertTrue(w169 > h169)
    }

    @Test
    fun jsonSerializationMatchesRustSnakeCaseSchema() {
        val cmd = NativeEngine.cmdSetSpeed("clip_1", 2.5f, SpeedCurvePreset.JUMP_CUT)
        val raw = cmd.toString()
        assertTrue(raw.contains("\"type\":\"set_speed\""))
        assertTrue(raw.contains("\"speed_curve\":\"jump_cut\""))

        val fxCmd = NativeEngine.cmdSetEffects(
            "clip_1",
            listOf(VideoEffect(VideoEffectKind.BLACK_AND_WHITE, 0.8f, 1.0f)),
        )
        assertTrue(fxCmd.toString().contains("\"black_and_white\""))
    }

    @Test
    fun glesVersionParserHandlesRealDriverStrings() {
        assertEquals(3, GpuDriverProbe.parseMajorVersion("OpenGL ES 3.2 V@0615.0"))
        assertEquals(2, GpuDriverProbe.parseMinorVersion("OpenGL ES 3.2 V@0615.0"))
        assertEquals(3, GpuDriverProbe.parseMajorVersion("OpenGL ES 3.0 SwiftShader"))
        assertEquals(0, GpuDriverProbe.parseMinorVersion("OpenGL ES 3.0 SwiftShader"))
    }

    @Test
    fun jvmFallbackSelectRespectsManualCpuOverride() {
        val gles = GlesProbeInfo(available = true, majorVersion = 3, minorVersion = 2, maxTextureSize = 8192)
        val autoRes = NativeEngine.fallbackSelectOnJvm(gles, BackendPreference.AUTO)
        assertEquals(GraphicsBackend.OPENGL_ES, autoRes.selectedBackend)

        val cpuRes = NativeEngine.fallbackSelectOnJvm(gles, BackendPreference.FORCE_CPU)
        assertEquals(GraphicsBackend.CPU_FALLBACK, cpuRes.selectedBackend)
        assertFalse(cpuRes.fallbackChain.contains(GraphicsBackend.VULKAN))
    }

    @Test
    fun clipTimelineDurationAccountsForSpeedAndMinimumFloor() {
        val clip = ClipModel(
            id = "c1",
            mediaKind = ClipMediaKind.VIDEO,
            displayName = "Test",
            timelineStartUs = 500_000L,
            sourceInUs = 0L,
            sourceOutUs = 4_000_000L,
            sourceDurationUs = 4_000_000L,
            speed = 2.0f,
        )
        assertEquals(2_000_000L, clip.timelineDurationUs)
        assertEquals(2_500_000L, clip.timelineEndUs)
    }
}
