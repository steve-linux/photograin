// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.AdjustmentGroup
import io.github.steve_linux.photograin.model.Adjustments
import io.github.steve_linux.photograin.model.CopiedAdjustments
import io.github.steve_linux.photograin.model.ModelPack
import io.github.steve_linux.photograin.model.Params
import io.github.steve_linux.photograin.model.Preset
import io.github.steve_linux.photograin.model.ToolGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AiDenoiseTest {
    @Test
    fun theStrengthIsADetailSliderThatStartsOff() {
        val spec = Params.all.single { it.id == "aiDenoise" }
        assertEquals(ToolGroup.DETAIL, spec.group)
        assertEquals(0f, spec.default)
        assertEquals(0.7f, spec.get(spec.set(Adjustments(), 0.7f)))
    }

    @Test
    fun presetsKeepThePhotosNoiseReduction() {
        val current = Adjustments(aiDenoise = 0.6f, noiseReduction = 0.2f)
        val applied = Preset.BUILT_IN.first { it.adjustments != Adjustments() }.applyTo(current)
        assertEquals(0.6f, applied.aiDenoise)
        assertEquals(0.2f, applied.noiseReduction)
    }

    @Test
    fun theStrengthIsCopiedWithTheDetailGroup() {
        val copied = CopiedAdjustments(Adjustments(aiDenoise = 0.5f), setOf(AdjustmentGroup.DETAIL)).applyTo(Adjustments())
        assertEquals(0.5f, copied.aiDenoise)
        val other = CopiedAdjustments(Adjustments(aiDenoise = 0.5f), setOf(AdjustmentGroup.LIGHT)).applyTo(Adjustments())
        assertEquals(0f, other.aiDenoise)
    }

    @Test
    fun theModelPackIsKnownByItsChecksumAndSize() {
        assertSame(ModelPack.DENOISE, ModelPack.bySha256(ModelPack.DENOISE.sha256))
        assertSame(ModelPack.DENOISE, ModelPack.bySize(ModelPack.DENOISE.bytes))
        assertNotSame(ModelPack.ISNET.id, ModelPack.DENOISE.id)
        assertTrue(ModelPack.DENOISE.files.containsAll(listOf("scunet.ncnn.param", "scunet.ncnn.bin")))
        assertEquals(
            "https://github.com/steve-linux/photograin/releases/download/models-1/photograin-denoise.zip",
            ModelPack.DENOISE.downloadUrl,
        )
    }
}
