// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

/**
 * A larger AI model that does not ship with the app: the user downloads its file from the
 * project's releases with the browser and imports it from Settings, so the app needs no
 * internet access. The file is a zip of [files], recognized by its [sha256] alone; docs/MODELS.md
 * says how each pack is made.
 */
data class ModelPack(
    val id: String,
    /** The name of the file in the releases. */
    val fileName: String,
    /** SHA-256 of the whole file, lowercase hex. */
    val sha256: String,
    /** The size of the file, in bytes. */
    val bytes: Long,
    /** What the zip holds, by name. */
    val files: List<String>,
) {
    /** The direct link to the file in the releases, for the browser to download. */
    val downloadUrl: String get() = "$DOWNLOAD_URL/$fileName"

    companion object {
        /** Where the packs are published. */
        const val RELEASES_URL = "https://github.com/steve-linux/photograin/releases/tag/models-1"

        /** Where the files of the packs are downloaded from, by name. */
        const val DOWNLOAD_URL = "https://github.com/steve-linux/photograin/releases/download/models-1"

        /** IS-Net: cuts out the main subject with finer edges than the bundled U^2-Net-p, slowly. */
        val ISNET = ModelPack(
            id = "isnet",
            fileName = "photograin-isnet.zip",
            sha256 = "bfbde8053f32c2fdcd5115a0d7818ee1b2d0c49f3ec935028e7453ce6b180e73",
            bytes = 88_095_161,
            files = listOf("isnet.ncnn.param", "isnet.ncnn.bin"),
        )

        /** SCUNet: removes the noise of real photos, for the AI noise reduction. */
        val DENOISE = ModelPack(
            id = "denoise",
            fileName = "photograin-denoise.zip",
            sha256 = "9a791008cadfebc43798a99994d5212117d86dbc49f4b222c098e8be9fadad0d",
            bytes = 39_438_813,
            files = listOf("scunet.ncnn.param", "scunet.ncnn.bin"),
        )

        /**
         * The models of the people and landscape masks: people (hair, skin, clothes), face
         * landmarks (eyes, eyebrows, lips) and scene (water, vegetation, mountains...).
         */
        val MASKS = ModelPack(
            id = "masks",
            fileName = "photograin-masks.zip",
            sha256 = "951ed1cbd0b38836834a354870332761eb8eafdd7e82c7b66601a0c9d118bdae",
            bytes = 22_645_611,
            files = listOf(
                "people.ncnn.param", "people.ncnn.bin", "face.ncnn.param", "face.ncnn.bin",
                "landscape.ncnn.param", "landscape.ncnn.bin",
            ),
        )

        /**
         * Depth Anything V2 Small: how far each part of a photo is, for depth masks and the lens
         * blur by depth.
         */
        val DEPTH = ModelPack(
            id = "depth",
            fileName = "photograin-depth.zip",
            sha256 = "aec771af22250ddcdd9a665b490d3a7ec2b17d6e6ca23660b901017591fbbe12",
            bytes = 50_604_952,
            files = listOf("depth.ncnn.param", "depth.ncnn.bin"),
        )

        /**
         * The models of the People view: YuNet finds the faces, SFace tells who they are. Used
         * only once the user turns the People view on.
         */
        val FACES = ModelPack(
            id = "faces",
            fileName = "photograin-faces.zip",
            sha256 = "19f153cb9a07b9c68fc8c70b47ee0c05b71c5c6f1a3a9ba30205e912065ec6de",
            bytes = 19_427_825,
            files = listOf("yunet.ncnn.param", "yunet.ncnn.bin", "sface.ncnn.param", "sface.ncnn.bin"),
        )

        /**
         * InternVL3.5-1B: a small vision language model that looks at the photo and answers
         * questions about it, for the assistant's chat. Run by llama.cpp; 64-bit phones only.
         */
        val ASSISTANT = ModelPack(
            id = "assistant",
            fileName = "photograin-assistant.zip",
            // Filled in once the pack is built: see docs/MODELS.md.
            sha256 = "0000000000000000000000000000000000000000000000000000000000000000",
            bytes = -1,
            files = listOf("assistant.gguf", "assistant-mmproj.gguf"),
        )

        val all = listOf(ISNET, DENOISE, MASKS, FACES, DEPTH, ASSISTANT)

        /** The pack whose file has checksum [sha256], or null if the file is not a known pack. */
        fun bySha256(sha256: String): ModelPack? = all.firstOrNull { it.sha256.equals(sha256, ignoreCase = true) }

        /**
         * The pack a file of [bytes] bytes was meant to be, if its checksum did not match: a
         * download of the right size with some bytes wrong, rather than some other file.
         */
        fun bySize(bytes: Long): ModelPack? = all.firstOrNull { it.bytes == bytes }

        /** [bytes] as lowercase hex. */
        fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }
}
