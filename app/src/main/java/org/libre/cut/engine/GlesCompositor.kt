package org.libre.cut.engine

import android.content.Context
import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLUtils
import android.view.Surface
import java.nio.ByteBuffer

/**
 * Full-parity OpenGL ES 3.0+ GPU compositor using ping-pong FBOs and GLSL ES 300 shaders
 * (`assets/shaders/gles/composite.frag` and `transition.frag`).
 * Supports all 9 VFX, 13 transitions, 4 masks, 12 color controls, 3D LUT strip, 7 blend modes,
 * chroma key with spill suppression, HDR->SDR tone mapping, and AI person cutout alpha matte.
 */
class GlesCompositor(private val context: Context) {
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var eglConfig: EGLConfig? = null

    private var compositeProgram: Int = 0
    private var transitionProgram: Int = 0
    private var blitProgram: Int = 0
    private var emptyVao: Int = 0

    private val fboIds = IntArray(2)
    private val fboTexIds = IntArray(2)
    private var fboWidth = 0
    private var fboHeight = 0

    private var srcTexId = 0
    private var outTexId = 0
    private var matteTexId = 0
    private var lutTexId = 0
    private var loadedLutKey: String? = null

    private var surfaceWidth = 0
    private var surfaceHeight = 0

    val isReady: Boolean
        get() = eglContext != EGL14.EGL_NO_CONTEXT && eglSurface != EGL14.EGL_NO_SURFACE && compositeProgram != 0

    fun initForSurface(surface: Surface, width: Int, height: Int): Result<Unit> {
        release()
        if (width <= 0 || height <= 0) {
            return Result.failure(IllegalArgumentException("Surface has zero dimension"))
        }
        return try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (display == EGL14.EGL_NO_DISPLAY) error("EGL_NO_DISPLAY")
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) error("eglInitialize failed")

            val attribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, 0x0040, // EGL_OPENGL_ES3_BIT_KHR
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (!EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, numConfigs, 0) ||
                numConfigs[0] <= 0 || configs[0] == null
            ) {
                error("No EGL window ES3 config")
            }
            eglConfig = configs[0]

            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
            eglContext = EGL14.eglCreateContext(display, eglConfig, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            if (eglContext == EGL14.EGL_NO_CONTEXT) error("eglCreateContext failed")

            eglSurface = EGL14.eglCreateWindowSurface(display, eglConfig, surface, intArrayOf(EGL14.EGL_NONE), 0)
            if (eglSurface == EGL14.EGL_NO_SURFACE) error("eglCreateWindowSurface failed")

            if (!EGL14.eglMakeCurrent(display, eglSurface, eglSurface, eglContext)) {
                error("eglMakeCurrent failed")
            }

            val vertSrc = context.assets.open("shaders/gles/fullscreen.vert").bufferedReader().use { it.readText() }
            val compFrag = context.assets.open("shaders/gles/composite.frag").bufferedReader().use { it.readText() }
            val transFrag = context.assets.open("shaders/gles/transition.frag").bufferedReader().use { it.readText() }

            compositeProgram = linkProgram(vertSrc, compFrag)
            transitionProgram = linkProgram(vertSrc, transFrag)
            blitProgram = linkProgram(vertSrc, SIMPLE_BLIT_FRAG)

            val vao = IntArray(1)
            GLES30.glGenVertexArrays(1, vao, 0)
            emptyVao = vao[0]

            val texs = IntArray(4)
            GLES30.glGenTextures(4, texs, 0)
            srcTexId = texs[0]
            outTexId = texs[1]
            matteTexId = texs[2]
            lutTexId = texs[3]
            texs.forEach { configureTexture(it) }

            surfaceWidth = width
            surfaceHeight = height
            ensureFbos(width, height)
            Result.success(Unit)
        } catch (t: Throwable) {
            release()
            Result.failure(t)
        }
    }

    fun resize(width: Int, height: Int) {
        if (!isReady || width <= 0 || height <= 0) return
        surfaceWidth = width
        surfaceHeight = height
        EGL14.eglMakeCurrent(display, eglSurface, eglSurface, eglContext)
        ensureFbos(width, height)
    }

    /**
     * Composites all layers in `plan` via OpenGL ES 3.0 ping-pong FBO passes and swaps to the Surface.
     */
    fun renderPlan(
        plan: GpuDrawPlan,
        layerBitmaps: Map<String, Bitmap>,
        outgoingBitmaps: Map<String, Bitmap>,
        matteAlphaMaps: Map<String, Pair<Int, Pair<Int, ByteArray>>>,
        lutResolver: (String) -> Pair<Int, ByteArray>?,
    ): Boolean {
        if (!isReady || surfaceWidth <= 0 || surfaceHeight <= 0) return false
        if (!EGL14.eglMakeCurrent(display, eglSurface, eglSurface, eglContext)) return false

        ensureFbos(surfaceWidth, surfaceHeight)
        GLES30.glBindVertexArray(emptyVao)
        GLES30.glViewport(0, 0, surfaceWidth, surfaceHeight)

        // Clear FBO[0] to project studio background color
        var readIdx = 0
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboIds[readIdx])
        val bg = plan.bgRgba
        GLES30.glClearColor(
            bg.getOrElse(0) { 0.04f },
            bg.getOrElse(1) { 0.04f },
            bg.getOrElse(2) { 0.05f },
            bg.getOrElse(3) { 1.0f }
        )
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        for (layer in plan.layers) {
            val bmp = layerBitmaps[layer.clipId] ?: continue
            val writeIdx = 1 - readIdx

            // Upload source bitmap (or run transition pass first if transitioning from outgoing clip)
            uploadBitmap(srcTexId, bmp)
            val outBmp = layer.outgoingClipId?.let { outgoingBitmaps[it] }
            if (layer.transitionId >= 0 && outBmp != null) {
                uploadBitmap(outTexId, outBmp)
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboIds[writeIdx])
                GLES30.glUseProgram(transitionProgram)
                bindTexUnit(0, outTexId, transitionProgram, "uFromTex")
                bindTexUnit(1, srcTexId, transitionProgram, "uToTex")
                GLES30.glUniform1i(GLES30.glGetUniformLocation(transitionProgram, "uTransitionId"), layer.transitionId)
                GLES30.glUniform1f(GLES30.glGetUniformLocation(transitionProgram, "uProgress"), layer.transitionProgress)
                GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
                readIdx = writeIdx
                continue
            }

            // Optional 3D LUT packed 2D strip
            val lutId = layer.lutId
            var hasLut = false
            if (lutId != null && layer.lutParams.getOrElse(0) { 0f } > 0.5f) {
                if (loadedLutKey != lutId) {
                    lutResolver(lutId)?.let { (size, bytes) ->
                        uploadRgbaBytes(lutTexId, size * size, size, bytes)
                        loadedLutKey = lutId
                    }
                }
                hasLut = loadedLutKey == lutId
            }

            // Optional AI Person Cutout matte
            val matteEntry = matteAlphaMaps[layer.clipId]
            var hasMatte = false
            if (matteEntry != null && layer.matteParams.getOrElse(0) { 0f } > 0.5f) {
                val (mw, pair) = matteEntry
                val (mh, alphaBytes) = pair
                uploadAlphaAsRgba(matteTexId, mw, mh, alphaBytes)
                hasMatte = true
            }

            // Run composite fragment pass from fboTex[readIdx] + srcTex -> fbo[writeIdx]
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboIds[writeIdx])
            GLES30.glUseProgram(compositeProgram)
            bindTexUnit(0, srcTexId, compositeProgram, "uSourceTex")
            bindTexUnit(1, fboTexIds[readIdx], compositeProgram, "uBaseTex")
            bindTexUnit(2, lutTexId, compositeProgram, "uLutTex")
            bindTexUnit(3, matteTexId, compositeProgram, "uMatteTex")

            setVec4(compositeProgram, "uCanvasAndSrc", surfaceWidth.toFloat(), surfaceHeight.toFloat(), bmp.width.toFloat(), bmp.height.toFloat())
            setVec4List(compositeProgram, "uTransform0", layer.transform0)
            setVec4List(compositeProgram, "uTransform1", layer.transform1)
            setVec4List(compositeProgram, "uCropRect", layer.cropRect)
            setVec4List(compositeProgram, "uColor0", layer.color0)
            setVec4List(compositeProgram, "uColor1", layer.color1)
            setVec4List(compositeProgram, "uColor2", layer.color2)
            setVec4(
                compositeProgram,
                "uLutParams",
                if (hasLut) 1f else 0f,
                layer.lutParams.getOrElse(1) { 0f },
                layer.lutParams.getOrElse(2) { 0f },
                layer.lutParams.getOrElse(3) { 0f }
            )
            setVec4List(compositeProgram, "uEffectParams", layer.effectParams)
            setVec4List(compositeProgram, "uChroma0", layer.chroma0)
            setVec4List(compositeProgram, "uChroma1", layer.chroma1)
            setVec4List(compositeProgram, "uMask0", layer.mask0)
            setVec4List(compositeProgram, "uMask1", layer.mask1)
            setVec4(
                compositeProgram,
                "uMatteParams",
                layer.matteParams.getOrElse(0) { 0f },
                layer.matteParams.getOrElse(1) { 0.04f },
                if (hasMatte) 1f else 0f,
                layer.matteParams.getOrElse(3) { 0f }
            )

            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
            readIdx = writeIdx
        }

        // Blit final composited FBO texture to the EGL window surface
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, surfaceWidth, surfaceHeight)
        GLES30.glUseProgram(blitProgram)
        bindTexUnit(0, fboTexIds[readIdx], blitProgram, "uTex")
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)

        return EGL14.eglSwapBuffers(display, eglSurface)
    }

    fun release() {
        if (display != EGL14.EGL_NO_DISPLAY) {
            if (eglContext != EGL14.EGL_NO_CONTEXT && eglSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglMakeCurrent(display, eglSurface, eglSurface, eglContext)
                if (fboIds[0] != 0) GLES30.glDeleteFramebuffers(2, fboIds, 0)
                if (fboTexIds[0] != 0) GLES30.glDeleteTextures(2, fboTexIds, 0)
                val texs = intArrayOf(srcTexId, outTexId, matteTexId, lutTexId).filter { it != 0 }.toIntArray()
                if (texs.isNotEmpty()) GLES30.glDeleteTextures(texs.size, texs, 0)
                if (emptyVao != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(emptyVao), 0)
                if (compositeProgram != 0) GLES30.glDeleteProgram(compositeProgram)
                if (transitionProgram != 0) GLES30.glDeleteProgram(transitionProgram)
                if (blitProgram != 0) GLES30.glDeleteProgram(blitProgram)
            }
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, eglSurface)
            if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, eglContext)
            EGL14.eglTerminate(display)
        }
        display = EGL14.EGL_NO_DISPLAY
        eglContext = EGL14.EGL_NO_CONTEXT
        eglSurface = EGL14.EGL_NO_SURFACE
        eglConfig = null
        compositeProgram = 0
        transitionProgram = 0
        blitProgram = 0
        emptyVao = 0
        fboIds[0] = 0
        fboIds[1] = 0
        fboTexIds[0] = 0
        fboTexIds[1] = 0
        srcTexId = 0
        outTexId = 0
        matteTexId = 0
        lutTexId = 0
        fboWidth = 0
        fboHeight = 0
        loadedLutKey = null
    }

    private fun ensureFbos(w: Int, h: Int) {
        if (fboWidth == w && fboHeight == h && fboIds[0] != 0) return
        if (fboIds[0] != 0) GLES30.glDeleteFramebuffers(2, fboIds, 0)
        if (fboTexIds[0] != 0) GLES30.glDeleteTextures(2, fboTexIds, 0)
        GLES30.glGenFramebuffers(2, fboIds, 0)
        GLES30.glGenTextures(2, fboTexIds, 0)
        for (i in 0..1) {
            configureTexture(fboTexIds[i])
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboIds[i])
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, fboTexIds[i], 0)
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        fboWidth = w
        fboHeight = h
    }

    private fun configureTexture(id: Int) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    }

    private fun uploadBitmap(texId: Int, bmp: Bitmap) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
    }

    private fun uploadRgbaBytes(texId: Int, w: Int, h: Int, bytes: ByteArray) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
        val buf = ByteBuffer.allocateDirect(bytes.size).apply {
            put(bytes)
            position(0)
        }
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
    }

    private fun uploadAlphaAsRgba(texId: Int, w: Int, h: Int, alpha: ByteArray) {
        val rgba = ByteArray(w * h * 4)
        val count = minOf(alpha.size, w * h)
        for (i in 0 until count) {
            val v = alpha[i]
            val o = i * 4
            rgba[o] = v
            rgba[o + 1] = v
            rgba[o + 2] = v
            rgba[o + 3] = 0xFF.toByte()
        }
        uploadRgbaBytes(texId, w, h, rgba)
    }

    private fun bindTexUnit(unit: Int, texId: Int, program: Int, uniformName: String) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, uniformName), unit)
    }

    private fun setVec4(program: Int, name: String, x: Float, y: Float, z: Float, w: Float) {
        GLES30.glUniform4f(GLES30.glGetUniformLocation(program, name), x, y, z, w)
    }

    private fun setVec4List(program: Int, name: String, v: List<Float>) {
        setVec4(program, name, v.getOrElse(0) { 0f }, v.getOrElse(1) { 0f }, v.getOrElse(2) { 0f }, v.getOrElse(3) { 0f })
    }

    private fun compileShader(type: Int, src: String): Int {
        val id = GLES30.glCreateShader(type)
        GLES30.glShaderSource(id, src)
        GLES30.glCompileShader(id)
        val status = IntArray(1)
        GLES30.glGetShaderiv(id, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(id)
            GLES30.glDeleteShader(id)
            error("GLES shader compile failed: $log")
        }
        return id
    }

    private fun linkProgram(vertSrc: String, fragSrc: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertSrc)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragSrc)
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        val status = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, status, 0)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        if (status[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(prog)
            GLES30.glDeleteProgram(prog)
            error("GLES program link failed: $log")
        }
        return prog
    }

    companion object {
        private const val SIMPLE_BLIT_FRAG = """#version 300 es
precision highp float;
in vec2 vUv;
out vec4 fragColor;
uniform sampler2D uTex;
void main() {
    fragColor = texture(uTex, vec2(vUv.x, 1.0 - vUv.y));
}
"""
    }
}
