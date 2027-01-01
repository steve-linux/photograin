// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

/**
 * An artistic style for the whole photo: one of the filters that need no model (comic, pop art,
 * pixel art, watercolour, oil painting), or one of the AI styles of the styles pack
 * ([ModelPack.STYLES]), which turn the photo into a cartoon (DCT-Net) or a painting (Fast Neural
 * Style). docs/MODELS.md says where each comes from. The style is worked out on a copy of the
 * photo of about [Kind.workLongEdge] pixels, the size its model was trained at (how large its
 * strokes are depends on it), and carried over the photo at any size as [mapping] says.
 */
enum class ArtStyle(
    /** Stored in the edit, so a renamed entry keeps reading old edits. */
    val id: String,
    val kind: Kind,
    /** The weights in the pack, for the AI styles. */
    val model: String? = null,
    /**
     * DCT-Net's model for faces, lined up on their eyes, nose and mouth: used when the faces pack
     * finds them. The styles without one have a single model for the faces and the rest.
     */
    val head: String? = null,
    /** The filter in stylizer.h, for the styles without a model (AiStylizer.nativeFilter). */
    val filter: Int = -1,
    val mapping: Mapping = Mapping.GUIDED,
    /** The default of the style's two sliders, [Adjustments.artStyleA] and [Adjustments.artStyleB]; NaN for none. */
    val defaultA: Float = Float.NaN,
    val defaultB: Float = Float.NaN,
) {
    COMIC("comic", Kind.FILTER, filter = 0, defaultA = 0.6f, defaultB = 0.4f),
    POP_ART("popart", Kind.FILTER, filter = 1, mapping = Mapping.DIRECT, defaultA = 0.6f, defaultB = 0.25f),
    PIXEL_ART("pixel", Kind.FILTER, filter = 2, mapping = Mapping.NEAREST, defaultA = 0.5f, defaultB = 0.5f),
    WATERCOLOR("watercolor", Kind.FILTER, filter = 3, mapping = Mapping.DIRECT, defaultA = 0.5f, defaultB = 0.5f),
    OIL("oil", Kind.FILTER, filter = 4, mapping = Mapping.DIRECT, defaultA = 0.5f, defaultB = 0.5f),
    ANIME("anime", Kind.CARTOON, "dct_anime_bg.bin", "dct_anime_h.bin"),
    CARTOON_3D("3d", Kind.CARTOON, "dct_3d_bg.bin"),
    HAND_DRAWN("handdrawn", Kind.CARTOON, "dct_handdrawn_bg.bin", "dct_handdrawn_h.bin"),
    SKETCH("sketch", Kind.CARTOON, "dct_sketch_bg.bin"),
    ART("artstyle", Kind.CARTOON, "dct_artstyle_bg.bin"),
    CANDY("candy", Kind.PAINTING, "fns_candy.bin"),
    MOSAIC("mosaic", Kind.PAINTING, "fns_mosaic.bin"),
    POINTILLISM("pointillism", Kind.PAINTING, "fns_pointilism.bin"),
    RAIN("rain", Kind.PAINTING, "fns_rain_princess.bin"),
    UDNIE("udnie", Kind.PAINTING, "fns_udnie.bin");

    enum class Kind(
        /** Long edge of the copy of the photo the style is worked out on. */
        val workLongEdge: Int,
        /** Stylizer::Kind in stylizer.h, for the models. */
        val native: Int,
        /** The model description in the pack, shared by every style of the kind. */
        val param: String?,
    ) {
        /** The filters without a model: their strokes, dots and blocks are sized for this. */
        FILTER(1280, -1, null),
        /** DCT-Net was trained on photos of about 720 pixels on the short side. */
        CARTOON(1280, 0, "dct.ncnn.param"),
        /** Fast Neural Style's strokes are a few dozen pixels across at this size. */
        PAINTING(1024, 1, "fns.ncnn.param"),
    }

    /** How the style, worked out on the small copy, is carried over the photo at its size. */
    enum class Mapping {
        /**
         * A guided filter (AiStylizer.maps): the style's colours over the photo's own detail, with
         * the style's sharp edges.
         */
        GUIDED,
        /** The style itself, enlarged smoothly: for textures of its own (dots, paper, paint). */
        DIRECT,
        /** The style itself, enlarged to the nearest pixel: for the blocks of pixel art. */
        NEAREST,
    }

    /** Whether the style needs the styles pack. */
    val needsPack: Boolean get() = kind != Kind.FILTER

    /** Whether the style has the two sliders [defaultA] and [defaultB]. */
    val hasOptions: Boolean get() = !defaultA.isNaN()

    companion object {
        /** The mask DCT-Net blends a stylized head back into the photo with, in the pack. */
        const val HEAD_MASK = "dct_head_mask.jpg"

        /** The style stored as [id] in an edit, or null for none (or one this version does not know). */
        fun byId(id: String): ArtStyle? = if (id.isEmpty()) null else entries.firstOrNull { it.id == id }
    }
}
