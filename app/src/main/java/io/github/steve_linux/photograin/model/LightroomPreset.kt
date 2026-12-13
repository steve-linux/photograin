// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlin.math.abs

/**
 * The develop settings of a Lightroom or Camera Raw preset, as read from its file: the plain
 * values by their Camera Raw name (`Exposure2012`, `HueAdjustmentRed`...), the tone curves as
 * flat x, y lists in 0..255, and the names of the settings that hold structures Photograin
 * does not read (masks, retouching...).
 */
data class LightroomSettings(
    val name: String? = null,
    val values: Map<String, String> = emptyMap(),
    val curves: Map<String, List<Float>> = emptyMap(),
    val structures: Set<String> = emptySet(),
)

/** What an imported preset carried that Photograin leaves out, grouped as the person would name it. */
enum class LightroomSkipped { MASKS, PROFILE, WHITE_BALANCE, LENS_AND_GEOMETRY, OTHER }

/** A preset converted from Lightroom: its name, Photograin's nearest adjustments, and what was left out. */
data class LightroomImport(
    val name: String?,
    val adjustments: Adjustments,
    /** How many Lightroom settings found a counterpart. */
    val converted: Int,
    val skipped: Set<LightroomSkipped>,
) {
    fun toPreset(fallbackName: String): Preset =
        Preset(id = "", name = name?.takeIf { it.isNotBlank() } ?: fallbackName, adjustments = adjustments)
}

/**
 * Reads Lightroom and Camera Raw presets, the .xmp files of Lightroom Classic 7.3 and later,
 * Lightroom (cloud) and Camera Raw, and the older .lrtemplate files, and converts their
 * sliders to Photograin's. Both formats are open text formats read here without any Adobe
 * code. The conversion is approximate: the two programs do not compute the same way, so an
 * imported preset gives the same direction and about the same strength, not the same pixels.
 */
object LightroomPreset {
    const val CRS = "http://ns.adobe.com/camera-raw-settings/1.0/"
    const val RDF = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"

    /** The settings of [text], an .xmp or .lrtemplate file; throws [IllegalArgumentException] when it is neither. */
    fun read(text: String): LightroomSettings {
        val trimmed = text.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        val settings = if (trimmed.startsWith("<")) readXmp(trimmed) else readLrTemplate(trimmed)
        require(settings.values.isNotEmpty() || settings.curves.isNotEmpty() || settings.structures.isNotEmpty()) {
            "No Lightroom settings"
        }
        return settings
    }

    /** [text] read and converted; see [convert]. */
    fun import(text: String): LightroomImport = convert(read(text))

    // --- XMP ---------------------------------------------------------------------------------

    private fun readXmp(text: String): LightroomSettings {
        val root = MiniXml.parse(text)
        val values = LinkedHashMap<String, String>()
        val curves = LinkedHashMap<String, List<Float>>()
        val structures = LinkedHashSet<String>()
        var name: String? = null
        // The top-level descriptions only: masks nest descriptions of their own, whose
        // values are local and must not become global adjustments.
        for (description in topDescriptions(root)) {
            for ((key, value) in description.attributes) {
                if (key.startsWith("$CRS|")) values[key.removePrefix("$CRS|")] = value.trim()
            }
            for (property in description.children) {
                if (property.namespace != CRS) continue
                val key = property.name
                val container = property.children.firstOrNull()
                when {
                    container == null -> values[key] = property.text.trim()
                    key == "Name" -> name = alternative(container)
                    // A profile ("look") is a structure whose name tells whether it is the default.
                    key == "Look" -> values[key] = container.attribute(CRS, "Name")
                        ?: container.child(CRS, "Name")?.let { n -> n.children.firstOrNull()?.let(::alternative) ?: n.text.trim() }
                        ?: ""
                    container.namespace == RDF && container.name == "Seq" && key.startsWith("ToneCurve") ->
                        curves[key] = container.children.flatMap { li ->
                            li.text.split(',').mapNotNull { it.trim().toFloatOrNull() }
                        }
                    container.namespace == RDF && container.name == "Alt" -> alternative(container)?.let { values[key] = it }
                    else -> structures += key
                }
            }
        }
        if (name == null) name = values.remove("Name")
        return LightroomSettings(name?.trim(), values, curves, structures)
    }

    private fun topDescriptions(root: XmlElement): List<XmlElement> {
        val rdf = if (root.namespace == RDF && root.name == "RDF") root
            else root.descendants().firstOrNull { it.namespace == RDF && it.name == "RDF" }
            ?: return emptyList()
        return rdf.children.filter { it.namespace == RDF && it.name == "Description" }
    }

    /** The default language of an rdf:Alt, or its first entry. */
    private fun alternative(alt: XmlElement): String? {
        val items = alt.children.filter { it.namespace == RDF && it.name == "li" }
        val chosen = items.firstOrNull { it.attribute("http://www.w3.org/XML/1998/namespace", "lang") == "x-default" }
            ?: items.firstOrNull()
        return chosen?.text?.trim()
    }

    // --- .lrtemplate (a Lua table) -----------------------------------------------------------

    private fun readLrTemplate(text: String): LightroomSettings {
        val table = LuaReader(text).file() as? Map<*, *> ?: throw IllegalArgumentException("Not a Lightroom template")
        val value = table["value"] as? Map<*, *>
        val settings = value?.get("settings") as? Map<*, *> ?: throw IllegalArgumentException("No settings in the template")
        val values = LinkedHashMap<String, String>()
        val curves = LinkedHashMap<String, List<Float>>()
        val structures = LinkedHashSet<String>()
        for ((k, v) in settings) {
            val key = k as? String ?: continue
            when (v) {
                is Map<*, *> -> {
                    val numbers = v.values.filterIsInstance<Double>()
                    if (key.startsWith("ToneCurve") && numbers.size == v.size) curves[key] = numbers.map { it.toFloat() }
                    else if (v.isNotEmpty()) structures += key
                }
                is Double -> values[key] = v.toString()
                is Boolean -> values[key] = if (v) "True" else "False"
                is String -> values[key] = v
            }
        }
        val title = (table["title"] ?: table["internalName"]) as? String
        return LightroomSettings(title?.let(::localized), values, curves, structures)
    }

    /** Text of a Lightroom ZSTR such as `$$$/Presets/Name=Name`: what follows the key. */
    private fun localized(s: String): String =
        if (s.startsWith("$$$/") && '=' in s) s.substringAfter('=') else s

    /**
     * Just enough Lua to read a preset: `s = { key = value, ... }` with numbers, strings,
     * booleans, nested tables and the ZSTR function lrtemplate files wrap names in. Lists
     * become maps from their 1-based index, as in Lua.
     */
    private class LuaReader(private val s: String) {
        private var i = 0

        fun file(): Any? {
            skip()
            // `s = { ... }` or a bare `return { ... }`.
            val word = identifier()
            skip()
            if (word != "return") expect('=')
            val value = value(0)
            skip()
            return value
        }

        private fun value(depth: Int): Any? {
            require(depth < 32) { "Too deeply nested" }
            skip()
            require(i < s.length) { "Unexpected end" }
            val c = s[i]
            return when {
                c == '{' -> table(depth)
                c == '"' || c == '\'' -> string()
                c == '[' && s.startsWith("[[", i) -> longString()
                c == '-' || c == '+' || c == '.' || c.isDigit() -> number()
                c.isLetter() || c == '_' -> {
                    when (val word = identifier()) {
                        "true" -> true
                        "false" -> false
                        "nil" -> null
                        else -> {
                            // A call such as ZSTR "..." or ZSTR("...") is read as its argument.
                            skip()
                            val paren = s.getOrNull(i) == '('
                            if (paren) i++
                            val inner = value(depth + 1)
                            if (paren) { skip(); expect(')') }
                            if (word.isEmpty()) null else inner
                        }
                    }
                }
                else -> throw IllegalArgumentException("Unexpected '$c' at $i")
            }
        }

        private fun table(depth: Int): Map<Any, Any?> {
            expect('{')
            val out = LinkedHashMap<Any, Any?>()
            var index = 1
            while (true) {
                skip()
                if (s.getOrNull(i) == '}') { i++; return out }
                val start = i
                var key: Any? = null
                if (s.getOrNull(i) == '[' && !s.startsWith("[[", i)) {
                    i++
                    key = value(depth + 1)
                    skip(); expect(']'); skip(); expect('=')
                } else if (s.getOrNull(i)?.let { it.isLetter() || it == '_' } == true) {
                    val word = identifier()
                    skip()
                    if (s.getOrNull(i) == '=' && s.getOrNull(i + 1) != '=') { i++; key = word } else i = start
                }
                val v = value(depth + 1)
                if (key == null) out[(index++).toDouble()] = v else out[key] = v
                skip()
                when (s.getOrNull(i)) {
                    ',', ';' -> i++
                    '}' -> {}
                    else -> throw IllegalArgumentException("Expected ',' or '}' at $i")
                }
            }
        }

        private fun string(): String {
            val quote = s[i++]
            val out = StringBuilder()
            while (true) {
                require(i < s.length) { "Unclosed string" }
                val c = s[i++]
                if (c == quote) return out.toString()
                if (c != '\\') { out.append(c); continue }
                require(i < s.length) { "Unclosed string" }
                when (val e = s[i++]) {
                    'n' -> out.append('\n')
                    't' -> out.append('\t')
                    'r' -> out.append('\r')
                    '\n' -> out.append('\n')
                    else -> if (e.isDigit()) {
                        var code = e - '0'
                        repeat(2) { if (i < s.length && s[i].isDigit()) code = code * 10 + (s[i++] - '0') }
                        out.append(code.toChar())
                    } else out.append(e)
                }
            }
        }

        private fun longString(): String {
            val end = s.indexOf("]]", i + 2)
            require(end >= 0) { "Unclosed long string" }
            return s.substring(i + 2, end).also { i = end + 2 }
        }

        private fun number(): Double {
            val start = i
            if (s[i] == '-' || s[i] == '+') i++
            while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '.' ||
                    ((s[i] == '-' || s[i] == '+') && s[i - 1].lowercaseChar() == 'e'))) i++
            val token = s.substring(start, i)
            return token.toDoubleOrNull()
                ?: token.removePrefix("-").removePrefix("0x").toLongOrNull(16)?.toDouble()?.let { if (token.startsWith("-")) -it else it }
                ?: throw IllegalArgumentException("Bad number $token")
        }

        private fun identifier(): String {
            val start = i
            while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_')) i++
            require(i > start) { "Expected a name at $start" }
            return s.substring(start, i)
        }

        private fun expect(c: Char) {
            require(s.getOrNull(i) == c) { "Expected '$c' at $i" }
            i++
        }

        /** Spaces and comments. */
        private fun skip() {
            while (i < s.length) {
                when {
                    s[i].isWhitespace() -> i++
                    s.startsWith("--[[", i) -> i = s.indexOf("]]", i).let { if (it < 0) s.length else it + 2 }
                    s.startsWith("--", i) -> i = s.indexOf('\n', i).let { if (it < 0) s.length else it + 1 }
                    else -> return
                }
            }
        }
    }

    // --- Conversion --------------------------------------------------------------------------

    private val BANDS = listOf("Red", "Orange", "Yellow", "Green", "Aqua", "Blue", "Purple", "Magenta")

    /** Bookkeeping and sub-sliders with no counterpart whose default is not zero: never reported. */
    private val SILENT = setOf(
        "Version", "ProcessVersion", "HasSettings", "PresetType", "UUID", "Cluster", "Group", "Name", "ShortName",
        "SortName", "Description", "Copyright", "ContactInfo", "SupportsAmount", "SupportsAmount2", "SupportsColor",
        "SupportsMonochrome", "SupportsHighDynamicRange", "SupportsNormalDynamicRange", "SupportsSceneReferred",
        "SupportsOutputReferred", "CameraModelRestriction", "RequiresRGBTables", "AlreadyApplied", "RawFileName",
        "ToneCurveName", "ToneCurveName2012", "ToneCurveName2012Red", "ToneCurveName2012Green", "ToneCurveName2012Blue",
        "SharpenDetail", "LuminanceNoiseReductionDetail", "LuminanceNoiseReductionContrast", "ColorNoiseReductionDetail",
        "ColorNoiseReductionSmoothness", "ParametricShadowSplit", "ParametricMidtoneSplit", "ParametricHighlightSplit",
        "GrainSeed", "ColorGradeBlending", "OverrideLookVignette", "PostCropVignetteStyle", "Brightness",
        "WhiteBalance", "HasCrop", "CropConstrainToWarp", "CropConstrainToUnitSquare", "LensProfileEnable",
        "LensProfileSetup", "AutoLateralCA", "CompatibleVersion", "PresetName", "Look", "ProfileName",
        "CameraProfile", "CameraProfileDigest", "DefringePurpleHueLo", "DefringePurpleHueHi",
        "DefringeGreenHueLo", "DefringeGreenHueHi", "LensManualDistortionAmount", "PerspectiveScale",
    )

    /**
     * Photograin's nearest [Adjustments] to [settings]. Sliders are rescaled from Lightroom's
     * -100..100 (or 0..100) to Photograin's -1..1 (or 0..1). White balance in kelvin, camera
     * profiles, masks, lens corrections and crop belong to one photo or one camera and are
     * left out, as Lightroom itself offers to leave them out of a preset.
     */
    fun convert(settings: LightroomSettings): LightroomImport {
        val v = settings.values
        val used = HashSet<String>()
        var converted = 0
        fun num(key: String): Float? = v[key]?.trim()?.toFloatOrNull()?.takeIf { it.isFinite() }?.also { used += key }
        fun flag(key: String): Boolean? = v[key]?.let { used += key; it.trim().equals("true", ignoreCase = true) }
        /** [key] / [scale] if set and not zero; counts it as converted. */
        fun scaled(key: String, scale: Float, min: Float = -1f, max: Float = 1f): Float? =
            num(key)?.takeIf { it != 0f }?.let { converted++; (it / scale).coerceIn(min, max) }

        var a = Adjustments()
        // Light, process version 2012 and later; the 2010 names only when the 2012 one is missing.
        fun modern(key: String, legacy: String): Boolean =
            v.containsKey(key).also { if (it) used += legacy }
        (if (modern("Exposure2012", "Exposure")) scaled("Exposure2012", 1f, -4f, 4f) else scaled("Exposure", 1f, -4f, 4f))
            ?.let { a = a.copy(exposure = it) }
        (if (modern("Contrast2012", "Contrast")) scaled("Contrast2012", 100f)
            else num("Contrast")?.let { c -> ((c - 25f) / 100f).takeIf { it != 0f }?.also { converted++ } })
            ?.let { a = a.copy(contrast = it.coerceIn(-1f, 1f)) }
        (if (modern("Highlights2012", "Recovery")) scaled("Highlights2012", 100f) else scaled("Recovery", -100f))
            ?.let { a = a.copy(highlights = it) }
        (if (modern("Shadows2012", "FillLight")) scaled("Shadows2012", 100f) else scaled("FillLight", 100f))
            ?.let { a = a.copy(shadows = it) }
        scaled("Whites2012", 100f)?.let { a = a.copy(whites = it) }
        (if (modern("Blacks2012", "Blacks")) scaled("Blacks2012", 100f)
            else num("Blacks")?.let { b -> (-(b - 5f) / 100f).takeIf { it != 0f }?.also { converted++ } })
            ?.let { a = a.copy(blacks = it.coerceIn(-1f, 1f)) }
        // Presence
        scaled("Texture", 100f)?.let { a = a.copy(texture = it) }
        (if (modern("Clarity2012", "Clarity")) scaled("Clarity2012", 100f) else scaled("Clarity", 100f))?.let { a = a.copy(clarity = it) }
        scaled("Dehaze", 100f)?.let { a = a.copy(dehaze = it) }
        scaled("Vibrance", 100f)?.let { a = a.copy(vibrance = it) }
        scaled("Saturation", 100f)?.let { a = a.copy(saturation = it) }
        // White balance: only the relative sliders of JPEG presets travel between photos.
        scaled("IncrementalTemperature", 100f)?.let { a = a.copy(temperature = it) }
        scaled("IncrementalTint", 100f)?.let { a = a.copy(tint = it) }
        // Detail
        scaled("Sharpness", 150f, 0f, 1f)?.let { a = a.copy(sharpness = it) }
        num("SharpenRadius")?.let { a = a.copy(sharpnessRadius = it.coerceIn(0.5f, 3f)) }
        scaled("SharpenEdgeMasking", 100f, 0f, 1f)?.let { a = a.copy(sharpnessMasking = it) }
        scaled("LuminanceSmoothing", 100f, 0f, 1f)?.let { a = a.copy(noiseReduction = it) }
        scaled("ColorNoiseReduction", 100f, 0f, 1f)?.let { a = a.copy(colorNoiseReduction = it) }
        // Effects
        scaled("PostCropVignetteAmount", 100f)?.let { a = a.copy(vignette = it) }
        num("PostCropVignetteMidpoint")?.let { a = a.copy(vignetteMidpoint = (it / 100f).coerceIn(0f, 1f)) }
        num("PostCropVignetteFeather")?.let { a = a.copy(vignetteFeather = (it / 100f).coerceIn(0f, 1f)) }
        // Lightroom's 0 is an ellipse fitted to the frame, Photograin's 0; +100 is a circle.
        num("PostCropVignetteRoundness")?.let { a = a.copy(vignetteRoundness = (it / 100f).coerceIn(0f, 1f)) }
        num("PostCropVignetteHighlightContrast")?.let { a = a.copy(vignetteHighlights = (it / 100f).coerceIn(0f, 1f)) }
        scaled("GrainAmount", 100f, 0f, 1f)?.let { a = a.copy(grain = it) }
        num("GrainSize")?.let { a = a.copy(grainSize = (it / 100f).coerceIn(0f, 1f)) }
        num("GrainFrequency")?.let { a = a.copy(grainRoughness = (it / 100f).coerceIn(0f, 1f)) }

        // Color mixer: Lightroom's eight bands are Photograin's, in the same order.
        fun bands(prefix: String): List<Float> = BANDS.map { scaled(prefix + it, 100f) ?: 0f }
        a = a.copy(hsl = Hsl(bands("HueAdjustment"), bands("SaturationAdjustment"), bands("LuminanceAdjustment")))
        if (flag("ConvertToGrayscale") == true) {
            converted++
            a = a.copy(monochrome = MonochromeMix(enabled = true, bands = bands("GrayMixer")))
        } else BANDS.forEach { used += "GrayMixer$it" }

        // Color grading; the split toning names carry the shadows and highlights hues.
        fun tone(hueKey: String, satKey: String, lumKey: String) = GradeTone(
            hue = num(hueKey)?.mod(360f) ?: 0f,
            intensity = scaled(satKey, 100f, 0f, 1f) ?: 0f,
            luminance = scaled(lumKey, 100f) ?: 0f,
        )
        a = a.copy(
            colorGrade = ColorGrade(
                shadows = tone("SplitToningShadowHue", "SplitToningShadowSaturation", "ColorGradeShadowLum"),
                midtones = tone("ColorGradeMidtoneHue", "ColorGradeMidtoneSat", "ColorGradeMidtoneLum"),
                highlights = tone("SplitToningHighlightHue", "SplitToningHighlightSaturation", "ColorGradeHighlightLum"),
                balance = scaled("SplitToningBalance", 100f) ?: 0f,
            ),
        )

        // Tone curve
        var curves = Curves(
            parametric = ParametricCurve(
                highlights = scaled("ParametricHighlights", 100f) ?: 0f,
                lights = scaled("ParametricLights", 100f) ?: 0f,
                darks = scaled("ParametricDarks", 100f) ?: 0f,
                shadows = scaled("ParametricShadows", 100f) ?: 0f,
            ),
        )
        for (channel in CurveChannel.entries) {
            val suffix = when (channel) {
                CurveChannel.MASTER -> ""
                CurveChannel.RED -> "Red"
                CurveChannel.GREEN -> "Green"
                CurveChannel.BLUE -> "Blue"
            }
            val raw = settings.curves["ToneCurvePV2012$suffix"] ?: settings.curves["ToneCurve$suffix"]
            val curve = raw?.let(::curve) ?: continue
            if (!curve.isIdentity) {
                converted++
                curves = curves.with(channel, curve)
            }
        }
        a = a.copy(curves = curves)

        val skipped = LinkedHashSet<LightroomSkipped>()
        for (key in settings.structures) skipped += group(key)
        for ((key, value) in v) {
            if (key in used || key in SILENT || isNeutral(value)) continue
            skipped += group(key)
        }
        // A named profile other than the default color one changes the look.
        val profiles = listOfNotNull(v["Look"], v["CameraProfile"], v["ProfileName"]).filter { it.isNotBlank() }
        if (profiles.any { it !in DEFAULT_PROFILES }) skipped += LightroomSkipped.PROFILE
        if (v["WhiteBalance"]?.let { it !in setOf("As Shot", "Auto") } == true || v.containsKey("Temperature")) {
            skipped += LightroomSkipped.WHITE_BALANCE
        }
        return LightroomImport(settings.name, a, converted, skipped)
    }

    /** Camera calibration: it corrects one camera's colors, so it is part of the profile. */
    private val CALIBRATION = setOf("RedHue", "RedSaturation", "GreenHue", "GreenSaturation", "BlueHue", "BlueSaturation")

    private val DEFAULT_PROFILES = setOf("Adobe Standard", "Adobe Color", "Embedded")

    private fun isNeutral(value: String): Boolean {
        val t = value.trim()
        if (t.isEmpty() || t.equals("false", ignoreCase = true)) return true
        return t.toFloatOrNull()?.let { abs(it) < 1e-6f } ?: false
    }

    private fun group(key: String): LightroomSkipped = when {
        "Corrections" in key || key.startsWith("Retouch") || key.startsWith("RedEye") || key.startsWith("Mask") ->
            LightroomSkipped.MASKS
        key.startsWith("Look") || key.startsWith("CameraProfile") || key.startsWith("Profile") || key.endsWith("Table") ||
            key == "ShadowTint" || key in CALIBRATION -> LightroomSkipped.PROFILE
        key == "Temperature" || key == "Tint" || key == "WhiteBalance" -> LightroomSkipped.WHITE_BALANCE
        key.startsWith("Lens") || key.startsWith("Perspective") || key.startsWith("Upright") || key.startsWith("Crop") ||
            key.startsWith("Defringe") || key.startsWith("Vignette") || key.startsWith("ChromaticAberration") ||
            key == "AutoLateralCA" -> LightroomSkipped.LENS_AND_GEOMETRY
        else -> LightroomSkipped.OTHER
    }

    /** A Lightroom curve, flat x, y pairs in 0..255, as a [ToneCurve]; null if it has no two points. */
    internal fun curve(flat: List<Float>): ToneCurve? {
        val points = flat.chunked(2).filter { it.size == 2 }
            .map { (x, y) -> CurvePoint((x / 255f).coerceIn(0f, 1f), (y / 255f).coerceIn(0f, 1f)) }
            .sortedBy { it.x }
        val distinct = mutableListOf<CurvePoint>()
        for (p in points) if (distinct.isEmpty() || p.x - distinct.last().x > 1e-3f) distinct += p
        return if (distinct.size >= 2) ToneCurve(distinct) else null
    }
}
