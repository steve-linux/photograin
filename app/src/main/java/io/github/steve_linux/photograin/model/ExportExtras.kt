// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlinx.serialization.Serializable
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Descriptive information written into the exported file as IPTC (IIM and XMP) and EXIF, the
 * fields photo agencies, galleries and Lightroom read. Text may hold [ExportTemplates] tokens,
 * such as "© {year} {creator}".
 */
@Serializable
data class IptcInfo(
    val title: String = "",
    val caption: String = "",
    val creator: String = "",
    val copyright: String = "",
    /** Keywords, written one by one; in the editor they are typed separated by commas. */
    val keywords: List<String> = emptyList(),
) {
    val isEmpty: Boolean
        get() = title.isBlank() && caption.isBlank() && creator.isBlank() && copyright.isBlank() && keywords.none { it.isNotBlank() }

    /** The fields with their tokens filled in for an export made at [now]. */
    fun expanded(now: Date = Date(), photoTitle: String? = null): IptcInfo {
        val c = creator.trim()
        fun x(s: String) = ExportTemplates.expandText(s, c, now, photoTitle).trim()
        return IptcInfo(
            title = x(title),
            caption = x(caption),
            creator = c,
            copyright = x(copyright),
            keywords = keywords.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
        )
    }

    companion object {
        /** "travel, sea,  Sicily" as ["travel", "sea", "Sicily"]. */
        fun parseKeywords(text: String): List<String> =
            text.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }
}

/** What an export is sharpened for, after it is resized: detail lost to scaling and to ink spreading on paper. */
@Serializable
enum class SharpenTarget { NONE, SCREEN, MATTE, GLOSSY }

@Serializable
enum class SharpenAmount { LOW, STANDARD, HIGH }

/**
 * Output sharpening, applied to the finished pixels at their final size. Prints get a wider
 * radius because ink spreads, matte paper more than glossy.
 */
@Serializable
data class OutputSharpening(
    val target: SharpenTarget = SharpenTarget.NONE,
    val amount: SharpenAmount = SharpenAmount.STANDARD,
) {
    val enabled: Boolean get() = target != SharpenTarget.NONE

    /** Gaussian sigma of the unsharp mask, in output pixels. */
    val sigma: Float
        get() = when (target) {
            SharpenTarget.NONE -> 0f
            SharpenTarget.SCREEN -> 0.6f
            SharpenTarget.GLOSSY -> 0.9f
            SharpenTarget.MATTE -> 1.2f
        }

    /** How much of the detail is added back. */
    val strength: Float
        get() {
            val base = when (target) {
                SharpenTarget.NONE -> return 0f
                SharpenTarget.SCREEN -> 0.7f
                SharpenTarget.GLOSSY -> 0.85f
                SharpenTarget.MATTE -> 1.0f
            }
            return base * when (amount) {
                SharpenAmount.LOW -> 0.55f
                SharpenAmount.STANDARD -> 1f
                SharpenAmount.HIGH -> 1.6f
            }
        }
}

@Serializable
enum class SignaturePosition { BOTTOM_RIGHT, BOTTOM_LEFT, BOTTOM_CENTER, TOP_RIGHT, TOP_LEFT, TILED }

/**
 * A signature or watermark text drawn on every photo exported with these options, unlike the
 * captions placed by hand on one photo. [size] and [opacity] are 0..1; [text] may hold tokens.
 */
@Serializable
data class Signature(
    val text: String = "© {year} {creator}",
    val position: SignaturePosition = SignaturePosition.BOTTOM_RIGHT,
    val size: Float = 0.12f,
    val opacity: Float = 0.8f,
    val font: TextFont = TextFont.SANS,
    val color: Int = Frame.WHITE,
) {
    /**
     * Center of the text, normalized to an output of [total] pixels, for a text block [textW] x
     * [textH] pixels: a corner keeps a margin of a third of the letter height from the edges.
     */
    fun center(total: PxSize, textW: Float, textH: Float): Pair<Float, Float> {
        val w = total.width.toFloat()
        val h = total.height.toFloat()
        val margin = maxOf(textH * 0.6f, minOf(w, h) * 0.02f)
        val left = (margin + textW / 2) / w
        val right = (w - margin - textW / 2) / w
        val top = (margin + textH / 2) / h
        val bottom = (h - margin - textH / 2) / h
        return when (position) {
            SignaturePosition.BOTTOM_RIGHT -> right to bottom
            SignaturePosition.BOTTOM_LEFT -> left to bottom
            SignaturePosition.BOTTOM_CENTER -> 0.5f to bottom
            SignaturePosition.TOP_RIGHT -> right to top
            SignaturePosition.TOP_LEFT -> left to top
            SignaturePosition.TILED -> 0.5f to 0.5f
        }
    }

    /** The text item that draws this signature, centered on ([x], [y]). */
    fun toTextItem(text: String, x: Float = 0.5f, y: Float = 0.5f) = TextItem(
        text = text,
        x = x,
        y = y,
        size = size.coerceIn(0f, 1f),
        color = color,
        font = font,
        shadow = position != SignaturePosition.TILED,
        shadowDistance = 0.15f,
        shadowBlur = 0.4f,
        shadowOpacity = 0.6f,
        opacity = opacity.coerceIn(0f, 1f),
        angle = if (position == SignaturePosition.TILED) -30f else 0f,
        tiled = position == SignaturePosition.TILED,
    )
}

/** What a file name template can draw on for one exported photo. */
data class NameFields(
    /** The original's file name, with or without extension; null when unknown. */
    val original: String?,
    val now: Date = Date(),
    /** When the photo was taken, from its EXIF data. */
    val taken: Date? = null,
    /** Position in a batch, from 1. */
    val sequence: Int = 1,
    val title: String = "",
    val width: Int = 0,
    val height: Int = 0,
)

/** Tokens in file name templates and in IPTC and signature texts. */
object ExportTemplates {
    /** Tokens a file name template understands, in the order the editor offers them. */
    val NAME_TOKENS = listOf("{name}", "{date}", "{time}", "{taken}", "{seq}", "{title}", "{size}")

    private val FORBIDDEN = Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]")
    // Android's ICU regex refuses a bare "}" (the JVM accepts it), so both braces are escaped.
    private val TOKEN = Regex("\\{([a-z]+)\\}")
    private const val MAX_LENGTH = 120

    /**
     * The file name (without extension) [template] gives for [f]: "{name}_web" for IMG_1234.jpg is
     * "IMG_1234_web". Unknown tokens are left as typed; characters file systems refuse become "_".
     * Null when the template leaves nothing usable, so the caller falls back to its own naming.
     */
    fun fileName(template: String, f: NameFields): String? {
        val base = f.original?.let { if ('.' in it) it.substringBeforeLast('.') else it }?.takeIf { it.isNotBlank() } ?: "photo"
        val out = TOKEN.replace(template) { m ->
            when (m.groupValues[1]) {
                "name" -> base
                "date" -> format("yyyyMMdd", f.now)
                "time" -> format("HHmmss", f.now)
                "taken" -> format("yyyyMMdd_HHmmss", f.taken ?: f.now)
                "seq" -> f.sequence.toString().padStart(3, '0')
                "title" -> f.title.trim()
                "size" -> if (f.width > 0 && f.height > 0) "${f.width}x${f.height}" else ""
                "year" -> format("yyyy", f.now)
                else -> m.value
            }
        }
        val clean = FORBIDDEN.replace(out, "_")
            .replace(Regex("\\s+"), " ")
            .trim(' ', '.', '_', '-')
            .take(MAX_LENGTH)
            .trimEnd(' ', '.')
        return clean.takeIf { it.isNotEmpty() }
    }

    /** [text] with {year}, {date}, {creator} and {title} filled in. */
    fun expandText(text: String, creator: String, now: Date = Date(), title: String? = null): String =
        TOKEN.replace(text) { m ->
            when (m.groupValues[1]) {
                "year" -> Calendar.getInstance().apply { time = now }.get(Calendar.YEAR).toString()
                "date" -> format("yyyy-MM-dd", now)
                "creator" -> creator
                "title" -> title.orEmpty()
                else -> m.value
            }
        }.replace(Regex("[ \\t]{2,}"), " ").trim()

    private fun format(pattern: String, date: Date) = SimpleDateFormat(pattern, Locale.US).format(date)
}
