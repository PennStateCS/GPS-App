#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Stdlib-only tests for sanitize_capture.py. Run: python -I -m unittest test_sanitize_capture

Covers: no original-region coordinate survives, every checksum valid, every coordinate-bearing
sentence type handled, hemisphere + boundary (equator / date line / +-90 / +-180) cases, local
metric structure preserved, timestamps scrubbed but relative timing preserved, and that the
relocation cannot be reversed without the private --ref/--seed parameters.
"""
import math
import os
import sys
import unittest

# `python -I` implies `-P`/`-E`, so neither the script directory nor PYTHONPATH is on sys.path.
# Add this test's own (trusted) directory so the sibling tool under test can be imported.
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import sanitize_capture as sc


def body_of(sentence):
    return sentence[1:].split("*", 1)[0]


def checksum_ok(sentence):
    body, _, cs = sentence[1:].partition("*")
    x = 0
    for ch in body.encode("ascii", "ignore"):
        x ^= ch
    return f"{x:02X}" == cs.strip()[:2].upper()


def decimal_of(sentence, lat_idx, ns_idx, lon_idx, ew_idx):
    f = body_of(sentence).split(",")
    lat, _ = sc.parse_nmea_coord(f[lat_idx], f[ns_idx])
    lon, _ = sc.parse_nmea_coord(f[lon_idx], f[ew_idx])
    return lat, lon


def new_sanitizer(ref_lat=39.5, ref_lon=-98.35, seed="unit-test-seed", ref_alt=300.0, ref_geoid=-29.0):
    return sc.Sanitizer(
        ref_lat=ref_lat, ref_lon=ref_lon, ref_alt=ref_alt, ref_geoid=ref_geoid, seed=seed,
        synth_start_sod=43200.0, synth_date=("01", "01", "20"),
    )


# A small "real" capture near ~41.3 N / 76.0 W (the kind of region the privacy audit flagged).
REAL_GGA = "$GNGGA,133045.20,4118.3990546,N,07601.0359618,W,5,12,0.8,374.038,M,-33.1,M,2.0,1116*XX"
REAL_RMC = "$GNRMC,133045.20,A,4118.3990546,N,07601.0359618,W,0.02,0.0,051226,,,R*XX"
REAL_GLL = "$GNGLL,4118.3990546,N,07601.0359618,W,133045.20,A,R*XX"
REAL_GNS = "$GNGNS,133045.20,4118.3990546,N,07601.0359618,W,RRRR,12,0.8,374.0,-33.1,2.0,1116*XX"
REAL_EBP = "$GNEBP,4115.9000000,N,07601.5000000,W,374.038,M*XX"  # base ~south of the rover
REAL_GST = "$GNGST,133045.20,33.000,,,,0.010,0.010,0.016*XX"
REAL_ZDA = "$GNZDA,133045.20,05,12,2026,00,00*XX"
REAL_GSA = "$GPGSA,A,3,01,02,03,,,,,,,,,,1.8,0.8,1.6*XX"


class CoordHandlingTest(unittest.TestCase):
    def setUp(self):
        self.lines = [REAL_GGA, REAL_RMC, REAL_GLL, REAL_GNS, REAL_EBP, REAL_GST, REAL_ZDA, REAL_GSA]
        self.san = new_sanitizer()
        self.out = sc.sanitize_lines(self.lines, self.san)

    def test_every_output_checksum_valid(self):
        for s in self.out:
            self.assertTrue(checksum_ok(s), f"bad checksum: {s}")

    def test_all_coord_types_relocated(self):
        # GGA, RMC, GLL, GNS, EBP each carry a coordinate -> 5 relocations.
        self.assertEqual(self.san.stats["coord_relocated"], 5)

    def test_no_original_region_coordinate_survives(self):
        # The real site is ~41 N / ~ -76 W. Nothing near that may appear in the output.
        for s in self.out:
            f = body_of(s).split(",")
            for i, v in enumerate(f):
                if v.strip().upper() in sc._NSEW:
                    continue
                if sc._COORD_RE.match(v.strip()):
                    hemi = f[i + 1] if i + 1 < len(f) else ""
                    dec, _ = sc.parse_nmea_coord(v.strip(), hemi)
                    if dec is None:
                        continue
                    # No value within 0.5 deg of the original 41.30.. N or 76.01.. W.
                    self.assertFalse(abs(abs(dec) - 41.306) < 0.5,
                                     f"latitude near the real site leaked: {s}")
                    self.assertFalse(abs(abs(dec) - 76.017) < 0.5,
                                     f"longitude near the real site leaked: {s}")

    def test_output_coords_near_synthetic_reference(self):
        for s in self.out:
            tag = sc.split_tag(body_of(s))
            spec = sc.COORD_SPECS.get(tag)
            if not spec:
                continue
            lat, lon = decimal_of(s, spec["lat"], spec["ns"], spec["lon"], spec["ew"])
            if lat is None:
                continue
            self.assertLess(abs(lat - 39.5), 0.5, f"lat not near synthetic ref: {s}")
            self.assertLess(abs(lon - (-98.35)), 0.5, f"lon not near synthetic ref: {s}")

    def test_non_coord_sentences_pass_through_structurally(self):
        tags = [sc.split_tag(body_of(s)) for s in self.out]
        self.assertIn("GST", tags)
        self.assertIn("ZDA", tags)
        self.assertIn("GSA", tags)


class MetricStructureTest(unittest.TestCase):
    """A rigid relocation must preserve metre distances between points (rover<->base baseline)."""

    def _distance_m(self, lat1, lon1, lat2, lon2, lat_ref):
        dn = (lat2 - lat1) * sc.metres_per_deg_lat(lat_ref)
        de = (lon2 - lon1) * sc.metres_per_deg_lon(lat_ref)
        return math.hypot(dn, de)

    def test_rover_to_base_baseline_preserved(self):
        san = new_sanitizer()
        out = sc.sanitize_lines([REAL_GGA, REAL_EBP], san)
        gga, ebp = out[0], out[1]
        # original baseline (rover GGA vs base EBP)
        r_lat, r_lon = sc.parse_nmea_coord("4118.3990546", "N")[0], sc.parse_nmea_coord("07601.0359618", "W")[0]
        b_lat, b_lon = sc.parse_nmea_coord("4115.9000000", "N")[0], sc.parse_nmea_coord("07601.5000000", "W")[0]
        orig = self._distance_m(r_lat, r_lon, b_lat, b_lon, r_lat)
        nr = decimal_of(gga, 2, 3, 4, 5)
        nb = decimal_of(ebp, 1, 2, 3, 4)
        new = self._distance_m(nr[0], nr[1], nb[0], nb[1], nr[0])
        self.assertLess(abs(orig - new), 0.05, f"baseline changed: {orig:.3f} -> {new:.3f} m")

    def test_decimal_precision_preserved(self):
        san = new_sanitizer()
        out = sc.sanitize_lines([REAL_GGA], san)
        f = body_of(out[0]).split(",")
        self.assertEqual(len(f[2].split(".")[1]), len("3990546"))  # lat minutes decimals
        self.assertEqual(len(f[4].split(".")[1]), len("0359618"))  # lon minutes decimals


class HemisphereBoundaryTest(unittest.TestCase):
    def test_southern_and_eastern_hemispheres(self):
        # A reference in the southern + eastern hemisphere must emit S and E.
        san = new_sanitizer(ref_lat=-33.86, ref_lon=151.21, seed="s")
        out = sc.sanitize_lines([REAL_GGA, REAL_EBP], san)
        f = body_of(out[0]).split(",")
        self.assertIn(f[3], ("N", "S"))
        self.assertIn(f[5], ("E", "W"))
        lat, lon = decimal_of(out[0], 2, 3, 4, 5)
        self.assertLess(lat, 0)   # southern
        self.assertGreater(lon, 0)  # eastern

    def test_normalize_date_line(self):
        lat, lon = sc.normalize_geographic(10.0, 181.0)
        self.assertAlmostEqual(lon, -179.0, places=6)
        lat, lon = sc.normalize_geographic(10.0, -181.0)
        self.assertAlmostEqual(lon, 179.0, places=6)

    def test_normalize_pole_crossing(self):
        lat, lon = sc.normalize_geographic(91.0, 10.0)
        self.assertAlmostEqual(lat, 89.0, places=6)
        self.assertAlmostEqual(lon, -170.0, places=6)  # lon flips 180 across the pole
        lat, lon = sc.normalize_geographic(-91.0, 10.0)
        self.assertAlmostEqual(lat, -89.0, places=6)

    def test_equator_sign(self):
        s, _ = sc.format_nmea_coord(-0.0001, is_lon=False, decimals=7)
        self.assertEqual(_hemi_of(sc.format_nmea_coord(0.0001, False, 7)), "N")
        self.assertEqual(_hemi_of(sc.format_nmea_coord(-0.0001, False, 7)), "S")

    def test_roundtrip_coord_parse_format(self):
        for dec in (41.30665091, -41.30665091, 0.5, -0.5, 179.9, -179.9):
            is_lon = abs(dec) > 90
            s, hemi = sc.format_nmea_coord(dec, is_lon, 7)
            back, _ = sc.parse_nmea_coord(s, hemi)
            self.assertAlmostEqual(back, dec, places=5, msg=f"{dec} -> {s},{hemi} -> {back}")


def _hemi_of(coord_hemi):
    return coord_hemi[1]


class UnknownSentenceTest(unittest.TestCase):
    def test_unknown_coord_bearing_is_stripped(self):
        # A fabricated proprietary sentence carrying a hemisphere field must NOT pass through.
        san = new_sanitizer()
        unknown = "$PXYZ,4118.3990546,N,07601.0359618,W,extra*XX"
        out = sc.sanitize_lines([REAL_GGA, unknown], san)
        self.assertEqual(san.stats["stripped_unknown_coord"], 1)
        self.assertTrue(all("PXYZ" not in s for s in out))

    def test_unknown_non_coord_passes_through_reported(self):
        san = new_sanitizer()
        unknown = "$PABC,1,2,3,hello*XX"
        out = sc.sanitize_lines([REAL_GGA, unknown], san)
        self.assertEqual(san.stats["passthrough_unknown"], 1)
        self.assertIn("PABC", san.unknown_tags)
        self.assertTrue(any("PABC" in s for s in out))

    def test_known_coord_without_relocation_spec_is_stripped(self):
        san = new_sanitizer()
        ggk = "$GNGGK,133045.20,051226,4118.3990546,N,07601.0359618,W,5,12,1.0,EHT374.0,M*XX"
        out = sc.sanitize_lines([REAL_GGA, ggk], san)
        self.assertEqual(san.stats["stripped_known_coord_unhandled"], 1)
        self.assertTrue(all("GGK" not in s for s in out))


class TimestampTest(unittest.TestCase):
    def test_absolute_time_scrubbed_relative_preserved(self):
        # Two GGA 1.00 s apart; after scrubbing the first is at the synthetic start and the delta holds.
        g1 = "$GNGGA,133045.00,4118.3990546,N,07601.0359618,W,5,12,0.8,374.0,M,-33.1,M,2.0,1116*XX"
        g2 = "$GNGGA,133046.00,4118.3990600,N,07601.0359700,W,5,12,0.8,374.0,M,-33.1,M,2.0,1116*XX"
        san = new_sanitizer()
        out = sc.sanitize_lines([g1, g2], san)
        t1, _ = sc.parse_tod_seconds(body_of(out[0]).split(",")[1])
        t2, _ = sc.parse_tod_seconds(body_of(out[1]).split(",")[1])
        self.assertAlmostEqual(t1, 43200.0, places=2)   # synthetic start 12:00:00
        self.assertAlmostEqual(t2 - t1, 1.0, places=2)   # relative spacing kept
        self.assertNotIn("133045", body_of(out[0]))      # original wall-clock gone

    def test_date_replaced_in_rmc_and_zda(self):
        san = new_sanitizer()
        out = sc.sanitize_lines([REAL_GGA, REAL_RMC, REAL_ZDA], san)
        rmc = next(s for s in out if sc.split_tag(body_of(s)) == "RMC")
        zda = next(s for s in out if sc.split_tag(body_of(s)) == "ZDA")
        self.assertEqual(body_of(rmc).split(",")[9], "010120")   # synthetic ddmmyy
        self.assertNotIn("2026", zda)
        self.assertEqual(body_of(zda).split(",")[4], "2020")


class NonReversibilityTest(unittest.TestCase):
    def test_different_seed_gives_different_cloud(self):
        a = sc.sanitize_lines([REAL_GGA, REAL_EBP], new_sanitizer(seed="alpha"))
        b = sc.sanitize_lines([REAL_GGA, REAL_EBP], new_sanitizer(seed="beta"))
        self.assertNotEqual(a, b, "seed must change the relocated orientation")

    def test_different_reference_gives_different_cloud(self):
        a = sc.sanitize_lines([REAL_GGA], new_sanitizer(ref_lat=39.5, ref_lon=-98.35))
        b = sc.sanitize_lines([REAL_GGA], new_sanitizer(ref_lat=10.0, ref_lon=20.0))
        self.assertNotEqual(a, b)

    def test_cannot_recover_original_from_output_alone(self):
        # Without the private anchor/ref/seed, the output discloses only the synthetic region.
        san = new_sanitizer()
        out = sc.sanitize_lines([REAL_GGA], san)
        lat, lon = decimal_of(out[0], 2, 3, 4, 5)
        # Output is near the synthetic reference, never near the ~41/-76 original.
        self.assertGreater(abs(abs(lat) - 41.306), 0.5)
        self.assertGreater(abs(abs(lon) - 76.017), 0.5)

    def test_output_contains_no_reference_or_seed(self):
        # The emitted text must not embed the relocation parameters anywhere.
        san = new_sanitizer(ref_lat=39.5, ref_lon=-98.35, seed="secretseed")
        out = "\n".join(sc.sanitize_lines([REAL_GGA, REAL_RMC], san))
        self.assertNotIn("secretseed", out)
        self.assertNotIn("39.5", out)
        self.assertNotIn("98.35", out)


if __name__ == "__main__":
    unittest.main()
