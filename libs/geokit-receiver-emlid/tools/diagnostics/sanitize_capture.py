#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Sanitize a real Emlid Reach NMEA capture into a committable regression fixture (stdlib only).

Why: a raw capture carries the operator's real position (and the RTK base position in EBP), which
must never be committed. This tool relocates every coordinate by a whole-degree offset so that:

  * the minutes-and-decimals of every lat/lon are preserved byte-for-byte (so the per-epoch jitter,
    precision, and relative rover<->base geometry stay realistic), while
  * the absolute location is moved to a neutral place that is obviously not the real site, and
  * every sentence checksum is recomputed (the degree digits changed), so the fixture is valid NMEA.

A whole-degree shift keeps the baseline within ~1% (only the cos(latitude) term changes), which is
immaterial for a structural fixture. The tool never invents data: it only moves coordinates and
recomputes checksums; sentences with no coordinate (GSA/GSV/GST/VTG/ZDA/ETC) pass through unchanged
except for the (identical) recomputed checksum.

Default offset: latitude -2 deg, longitude +22 deg -> a Pennsylvania site maps into generic Kansas
farmland (clearly relocated, on land). Override with --dlat / --dlon.

Usage (run with -I so a planted module on the path can't be imported):
    python -I sanitize_capture.py --in raw.nmea --out fixture.nmea
    python -I sanitize_capture.py --in raw.tsv --out fixture.nmea --strip-tsv --max-lines 600
"""
from __future__ import annotations

import argparse
import sys


def checksum(body: str) -> str:
    x = 0
    for ch in body.encode("ascii", "ignore"):
        x ^= ch
    return f"{x:02X}"


def shift_lat(ddmm: str, hemi: str, dlat: int) -> str:
    """ddmm.mmmm (2-digit degrees) shifted by dlat whole degrees; hemisphere assumed unchanged."""
    if not ddmm or "." not in ddmm or len(ddmm) < 4:
        return ddmm
    deg = int(ddmm[:2])
    rest = ddmm[2:]  # mm.mmmm, preserved exactly
    return f"{deg + dlat:02d}{rest}"


def shift_lon(dddmm: str, hemi: str, dlon: int) -> str:
    """dddmm.mmmm (3-digit degrees) shifted by dlon whole degrees; hemisphere assumed unchanged."""
    if not dddmm or "." not in dddmm or len(dddmm) < 5:
        return dddmm
    deg = int(dddmm[:3])
    rest = dddmm[3:]
    return f"{deg + dlon:03d}{rest}"


def sanitize_line(line: str, dlat: int, dlon: int) -> str | None:
    """Return the sanitized sentence with a recomputed checksum, or None to drop a non-'$' line."""
    line = line.strip()
    if not line.startswith("$"):
        return None
    body = line[1:].split("*", 1)[0]
    f = body.split(",")
    tag = f[0][2:] if len(f[0]) >= 5 else f[0]

    # Coordinate positions per sentence (lat, N/S, lon, E/W field indices after the tag field).
    if tag in ("GGA", "GNS") and len(f) > 5:
        f[2], f[4] = shift_lat(f[2], f[3], dlat), shift_lon(f[4], f[5], dlon)
    elif tag == "RMC" and len(f) > 6:
        f[3], f[5] = shift_lat(f[3], f[4], dlat), shift_lon(f[5], f[6], dlon)
    elif tag == "EBP" and len(f) > 4:  # Emlid base position: $..EBP,lat,N,lon,W,alt,M
        f[1], f[3] = shift_lat(f[1], f[2], dlat), shift_lon(f[3], f[4], dlon)
    # GLL has lat first too; handle if present.
    elif tag == "GLL" and len(f) > 4:
        f[1], f[3] = shift_lat(f[1], f[2], dlat), shift_lon(f[3], f[4], dlon)

    new_body = ",".join(f)
    return f"${new_body}*{checksum(new_body)}"


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="Relocate + re-checksum a Reach NMEA capture into a fixture.")
    ap.add_argument("--in", dest="inp", required=True, help="Raw capture path.")
    ap.add_argument("--out", required=True, help="Sanitized fixture path.")
    ap.add_argument("--dlat", type=int, default=-2, help="Whole-degree latitude offset (default -2).")
    ap.add_argument("--dlon", type=int, default=22, help="Whole-degree longitude offset (default +22).")
    ap.add_argument("--strip-tsv", action="store_true",
                    help="Input lines are '<ms>\\t<sentence>'; keep only the sentence.")
    ap.add_argument("--max-lines", type=int, default=0, help="Cap output lines (0 = no cap).")
    args = ap.parse_args(argv)

    out_lines = []
    with open(args.inp, "r", encoding="ascii", errors="ignore") as fp:
        for raw in fp:
            s = raw.rstrip("\n")
            if args.strip_tsv and "\t" in s:
                s = s.split("\t", 1)[1]
            san = sanitize_line(s, args.dlat, args.dlon)
            if san is not None:
                out_lines.append(san)
                if args.max_lines and len(out_lines) >= args.max_lines:
                    break

    with open(args.out, "w", encoding="ascii", newline="\n") as fp:
        fp.write("\n".join(out_lines) + "\n")
    print(f"wrote {len(out_lines)} sanitized sentences to {args.out} "
          f"(dlat={args.dlat}, dlon={args.dlon})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
