// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.render.Shaders
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShaderSamplingTest {
    /**
     * The geometry texture has mipmaps, and the color shader reads it inside branches that
     * depend on each pixel's mask weight. There texture() takes its level from undefined
     * derivatives: a mask's sharpening left orange dots along edges, its noise reduction blue
     * ones. Every read must take the level that main() works out where all pixels run.
     */
    @Test
    fun colorShaderReadsTheMipmappedGeometryOnlyAtAnExplicitLevel() {
        assertTrue(Shaders.COLOR.contains("gGeoLod = max(0.0, log2("))
        assertFalse(Regex("""\btexture\(\s*uGeo\b""").containsMatchIn(Shaders.COLOR))
    }
}
