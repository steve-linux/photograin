// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.render

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.github.steve_linux.photograin.math.Homography
import io.github.steve_linux.photograin.model.Adjustments
import io.github.steve_linux.photograin.model.CubeLut
import io.github.steve_linux.photograin.model.LiveOrientation
import io.github.steve_linux.photograin.model.PxSize
import java.nio.ByteBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.max
import kotlin.math.min

/** What the live view applies to each frame: the same global adjustments as a photo. */
data class LiveLook(val adjustments: Adjustments = Adjustments(), val lut: CubeLut? = null)

/**
 * Where a live stream comes from: its frame size as delivered, and how to turn it upright.
 * With [sizeIsUpright] the size already accounts for the stream's own transform (a video
 * player reports it so); otherwise it is the buffer size (a camera reports it so).
 */
data class LiveSource(
    val width: Int,
    val height: Int,
    val rotation: Int = 0,
    val mirror: Boolean = false,
    val sizeIsUpright: Boolean = false,
)

/**
 * Shows a stream of frames (camera preview or video) through Photograin's GPU pipeline, live.
 *
 * Frames arrive in a [SurfaceTexture] this renderer owns; each is copied upright into a plain
 * texture, then developed with the [LiveLook] exactly as a photo would be, and fitted into
 * the view. Must be the renderer of a GLES 3 [GLSurfaceView].
 */
internal class LiveRenderer(
    /** Called on the main thread with each new input texture: give it to the camera or player. */
    private val onSurfaceTexture: (SurfaceTexture) -> Unit,
) : GLSurfaceView.Renderer {
    @Volatile var look = LiveLook()
    @Volatile var source: LiveSource? = null
    /** Shows the frames as they come, without the look. */
    @Volatile var showOriginal = false
    /** Receives an RGB histogram of the developed frames now and then, on the main thread. */
    @Volatile var onHistogram: ((RgbHistogram) -> Unit)? = null
    /** Receives the upright frame size whenever it changes, on the main thread. */
    @Volatile var onFrameSize: ((PxSize) -> Unit)? = null
    /** Background around the frame, linear 0..1 RGB. */
    @Volatile var background = floatArrayOf(0f, 0f, 0f)

    var view: GLSurfaceView? = null

    private val mainThread = Handler(Looper.getMainLooper())
    private var surfaceTexture: SurfaceTexture? = null
    private var oesTexture = 0
    private var copyProgram: GlProgram? = null
    private var copyTarget: RenderTarget? = null
    private var pipeline: Pipeline? = null
    private var histogramTarget: RenderTarget? = null
    private var histogramPixels: ByteBuffer? = null
    private var frames = 0
    private var hasFrame = false
    private var surfaceWidth = 1
    private var surfaceHeight = 1
    private var lastSize: PxSize? = null
    private val streamMatrix = FloatArray(16)

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // A new context: everything from an old one is gone.
        releaseGl(deleteObjects = false)
        oesTexture = GlUtil.genTexture()
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexture)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        copyProgram = GlProgram(Shaders.VERTEX, COPY_OES)
        pipeline = Pipeline()
        val texture = SurfaceTexture(oesTexture)
        texture.setOnFrameAvailableListener { view?.requestRender() }
        surfaceTexture = texture
        hasFrame = false
        mainThread.post { onSurfaceTexture(texture) }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceWidth = max(1, width)
        surfaceHeight = max(1, height)
        GLES30.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, surfaceWidth, surfaceHeight)
        val bg = background
        GLES30.glClearColor(bg[0], bg[1], bg[2], 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        val texture = surfaceTexture ?: return
        try {
            texture.updateTexImage()
            hasFrame = true
        } catch (e: RuntimeException) {
            // The producer went away (camera closed, player released): keep the last frame.
            Log.w(TAG, "No frame", e)
        }
        if (!hasFrame) return
        try {
            draw(texture)
        } catch (e: RuntimeException) {
            Log.e(TAG, "Live rendering failed", e)
        }
    }

    private fun draw(texture: SurfaceTexture) {
        val src = source ?: return
        val p = pipeline ?: return
        val copy = copyProgram ?: return
        texture.getTransformMatrix(streamMatrix)
        val size = if (src.sizeIsUpright) {
            LiveOrientation.uprightSize(src.width, src.height, null, src.rotation)
        } else {
            LiveOrientation.uprightSize(src.width, src.height, streamMatrix, src.rotation)
        }
        if (size.width <= 0 || size.height <= 0) return
        if (size != lastSize) {
            lastSize = size
            onFrameSize?.let { publish -> mainThread.post { publish(size) } }
        }

        // 1. The stream, upright, top row first, into a plain texture the pipeline can sample.
        val target = copyTarget?.takeIf { it.matches(size.width, size.height) } ?: run {
            copyTarget?.release()
            RenderTarget(size.width, size.height, mipmap = false, halfFloat = false).also { copyTarget = it }
        }
        target.bind()
        GLES30.glDisable(GLES30.GL_BLEND)
        copy.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexture)
        copy.int("uTex", 0)
        copy.mat4("uSt", streamMatrix)
        copy.mat3("uOutToTex", LiveOrientation.toGlMat3(LiveOrientation.outputToTexture(src.rotation, src.mirror)))
        drawFullQuad(copy)

        // 2. The photo pipeline, as for a picture of this size.
        val w = size.width
        val h = size.height
        val look = look
        val adjustments = if (showOriginal) Adjustments() else look.adjustments
        p.renderIntermediate(
            target.texture, Homography(a = 1.0 / w, e = 1.0 / h), 0f, 0f, w, h, max(w, h),
            glow = ShaderParams.glow(adjustments),
            halation = ShaderParams.halation(adjustments),
        )

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, surfaceWidth, surfaceHeight)
        val fit = fit(size)
        p.renderColor(
            adjustments = adjustments,
            lut = look.lut,
            clipRect = fit,
            geoUvRect = Pipeline.UNIT_RECT,
            imageMap = Pipeline.UNIT_RECT,
            outputWidth = w,
            outputHeight = h,
            compareSplit = -1f,
            composite = true,
            background = background,
        )
        sampleHistogram(p, adjustments, look.lut, size)
    }

    /** The clip-space rectangle (left, top, right, bottom) that fits [size] in the view. */
    private fun fit(size: PxSize): FloatArray {
        val scale = min(surfaceWidth / size.width.toFloat(), surfaceHeight / size.height.toFloat())
        val w = size.width * scale / surfaceWidth
        val h = size.height * scale / surfaceHeight
        return floatArrayOf(-w, h, w, -h)
    }

    private fun sampleHistogram(p: Pipeline, adjustments: Adjustments, lut: CubeLut?, size: PxSize) {
        val publish = onHistogram ?: return
        if (frames++ % HISTOGRAM_EVERY != 0) return
        val target = histogramTarget ?: RenderTarget(SAMPLE_SIZE, SAMPLE_SIZE, mipmap = false, halfFloat = false)
            .also { histogramTarget = it }
        target.bind()
        p.renderColor(
            adjustments = adjustments,
            lut = lut,
            clipRect = Pipeline.FULL_CLIP,
            geoUvRect = Pipeline.UNIT_RECT,
            imageMap = Pipeline.UNIT_RECT,
            outputWidth = size.width,
            outputHeight = size.height,
            compareSplit = -1f,
            composite = false,
            histogramSample = true,
        )
        val pixels = histogramPixels ?: ByteBuffer.allocateDirect(SAMPLE_SIZE * SAMPLE_SIZE * 4).also { histogramPixels = it }
        pixels.clear()
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        GLES30.glReadPixels(0, 0, SAMPLE_SIZE, SAMPLE_SIZE, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels)
        pixels.rewind()
        val histogram = RgbHistogram.fromRgba(pixels)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        mainThread.post { publish(histogram) }
    }

    private fun drawFullQuad(program: GlProgram) {
        program.vec4("uDst", Pipeline.FULL_CLIP)
        program.vec4("uSrc", Pipeline.UNIT_RECT)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, QUAD)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(0)
    }

    /** Frees the GL objects; call on the GL thread (queueEvent) when the view goes away. */
    fun release() = releaseGl(deleteObjects = true)

    private fun releaseGl(deleteObjects: Boolean) {
        if (deleteObjects) {
            copyTarget?.release()
            histogramTarget?.release()
            pipeline?.release()
            copyProgram?.release()
            GlUtil.deleteTexture(oesTexture)
        }
        copyTarget = null
        histogramTarget = null
        pipeline = null
        copyProgram = null
        oesTexture = 0
        surfaceTexture?.setOnFrameAvailableListener(null)
        surfaceTexture?.release()
        surfaceTexture = null
    }

    private companion object {
        const val TAG = "LiveRenderer"
        const val SAMPLE_SIZE = 96
        const val HISTOGRAM_EVERY = 6

        val QUAD: java.nio.FloatBuffer = ByteBuffer.allocateDirect(8 * 4).order(java.nio.ByteOrder.nativeOrder())
            .asFloatBuffer().put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)).also { it.position(0) }

        /** Copies the external (camera or decoder) texture upright; vCoord is the output position. */
        const val COPY_OES = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES uTex;
uniform mat4 uSt;
uniform mat3 uOutToTex;
in vec2 vCoord;
out vec4 oColor;
void main() {
    vec2 t = (uOutToTex * vec3(vCoord, 1.0)).xy;
    vec2 s = (uSt * vec4(t, 0.0, 1.0)).xy;
    oColor = vec4(texture(uTex, s).rgb, 1.0);
}
"""
    }
}
