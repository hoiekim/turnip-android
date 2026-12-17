package com.hoiekim.turnip.clipeditor

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.hardware.HardwareBuffer
import android.media.Image
import android.media.ImageReader
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * What the editor's frames are drawn at (`PreviewFrames.composition`): each frame turned upright at its displayed
 * size, within [PreviewFrames.maximumDimension], and whether an HDR track's frames are tone mapped to standard range.
 *
 * iOS's `AVVideoComposition` with its one instruction (`PreviewCompositionInstruction`); here the player's decoder
 * already hands the frames over upright (the track's rotation is in the surface's transform), so the composition is
 * the size to draw them at.
 */
data class PreviewComposition(
    /** The composed frame's size in pixels: the displayed frame's, scaled down to the cap, rounded. */
    val renderSize: CGSize,
    /** Whether the frames are tone mapped from HDR (`PreviewCompositor.shader`). */
    val toneMapsHDR: Boolean,
)

/**
 * A composed frame ready to draw (iOS's `PreviewCompositorFrame`, with the presentation time `PreviewFrames.latest`
 * keeps beside it): the upright picture at the composition's size, its presentation time on the item's clock, the
 * `System.nanoTime()` it is due on screen at, and whether it was tone mapped from HDR.
 *
 * The bitmap wraps one of the compositor's buffers: [close] hands it back for a later frame, so a frame is closed only
 * once nothing can still be drawing it (`PreviewFrames` holds the two before the one on screen).
 */
class PreviewCompositorFrame internal constructor(
    val bitmap: Bitmap,
    val time: TimeInterval,
    val releaseNanos: Long,
    val isToneMapped: Boolean,
    /** The compositor's buffer behind [bitmap]; `null` for a still `PreviewFrames.showStill` holds. */
    private val image: Image?,
) {
    fun close() {
        image?.close()
    }
}

/**
 * Draws the editor's frames ahead of the display, off the main thread: each decoded frame turned upright at the
 * preview's size, a standard-range frame in its own colour as it was, and an HDR frame tone mapped to standard range
 * at the frame's own transfer, then encoded for a standard-range display the way an SDR camera take is.
 *
 * The player decodes into [surface], an OpenGL external texture; each frame is drawn into a buffer of an
 * [ImageReader] on the compositor's own thread, stamped with the moment the player meant it to reach the screen, and
 * handed to `onFrame` on the main thread as a hardware [Bitmap] the editor's views draw with their framing for that
 * frame (`EditorPlayerView`) — the frame and its pan, zoom and turn in one Compose frame, as iOS draws them in one
 * Core Animation transaction.
 *
 * Tone mapping is Media3's own, as its effects pipeline does it (`fragment_shader_transformation_external_yuv_es3`):
 * the frame's YUV read as it was decoded (`GL_EXT_YUV_target`), through the HLG or PQ EOTF, Media3's OOTF from BT.2020
 * to BT.709, and a gamma of 2.2. A device whose GPU can't read the decoded YUV (no `GL_EXT_YUV_target`, or no OpenGL
 * ES 3) draws an HDR frame the way its own sampler converts it, untouched, as [shader] decides.
 *
 * Create it on the main thread; [release] lets go of the thread and the buffers.
 */
class PreviewCompositor(
    /** The frames' colour, read as each frame is drawn (`EditorPlayer.videoColorInfo`). */
    private val colorInfo: () -> ColorInfo?,
    /** The presentation time of the frame released at a `System.nanoTime()`, on the main thread. */
    private val presentationTime: (releaseNanos: Long) -> TimeInterval,
    /** Each composed frame, on the main thread. The receiver closes it. */
    private val onFrame: (PreviewCompositorFrame) -> Unit,
) {
    /** How a frame is drawn. */
    enum class Shader {
        /** The decoded frame as the GPU samples it: a standard-range frame comes through as it was. */
        STANDARD,

        /** The decoded YUV through Media3's HDR-to-SDR tone mapping. */
        TONE_MAPPING,
    }

    /** Where the player decodes its frames to (`EditorPlayer.setVideoSurface`). */
    val surface: Surface

    private val thread = HandlerThread("PreviewCompositor").apply { start() }
    private val gl = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    private val texture = SurfaceTexture(false)

    // The compositor thread's own.
    private var egl: Egl? = null
    private var textureId = 0
    private val programs = mutableMapOf<Shader, Program>()
    private var output: Output? = null
    private var renderSize: CGSize? = null
    private var hasFrame = false
    private var isReleased = false
    private val textureMatrix = FloatArray(16)

    init {
        surface = Surface(texture)
        gl.post(::setUp)
        texture.setOnFrameAvailableListener({ draw(latch = true) }, gl)
    }

    /** Draws the frames at `size` (`PreviewComposition.renderSize`) from now on, the one in hand again included. */
    fun setRenderSize(size: CGSize) {
        gl.post {
            if (size == renderSize || isReleased) return@post
            renderSize = size
            if (hasFrame) draw(latch = false)
        }
    }

    /** Lets go of the surface, the thread and the buffers. The player must no longer be drawing into [surface]. */
    fun release() {
        gl.post {
            isReleased = true
            output?.let { closeOutput(it) }
            output = null
            programs.values.forEach { GLES20.glDeleteProgram(it.id) }
            programs.clear()
            if (textureId != 0) {
                runCatching { texture.detachFromGLContext() }
                GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
            }
            texture.release()
            surface.release()
            egl?.release()
            egl = null
            thread.quitSafely()
        }
    }

    /**
     * Makes the context and attaches the decoder's texture to it. A device without a usable EGL context logs it and
     * shows no frames rather than taking the app down.
     */
    private fun setUp() {
        try {
            val egl = Egl()
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            // An external texture samples linearly and clamps to its edge by default (OES_EGL_image_external).
            texture.attachToGLContext(ids[0])
            textureId = ids[0]
            this.egl = egl
        } catch (e: RuntimeException) {
            Log.e("PreviewCompositor", "Couldn't set up the preview's OpenGL context", e)
        }
    }

    /**
     * Takes the next decoded frame if `latch` (else draws the one in hand again) and draws it into the output's next
     * buffer, stamped with its release time.
     */
    private fun draw(latch: Boolean) {
        val egl = egl ?: return
        if (isReleased) return
        if (latch) {
            egl.makeCurrent(egl.pbuffer)
            texture.updateTexImage()
            hasFrame = true
        }
        val size = renderSize ?: return
        val width = size.width.roundToInt()
        val height = size.height.roundToInt()
        if (width <= 0 || height <= 0) return
        val output = output?.takeIf { it.width == width && it.height == height }
            ?: makeOutput(egl, width, height).also { made ->
                output?.let { closeOutput(it) }
                output = made
            }
        egl.makeCurrent(output.surface)
        val color = colorInfo()
        val shader = shader(color?.colorTransfer ?: C.COLOR_TRANSFER_SDR, egl.canSampleYuv)
        val program = programs.getOrPut(shader) { Program.make(shader) }
        texture.getTransformMatrix(textureMatrix)
        GLES20.glViewport(0, 0, width, height)
        program.draw(textureId, textureMatrix, color)
        output.toneMapped[texture.timestamp] = shader == Shader.TONE_MAPPING
        EGLExt.eglPresentationTimeANDROID(egl.display, output.surface, texture.timestamp)
        EGL14.eglSwapBuffers(egl.display, output.surface)
    }

    /** An image reader at the render size, its buffers drawable by the GPU and readable as a hardware bitmap. */
    private fun makeOutput(egl: Egl, width: Int, height: Int): Output {
        val reader = ImageReader.newInstance(
            width,
            height,
            PixelFormat.RGBA_8888,
            MAXIMUM_IMAGES,
            HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
        )
        val attributes = intArrayOf(EGL14.EGL_NONE)
        val surface = EGL14.eglCreateWindowSurface(egl.display, egl.config, reader.surface, attributes, 0)
        val output = Output(reader, surface, width, height)
        reader.setOnImageAvailableListener({ deliver(output) }, main)
        return output
    }

    /** On the main thread: hands the next drawn buffer on as a frame. */
    private fun deliver(output: Output) {
        if (output.isClosed) return
        val image = runCatching { output.reader.acquireNextImage() }.getOrNull() ?: return
        val buffer = image.hardwareBuffer
        val bitmap = buffer?.let { Bitmap.wrapHardwareBuffer(it, ColorSpace.get(ColorSpace.Named.SRGB)) }
        buffer?.close()
        if (bitmap == null) {
            image.close()
            return
        }
        val isToneMapped = output.toneMapped.remove(image.timestamp) ?: false
        onFrame(
            PreviewCompositorFrame(
                bitmap = bitmap,
                time = presentationTime(image.timestamp),
                releaseNanos = image.timestamp,
                isToneMapped = isToneMapped,
                image = image,
            ),
        )
    }

    private fun closeOutput(output: Output) {
        egl?.let { egl ->
            egl.makeCurrent(egl.pbuffer)
            EGL14.eglDestroySurface(egl.display, output.surface)
        }
        // On the main thread, after any delivery already queued there: the frames it handed on are closed with it.
        main.post {
            output.isClosed = true
            output.reader.close()
        }
    }

    /** An image reader the frames are drawn into, with its EGL surface and which of its frames were tone mapped. */
    private class Output(val reader: ImageReader, val surface: EGLSurface, val width: Int, val height: Int) {
        @Volatile var isClosed = false
        val toneMapped: MutableMap<Long, Boolean> = ConcurrentHashMap()
    }

    /** The compositor thread's EGL display, config and context, with a 1×1 pbuffer to make it current on. */
    private class Egl {
        val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val config: EGLConfig
        val context: EGLContext
        val version: Int
        val pbuffer: EGLSurface

        /** Whether the GPU reads a decoded frame's YUV as it is (`GL_EXT_YUV_target`, OpenGL ES 3). */
        val canSampleYuv: Boolean

        init {
            val versions = IntArray(2)
            check(EGL14.eglInitialize(display, versions, 0, versions, 1)) { "eglInitialize failed" }
            val attributes = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            check(EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0) {
                "No RGBA 8888 EGL config"
            }
            config = checkNotNull(configs[0])
            var made: EGLContext = EGL14.EGL_NO_CONTEXT
            var madeVersion = 0
            for (candidate in intArrayOf(3, 2)) {
                val context = EGL14.eglCreateContext(
                    display,
                    config,
                    EGL14.EGL_NO_CONTEXT,
                    intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, candidate, EGL14.EGL_NONE),
                    0,
                )
                if (context != null && context != EGL14.EGL_NO_CONTEXT) {
                    made = context
                    madeVersion = candidate
                    break
                }
            }
            check(made != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed" }
            context = made
            version = madeVersion
            pbuffer = EGL14.eglCreatePbufferSurface(
                display,
                config,
                intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE),
                0,
            )
            makeCurrent(pbuffer)
            val extensions = GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty()
            canSampleYuv = version >= 3 && extensions.split(' ').contains("GL_EXT_YUV_target")
        }

        fun makeCurrent(surface: EGLSurface) {
            EGL14.eglMakeCurrent(display, surface, surface, context)
        }

        fun release() {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, pbuffer)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglReleaseThread()
            EGL14.eglTerminate(display)
        }
    }

    /** A linked shader program over the full-frame quad, and its uniforms. */
    private class Program(val id: Int, val shader: Shader) {
        private val position = GLES20.glGetAttribLocation(id, "aPosition")
        private val textureMatrix = GLES20.glGetUniformLocation(id, "uTexMatrix")
        private val sampler = GLES20.glGetUniformLocation(id, "uTexSampler")
        private val yuvToRgb = GLES20.glGetUniformLocation(id, "uYuvToRgb")
        private val yuvOffset = GLES20.glGetUniformLocation(id, "uYuvOffset")
        private val inputTransfer = GLES20.glGetUniformLocation(id, "uInputColorTransfer")

        fun draw(texture: Int, matrix: FloatArray, color: ColorInfo?) {
            GLES20.glUseProgram(id)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
            GLES20.glUniform1i(sampler, 0)
            GLES20.glUniformMatrix4fv(textureMatrix, 1, false, matrix, 0)
            if (shader == Shader.TONE_MAPPING) {
                val isFullRange = color?.colorRange == C.COLOR_RANGE_FULL
                GLES20.glUniformMatrix3fv(
                    yuvToRgb,
                    1,
                    false,
                    if (isFullRange) BT2020_FULL_RANGE_YUV_TO_RGB else BT2020_LIMITED_RANGE_YUV_TO_RGB,
                    0,
                )
                if (isFullRange) {
                    GLES20.glUniform3f(yuvOffset, 0f, 0.5f, 0.5f)
                } else {
                    GLES20.glUniform3f(yuvOffset, 0.0625f, 0.5f, 0.5f)
                }
                GLES20.glUniform1i(inputTransfer, color?.colorTransfer ?: C.COLOR_TRANSFER_HLG)
            }
            GLES20.glEnableVertexAttribArray(position)
            GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, QUAD)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(position)
        }

        companion object {
            fun make(shader: Shader): Program {
                val (vertex, fragment) = when (shader) {
                    Shader.STANDARD -> VERTEX_ES2 to STANDARD_ES2
                    Shader.TONE_MAPPING -> VERTEX_ES3 to TONE_MAPPING_ES3
                }
                val id = GLES20.glCreateProgram()
                GLES20.glAttachShader(id, compile(GLES20.GL_VERTEX_SHADER, vertex))
                GLES20.glAttachShader(id, compile(GLES20.GL_FRAGMENT_SHADER, fragment))
                GLES20.glLinkProgram(id)
                val status = IntArray(1)
                GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, status, 0)
                check(status[0] == GLES20.GL_TRUE) { "Link failed: ${GLES20.glGetProgramInfoLog(id)}" }
                return Program(id, shader)
            }

            private fun compile(type: Int, source: String): Int {
                val id = GLES20.glCreateShader(type)
                GLES20.glShaderSource(id, source)
                GLES20.glCompileShader(id)
                val status = IntArray(1)
                GLES20.glGetShaderiv(id, GLES20.GL_COMPILE_STATUS, status, 0)
                check(status[0] == GLES20.GL_TRUE) { "Compile failed: ${GLES20.glGetShaderInfoLog(id)}" }
                return id
            }
        }
    }

    companion object {
        /**
         * Buffers the output keeps: the frame on screen and the two before it (`PreviewFrames`), a few drawn ahead of
         * the display, and one being drawn.
         */
        private const val MAXIMUM_IMAGES = 8

        /**
         * How a frame of `colorTransfer` (Media3's `C.ColorTransfer`) is drawn: an HLG or PQ frame tone mapped where
         * the GPU can read its YUV (`canSampleYuv`), anything else as the GPU samples it — a standard-range frame as
         * it was, the way iOS's compositor keeps a standard-range frame's own colour.
         */
        fun shader(colorTransfer: Int, canSampleYuv: Boolean): Shader {
            val isHDR = colorTransfer == C.COLOR_TRANSFER_HLG || colorTransfer == C.COLOR_TRANSFER_ST2084
            return if (isHDR && canSampleYuv) Shader.TONE_MAPPING else Shader.STANDARD
        }

        /** Media3's BT.2020 YUV to RGB matrices, column major (`DefaultShaderProgram`). */
        private val BT2020_LIMITED_RANGE_YUV_TO_RGB =
            floatArrayOf(1.1689f, 1.1689f, 1.1689f, 0.0f, -0.1881f, 2.1502f, 1.6853f, -0.6530f, 0.0f)
        private val BT2020_FULL_RANGE_YUV_TO_RGB =
            floatArrayOf(1.0f, 1.0f, 1.0f, 0.0f, -0.1646f, 1.8814f, 1.4746f, -0.5714f, 0.0f)

        /** The full-frame quad as a triangle strip. */
        private val QUAD: FloatBuffer = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            .apply {
                put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
                position(0)
            }

        private val VERTEX_ES2 = """
            attribute vec4 aPosition;
            uniform mat4 uTexMatrix;
            varying vec2 vTexCoord;
            void main() {
              gl_Position = aPosition;
              vTexCoord = (uTexMatrix * vec4(aPosition.xy * 0.5 + 0.5, 0.0, 1.0)).xy;
            }
        """.trimIndent()

        private val VERTEX_ES3 = """
            #version 300 es
            in vec4 aPosition;
            uniform mat4 uTexMatrix;
            out vec2 vTexCoord;
            void main() {
              gl_Position = aPosition;
              vTexCoord = (uTexMatrix * vec4(aPosition.xy * 0.5 + 0.5, 0.0, 1.0)).xy;
            }
        """.trimIndent()

        private val STANDARD_ES2 = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES uTexSampler;
            varying vec2 vTexCoord;
            void main() {
              gl_FragColor = vec4(texture2D(uTexSampler, vTexCoord).rgb, 1.0);
            }
        """.trimIndent()

        /** Media3's `fragment_shader_transformation_external_yuv_es3`, for tone mapping to a gamma 2.2 output. */
        private val TONE_MAPPING_ES3 = """
            #version 300 es
            #extension GL_OES_EGL_image_external : require
            #extension GL_EXT_YUV_target : require
            precision mediump float;
            uniform __samplerExternal2DY2YEXT uTexSampler;
            uniform mat3 uYuvToRgb;
            uniform vec3 uYuvOffset;
            uniform int uInputColorTransfer;
            in vec2 vTexCoord;
            out vec4 outColor;
            const int COLOR_TRANSFER_ST2084 = 6;
            const int COLOR_TRANSFER_HLG = 7;
            const mat3 RGB_BT2020_TO_XYZ =
                mat3(0.63695805, 0.26270021, 0.00000000, 0.14461690, 0.67799807,
                     0.02807269, 0.16888098, 0.05930172, 1.06098506);
            const mat3 XYZ_TO_RGB_BT709 =
                mat3(3.24096994, -0.96924364, 0.05563008, -1.53738318, 1.87596750,
                     -0.20397696, -0.49861076, 0.04155506, 1.05697151);

            highp float hlgEotfSingleChannel(highp float hlgChannel) {
              const highp float a = 0.17883277;
              const highp float b = 0.28466892;
              const highp float c = 0.55991073;
              return hlgChannel <= 0.5 ? hlgChannel * hlgChannel / 3.0
                                       : (b + exp((hlgChannel - c) / a)) / 12.0;
            }

            highp vec3 hlgEotf(highp vec3 hlgColor) {
              return vec3(hlgEotfSingleChannel(hlgColor.r), hlgEotfSingleChannel(hlgColor.g),
                          hlgEotfSingleChannel(hlgColor.b));
            }

            highp vec3 pqEotf(highp vec3 pqColor) {
              const highp float m1 = (2610.0 / 16384.0);
              const highp float m2 = (2523.0 / 4096.0) * 128.0;
              const highp float c1 = (3424.0 / 4096.0);
              const highp float c2 = (2413.0 / 4096.0) * 32.0;
              const highp float c3 = (2392.0 / 4096.0) * 32.0;
              highp vec3 temp = pow(clamp(pqColor, 0.0, 1.0), 1.0 / vec3(m2));
              temp = max(temp - c1, 0.0) / (c2 - c3 * temp);
              return pow(temp, 1.0 / vec3(m1));
            }

            highp vec3 applyHlgBt2020ToBt709Ootf(highp vec3 linearRgbBt2020) {
              const float hlgGamma = 1.0735674018211279;
              vec3 linearXyz = RGB_BT2020_TO_XYZ * linearRgbBt2020;
              linearXyz = linearXyz * pow(linearXyz[1], hlgGamma - 1.0);
              return clamp(XYZ_TO_RGB_BT709 * linearXyz, 0.0, 1.0);
            }

            highp vec3 applyPqBt2020ToBt709Ootf(highp vec3 linearRgbBt2020) {
              const float pqMaxLuminance = 10000.0;
              const float sdrMaxLuminance = 500.0;
              const float maxInputLuminance = 1000.0;
              const float maxOutputLuminance = sdrMaxLuminance;
              linearRgbBt2020 = linearRgbBt2020 * pqMaxLuminance;
              float nits = clamp(linearRgbBt2020.y, 0.0, maxInputLuminance);
              float x1 = maxOutputLuminance * 0.75;
              float y1 = x1;
              float x2 = x1 + (maxInputLuminance - x1) / 2.0;
              float y2 = y1 + (maxOutputLuminance - y1) * 0.75;
              float h12 = x2 - x1;
              float h23 = maxInputLuminance - x2;
              float m1 = (y2 - y1) / h12;
              float m3 = (maxOutputLuminance - y2) / h23;
              float m2 = (m1 + m3) / 2.0;
              if (nits < x1) {
                nits = nits * (y1 / x1);
              } else if (nits < x2) {
                float t = (nits - x1) / h12;
                nits = (y1 * (1.0 + 2.0 * t) + h12 * m1 * t) * (1.0 - t) * (1.0 - t) +
                       (y2 * (3.0 - 2.0 * t) + h12 * m2 * (t - 1.0)) * t * t;
              } else {
                float t = (nits - x2) / h23;
                nits = (y2 * (1.0 + 2.0 * t) + h23 * m2 * t) * (1.0 - t) * (1.0 - t) +
                       (maxOutputLuminance * (3.0 - 2.0 * t) + h23 * m3 * (t - 1.0)) * t * t;
              }
              linearRgbBt2020 = linearRgbBt2020 * (nits / linearRgbBt2020.y);
              linearRgbBt2020 = linearRgbBt2020 / sdrMaxLuminance;
              return XYZ_TO_RGB_BT709 * RGB_BT2020_TO_XYZ * linearRgbBt2020;
            }

            void main() {
              vec3 yuv = texture(uTexSampler, vTexCoord).xyz;
              vec3 rgb = clamp(uYuvToRgb * (yuv - uYuvOffset), 0.0, 1.0);
              vec3 linear = uInputColorTransfer == COLOR_TRANSFER_ST2084
                  ? applyPqBt2020ToBt709Ootf(pqEotf(rgb))
                  : applyHlgBt2020ToBt709Ootf(hlgEotf(rgb));
              outColor = vec4(pow(clamp(linear, 0.0, 1.0), vec3(1.0 / 2.2)), 1.0);
            }
        """.trimIndent()
    }
}
