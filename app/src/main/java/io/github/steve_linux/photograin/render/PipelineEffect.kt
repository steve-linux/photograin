// SPDX-License-Identifier: GPL-3.0-or-later
@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package io.github.steve_linux.photograin.render

import android.content.Context
import android.opengl.GLES30
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import io.github.steve_linux.photograin.math.Homography
import io.github.steve_linux.photograin.model.Adjustments
import io.github.steve_linux.photograin.model.CubeLut
import kotlin.math.max

/**
 * A Media3 video effect that develops every frame with Photograin's photo pipeline, so a
 * video gets exactly the look its preview showed. HDR input is tone-mapped to SDR first.
 */
internal class PipelineEffect(private val adjustments: Adjustments, private val lut: CubeLut?) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        if (useHdr) throw VideoFrameProcessingException("HDR frames are not supported; export tone-maps them to SDR")
        return PipelineShaderProgram(adjustments, lut)
    }
}

private class PipelineShaderProgram(
    private val adjustments: Adjustments,
    private val lut: CubeLut?,
) : BaseGlShaderProgram(/* useHighPrecisionColorComponents = */ false, /* texturePoolCapacity = */ 1) {
    private var pipeline: Pipeline? = null
    private var width = 1
    private var height = 1
    private val framebuffer = IntArray(1)

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        width = max(1, inputWidth)
        height = max(1, inputHeight)
        return Size(inputWidth, inputHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            val p = pipeline ?: Pipeline().also { pipeline = it }
            // Media3 has bound the output texture; the pipeline's first passes bind their own.
            GLES30.glGetIntegerv(GLES30.GL_FRAMEBUFFER_BINDING, framebuffer, 0)
            p.renderIntermediate(
                inputTexId, Homography(a = 1.0 / width, e = 1.0 / height), 0f, 0f, width, height, max(width, height),
                glow = ShaderParams.glow(adjustments),
                halation = ShaderParams.halation(adjustments),
            )
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer[0])
            GLES30.glViewport(0, 0, width, height)
            p.renderColor(
                adjustments = adjustments,
                lut = lut,
                clipRect = Pipeline.FULL_CLIP,
                geoUvRect = Pipeline.UNIT_RECT,
                imageMap = Pipeline.UNIT_RECT,
                outputWidth = width,
                outputHeight = height,
                compareSplit = -1f,
                composite = false,
            )
        } catch (e: RuntimeException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        pipeline?.release()
        pipeline = null
    }
}
