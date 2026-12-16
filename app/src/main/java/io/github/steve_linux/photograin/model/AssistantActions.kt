// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import java.util.Locale

/** Where an action of the assistant applies: the whole photo, or one of the AI masks. */
enum class ActionTarget(val word: String) {
    SKY("sky"),
    SUBJECT("subject"),
    BACKGROUND("background"),
    ;

    val mask: Mask
        get() = when (this) {
            SKY -> Mask(MaskType.SKY)
            SUBJECT -> Mask(MaskType.SUBJECT)
            BACKGROUND -> Mask(MaskType.SUBJECT, invert = true)
        }
}

/**
 * One edit the assistant asked for: [param] (a [ParamSpec] id, or a mask's slider) moved by
 * [change] from where it is (EV for exposure, -1..1 for the rest), on [target] or the whole
 * photo; or a built-in [preset].
 */
data class AssistantAction(
    val param: String? = null,
    val change: Float = 0f,
    val target: ActionTarget? = null,
    val preset: String? = null,
)

/**
 * Lets the assistant's model edit the photo, as in "make the sky more dramatic and warm it
 * up": after its answer the model writes its edits as actions, and its sampling is held to
 * [GRAMMAR], so it can only write actions that exist. [parse] reads them and [apply] makes
 * them, all as one step to undo.
 */
object AssistantActions {
    const val MAX_ACTIONS = 8

    /** The words the model writes for the global sliders, and the [ParamSpec] each moves. */
    val GLOBAL: Map<String, String> = linkedMapOf(
        "exposure" to "exposure", "contrast" to "contrast", "highlights" to "highlights", "shadows" to "shadows",
        "whites" to "whites", "blacks" to "blacks", "temperature" to "temperature", "tint" to "tint",
        "vibrance" to "vibrance", "saturation" to "saturation", "clarity" to "clarity", "dehaze" to "dehaze",
        "texture" to "texture", "vignette" to "vignette", "grain" to "grain", "sharpening" to "sharpness",
        "noise" to "noiseReduction",
    )

    /** The sliders of a mask the model can move. */
    val MASK: List<String> = listOf(
        "exposure", "contrast", "highlights", "shadows", "temperature", "tint", "saturation", "clarity", "texture", "dehaze", "blur",
    )

    /** The built-in presets that change the whole photo. */
    val PRESETS: List<String> get() = Preset.BUILT_IN.mapNotNull { it.builtIn }

    /** How far each word moves a slider: small models judge a direction well, an amount badly. */
    val STEPS: Map<String, Float> = linkedMapOf("much more" to 2f, "much less" to -2f, "more" to 1f, "less" to -1f)

    /** One step: in EV for exposure, of the -1..1 range for the rest. */
    const val EV_STEP = 0.3f
    const val STEP = 0.15f

    /** The GBNF grammar of llama.cpp the answer is held to. */
    val GRAMMAR: String
        get() = """
            root ::= ("none" | line ("\n" line){0,${MAX_ACTIONS - 1}}) "\n"?
            line ::= global | masked | preset
            global ::= (${alternatives(GLOBAL.keys)}) " " step
            masked ::= (${alternatives(ActionTarget.entries.map { it.word })}) " " (${alternatives(MASK)}) " " step
            preset ::= "preset " (${alternatives(PRESETS)})
            step ::= ${alternatives(STEPS.keys)}
        """.trimIndent()

    /** What the model is asked, after its answer, to get its edits as actions. */
    fun request(): String = buildString {
        append("Write the edits of your advice for the app, one per line, nothing else, at most $MAX_ACTIONS. ")
        append("Each line is \"<slider> <more|less|much more|much less>\" for the whole photo, ")
        append("\"<sky|subject|background> <slider> <more|less|much more|much less>\" for one part, or \"preset <name>\". ")
        append("Each slider at most once; only the edits the photo needs. ")
        append("Sliders: ${GLOBAL.keys.joinToString(", ")}. For a part: ${MASK.joinToString(", ")}. Presets: ${PRESETS.joinToString(", ")}. ")
        append("Example for \"darker sky, a bit warmer\":\nsky exposure less\ntemperature more\n")
        append("Write none if no edit fits.")
    }

    /**
     * The actions in [text], skipping any line that is not one. Each slider moves once, as its
     * first line says: a small model sometimes writes one way and then the other.
     */
    fun parse(text: String): List<AssistantAction> =
        text.lines().mapNotNull { parseLine(it.trim().lowercase(Locale.ROOT)) }
            .distinctBy { Triple(it.param, it.target, it.preset) }
            .take(MAX_ACTIONS)

    private fun parseLine(line: String): AssistantAction? {
        val words = line.split(' ').filter { it.isNotEmpty() }
        if (words.size == 2 && words[0] == "preset") return words[1].takeIf { it in PRESETS }?.let { AssistantAction(preset = it) }
        val target = ActionTarget.entries.firstOrNull { it.word == words.firstOrNull() }
        val rest = if (target != null) words.drop(1) else words
        if (rest.size < 2) return null
        val steps = STEPS[rest.drop(1).joinToString(" ")] ?: return null
        val name = rest[0]
        val param = if (target != null) name.takeIf { it in MASK } else GLOBAL[name]
        if (param == null) return null
        val change = steps * if (param == "exposure") EV_STEP else STEP
        return AssistantAction(param = param, change = change, target = target)
    }

    /** [edit] with [actions] made; a mask that is missing is added, named [maskName]. */
    fun apply(edit: EditState, actions: List<AssistantAction>, maskName: String): EditState {
        var e = edit
        for (action in actions) {
            val preset = action.preset
            val param = action.param
            e = when {
                preset != null -> Preset.ALL_BUILT_IN[Preset.builtInId(preset)]?.applyTo(e) ?: e
                param == null -> e
                action.target == null -> {
                    val spec = Params.all.firstOrNull { it.id == param } ?: continue
                    e.copy(adjustments = spec.set(e.adjustments, (spec.get(e.adjustments) + action.change).coerceIn(spec.min, spec.max)))
                }
                else -> applyToMask(e, action.target, param, action.change, maskName)
            }
        }
        return e
    }

    private fun applyToMask(edit: EditState, target: ActionTarget, param: String, change: Float, name: String): EditState {
        val wanted = target.mask
        var index = edit.masks.indexOfFirst { local ->
            local.mask.parts.isEmpty() && local.mask.type == wanted.type && local.mask.invert == wanted.invert &&
                local.mask.points.isEmpty() && local.mask.strokes.isEmpty()
        }
        var masks = edit.masks
        if (index < 0) {
            if (masks.size >= LocalAdjustment.MAX) return edit
            masks = masks + LocalAdjustment(mask = wanted, name = name)
            index = masks.lastIndex
        }
        val l = masks[index]
        fun add(v: Float, lo: Float = -1f) = (v + change).coerceIn(lo, if (param == "exposure") 4f else 1f)
        val changed = when (param) {
            "exposure" -> l.copy(exposure = (l.exposure + change).coerceIn(-4f, 4f))
            "contrast" -> l.copy(contrast = add(l.contrast))
            "highlights" -> l.copy(highlights = add(l.highlights))
            "shadows" -> l.copy(shadows = add(l.shadows))
            "temperature" -> l.copy(temperature = add(l.temperature))
            "tint" -> l.copy(tint = add(l.tint))
            "saturation" -> l.copy(saturation = add(l.saturation))
            "clarity" -> l.copy(clarity = add(l.clarity))
            "texture" -> l.copy(texture = add(l.texture))
            "dehaze" -> l.copy(dehaze = add(l.dehaze))
            "blur" -> l.copy(blur = add(l.blur, lo = 0f))
            else -> return edit
        }
        return edit.copy(masks = masks.toMutableList().also { it[index] = changed })
    }

    private fun alternatives(words: Collection<String>) = words.joinToString(" | ") { "\"$it\"" }
}
