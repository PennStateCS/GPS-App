#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Emlid Reach position-stream NMEA diagnostic probe (stdlib only).

Connects to a user-supplied Reach "Position streaming" TCP server (NMEA), captures a
bounded sample, and reports what it actually saw: sentence types and talkers, checksum
validity, per-type frequencies, GGA fix quality, correction age/station, gaps and
stale/missing observations. Nothing about the host or the network is hard-coded.

It is a *diagnostic* tool, not a parser: it classifies sentences and validates framing so a
field engineer can confirm a receiver is streaming what SurReal AR expects before blaming the
app. The structural checks mirror the geokit-gnss NMEA contracts (framing/checksum, GGA fix
quality, GST accuracy fields, the Emlid EBP/ETC sentences).

Privacy: the printed summary never includes a coordinate. Raw NMEA (which contains the
receiver's real position) is only written when you pass --raw-out, and that path should be
kept out of version control (see the repo .gitignore note for scratch captures).

Examples
--------
    python -I rs4_nmea_probe.py --host 192.168.1.50 --port 9001 --duration 30
    python -I rs4_nmea_probe.py --host reach.local --duration 120 --raw-out capture.nmea

Exit status: 0 if a valid live position stream was seen (>=1 GGA with a fix and no checksum
errors), 1 otherwise. Run with `python -I` so an attacker-planted module on the path cannot
be imported.
"""
from __future__ import annotations

import argparse
import socket
import sys
import time
from collections import Counter, defaultdict

# Sentences SurReal AR consumes (geokit-gnss standard + Emlid EBP/ETC). Used only to flag
# "expected but absent", never to reject anything the receiver sends.
EXPECTED_STANDARD = ("GGA", "GSA", "GSV", "RMC", "VTG", "ZDA", "GST")
EXPECTED_EMLID = ("EBP", "ETC")

# GGA field 6 fix-quality codes (NMEA 0183 + RTK extensions).
FIX_QUALITY = {
    "0": "invalid/no-fix",
    "1": "autonomous (GPS SPS)",
    "2": "DGPS/SBAS",
    "4": "RTK fixed",
    "5": "RTK float",
    "6": "dead reckoning",
}


def nmea_checksum_ok(line: str) -> bool:
    """True when the *..* checksum matches the XOR of the bytes between '$' and '*'."""
    if not line.startswith("$") or "*" not in line:
        return False
    body, _, cksum = line[1:].partition("*")
    cksum = cksum.strip()
    if len(cksum) < 2:
        return False
    x = 0
    for ch in body.encode("ascii", "ignore"):
        x ^= ch
    return f"{x:02X}" == cksum[:2].upper()


def split_tag(line: str):
    """Return (talker, sentence) for a '$' line, e.g. '$GNGGA,...' -> ('GN','GGA')."""
    body = line[1:].split("*", 1)[0]
    tag = body.split(",", 1)[0]
    if len(tag) >= 5:
        return tag[:2], tag[2:]
    return "??", tag


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="Emlid Reach NMEA position-stream diagnostic probe.")
    ap.add_argument("--host", required=True, help="Receiver IP or hostname (not stored).")
    ap.add_argument("--port", type=int, default=9001, help="Position-streaming TCP port (default 9001).")
    ap.add_argument("--duration", type=float, default=30.0, help="Capture seconds (default 30).")
    ap.add_argument("--connect-timeout", type=float, default=5.0, help="TCP connect timeout seconds.")
    ap.add_argument("--read-timeout", type=float, default=5.0, help="Per-read timeout seconds (stall detect).")
    ap.add_argument("--raw-out", default=None,
                    help="Optional path to write raw NMEA (contains real coordinates; keep out of git).")
    args = ap.parse_args(argv)

    print(f"Connecting to {args.host}:{args.port} (timeout {args.connect_timeout}s)...")
    try:
        sock = socket.create_connection((args.host, args.port), timeout=args.connect_timeout)
    except OSError as e:
        print(f"CONNECT FAILED: {e}")
        return 1
    sock.settimeout(args.read_timeout)

    raw_fp = open(args.raw_out, "w", encoding="ascii", newline="\n") if args.raw_out else None
    type_counts: Counter = Counter()
    talker_counts: Counter = Counter()
    gga_quality: Counter = Counter()
    bad_checksum = 0
    non_dollar = 0
    total = 0
    last_corr_age = None
    last_station = None
    first_t = None
    last_t = None
    max_gap = 0.0
    prev_t = None
    etc_states: Counter = Counter()
    buf = b""

    deadline = time.monotonic() + args.duration
    try:
        while time.monotonic() < deadline:
            try:
                chunk = sock.recv(8192)
            except socket.timeout:
                print("  (read stalled: no data within read-timeout)")
                break
            if not chunk:
                print("  (connection closed by receiver)")
                break
            buf += chunk
            while b"\n" in buf:
                raw, buf = buf.split(b"\n", 1)
                line = raw.decode("ascii", "ignore").strip()
                if not line:
                    continue
                now = time.monotonic()
                if first_t is None:
                    first_t = now
                if prev_t is not None:
                    max_gap = max(max_gap, now - prev_t)
                prev_t = now
                last_t = now
                if raw_fp:
                    raw_fp.write(line + "\n")
                total += 1
                if not line.startswith("$"):
                    non_dollar += 1
                    continue
                if not nmea_checksum_ok(line):
                    bad_checksum += 1
                talker, sentence = split_tag(line)
                type_counts[sentence] += 1
                talker_counts[talker] += 1
                fields = line[1:].split("*", 1)[0].split(",")
                if sentence == "GGA" and len(fields) > 6:
                    gga_quality[fields[6] or "(empty)"] += 1
                    if len(fields) > 13:
                        last_corr_age = fields[13] or last_corr_age
                    if len(fields) > 14:
                        last_station = fields[14] or last_station
                elif sentence == "ETC":
                    state = fields[2] if len(fields) > 2 else ""
                    etc_states[state if state else "(empty=tilt off)"] += 1
    finally:
        sock.close()
        if raw_fp:
            raw_fp.close()

    elapsed = (last_t - first_t) if (first_t and last_t and last_t > first_t) else args.duration
    print("\n===== Emlid Reach NMEA stream summary (no coordinates) =====")
    print(f"sentences: {total}   elapsed: {elapsed:.1f}s   rate: {total / elapsed:.2f}/s")
    print(f"checksum errors: {bad_checksum}   non-'$' lines: {non_dollar}")
    print(f"max inter-sentence gap: {max_gap * 1000:.0f} ms")
    print("talkers: " + ", ".join(f"{k}={v}" for k, v in sorted(talker_counts.items())))
    print("sentence types (per second):")
    for k, v in sorted(type_counts.items(), key=lambda kv: -kv[1]):
        print(f"   {k:<5} {v:>5}  {v / elapsed:.2f}/s")
    if gga_quality:
        print("GGA fix quality:")
        for q, v in sorted(gga_quality.items()):
            print(f"   {q} = {FIX_QUALITY.get(q, 'unknown')}: {v}")
        print(f"last correction age (GGA field 14): {last_corr_age}  station: {last_station}")
    if etc_states:
        print("ETC tilt state field: " + ", ".join(f"{k}={v}" for k, v in etc_states.items()))

    missing_std = [s for s in EXPECTED_STANDARD if s not in type_counts]
    missing_emlid = [s for s in EXPECTED_EMLID if s not in type_counts]
    if missing_std:
        print(f"NOTE: expected standard sentences not seen: {', '.join(missing_std)}")
    if missing_emlid:
        print(f"NOTE: Emlid sentences not seen (ok if not enabled): {', '.join(missing_emlid)}")

    # A trustworthy live stream: at least one GGA with a real fix (quality != 0/empty) and no
    # checksum errors. A syntactically valid GGA with quality 0 is NOT a trustworthy observation.
    good_fix = any(q in ("1", "2", "4", "5", "6") for q in gga_quality)
    ok = good_fix and bad_checksum == 0 and total > 0
    print(f"\nVERDICT: {'live position stream OK' if ok else 'NO trustworthy live fix'}")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
