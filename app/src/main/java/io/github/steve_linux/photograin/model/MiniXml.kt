// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

/**
 * An element of a parsed XML document. Names are split into their namespace URI and local
 * name; attributes are keyed as `namespace|local` (an empty namespace for plain names), with
 * the namespace declarations themselves left out.
 */
class XmlElement(
    val namespace: String,
    val name: String,
    val attributes: Map<String, String>,
    val children: List<XmlElement>,
    /** The element's own text, CDATA included, without that of its children. */
    val text: String,
) {
    fun attribute(namespace: String, name: String): String? = attributes["$namespace|$name"]

    fun child(namespace: String, name: String): XmlElement? =
        children.firstOrNull { it.namespace == namespace && it.name == name }

    /** Every element below this one, depth first, this one excluded. */
    fun descendants(): Sequence<XmlElement> = sequence {
        for (c in children) {
            yield(c)
            yieldAll(c.descendants())
        }
    }
}

/**
 * A small, strict XML reader for the files Photograin imports (XMP presets and sidecars). It
 * needs no platform parser, so it reads the same on Android and in unit tests, and it refuses
 * document type declarations: no external or expanding entities can be smuggled in.
 */
object MiniXml {
    private const val MAX_DEPTH = 64
    private const val XMLNS = "http://www.w3.org/2000/xmlns/"
    private const val XML = "http://www.w3.org/XML/1998/namespace"

    /** The root element of [text]; throws [IllegalArgumentException] when it is not well formed. */
    fun parse(text: String): XmlElement = Reader(text).document()

    private class Building(val prefixed: String, val rawAttributes: List<Pair<String, String>>, val scope: Map<String, String>) {
        val children = mutableListOf<XmlElement>()
        val text = StringBuilder()
    }

    private class Reader(private val s: String) {
        private var i = if (s.startsWith("\uFEFF")) 1 else 0

        fun document(): XmlElement {
            var root: XmlElement? = null
            val stack = ArrayDeque<Building>()
            while (i < s.length) {
                when {
                    s.startsWith("<!--", i) -> skipPast("-->")
                    s.startsWith("<?", i) -> skipPast("?>")
                    s.startsWith("<![CDATA[", i) -> {
                        val end = s.indexOf("]]>", i + 9)
                        require(end >= 0) { "Unclosed CDATA" }
                        require(stack.isNotEmpty()) { "Text outside the root element" }
                        stack.last().text.append(s, i + 9, end)
                        i = end + 3
                    }
                    s.startsWith("<!", i) -> throw IllegalArgumentException("Document type declarations are not allowed")
                    s.startsWith("</", i) -> {
                        i += 2
                        val name = name()
                        spaces()
                        expect('>')
                        val open = stack.removeLastOrNull() ?: throw IllegalArgumentException("Unexpected </$name>")
                        require(open.prefixed == name) { "Expected </${open.prefixed}>, found </$name>" }
                        val element = finish(open)
                        if (stack.isEmpty()) root = element else stack.last().children += element
                    }
                    s[i] == '<' -> {
                        require(root == null || stack.isNotEmpty()) { "More than one root element" }
                        i++
                        val name = name()
                        val attributes = mutableListOf<Pair<String, String>>()
                        while (true) {
                            val hadSpace = spaces()
                            if (i >= s.length) throw IllegalArgumentException("Unclosed tag <$name>")
                            if (s[i] == '/' || s[i] == '>') break
                            require(hadSpace) { "Attributes must be separated by spaces" }
                            val key = name()
                            spaces()
                            expect('=')
                            spaces()
                            val quote = s.getOrNull(i)
                            require(quote == '"' || quote == '\'') { "Attribute $key is not quoted" }
                            val end = s.indexOf(quote!!, i + 1)
                            require(end >= 0) { "Unclosed attribute $key" }
                            val raw = s.substring(i + 1, end)
                            require('<' !in raw) { "'<' in attribute $key" }
                            attributes += key to decode(raw)
                            i = end + 1
                        }
                        val parentScope = stack.lastOrNull()?.scope ?: mapOf("xml" to XML)
                        val scope = parentScope.toMutableMap()
                        for ((k, v) in attributes) {
                            if (k == "xmlns") scope[""] = v
                            else if (k.startsWith("xmlns:")) scope[k.substring(6)] = v
                        }
                        val building = Building(name, attributes, scope)
                        if (s[i] == '/') {
                            i++
                            expect('>')
                            val element = finish(building)
                            if (stack.isEmpty()) root = element else stack.last().children += element
                        } else {
                            i++
                            require(stack.size < MAX_DEPTH) { "Too deeply nested" }
                            stack.addLast(building)
                        }
                    }
                    else -> {
                        val end = s.indexOf('<', i).let { if (it < 0) s.length else it }
                        val chunk = s.substring(i, end)
                        if (stack.isEmpty()) require(chunk.isBlank()) { "Text outside the root element" }
                        else stack.last().text.append(decode(chunk))
                        i = end
                    }
                }
            }
            require(stack.isEmpty()) { "Unclosed <${stack.lastOrNull()?.prefixed}>" }
            return root ?: throw IllegalArgumentException("No root element")
        }

        private fun finish(b: Building): XmlElement {
            val (ns, local) = resolve(b.prefixed, b.scope, element = true)
            val attributes = LinkedHashMap<String, String>()
            for ((k, v) in b.rawAttributes) {
                if (k == "xmlns" || k.startsWith("xmlns:")) continue
                val (ans, alocal) = resolve(k, b.scope, element = false)
                if (ans != XMLNS) attributes["$ans|$alocal"] = v
            }
            return XmlElement(ns, local, attributes, b.children.toList(), b.text.toString())
        }

        private fun resolve(name: String, scope: Map<String, String>, element: Boolean): Pair<String, String> {
            val colon = name.indexOf(':')
            if (colon < 0) return (if (element) scope[""].orEmpty() else "") to name
            val prefix = name.substring(0, colon)
            val ns = scope[prefix] ?: throw IllegalArgumentException("Undeclared prefix $prefix")
            return ns to name.substring(colon + 1)
        }

        private fun name(): String {
            val start = i
            while (i < s.length && (s[i].isLetterOrDigit() || s[i] in "_:-.")) i++
            require(i > start) { "Expected a name at $start" }
            return s.substring(start, i)
        }

        private fun spaces(): Boolean {
            val start = i
            while (i < s.length && s[i].isWhitespace()) i++
            return i > start
        }

        private fun expect(c: Char) {
            require(i < s.length && s[i] == c) { "Expected '$c' at $i" }
            i++
        }

        private fun skipPast(end: String) {
            val at = s.indexOf(end, i)
            require(at >= 0) { "Expected $end" }
            i = at + end.length
        }

        private fun decode(raw: String): String {
            if ('&' !in raw) return raw
            val out = StringBuilder(raw.length)
            var k = 0
            while (k < raw.length) {
                val c = raw[k]
                if (c != '&') {
                    out.append(c); k++; continue
                }
                val semi = raw.indexOf(';', k)
                require(semi > k) { "Unterminated entity" }
                val entity = raw.substring(k + 1, semi)
                when {
                    entity == "lt" -> out.append('<')
                    entity == "gt" -> out.append('>')
                    entity == "amp" -> out.append('&')
                    entity == "quot" -> out.append('"')
                    entity == "apos" -> out.append('\'')
                    entity.startsWith("#x") || entity.startsWith("#X") -> out.appendCodePoint(codePoint(entity.substring(2), 16))
                    entity.startsWith("#") -> out.appendCodePoint(codePoint(entity.substring(1), 10))
                    else -> throw IllegalArgumentException("Unknown entity &$entity;")
                }
                k = semi + 1
            }
            return out.toString()
        }

        private fun codePoint(digits: String, radix: Int): Int {
            val cp = digits.toIntOrNull(radix) ?: throw IllegalArgumentException("Bad character reference")
            require(cp in 1..0x10FFFF) { "Bad character reference" }
            return cp
        }
    }

    /** [value] with the characters XML reserves escaped, for text and attribute values alike. */
    fun escape(value: String): String = buildString(value.length) {
        for (c in value) when (c) {
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '&' -> append("&amp;")
            '"' -> append("&quot;")
            '\'' -> append("&apos;")
            else -> if (c < ' ' && c != '\n' && c != '\t' && c != '\r') Unit else append(c)
        }
    }
}
