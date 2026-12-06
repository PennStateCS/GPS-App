#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Sanitize a real Emlid Reach NMEA capture into a committable regression fixture (stdlib only).

Why
---
A raw capture carries the operator's real rover position and, in the Emlid ``EBP`` sentence, the
real RTK base position. Neither must ever be committed. This tool relocates the whole observation
cloud to an *unrelated* synthetic reference so the fixture keeps the **local metric structure** a
regression test needs (per-epoch jitter, precision, rover<->base baseline length, relative timing)
while disclosing **nothing** about where or when the capture was taken.

How (and why it is not reversible)
----------------------------------
The previous version shifted every coordinate by a committed whole-degree offset. That was
trivially reversible: anyone with the repo added the offset back. This version instead:

  1. Picks the capture's *original anchor* = the first valid lat/lon seen. This value is computed at
     run time from the raw input and is **never stored or printed**.
  2. Converts every coordinate to a local East/North/Up vector **in metres** relative to that anchor
     (local tangent plane; WGS84 metres-per-degree). Metre distances between any two points are
     therefore preserved.
  3. Rotates that cloud about the vertical axis by an angle derived from a required ``--seed``. A
     rotation is an isometry: every inter-point distance (and the cloud's shape) is preserved, but
     the absolute bearing/orientation is scrambled.
  4. Re-plants the rotated cloud at a required synthetic reference (``--ref-lat/--ref-lon``), using
     that reference's own metres-per-degree so the metre distances survive the move.
  5. Shifts every absolute timestamp so the first one becomes a fixed synthetic start, preserving
     inter-sentence timing; replaces every absolute date with a fixed synthetic date.
  6. Recomputes every checksum.

Reversing the relocation needs three secrets that are **never written anywhere**: the original
anchor (derived from the uncommitted raw capture), the rotation angle (from ``--seed``) and the
synthetic reference. Knowing any one of them is not enough. There are no revealing argparse
defaults, and the tool prints only aggregate counts -- never a coordinate, a reference, a seed or
an offset.

Every coordinate-bearing sentence type is audited explicitly (GGA, GNS, RMC, GLL, EBP). A sentence
type this tool does not recognise is **stripped** if it looks coordinate-bearing (any N/S/E/W
hemisphere field), and otherwise passed through with a recomputed checksum and reported -- it is
never silently emitted with original coordinates.

Preserved (to sub-mm over typical survey extents):
  * horizontal distance between any two points (rover jitter, rover<->base baseline length);
  * vertical differences (height jitter, rover<->base height offset);
  * decimal precision of every lat/lon/altitude (same digit count as the input);
  * relative timing of every sentence (exact, except across a 24 h wrap).

Changed on purpose (not recoverable without the secret parameters):
  * absolute position (relocated to the synthetic reference);
  * absolute bearing/orientation of the cloud (rotated by the seed angle) -- azimuths in the fixture
    are NOT the real ones;
  * absolute timestamps and dates (shifted / replaced);
  * absolute altitude and geoid separation (re-anchored to fixed synthetic constants).

Approximated: a local-tangent-plane relocation introduces < ~1 mm of distortion per km of extent --
negligible for a structural fixture.

Usage (run with -I so a planted module on the path cannot be imported)
----------------------------------------------------------------------
    python -I sanitize_capture.py --in raw.nmea --out fixture.nmea \
        --ref-lat 39.5 --ref-lon -98.35 --seed "pick-a-private-string"

``--ref-lat``/``--ref-lon`` and ``--seed`` are required and must be kept private (do NOT commit them,
and do NOT record them in the fixture README). Choose a reference on land, away from the poles and
the date line, in a region unrelated to the real site.
"""
from __future__ import annotations

import argparse
import hashlib
import math
import re
import sys

# ---------------------------------------------------------------------------
# WGS84 metres-per-degree (empirical, good to << 1 m; adequate for a fixture).
# ---------------------------------------------------------------------------

def metres_per_deg_lat(lat_deg: float) -> float:
    phi = math.radians(lat_deg)
    return (111132.92 - 559.82 * math.cos(2 * phi) + 1.175 * math.cos(4 * phi)
            - 0.0023 * math.cos(6 * phi))


def metres_per_deg_lon(lat_deg: float) -> float:
    phi = math.radians(lat_deg)
    val = (111412.84 * math.cos(phi) - 93.5 * math.cos(3 * phi)
           + 0.118 * math.cos(5 * phi))
    # Guard against a degenerate reference exactly at a pole (cos -> 0).
    return val if abs(val) > 1e-6 else 1e-6


def seed_angle(seed: str) -> float:
    """Deterministic rotation angle in [0, 2*pi) from an arbitrary seed string."""
    digest = hashlib.sha256(seed.encode("utf-8")).digest()
    frac = int.from_bytes(digest[:8], "big") / 2.0 ** 64
    return frac * 2.0 * math.pi


def normalize_geographic(lat: float, lon: float):
    """Normalize to lat in [-90, 90], lon in (-180, 180], handling pole/date-line crossings."""
    lat = (lat + 180.0) % 360.0 - 180.0  # [-180, 180)
    if lat > 90.0:
        lat = 180.0 - lat
        lon += 180.0
    elif lat < -90.0:
        lat = -180.0 - lat
        lon += 180.0
    lon = (lon + 180.0) % 360.0 - 180.0  # [-180, 180)
    if lon == -180.0:
        lon = 180.0
    return lat, lon


# ---------------------------------------------------------------------------
# NMEA coordinate / number parsing and formatting (precision-preserving).
# ---------------------------------------------------------------------------

_COORD_RE = re.compile(r"^\d{3,5}\.\d+$")  # D?DDMM.mmmm : >=1 degree digit + 2 minute digits
_NSEW = {"N", "S", "E", "W"}


def parse_nmea_coord(value: str, hemi: str):
    """``ddmm.mmmm`` / ``dddmm.mmmm`` + hemisphere -> (signed decimal degrees, decimal_places).

    Returns (None, 0) when the field is blank or not a coordinate.
    """
    if not value or "." not in value:
        return None, 0
    dot = value.index(".")
    if dot < 3:  # need at least 1 degree digit + 2 minute digits before the dot
        return None, 0
    try:
        degrees = int(value[:dot - 2])
        minutes = float(value[dot - 2:])
    except ValueError:
        return None, 0
    decimals = len(value) - dot - 1
    deg = degrees + minutes / 60.0
    if hemi and hemi.upper() in ("S", "W"):
        deg = -deg
    return deg, decimals


def format_nmea_coord(decimal_deg: float, is_lon: bool, decimals: int):
    """Signed decimal degrees -> (``ddmm.mmmm`` / ``dddmm.mmmm``, hemisphere) with `decimals` places."""
    hemi = ("E" if decimal_deg >= 0 else "W") if is_lon else ("N" if decimal_deg >= 0 else "S")
    v = abs(decimal_deg)
    degrees = int(v)
    minutes = (v - degrees) * 60.0
    # Round minutes to the requested precision; a round up to 60 carries into the degrees.
    minutes = round(minutes, decimals)
    if minutes >= 60.0:
        minutes -= 60.0
        degrees += 1
    deg_width = 3 if is_lon else 2
    # minutes field: 2 integer digits + '.' + `decimals`
    min_width = 2 + (1 + decimals if decimals > 0 else 0)
    coord = f"{degrees:0{deg_width}d}{minutes:0{min_width}.{decimals}f}"
    return coord, hemi


def shift_number(value: str, delta: float):
    """Add `delta` to a numeric NMEA field, preserving its decimal-place count. Blank stays blank."""
    if not value:
        return value
    try:
        num = float(value)
    except ValueError:
        return value
    decimals = len(value.split(".", 1)[1]) if "." in value else 0
    return f"{num + delta:.{decimals}f}"


# ---------------------------------------------------------------------------
# Time-of-day handling (preserve relative timing; scrub the absolute value).
# ---------------------------------------------------------------------------

def parse_tod_seconds(t: str):
    """``hhmmss`` or ``hhmmss.ss`` -> (seconds-of-day, decimal_places), or (None, 0)."""
    if not t or len(t) < 6:
        return None, 0
    try:
        hh = int(t[0:2]); mm = int(t[2:4]); ss = float(t[4:])
    except ValueError:
        return None, 0
    decimals = len(t.split(".", 1)[1]) if "." in t else 0
    return hh * 3600 + mm * 60 + ss, decimals


def format_tod_seconds(sec: float, decimals: int) -> str:
    sec = sec % 86400.0
    hh = int(sec // 3600)
    rem = sec - hh * 3600
    mm = int(rem // 60)
    ss = rem - mm * 60
    ss_width = 2 + (1 + decimals if decimals > 0 else 0)
    out = f"{hh:02d}{mm:02d}{ss:0{ss_width}.{decimals}f}"
    return out


# ---------------------------------------------------------------------------
# Sentence specifications. Field indices are into body.split(",") where f[0] is
# the talker+tag (e.g. "GNGGA"), so f[1] is the first data field.
# ---------------------------------------------------------------------------

# Coordinate-bearing sentences we understand and relocate.
COORD_SPECS = {
    "GGA": {"lat": 2, "ns": 3, "lon": 4, "ew": 5, "time": [1], "alt": [9], "geoid": [11]},
    "GNS": {"lat": 2, "ns": 3, "lon": 4, "ew": 5, "time": [1], "alt": [9], "geoid": [10]},
    "RMC": {"lat": 3, "ns": 4, "lon": 5, "ew": 6, "time": [1], "date": [9]},
    "GLL": {"lat": 1, "ns": 2, "lon": 3, "ew": 4, "time": [5]},
    "EBP": {"lat": 1, "ns": 2, "lon": 3, "ew": 4, "alt": [5]},  # Emlid base position (no time field)
}

# Recognised sentences with NO lat/lon (time/date scrubbed where present, otherwise untouched).
TIME_SPECS = {
    "GST": {"time": [1]},
    "ZDA": {"time": [1], "date_dmy": [2, 3, 4]},  # day, month, year
    "ETC": {"time": [1]},                          # Emlid tilt, time-of-fix only
    "GSA": {},
    "GSV": {},
    "VTG": {},
    "GRS": {"time": [1]},
}

# Sentences that MUST never reach the pass-through branch because they carry coordinates we are not
# relocating; listing them makes the fail-closed path explicit for known-but-unhandled coord types.
KNOWN_COORD_NO_RELOCATE = {"GGK"}


def split_tag(body: str) -> str:
    """'GNGGA,...' -> 'GGA' ; '$PFOO,...' body 'PFOO' -> 'PFOO' (proprietary, kept whole)."""
    first = body.split(",", 1)[0]
    if len(first) >= 5 and first[:2].isalpha():
        return first[2:]
    return first


def looks_coordinate_bearing(fields) -> bool:
    """A bare N/S/E/W hemisphere field is a strong signal of an (unhandled) coordinate."""
    for val in fields[1:]:
        if val.strip().upper() in _NSEW:
            return True
    return False


# ---------------------------------------------------------------------------
# Checksum.
# ---------------------------------------------------------------------------

def checksum(body: str) -> str:
    x = 0
    for ch in body.encode("ascii", "ignore"):
        x ^= ch
    return f"{x:02X}"


# ---------------------------------------------------------------------------
# Transform context carrying the (secret, in-memory only) relocation parameters.
# ---------------------------------------------------------------------------

class Sanitizer:
    def __init__(self, ref_lat, ref_lon, ref_alt, ref_geoid, seed,
                 synth_start_sod, synth_date):
        self.ref_lat = ref_lat
        self.ref_lon = ref_lon
        self.ref_alt = ref_alt
        self.ref_geoid = ref_geoid
        self.theta = seed_angle(seed)
        self.synth_start_sod = synth_start_sod
        self.synth_date = synth_date  # (dd, mm, yy) strings
        # Discovered in pass 1 (never emitted):
        self.anchor_lat = None
        self.anchor_lon = None
        self.anchor_alt = 0.0
        self.anchor_geoid = 0.0
        self.first_tod = None
        self.stats = {
            "coord_relocated": 0,
            "time_scrubbed": 0,
            "date_scrubbed": 0,
            "stripped_unknown_coord": 0,
            "passthrough_unknown": 0,
            "stripped_known_coord_unhandled": 0,
        }
        self.unknown_tags = set()

    # ---- relocation maths ----

    def relocate(self, lat, lon, alt):
        """Original (lat, lon, alt) -> synthetic (lat, lon, alt), metres-preserving + seed rotation."""
        dn = (lat - self.anchor_lat) * metres_per_deg_lat(self.anchor_lat)
        de = (lon - self.anchor_lon) * metres_per_deg_lon(self.anchor_lat)
        du = (alt - self.anchor_alt) if alt is not None else None
        c, s = math.cos(self.theta), math.sin(self.theta)
        de_r = de * c - dn * s
        dn_r = de * s + dn * c
        new_lat = self.ref_lat + dn_r / metres_per_deg_lat(self.ref_lat)
        new_lon = self.ref_lon + de_r / metres_per_deg_lon(self.ref_lat)
        new_lat, new_lon = normalize_geographic(new_lat, new_lon)
        new_alt = (self.ref_alt + du) if du is not None else None
        return new_lat, new_lon, new_alt

    # ---- pass 1: discover anchors ----

    def observe(self, body: str) -> None:
        fields = body.split(",")
        tag = split_tag(body)
        spec = COORD_SPECS.get(tag)
        if spec is not None:
            lat, _ = parse_nmea_coord(_get(fields, spec["lat"]), _get(fields, spec["ns"]))
            lon, _ = parse_nmea_coord(_get(fields, spec["lon"]), _get(fields, spec["ew"]))
            if lat is not None and lon is not None and self.anchor_lat is None:
                self.anchor_lat, self.anchor_lon = lat, lon
                alt = _finite(_get(fields, spec.get("alt", [None])[0]))
                if alt is not None:
                    self.anchor_alt = alt
                geoid = _finite(_get(fields, spec.get("geoid", [None])[0]))
                if geoid is not None:
                    self.anchor_geoid = geoid
        # First time-of-day from any time-bearing sentence.
        if self.first_tod is None:
            for spec_map in (COORD_SPECS, TIME_SPECS):
                sp = spec_map.get(tag)
                if sp and "time" in sp:
                    sec, _ = parse_tod_seconds(_get(fields, sp["time"][0]))
                    if sec is not None:
                        self.first_tod = sec
                    break

    # ---- pass 2: transform one sentence ----

    def transform(self, body: str):
        """Return the sanitized sentence body (no leading '$', no checksum), or None to drop it."""
        fields = body.split(",")
        tag = split_tag(body)

        if tag in COORD_SPECS:
            self._apply_time(fields, COORD_SPECS[tag])
            self._apply_coords(fields, COORD_SPECS[tag])
            return ",".join(fields)

        if tag in TIME_SPECS:
            self._apply_time(fields, TIME_SPECS[tag])
            return ",".join(fields)

        if tag in KNOWN_COORD_NO_RELOCATE:
            # Known to carry coordinates but we have no relocation spec -> never emit.
            self.stats["stripped_known_coord_unhandled"] += 1
            return None

        # Unknown sentence type: fail closed on anything that looks coordinate-bearing.
        self.unknown_tags.add(tag)
        if looks_coordinate_bearing(fields):
            self.stats["stripped_unknown_coord"] += 1
            return None
        self.stats["passthrough_unknown"] += 1
        return ",".join(fields)

    def _apply_coords(self, fields, spec):
        lat, lat_dec = parse_nmea_coord(_get(fields, spec["lat"]), _get(fields, spec["ns"]))
        lon, lon_dec = parse_nmea_coord(_get(fields, spec["lon"]), _get(fields, spec["ew"]))
        if lat is None or lon is None:
            return
        alt = _finite(_get(fields, spec.get("alt", [None])[0])) if "alt" in spec else None
        new_lat, new_lon, new_alt = self.relocate(lat, lon, alt)
        lat_str, ns = format_nmea_coord(new_lat, is_lon=False, decimals=lat_dec)
        lon_str, ew = format_nmea_coord(new_lon, is_lon=True, decimals=lon_dec)
        _set(fields, spec["lat"], lat_str)
        _set(fields, spec["ns"], ns)
        _set(fields, spec["lon"], lon_str)
        _set(fields, spec["ew"], ew)
        if "alt" in spec and new_alt is not None:
            _set(fields, spec["alt"][0], shift_number(_get(fields, spec["alt"][0]),
                                                       (self.ref_alt - self.anchor_alt)))
        if "geoid" in spec:
            g = _get(fields, spec["geoid"][0])
            if g:
                _set(fields, spec["geoid"][0],
                     shift_number(g, (self.ref_geoid - self.anchor_geoid)))
        self.stats["coord_relocated"] += 1

    def _apply_time(self, fields, spec):
        if "time" in spec:
            idx = spec["time"][0]
            sec, dec = parse_tod_seconds(_get(fields, idx))
            if sec is not None and self.first_tod is not None:
                shifted = sec - self.first_tod + self.synth_start_sod
                _set(fields, idx, format_tod_seconds(shifted, dec))
                self.stats["time_scrubbed"] += 1
        if "date" in spec:  # RMC ddmmyy
            idx = spec["date"][0]
            if _get(fields, idx):
                dd, mm, yy = self.synth_date
                _set(fields, idx, f"{dd}{mm}{yy}")
                self.stats["date_scrubbed"] += 1
        if "date_dmy" in spec:  # ZDA day, month, year (year 4-digit)
            d_i, m_i, y_i = spec["date_dmy"]
            dd, mm, yy = self.synth_date
            if _get(fields, d_i):
                _set(fields, d_i, dd)
            if _get(fields, m_i):
                _set(fields, m_i, mm)
            if _get(fields, y_i):
                _set(fields, y_i, f"20{yy}")
            self.stats["date_scrubbed"] += 1


def _get(fields, idx):
    if idx is None or idx < 0 or idx >= len(fields):
        return ""
    return fields[idx]


def _set(fields, idx, value):
    if 0 <= idx < len(fields):
        fields[idx] = value


def _finite(value):
    if not value:
        return None
    try:
        f = float(value)
    except ValueError:
        return None
    return f if math.isfinite(f) else None


# ---------------------------------------------------------------------------
# Driver.
# ---------------------------------------------------------------------------

def sanitize_lines(lines, sanitizer: Sanitizer):
    """Two-pass sanitize of an iterable of raw strings. Returns the list of output sentences."""
    sentences = [ln.strip() for ln in lines]
    sentences = [s for s in sentences if s.startswith("$")]
    bodies = [s[1:].split("*", 1)[0] for s in sentences]

    for body in bodies:  # pass 1: discover anchors (no output)
        sanitizer.observe(body)

    out = []
    for body in bodies:  # pass 2: transform
        new_body = sanitizer.transform(body)
        if new_body is None:
            continue
        out.append(f"${new_body}*{checksum(new_body)}")
    return out


def _parse_synth_date(ddmmyy: str):
    if not re.fullmatch(r"\d{6}", ddmmyy):
        raise argparse.ArgumentTypeError("synthetic date must be 6 digits ddmmyy")
    return ddmmyy[0:2], ddmmyy[2:4], ddmmyy[4:6]


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(
        description="Relocate a Reach NMEA capture to an unrelated synthetic reference (non-reversible).")
    ap.add_argument("--in", dest="inp", required=True, help="Raw capture path.")
    ap.add_argument("--out", required=True, help="Sanitized fixture path.")
    ap.add_argument("--ref-lat", type=float, required=True,
                    help="Synthetic reference latitude, decimal degrees (keep private; do NOT commit).")
    ap.add_argument("--ref-lon", type=float, required=True,
                    help="Synthetic reference longitude, decimal degrees (keep private; do NOT commit).")
    ap.add_argument("--ref-alt", type=float, default=0.0,
                    help="Synthetic reference orthometric height, metres (default 0).")
    ap.add_argument("--ref-geoid", type=float, default=0.0,
                    help="Synthetic geoid separation to re-anchor onto, metres (default 0).")
    ap.add_argument("--seed", required=True,
                    help="Private seed string driving the cloud rotation (keep private; do NOT commit).")
    ap.add_argument("--synth-start-time", default="120000",
                    help="Synthetic first time-of-day hhmmss (default 120000).")
    ap.add_argument("--synth-date", type=_parse_synth_date, default="010120",
                    help="Synthetic date ddmmyy stamped onto RMC/ZDA (default 010120).")
    ap.add_argument("--strip-tsv", action="store_true",
                    help="Input lines are '<ms>\\t<sentence>'; keep only the sentence.")
    ap.add_argument("--max-lines", type=int, default=0, help="Cap output sentences (0 = no cap).")
    args = ap.parse_args(argv)

    # Validate the synthetic reference and times.
    if not (-90.0 <= args.ref_lat <= 90.0) or not (-180.0 <= args.ref_lon <= 180.0):
        print("ERROR: --ref-lat/--ref-lon out of range", file=sys.stderr)
        return 2
    start_sec, _ = parse_tod_seconds(args.synth_start_time)
    if start_sec is None:
        print("ERROR: --synth-start-time must be hhmmss[.ss]", file=sys.stderr)
        return 2
    synth_date = args.synth_date if isinstance(args.synth_date, tuple) else _parse_synth_date(args.synth_date)

    sanitizer = Sanitizer(
        ref_lat=args.ref_lat, ref_lon=args.ref_lon, ref_alt=args.ref_alt,
        ref_geoid=args.ref_geoid, seed=args.seed,
        synth_start_sod=start_sec, synth_date=synth_date,
    )

    raw_lines = []
    with open(args.inp, "r", encoding="ascii", errors="ignore") as fp:
        for raw in fp:
            s = raw.rstrip("\n")
            if args.strip_tsv and "\t" in s:
                s = s.split("\t", 1)[1]
            raw_lines.append(s)

    out = sanitize_lines(raw_lines, sanitizer)
    if args.max_lines and len(out) > args.max_lines:
        out = out[:args.max_lines]

    with open(args.out, "w", encoding="ascii", newline="\n") as fp:
        fp.write("\n".join(out) + "\n")

    if sanitizer.anchor_lat is None:
        print("WARNING: no coordinate-bearing sentence found; nothing was relocated", file=sys.stderr)
    # Aggregate report only -- never a coordinate, reference, seed or offset.
    st = sanitizer.stats
    print(f"wrote {len(out)} sentences to {args.out}")
    print(f"  coordinates relocated : {st['coord_relocated']}")
    print(f"  timestamps scrubbed   : {st['time_scrubbed']}")
    print(f"  dates scrubbed        : {st['date_scrubbed']}")
    print(f"  stripped (unknown coord-bearing) : {st['stripped_unknown_coord']}")
    print(f"  stripped (known coord, no relocation spec) : {st['stripped_known_coord_unhandled']}")
    print(f"  passed through (unknown, no coord) : {st['passthrough_unknown']}")
    if sanitizer.unknown_tags:
        print(f"  unknown sentence tags seen : {', '.join(sorted(sanitizer.unknown_tags))}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
