package org.libre.cut.engine

import android.content.Context
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Probes BOTH the device's live OpenGL ES 3.x driver (via an offscreen 1x1 EGL PBuffer context)
 * and Vulkan 1.1+ driver (via Rust `libvulkan.so` dynamic probe), then runs the deterministic
 * Rust GPU driver scoring engine to pick the fastest stable backend for this phone.
 */
object GpuDriverProbe {
    private const val PREFS_NAME = "librecut_gpu_prefs"
    private const val KEY_PREF = "backend_preference"

    @Volatile
    private var cachedResult: GpuSelectionResult? = null

    fun loadPreference(context: Context): BackendPreference {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PREF, null) ?: return BackendPreference.AUTO
        return BackendPreference.entries.firstOrNull { it.name == raw } ?: BackendPreference.AUTO
    }

    fun savePreference(context: Context, pref: BackendPreference) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PREF, pref.name)
            .apply()
        cachedResult = null
    }

    suspend fun probeAndSelect(
        context: Context,
        forceRefresh: Boolean = false,
        overridePreference: BackendPreference? = null,
    ): GpuSelectionResult = withContext(Dispatchers.Default) {
        val pref = overridePreference ?: loadPreference(context)
        if (!forceRefresh && overridePreference == null) {
            cachedResult?.let { return@withContext it }
        }
        val glesInfo = probeOpenGlEsDriver()
        val result = NativeEngine.probeAndSelectGpu(glesInfo, pref)
        if (overridePreference == null) {
            cachedResult = result
        }
        result
    }

    /** Creates an isolated 1x1 EGL PBuffer context to inspect the real OpenGL ES 3.x driver. */
    fun probeOpenGlEsDriver(): GlesProbeInfo {
        var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        var context: EGLContext = EGL14.EGL_NO_CONTEXT
        var surface: EGLSurface = EGL14.EGL_NO_SURFACE
        return try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (display == EGL14.EGL_NO_DISPLAY) {
                return GlesProbeInfo(available = false, error = "EGL_NO_DISPLAY")
            }
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) {
                return GlesProbeInfo(available = false, error = "eglInitialize failed")
            }

            val configAttribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, 0x0040, // EGL_OPENGL_ES3_BIT_KHR
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (!EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, numConfigs, 0) ||
                numConfigs[0] <= 0 || configs[0] == null
            ) {
                return GlesProbeInfo(available = false, error = "No EGL ES3 config found")
            }

            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
            context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            if (context == EGL14.EGL_NO_CONTEXT) {
                return GlesProbeInfo(available = false, error = "eglCreateContext(ES3) failed")
            }

            val pbufAttribs = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
            surface = EGL14.eglCreatePbufferSurface(display, configs[0], pbufAttribs, 0)
            if (surface == EGL14.EGL_NO_SURFACE) {
                return GlesProbeInfo(available = false, error = "eglCreatePbufferSurface failed")
            }

            if (!EGL14.eglMakeCurrent(display, surface, surface, context)) {
                return GlesProbeInfo(available = false, error = "eglMakeCurrent failed")
            }

            val vendor = GLES30.glGetString(GLES30.GL_VENDOR).orEmpty()
            val renderer = GLES30.glGetString(GLES30.GL_RENDERER).orEmpty()
            val versionStr = GLES30.glGetString(GLES30.GL_VERSION).orEmpty()
            val extensions = GLES30.glGetString(GLES30.GL_EXTENSIONS).orEmpty()

            val majorArr = IntArray(1)
            val minorArr = IntArray(1)
            val maxTexArr = IntArray(1)
            GLES30.glGetIntegerv(GLES30.GL_MAJOR_VERSION, majorArr, 0)
            GLES30.glGetIntegerv(GLES30.GL_MINOR_VERSION, minorArr, 0)
            GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, maxTexArr, 0)

            val major = if (majorArr[0] > 0) majorArr[0] else parseMajorVersion(versionStr)
            val minor = if (majorArr[0] > 0) minorArr[0] else parseMinorVersion(versionStr)
            val lower = renderer.lowercase()
            val isSw = lower.contains("swiftshader") ||
                lower.contains("llvmpipe") ||
                lower.contains("software") ||
                lower.contains("android emulator")

            GlesProbeInfo(
                available = major >= 3,
                majorVersion = major,
                minorVersion = minor,
                vendor = vendor,
                renderer = renderer,
                versionString = versionStr,
                maxTextureSize = maxTexArr[0].coerceAtLeast(0),
                hasComputeShaders = major > 3 || (major == 3 && minor >= 1),
                hasExternalOes = extensions.contains("GL_OES_EGL_image_external"),
                isSoftwareRenderer = isSw,
                error = null,
            )
        } catch (t: Throwable) {
            GlesProbeInfo(available = false, error = t.message ?: "GLES probe exception")
        } finally {
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
                if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
                EGL14.eglTerminate(display)
            }
        }
    }

    internal fun parseMajorVersion(versionStr: String): Int {
        val m = Regex("(\\d+)\\.(\\d+)").find(versionStr) ?: return 0
        return m.groupValues[1].toIntOrNull() ?: 0
    }

    internal fun parseMinorVersion(versionStr: String): Int {
        val m = Regex("(\\d+)\\.(\\d+)").find(versionStr) ?: return 0
        return m.groupValues[2].toIntOrNull() ?: 0
    }
}
