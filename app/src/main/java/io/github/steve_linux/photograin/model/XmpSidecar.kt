// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

/**
 * What an .xmp sidecar beside a photo says about it, in the fields Lightroom, darktable,
 * digiKam and most catalogs share: the star [rating] (0 for none), whether the photo is
 * [rejected] (rating -1), its color [label] (xmp:Label) and its [keywords] (dc:subject, plus the
 * last level of Lightroom's hierarchical keywords).
 */
data class XmpSidecar(
    val rating: Int = 0,
    val rejected: Boolean = false,
    val keywords: List<String> = emptyList(),
    val label: PhotoLibraryQuery.ColorLabel = PhotoLibraryQuery.ColorLabel.NONE,
) {
    /** The sidecar as an XMP packet, ready to save as `<photo name>.xmp`. */
    fun write(): String = buildString {
        val stars = if (rejected) -1 else rating.coerceIn(0, 5)
        append("<?xpacket begin=\"\uFEFF\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>\n")
        append("<x:xmpmeta xmlns:x=\"adobe:ns:meta/\" x:xmptk=\"Photograin\">\n")
        append(" <rdf:RDF xmlns:rdf=\"").append(LightroomPreset.RDF).append("\">\n")
        append("  <rdf:Description rdf:about=\"\"\n")
        append("    xmlns:xmp=\"").append(XMP).append("\"\n")
        append("    xmlns:dc=\"").append(DC).append("\"\n")
        append("    xmp:Rating=\"").append(stars).append("\"")
        label.xmpName?.let { append("\n    xmp:Label=\"").append(it).append("\"") }
        if (keywords.isEmpty()) {
            append("/>\n")
        } else {
            append(">\n   <dc:subject>\n    <rdf:Bag>\n")
            for (k in keywords) append("     <rdf:li>").append(MiniXml.escape(k)).append("</rdf:li>\n")
            append("    </rdf:Bag>\n   </dc:subject>\n  </rdf:Description>\n")
        }
        append(" </rdf:RDF>\n</x:xmpmeta>\n<?xpacket end=\"w\"?>\n")
    }

    companion object {
        const val XMP = "http://ns.adobe.com/xap/1.0/"
        const val DC = "http://purl.org/dc/elements/1.1/"
        const val LR = "http://ns.adobe.com/lightroom/1.0/"

        /** The sidecar [text]; throws [IllegalArgumentException] if it is not XMP. */
        fun read(text: String): XmpSidecar {
            val root = MiniXml.parse(text.trimStart())
            val descriptions = (sequenceOf(root) + root.descendants())
                .filter { it.namespace == LightroomPreset.RDF && it.name == "Description" }.toList()
            require(root.name == "xmpmeta" || root.name == "RDF" || descriptions.isNotEmpty()) { "Not XMP" }
            var rating: Float? = null
            var label = PhotoLibraryQuery.ColorLabel.NONE
            val keywords = mutableListOf<String>()
            val hierarchical = mutableListOf<String>()
            for (d in descriptions) {
                (d.attribute(XMP, "Rating") ?: d.child(XMP, "Rating")?.text)?.trim()?.toFloatOrNull()?.let { rating = it }
                (d.attribute(XMP, "Label") ?: d.child(XMP, "Label")?.text)?.let {
                    PhotoLibraryQuery.ColorLabel.fromXmp(it).takeIf { l -> l != PhotoLibraryQuery.ColorLabel.NONE }?.let { l -> label = l }
                }
                d.child(DC, "subject")?.let { keywords += items(it) }
                d.child(LR, "hierarchicalSubject")?.let { list ->
                    hierarchical += items(list).map { it.substringAfterLast('|').trim() }
                }
            }
            val stars = rating ?: 0f
            return XmpSidecar(
                rating = if (stars < 0f) 0 else stars.toInt().coerceIn(0, 5),
                rejected = stars < 0f,
                keywords = Catalog.cleanKeywords(keywords + hierarchical),
                label = label,
            )
        }

        /** The entries of an rdf:Bag or rdf:Seq inside [property], or its own text. */
        private fun items(property: XmlElement): List<String> {
            val container = property.children.firstOrNull() ?: return listOf(property.text.trim()).filter { it.isNotEmpty() }
            return container.children.filter { it.namespace == LightroomPreset.RDF && it.name == "li" }
                .map { it.text.trim() }.filter { it.isNotEmpty() }
        }
    }
}
