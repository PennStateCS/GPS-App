package io.github.pennstatecs.geokit.gnss.nmea.parse

/** Structural / checksum verdict for one NMEA line ([NmeaFraming.check]). */
public enum class NmeaFrameStatus {
    /** Well framed and the checksum matches. */
    VALID,
    /** Well framed but the checksum does not match. */
    CHECKSUM_MISMATCH,
    /** Not a well-framed sentence (see [NmeaFraming.check]); its checksum is not evaluated. */
    MALFORMED,
}

/**
 * Strict, text-only NMEA 0183 framing: what a line *is* before any parser looks at it. Independent of [NmeaRegistry]
 * (whose own checks are deliberately more lenient for live streams), so raw recording, stream statistics and probes
 * can judge a line without depending on semantic parsing. Never modifies or allocates more than the address.
 *
 * The layers callers can tell apart:
 * 1. structurally valid ([check] != MALFORMED),
 * 2. checksum-valid ([check] == VALID),
 * 3. recognised by a registered parser (ask the injected [NmeaRegistry]),
 * 4. carrying a usable position / explicitly reporting none (the parsed sentence's fields).
 */
public object NmeaFraming {

    /**
     * Strict framing check:
     * - MALFORMED: shorter than 4 characters, not `$`-prefixed, any character outside printable ASCII (0x20..0x7E),
     *   no `*` exactly three characters from the end, no address before it, or a non-hex checksum digit;
     * - otherwise XOR of the characters between `$` and the last `*`, compared with the two hex digits after it.
     */
    public fun check(line: String): NmeaFrameStatus {
        if (line.length < 4 || line[0] != '$') return NmeaFrameStatus.MALFORMED
        for (c in line) if (c < ' ' || c > '~') return NmeaFrameStatus.MALFORMED
        val star = line.lastIndexOf('*')
        if (star < 2 || star != line.length - 3) return NmeaFrameStatus.MALFORMED
        val hi = hex(line[star + 1])
        val lo = hex(line[star + 2])
        if (hi < 0 || lo < 0) return NmeaFrameStatus.MALFORMED
        var sum = 0
        for (i in 1 until star) sum = sum xor line[i].code
        return if (sum == hi * 16 + lo) NmeaFrameStatus.VALID else NmeaFrameStatus.CHECKSUM_MISMATCH
    }

    /** The address field (between `$` and the first `,` or `*`), or null when the line does not start with `$`. */
    public fun address(line: String): String? {
        if (line.isEmpty() || line[0] != '$') return null
        var end = 1
        while (end < line.length && line[end] != ',' && line[end] != '*') end++
        return line.substring(1, end)
    }

    /**
     * Talker-agnostic sentence formatter of a standard `$ttSSS` address (`$GNGGA`, `$GPGGA` → "GGA"); null for a
     * proprietary (`$P…`) or non-standard address. Vendor formatters are returned like any other (callers decide
     * what they mean).
     */
    public fun formatter(line: String): String? {
        val address = address(line) ?: return null
        if (address.length != 5 || address[0] == 'P') return null
        return address.substring(2)
    }

    private fun hex(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'A'..'F' -> c - 'A' + 10
        in 'a'..'f' -> c - 'a' + 10
        else -> -1
    }
}
