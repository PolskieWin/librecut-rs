package org.libre.cut.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.view.Surface
import java.nio.ByteBuffer
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Unified surface lifecycle controller with serialized mutex + epoch guards.
 * Follows the probed GPU fallback chain (`Best GPU -> Alternate GPU -> CPU Fallback`) so if
 * Vulkan or OpenGL ES fails to initialize on an edge-case driver, it falls through automatically
 * without ever crashing or leaving a dangling ANativeWindow.
 */
class VideoRendererHost(private val context: Context) {
    private val lock = ReentrantLock()
    private val glesCompositor = GlesCompositor(context)

    @Volatile
    var activeBackend: GraphicsBackend = GraphicsBackend.CPU_FALLBACK
        private set

    @Volatile
    var activeDeviceSummary: String = "Probing GPU..."
        private set

    private var boundHandle: Long = 0L
    private var boundSurface: Surface? = null
    private var surfaceWidth: Int = 0
    private var surfaceHeight: Int = 0
    private var epoch: Long = 0L

    private val compositeSpv: ByteArray? by lazy { readOptionalAsset("shaders/spirv/composite.comp.spv") }
    private val transitionSpv: ByteArray? by lazy { readOptionalAsset("shaders/spirv/transition.comp.spv") }

    fun attachSurface(
        engineHandle: Long,
        surface: Surface,
        width: Int,
        height: Int,
        selection: GpuSelectionResult,
    ): GraphicsBackend = lock.withLock {
        detachSurfaceLocked()
        epoch++
        boundHandle = engineHandle
        boundSurface = surface
        surfaceWidth = width
        surfaceHeight = height

        if (width <= 0 || height <= 0 || !surface.isValid) {
            activeBackend = GraphicsBackend.CPU_FALLBACK
            activeDeviceSummary = "Waiting for valid surface"
            return activeBackend
        }

        for (candidate in selection.fallbackChain) {
            when (candidate) {
                GraphicsBackend.VULKAN -> {
                    if (engineHandle > 0L && NativeEngine.isNativeLoaded) {
                        val attachRes = NativeEngine.unwrap<String>(
                            NativeEngine.nativeVulkanAttachSurface(
                                engineHandle,
                                surface,
                                width,
                                height,
                                compositeSpv,
                                transitionSpv,
                            )
                        )
                        if (attachRes.isSuccess) {
                            activeBackend = GraphicsBackend.VULKAN
                            activeDeviceSummary = "Vulkan 1.1 · ${attachRes.getOrDefault(selection.vulkan.deviceName)}"
                            return activeBackend
                        }
                    }
                }
                GraphicsBackend.OPENGL_ES -> {
                    val glRes = glesCompositor.initForSurface(surface, width, height)
                    if (glRes.isSuccess) {
                        activeBackend = GraphicsBackend.OPENGL_ES
                        activeDeviceSummary = "OpenGL ES ${selection.gles.majorVersion}.${selection.gles.minorVersion} · ${selection.gles.renderer}"
                        return activeBackend
                    }
                }
                GraphicsBackend.CPU_FALLBACK -> {
                    activeBackend = GraphicsBackend.CPU_FALLBACK
                    activeDeviceSummary = "CPU Deterministic Fallback"
                    return activeBackend
                }
            }
        }

        activeBackend = GraphicsBackend.CPU_FALLBACK
        activeDeviceSummary = "CPU Deterministic Fallback"
        return activeBackend
    }

    fun resizeSurface(width: Int, height: Int) = lock.withLock {
        surfaceWidth = width
        surfaceHeight = height
        if (width <= 0 || height <= 0) return
        when (activeBackend) {
            GraphicsBackend.VULKAN -> {
                if (boundHandle > 0L && NativeEngine.isNativeLoaded) {
                    NativeEngine.nativeVulkanResize(boundHandle, width, height)
                }
            }
            GraphicsBackend.OPENGL_ES -> glesCompositor.resize(width, height)
            GraphicsBackend.CPU_FALLBACK -> Unit
        }
    }

    fun renderFrame(
        engineHandle: Long,
        timeUs: Long,
        plan: GpuDrawPlan,
        layerBitmaps: Map<String, Bitmap>,
        outgoingBitmaps: Map<String, Bitmap>,
        matteAlphaMaps: Map<String, Pair<Int, Pair<Int, ByteArray>>>,
        lutResolver: (String) -> Pair<Int, ByteArray>?,
    ): Boolean = lock.withLock {
        val surface = boundSurface ?: return false
        if (!surface.isValid || surfaceWidth <= 0 || surfaceHeight <= 0) return false

        when (activeBackend) {
            GraphicsBackend.OPENGL_ES -> {
                if (glesCompositor.renderPlan(plan, layerBitmaps, outgoingBitmaps, matteAlphaMaps, lutResolver)) {
                    return true
                }
            }
            GraphicsBackend.VULKAN -> {
                val frame = compositeFrameBytes(engineHandle, timeUs, plan, layerBitmaps, matteAlphaMaps)
                if (frame != null && engineHandle > 0L && NativeEngine.isNativeLoaded) {
                    val (outW, outH, rgba) = frame
                    val res = NativeEngine.unwrap<Boolean>(
                        NativeEngine.nativeVulkanPresentRgba(engineHandle, outW, outH, rgba)
                    )
                    if (res.getOrDefault(false)) return true
                    return blitRgbaToSurfaceCanvas(surface, outW, outH, rgba)
                }
            }
            GraphicsBackend.CPU_FALLBACK -> Unit
        }

        // Resilient CPU fallback directly to Surface Canvas if active GPU frame failed
        val (outW, outH, rgba) = compositeFrameBytes(engineHandle, timeUs, plan, layerBitmaps, matteAlphaMaps)
            ?: return false
        return blitRgbaToSurfaceCanvas(surface, outW, outH, rgba)
    }

    /**
     * Synchronously tears down Vulkan/EGL resources BEFORE returning from Android's `surfaceDestroyed`
     * so `ANativeWindow` is never used after free.
     */
    fun detachSurface() = lock.withLock {
        detachSurfaceLocked()
    }

    private fun detachSurfaceLocked() {
        epoch++
        if (boundHandle > 0L && NativeEngine.isNativeLoaded) {
            NativeEngine.nativeVulkanDestroySurface(boundHandle)
        }
        glesCompositor.release()
        boundSurface = null
        boundHandle = 0L
        surfaceWidth = 0
        surfaceHeight = 0
    }

    private fun compositeFrameBytes(
        engineHandle: Long,
        timeUs: Long,
        plan: GpuDrawPlan,
        layerBitmaps: Map<String, Bitmap>,
        matteAlphaMaps: Map<String, Pair<Int, Pair<Int, ByteArray>>>,
    ): Triple<Int, Int, ByteArray>? {
        if (engineHandle <= 0L || !NativeEngine.isNativeLoaded) return null
        val outW = surfaceWidth.coerceIn(1, 1920)
        val outH = surfaceHeight.coerceIn(1, 1920)
        val primaryLayer = plan.layers.firstOrNull()
        val primaryBmp = primaryLayer?.let { layerBitmaps[it.clipId] }
        val primaryRgba = primaryBmp?.let { bitmapToRgba(it) }
        val matteEntry = primaryLayer?.let { matteAlphaMaps[it.clipId] }
        val matteW = matteEntry?.first ?: 0
        val matteH = matteEntry?.second?.first ?: 0
        val matteBytes = matteEntry?.second?.second

        val baseBytes = NativeEngine.nativeRenderCpuFrame(
            handle = engineHandle,
            timeUs = timeUs,
            outW = outW,
            outH = outH,
            primaryClipId = primaryLayer?.clipId,
            primaryW = primaryBmp?.width ?: 1,
            primaryH = primaryBmp?.height ?: 1,
            primaryRgba = primaryRgba,
            matteW = matteW,
            matteH = matteH,
            matteAlpha = matteBytes,
        ) ?: return null

        // Overlay additional tracks (OverlayVideo / Text / Stickers) when presenting via Vulkan or CPU
        if (plan.layers.size <= 1) return Triple(outW, outH, baseBytes)
        val composed = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        composed.copyPixelsFromBuffer(ByteBuffer.wrap(baseBytes))
        val canvas = Canvas(composed)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
        for (i in 1 until plan.layers.size) {
            val layer = plan.layers[i]
            val bmp = layerBitmaps[layer.clipId] ?: continue
            paint.alpha = (layer.transform1.getOrElse(1) { 1f }.coerceIn(0f, 1f) * 255f).toInt()
            canvas.save()
            val tx = layer.transform0.getOrElse(0) { 0f } * outW
            val ty = layer.transform0.getOrElse(1) { 0f } * outH
            val sx = layer.transform0.getOrElse(2) { 1f }
            val sy = layer.transform0.getOrElse(3) { 1f }
            val rotDeg = Math.toDegrees(layer.transform1.getOrElse(0) { 0f }.toDouble()).toFloat()
            canvas.translate(outW / 2f + tx, outH / 2f + ty)
            canvas.rotate(rotDeg)
            canvas.scale(sx, sy)
            canvas.translate(-outW / 2f, -outH / 2f)
            canvas.drawBitmap(bmp, null, Rect(0, 0, outW, outH), paint)
            canvas.restore()
        }
        val outBuf = ByteBuffer.allocate(composed.byteCount)
        composed.copyPixelsToBuffer(outBuf)
        composed.recycle()
        return Triple(outW, outH, outBuf.array())
    }

    private fun blitRgbaToSurfaceCanvas(surface: Surface, w: Int, h: Int, rgba: ByteArray): Boolean {
        if (!surface.isValid || rgba.size < w * h * 4) return false
        return try {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.copyPixelsFromBuffer(ByteBuffer.wrap(rgba))
            val canvas: Canvas = surface.lockCanvas(null)
            try {
                canvas.drawBitmap(bmp, null, Rect(0, 0, canvas.width, canvas.height), null)
            } finally {
                surface.unlockCanvasAndPost(canvas)
                bmp.recycle()
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun bitmapToRgba(bmp: Bitmap): ByteArray {
        val converted = if (bmp.config == Bitmap.Config.ARGB_8888) bmp else bmp.copy(Bitmap.Config.ARGB_8888, false)
        val buf = ByteBuffer.allocate(converted.byteCount)
        converted.copyPixelsToBuffer(buf)
        if (converted !== bmp) converted.recycle()
        return buf.array()
    }

    private fun readOptionalAsset(path: String): ByteArray? = try {
        context.assets.open(path).use { it.readBytes() }
    } catch (_: Throwable) {
        null
    }
}
