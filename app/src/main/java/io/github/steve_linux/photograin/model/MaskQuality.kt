// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

/**
 * How large a model the subject mask and the object selection use, chosen in Settings: the
 * light one ships with the app, the others come in model packs (see [ModelPack]). A larger
 * model is more precise but slower and needs more memory.
 */
enum class MaskQuality {
    LIGHT,
    MEDIUM,
    HIGH;

    companion object {
        /**
         * The quality to run at when [wanted] was chosen: the first from [wanted] down whose
         * model [usable] says is installed and fits in memory. LIGHT is always usable: it ships
         * with the app and is small.
         */
        fun choose(wanted: MaskQuality, usable: (MaskQuality) -> Boolean): MaskQuality =
            entries.filter { it <= wanted }.lastOrNull { it == LIGHT || usable(it) } ?: LIGHT
    }
}
