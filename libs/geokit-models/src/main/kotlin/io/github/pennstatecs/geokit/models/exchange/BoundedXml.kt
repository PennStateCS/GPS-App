package io.github.pennstatecs.geokit.models.exchange

/** A parsed XML element. [name] is the local name (namespace prefix removed); [text] is the concatenated character data. */
public class XmlElement internal constructor(
    public val name: String,
    attributes: Map<String, String>,
    children: List<XmlElement>,
    public val text: String,
) {
    public val attributes: Map<String, String> = java.util.Collections.unmodifiableMap(LinkedHashMap(attributes))
    public val children: List<XmlElement> = java.util.Collections.unmodifiableList(ArrayList(children))
    public fun child(name: String): XmlElement? = children.firstOrNull { it.name == name }
    public fun children(name: String): List<XmlElement> = children.filter { it.name == name }
    public fun attribute(name: String): String? = attributes[name]
}

/** Limits for [BoundedXml.parse]. Defaults suit survey exchange files (LandXML) of up to tens of megabytes. */
public class XmlLimits(
    public val maxChars: Int = 64 * 1024 * 1024,
    public val maxDepth: Int = 64,
    public val maxElements: Int = 2_000_000,
    public val maxAttributesPerElement: Int = 64,
) {
    init { require(maxChars >= 0 && maxDepth > 0 && maxElements > 0 && maxAttributesPerElement >= 0) { "Limits must be positive" } }
}

/**
 * A small, non-validating XML parser for untrusted input, with no platform XML dependency (so it behaves the same on
 * Android and the JVM).
 *
 * Security properties, by construction:
 * - Any document type declaration (`<!DOCTYPE`) is REJECTED, so there are no DTDs, no general or parameter entities,
 *   no external entity resolution (XXE) and no entity-expansion attacks.
 * - Only the five predefined entities and numeric character references (valid XML code points) are expanded.
 * - Input size, element count, nesting depth and attributes per element are bounded ([XmlLimits]); parsing is
 *   iterative, so deep nesting cannot overflow the stack.
 * - Duplicate attributes, mismatched or unclosed tags, `<` in attribute values and content after the root are errors.
 *
 * Comments and processing instructions (including the XML declaration) are skipped; CDATA is character data.
 * Namespace prefixes are removed from element and attribute names without resolution, which suits single-vocabulary
 * formats such as LandXML but cannot distinguish two vocabularies that share a local name. Only UTF-16 text is accepted:
 * the caller decodes bytes (normally UTF-8). Every rejection is an [IllegalArgumentException].
 */
public object BoundedXml {
    public fun parse(text: String, limits: XmlLimits = XmlLimits()): XmlElement {
        require(text.length <= limits.maxChars) { "XML exceeds ${limits.maxChars} characters" }
        return Parser(text, limits).document()
    }

    private class Builder(val rawName: String, val name: String, val attributes: Map<String, String>) {
        val children = ArrayList<XmlElement>(); val text = StringBuilder()
        fun build() = XmlElement(name, attributes, children, text.toString())
    }

    private class Parser(private val s: String, private val limits: XmlLimits) {
        private var i = 0
        private var elements = 0

        fun document(): XmlElement {
            if (s.startsWith("﻿")) i = 1
            val stack = ArrayList<Builder>()
            var root: XmlElement? = null
            while (i < s.length) {
                val c = s[i]
                if (c != '<') {
                    val start = i
                    while (i < s.length && s[i] != '<') i++
                    val raw = s.substring(start, i)
                    if (stack.isEmpty()) { require(raw.isBlank()) { "Text outside the root element at $start" }; continue }
                    stack.last().text.append(unescape(raw, start))
                    continue
                }
                when {
                    s.startsWith("<!--", i) -> { val e = s.indexOf("-->", i + 4); require(e >= 0) { "Unterminated comment" }; i = e + 3 }
                    s.startsWith("<?", i) -> { val e = s.indexOf("?>", i + 2); require(e >= 0) { "Unterminated processing instruction" }; i = e + 2 }
                    s.startsWith("<![CDATA[", i) -> {
                        val e = s.indexOf("]]>", i + 9); require(e >= 0) { "Unterminated CDATA" }
                        require(stack.isNotEmpty()) { "CDATA outside the root element" }
                        stack.last().text.append(s, i + 9, e); i = e + 3
                    }
                    s.startsWith("<!", i) -> throw IllegalArgumentException("Document type declarations and other <! constructs are not accepted")
                    s.startsWith("</", i) -> {
                        i += 2
                        val name = name()
                        skipSpace(); expect('>')
                        require(stack.isNotEmpty()) { "Unexpected closing tag </$name>" }
                        val b = stack.removeAt(stack.size - 1)
                        require(b.rawName == name) { "Mismatched closing tag </$name> for <${b.rawName}>" }
                        val el = b.build()
                        if (stack.isEmpty()) root = el else stack.last().children.add(el)
                    }
                    else -> {
                        require(root == null) { "Content after the root element" }
                        i++
                        val name = name()
                        val attrs = LinkedHashMap<String, String>()
                        while (true) {
                            val hadSpace = skipSpace()
                            if (i >= s.length) throw IllegalArgumentException("Unterminated start tag <$name>")
                            if (s[i] == '>' || s.startsWith("/>", i)) break
                            require(hadSpace) { "Expected whitespace before attribute in <$name>" }
                            val an = name(); skipSpace(); expect('='); skipSpace()
                            val q = s.getOrNull(i); require(q == '"' || q == '\'') { "Attribute $an must be quoted" }
                            val e = s.indexOf(q!!, i + 1); require(e >= 0) { "Unterminated attribute $an" }
                            val raw = s.substring(i + 1, e)
                            require('<' !in raw) { "'<' in attribute $an" }
                            require(attrs.put(local(an), unescape(raw, i + 1)) == null) { "Duplicate attribute $an in <$name>" }
                            require(attrs.size <= limits.maxAttributesPerElement) { "Too many attributes in <$name>" }
                            i = e + 1
                        }
                        elements++
                        require(elements <= limits.maxElements) { "More than ${limits.maxElements} elements" }
                        val b = Builder(name, local(name), attrs)
                        if (s.startsWith("/>", i)) {
                            i += 2
                            val el = b.build()
                            if (stack.isEmpty()) root = el else stack.last().children.add(el)
                        } else {
                            i++
                            stack.add(b)
                            require(stack.size <= limits.maxDepth) { "Nesting deeper than ${limits.maxDepth}" }
                        }
                    }
                }
            }
            require(stack.isEmpty()) { "Unclosed element <${stack.lastOrNull()?.rawName}>" }
            return root ?: throw IllegalArgumentException("No root element")
        }

        private fun local(n: String) = n.substringAfterLast(':')

        private fun name(): String {
            val start = i
            while (i < s.length && (s[i].isLetterOrDigit() || s[i] in "_:-.")) i++
            require(i > start && !s[start].isDigit() && s[start] !in "-.") { "Invalid name at $start" }
            return s.substring(start, i)
        }

        private fun skipSpace(): Boolean { val start = i; while (i < s.length && s[i] in " \t\r\n") i++; return i > start }
        private fun expect(c: Char) { require(i < s.length && s[i] == c) { "Expected '$c' at $i" }; i++ }

        private fun unescape(raw: String, at: Int): String {
            if ('&' !in raw) return raw
            val out = StringBuilder(raw.length)
            var k = 0
            while (k < raw.length) {
                val c = raw[k]
                if (c != '&') { out.append(c); k++; continue }
                val e = raw.indexOf(';', k)
                require(e > k + 1 && e - k <= 12) { "Malformed entity reference at ${at + k}" }
                val ref = raw.substring(k + 1, e)
                when (ref) {
                    "lt" -> out.append('<'); "gt" -> out.append('>'); "amp" -> out.append('&'); "quot" -> out.append('"'); "apos" -> out.append('\'')
                    else -> {
                        require(ref.startsWith("#")) { "Undefined entity &$ref; (only predefined and numeric references are accepted)" }
                        val cp = (if (ref.startsWith("#x")) ref.substring(2).toIntOrNull(16) else ref.substring(1).toIntOrNull(10))
                        require(cp != null && (cp == 0x9 || cp == 0xA || cp == 0xD || cp in 0x20..0xD7FF || cp in 0xE000..0xFFFD || cp in 0x10000..0x10FFFF)) {
                            "Invalid character reference &$ref;"
                        }
                        out.appendCodePoint(cp)
                    }
                }
                k = e + 1
            }
            return out.toString()
        }
    }
}
