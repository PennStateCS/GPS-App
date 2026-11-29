package io.github.pennstatecs.geokit.models.glb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class BoundedJsonTest {
    private fun ok(text: String) = BoundedJson.parseObject(text, 1 shl 20)
    private fun bad(text: String, max: Int = 1 shl 20) = assertThrows(text, IllegalArgumentException::class.java) { BoundedJson.parseObject(text, max) }

    @Test fun `strings may contain brackets, braces, escaped quotes and escapes without affecting nesting`() {
        val j = ok("""{"a":"[{\"}]\\","b":"\u007B\u005b","c":[1,-0.5,2e3,-1E-2,0,true,false,null,{},[]],"d":"a/b\/c\b\f\n\r\t"}""")
        assertEquals("[{\"}]\\", j.getString("a")); assertEquals("{[", j.getString("b")); assertEquals(10, j.getJSONArray("c").length())
        val deepInString = "{\"s\":\"" + "[".repeat(10_000) + "\"}"
        assertEquals(10_000, ok(deepInString).getString("s").length)
    }

    @Test fun `nesting limit counts objects and arrays, exactly 128 accepted`() {
        ok("{\"x\":" + "[".repeat(127) + "]".repeat(127) + "}")
        bad("{\"x\":" + "[".repeat(128) + "]".repeat(128) + "}")
        bad("{\"x\":" + "{\"y\":".repeat(200_000) + "1" + "}".repeat(200_001))
    }

    @Test fun `non-standard syntax org-json would accept is rejected`() {
        for (t in listOf("{'a':1}", "{a:1}", "{\"a\":1,}", "{\"a\":[1,]}", "{\"a\":1;\"b\":2}", "{\"a\":1} x", "{\"a\":1}{}",
            "{\"a\":1 // c\n}", "{\"a\":1 /* c */}", "{\"a\":1 # c\n}", "{\"a\":01}", "{\"a\":.5}", "{\"a\":1.}", "{\"a\":+1}",
            "{\"a\":0x10}", "{\"a\":NaN}", "{\"a\":Infinity}", "{\"a\":\"\u0001\"}", "{\"a\":\"\\x\"}", "{\"a\":\"\\u12\"}", "{\"a\":\"open}",
            "[1]", "\"s\"", "", " ", "{", "{\"a\"}", "{\"a\":}", "{\"a\" 1}", "{,}", "{\"a\":tru}", "{\"a\":nul}"))
            bad(t)
    }

    @Test fun `duplicate member names are rejected, also when spelled with escapes`() {
        bad("""{"a":1,"a":2}"""); bad("""{"a":1,"\u0061":2}"""); bad("""{"o":{"k":1,"k":1}}""")
        ok("""{"a":{"a":1},"b":[{"a":1},{"a":2}]}""")   // same name in different objects is fine
    }

    @Test fun `trailing whitespace and NUL padding are accepted, size budget enforced`() {
        ok("{\"a\":1}   \u0000\u0000\n"); ok(" \r\n\t{\"a\":1}")
        bad("{\"a\":1}", max = 6); ok("{\"a\":1}".let { BoundedJson.validate(it, it.length); it })
    }
}
