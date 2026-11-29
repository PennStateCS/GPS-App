package io.github.pennstatecs.geokit.models.glb

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * The one way geokit-models parses externally supplied JSON (glTF documents, GLB JSON chunks, georeference
 * declarations and provenance).
 *
 * org.json parses recursively, so deeply nested input overflows the thread stack, and its tokenizer is lenient
 * (single-quoted strings, unquoted names, `//`, `/* */` and `#` comments, `;` separators, trailing content,
 * last-wins duplicate names). A naive bracket counter that only tracks double quotes can therefore be bypassed:
 * a `'"'` or a comment containing `"` hides every following bracket from it while org.json still nests.
 *
 * [validate] closes both gaps by accepting only strict RFC 8259 text, checked iteratively (no recursion; memory
 * proportional to the nesting depth plus the object member names). Text that passes is parsed by org.json with the
 * same meaning, at a depth no greater than [MAX_NESTING]. Additionally rejected: duplicate member names (ambiguous:
 * a declaration could be read differently by another parser) and a root that is not an object. Trailing
 * whitespace and NUL padding after the root object are accepted (some exporters pad GLB JSON chunks with NULs).
 *
 * Every rejection is an [IllegalArgumentException]; callers map it to their documented failure result.
 *
 * Public so that consumers which must parse untrusted JSON get the same guarantees instead of
 * reaching for org.json directly or copying this logic. [parseObject] and [validate] keep the
 * object-only root that glTF and the georeference formats require; [parseArray] exists for callers
 * whose format has a top-level array, and is the only entry point that accepts one.
 */
public object BoundedJson {
    /** glTF needs fewer than 10 levels; the limit leaves room for deep `extras` and keeps org.json's stack bounded. */
    public const val MAX_NESTING: Int = 128

    public fun parseObject(text: String, maxChars: Int): JSONObject {
        validate(text, maxChars)
        return try { JSONObject(text) } catch (e: JSONException) {
            throw IllegalArgumentException("Invalid JSON: ${e.message}", e)
        }
    }

    /** As [parseObject], but the root must be an array. Same depth, strictness and duplicate-name rules. */
    public fun parseArray(text: String, maxChars: Int): JSONArray {
        validate(text, maxChars, arrayRoot = true)
        return try { JSONArray(text) } catch (e: JSONException) {
            throw IllegalArgumentException("Invalid JSON: ${e.message}", e)
        }
    }

    /** @param arrayRoot when true the root must be an array instead of an object. */
    @JvmOverloads
    public fun validate(text: String, maxChars: Int, arrayRoot: Boolean = false) {
        require(maxChars >= 0)
        require(text.length <= maxChars) { "JSON exceeds $maxChars characters" }
        Validator(text, arrayRoot).run()
    }

    private class Validator(private val s: String, private val arrayRoot: Boolean = false) {
        private var i = 0
        private var depth = 0
        private val isObject = BooleanArray(MAX_NESTING)
        private val names = arrayOfNulls<HashSet<String>>(MAX_NESTING)

        private fun fail(message: String): Nothing = throw IllegalArgumentException("Invalid JSON at offset $i: $message")

        private fun ws() {
            while (i < s.length) {
                val c = s[i]
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') i++ else return
            }
        }

        private fun push(obj: Boolean) {
            if (depth >= MAX_NESTING) fail("nesting exceeds $MAX_NESTING")
            isObject[depth] = obj; names[depth] = if (obj) HashSet() else null; depth++
        }

        private fun pop() { depth--; names[depth] = null }

        /** At an opening quote; consumes the string. Returns the decoded text only when [decode]. */
        private fun string(decode: Boolean): String? {
            i++
            val out = if (decode) StringBuilder() else null
            while (true) {
                if (i >= s.length) fail("unterminated string")
                val c = s[i++]
                when {
                    c == '"' -> return out?.toString()
                    c == '\\' -> {
                        if (i >= s.length) fail("unterminated escape")
                        when (val e = s[i++]) {
                            '"', '\\', '/' -> out?.append(e)
                            'b' -> out?.append('\b'); 'f' -> out?.append('\u000C'); 'n' -> out?.append('\n')
                            'r' -> out?.append('\r'); 't' -> out?.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) fail("short \\u escape")
                                var v = 0
                                repeat(4) {
                                    val d = Character.digit(s[i++], 16)
                                    if (d < 0) fail("bad \\u escape")
                                    v = v * 16 + d
                                }
                                out?.append(v.toChar())
                            }
                            else -> fail("bad escape")
                        }
                    }
                    c < ' ' -> fail("unescaped control character")
                    else -> out?.append(c)
                }
            }
        }

        private fun digits(): Int { val start = i; while (i < s.length && s[i] in '0'..'9') i++; return i - start }

        private fun number() {
            if (s[i] == '-') i++
            if (i < s.length && s[i] == '0') i++ else if (digits() == 0) fail("bad number")
            if (i < s.length && s[i] == '.') { i++; if (digits() == 0) fail("bad fraction") }
            if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                i++
                if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                if (digits() == 0) fail("bad exponent")
            }
        }

        private fun literal(word: String) { if (!s.startsWith(word, i)) fail("bad literal"); i += word.length }

        /** Inside an object, before a member: name, colon. */
        private fun member() {
            ws()
            if (i >= s.length || s[i] != '"') fail("expected member name")
            val name = string(decode = true)!!
            if (!names[depth - 1]!!.add(name)) fail("duplicate member name")
            ws()
            if (i >= s.length || s[i] != ':') fail("expected ':'")
            i++
        }

        fun run() {
            ws()
            val root = if (arrayRoot) '[' else '{'
            if (i >= s.length || s[i] != root)
                fail(if (arrayRoot) "root must be an array" else "root must be an object")
            var expectValue = true
            while (true) {
                ws()
                if (expectValue) {
                    if (i >= s.length) fail("unexpected end")
                    when (s[i]) {
                        '{' -> {
                            push(true); i++; ws()
                            if (i < s.length && s[i] == '}') { i++; pop(); expectValue = false } else member()
                            continue
                        }
                        '[' -> {
                            push(false); i++; ws()
                            if (i < s.length && s[i] == ']') { i++; pop(); expectValue = false }
                            continue
                        }
                        '"' -> string(decode = false)
                        't' -> literal("true")
                        'f' -> literal("false")
                        'n' -> literal("null")
                        '-', in '0'..'9' -> number()
                        else -> fail("unexpected character")
                    }
                    expectValue = false
                } else {
                    if (depth == 0) break
                    if (i >= s.length) fail("unexpected end")
                    val c = s[i]
                    when {
                        c == ',' -> { i++; if (isObject[depth - 1]) member(); expectValue = true }
                        c == '}' && isObject[depth - 1] -> { i++; pop() }
                        c == ']' && !isObject[depth - 1] -> { i++; pop() }
                        else -> fail("expected ',' or close")
                    }
                }
            }
            while (i < s.length) {
                val c = s[i]
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u0000') i++ else fail("trailing content")
            }
        }
    }
}
