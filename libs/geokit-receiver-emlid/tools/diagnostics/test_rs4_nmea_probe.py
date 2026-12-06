#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Stdlib-only tests for rs4_nmea_probe.py helpers. Run: python -I test_rs4_nmea_probe.py

Covers: checksum validation (incl. trailing content + non-hex), bounded line framing (incl.
run-on with no newline), non-ASCII counting (not silently dropped), argument validation, and the
five independent determinations derived by StreamAnalyzer.
"""
import argparse
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import rs4_nmea_probe as probe


def gga(quality="5"):
    body = f"GNGGA,230649.20,4118.399,N,07601.035,W,{quality},12,0.8,374.0,M,-33.1,M,2.0,1116"
    x = 0
    for ch in body.encode("ascii"):
        x ^= ch
    return f"${body}*{x:02X}"


class ChecksumTest(unittest.TestCase):
    def test_valid(self):
        self.assertTrue(probe.nmea_checksum_ok(gga()))

    def test_trailing_content_after_checksum(self):
        # A trailing CR or extra fields after the two hex digits must not break validation.
        self.assertTrue(probe.nmea_checksum_ok(gga() + "\r"))
        self.assertTrue(probe.nmea_checksum_ok(gga() + ",garbage"))

    def test_non_hex_checksum_is_invalid(self):
        line = gga()[:-2] + "ZZ"
        self.assertFalse(probe.nmea_checksum_ok(line))

    def test_corrupted_body_is_invalid(self):
        self.assertFalse(probe.nmea_checksum_ok(gga().replace("12", "99", 1)))

    def test_non_dollar_or_missing_star(self):
        self.assertFalse(probe.nmea_checksum_ok("GNGGA,no-dollar*7C"))
        self.assertFalse(probe.nmea_checksum_ok("$GNGGA,no-star"))


class FramerTest(unittest.TestCase):
    def test_splits_lines_across_chunks(self):
        f = probe.LineFramer()
        out = list(f.feed(b"$AAA*01\n$BB"))
        out += list(f.feed(b"B*02\n"))
        self.assertEqual([b"$AAA*01", b"$BBB*02"], out)

    def test_bounded_buffer_on_runon_without_newline(self):
        f = probe.LineFramer(max_line_bytes=1024)
        # 10 KB with no newline must NOT accumulate unbounded.
        produced = list(f.feed(b"x" * 10240))
        self.assertEqual(produced, [])
        self.assertLessEqual(len(f.buf), 1024)
        self.assertGreaterEqual(f.oversized_dropped, 1)

    def test_recovers_after_dropping_oversized(self):
        f = probe.LineFramer(max_line_bytes=16)
        list(f.feed(b"y" * 64))
        out = list(f.feed(b"zz\n$GOOD*00\n"))
        self.assertIn(b"$GOOD*00", out)


class NonAsciiTest(unittest.TestCase):
    def test_counts_and_replaces_non_ascii(self):
        text, n = probe.decode_counting_non_ascii(b"$GN\xffGGA*00")
        self.assertEqual(n, 1)
        self.assertIn("?", text)  # not silently dropped
        self.assertNotIn("�", text)

    def test_pure_ascii_counts_zero(self):
        text, n = probe.decode_counting_non_ascii(b"$GNGGA,1,2*7C")
        self.assertEqual(n, 0)
        self.assertEqual(text, "$GNGGA,1,2*7C")


class ArgValidationTest(unittest.TestCase):
    def _args(self, **kw):
        base = dict(host="192.168.1.50", port=9001, duration=30.0,
                    connect_timeout=5.0, read_timeout=5.0, raw_out=None)
        base.update(kw)
        return argparse.Namespace(**base)

    def test_valid(self):
        self.assertIsNone(probe.validate_args(self._args()))

    def test_empty_host(self):
        self.assertIsNotNone(probe.validate_args(self._args(host="  ")))

    def test_bad_port(self):
        self.assertIsNotNone(probe.validate_args(self._args(port=0)))
        self.assertIsNotNone(probe.validate_args(self._args(port=70000)))

    def test_nonpositive_duration(self):
        self.assertIsNotNone(probe.validate_args(self._args(duration=0)))
        self.assertIsNotNone(probe.validate_args(self._args(duration=-5)))

    def test_nonfinite_timeout(self):
        self.assertIsNotNone(probe.validate_args(self._args(connect_timeout=float("inf"))))
        self.assertIsNotNone(probe.validate_args(self._args(read_timeout=float("nan"))))


class DeterminationTest(unittest.TestCase):
    def test_valid_rtk_float_stream(self):
        a = probe.StreamAnalyzer()
        for _ in range(5):
            a.feed_line(gga("5"), now=0.0)
        self.assertEqual(a.valid_frames, 5)
        self.assertEqual(a.bad_checksum, 0)
        self.assertEqual(a.positioning_observations(), 5)
        self.assertEqual(a.rtk_state(), "RTK float")

    def test_rtk_fixed_wins_over_float(self):
        a = probe.StreamAnalyzer()
        a.feed_line(gga("5"), now=0.0)
        a.feed_line(gga("4"), now=0.1)
        self.assertEqual(a.rtk_state(), "RTK fixed")

    def test_connected_but_no_fix(self):
        a = probe.StreamAnalyzer()
        a.feed_line(gga("0"), now=0.0)
        self.assertEqual(a.positioning_observations(), 0)
        self.assertEqual(a.rtk_state(), "no fix (GGA quality 0/empty)")

    def test_bad_checksum_counted_separately_from_valid(self):
        a = probe.StreamAnalyzer()
        a.feed_line(gga("5"), now=0.0)
        a.feed_line("$GNGGA,bad*ZZ", now=0.1)
        self.assertEqual(a.valid_frames, 1)
        self.assertEqual(a.bad_checksum, 1)

    def test_non_dollar_line_counted(self):
        a = probe.StreamAnalyzer()
        a.feed_line("garbage line", now=0.0)
        self.assertEqual(a.non_dollar, 1)
        self.assertEqual(a.valid_frames, 0)

    def test_corrupt_line_recorded(self):
        a = probe.StreamAnalyzer()
        a.feed_line(gga("5"), non_ascii=2, now=0.0)
        self.assertEqual(a.non_ascii_bytes, 2)
        self.assertEqual(a.corrupt_lines, 1)

    def test_no_gga_reports_no_gga(self):
        a = probe.StreamAnalyzer()
        a.feed_line("$GNVTG,0.0,T,,M,0.0,N,0.0,K*00", now=0.0)
        self.assertEqual(a.rtk_state(), "no GGA seen")


if __name__ == "__main__":
    unittest.main()
