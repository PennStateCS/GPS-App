#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Emlid Reach position-stream NMEA diagnostic probe (stdlib only).

Connects to a user-supplied Reach "Position streaming" TCP server (NMEA), captures a bounded
sample, and reports — as SEPARATE, independent determinations — exactly how far the stream got:

    1. connection established?        (TCP connect succeeded)
    2. bytes received?                (any payload at all)
    3. valid NMEA frames?             ('$...*CS' with a correct checksum)
    4. valid positioning observations? (>=1 GGA with a non-zero fix quality)
    5. RTK state                      (best GGA fix quality actually seen)

These are reported separately so a field engineer can tell "connected but silent" from "streaming
garbage" from "streaming valid NMEA but no fix" from "fixed RTK" — each is a different fault.

It is a *diagnostic* tool, not a parser: it classifies sentences and validates framing so a field
engineer can confirm a receiver is streaming what SurReal AR expects before blaming the app. The
structural checks mirror the geokit-gnss NMEA contracts (framing/checksum, GGA fix quality, GST
accuracy fields, the Emlid EBP/ETC sentences).

Privacy: the printed summary never includes a coordinate. Raw NMEA (which contains the receiver's
real position) is only written when you pass --raw-out, and that path must be kept out of version
control; sanitize it with sanitize_capture.py before committing anything.

Examples
--------
    python -I rs4_nmea_probe.py --host 192.168.1.50 --port 9001 --duration 30
    python -I rs4_nmea_probe.py --host reach.local --duration 120 --raw-out capture.nmea

Exit status: 0 when a valid live position stream was seen (>=1 GGA with a fix and no checksum
errors), 1 otherwise. Run with `python -I` so an attacker-planted module on the path cannot be
imported.
"""
from __future__ import annotations

import argparse
import math
import socket
import sys
import time
from collections import Counter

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
# Fix-quality codes that count as a real positioning observation, best first.
POSITIONING_QUALITIES = ("4", "5", "2", "1", "6")

# Upper bound on a single unterminated line. A stream that never sends '\n' must not buffer forever.
MAX_LINE_BYTES = 64 * 1024


def nmea_checksum_ok(line: str) -> bool:
    """True when the ``*CS`` checksum matches the XOR of the bytes between '$' and '*'.

    Tolerant of trailing content after the two checksum hex digits (e.g. '*7C\\r', '*7C,junk'):
    only the first two characters after '*' are the checksum, and they must be valid hex.
    """
    if not line.startswith("$") or "*" not in line:
        return False
    body, _, cksum = line[1:].partition("*")
    cksum = cksum.strip()
    if len(cksum) < 2:
        return False
    two = cksum[:2].upper()
    if any(c not in "0123456789ABCDEF" for c in two):
        return False
    x = 0
    for ch in body.encode("ascii", "ignore"):
        x ^= ch
    return f"{x:02X}" == two


def split_tag(line: str):
    """Return (talker, sentence) for a '$' line, e.g. '$GNGGA,...' -> ('GN','GGA')."""
    body = line[1:].split("*", 1)[0]
    tag = body.split(",", 1)[0]
    if len(tag) >= 5:
        return tag[:2], tag[2:]
    return "??", tag


def decode_counting_non_ascii(raw: bytes):
    """Decode bytes as ASCII, returning (text, non_ascii_count). Non-ASCII bytes are not silently
    dropped: they are counted and replaced with '?' so the caller can report line corruption."""
    non_ascii = sum(1 for b in raw if b > 0x7F)
    text = raw.decode("ascii", "replace").replace("�", "?")
    return text, non_ascii


class StreamAnalyzer:
    """Accumulates per-line statistics and derives the five independent determinations."""

    def __init__(self):
        self.type_counts: Counter = Counter()
        self.talker_counts: Counter = Counter()
        self.gga_quality: Counter = Counter()
        self.etc_states: Counter = Counter()
        self.bytes_received = 0
        self.total_lines = 0
        self.non_dollar = 0
        self.bad_checksum = 0
        self.valid_frames = 0
        self.non_ascii_bytes = 0
        self.corrupt_lines = 0
        self.last_corr_age = None
        self.last_station = None
        self.first_t = None
        self.last_t = None
        self.prev_t = None
        self.max_gap = 0.0

    def feed_line(self, line: str, non_ascii: int = 0, now: float | None = None) -> None:
        if non_ascii:
            self.non_ascii_bytes += non_ascii
            self.corrupt_lines += 1
        if now is not None:
            if self.first_t is None:
                self.first_t = now
            if self.prev_t is not None:
                self.max_gap = max(self.max_gap, now - self.prev_t)
            self.prev_t = now
            self.last_t = now
        self.total_lines += 1
        if not line.startswith("$"):
            self.non_dollar += 1
            return
        if nmea_checksum_ok(line):
            self.valid_frames += 1
        else:
            self.bad_checksum += 1
        talker, sentence = split_tag(line)
        self.type_counts[sentence] += 1
        self.talker_counts[talker] += 1
        fields = line[1:].split("*", 1)[0].split(",")
        if sentence == "GGA" and len(fields) > 6:
            self.gga_quality[fields[6] or "(empty)"] += 1
            if len(fields) > 13:
                self.last_corr_age = fields[13] or self.last_corr_age
            if len(fields) > 14:
                self.last_station = fields[14] or self.last_station
        elif sentence == "ETC":
            state = fields[2] if len(fields) > 2 else ""
            self.etc_states[state if state else "(empty=tilt off)"] += 1

    @property
    def elapsed(self) -> float:
        if self.first_t is not None and self.last_t is not None and self.last_t > self.first_t:
            return self.last_t - self.first_t
        return 0.0

    def positioning_observations(self) -> int:
        return sum(v for q, v in self.gga_quality.items() if q in POSITIONING_QUALITIES)

    def rtk_state(self) -> str:
        for q in POSITIONING_QUALITIES:
            if self.gga_quality.get(q, 0) > 0:
                return FIX_QUALITY[q]
        if self.gga_quality:
            return "no fix (GGA quality 0/empty)"
        return "no GGA seen"


class LineFramer:
    """Splits a byte stream into lines with a bounded buffer. A single line that exceeds
    MAX_LINE_BYTES without a newline is discarded (and counted) rather than buffered forever."""

    def __init__(self, max_line_bytes: int = MAX_LINE_BYTES):
        self.buf = b""
        self.max_line_bytes = max_line_bytes
        self.oversized_dropped = 0

    def feed(self, chunk: bytes):
        """Yield (raw_line_bytes) for each complete line in chunk (plus buffered carry-over)."""
        self.buf += chunk
        while b"\n" in self.buf:
            raw, self.buf = self.buf.split(b"\n", 1)
            yield raw
        if len(self.buf) > self.max_line_bytes:
            # No newline in an over-long buffer: a run-on / non-NMEA stream. Drop it, keep a tail
            # in case a delimiter was split across the boundary of the cap.
            self.oversized_dropped += 1
            self.buf = self.buf[-self.max_line_bytes:]


def validate_args(args) -> str | None:
    """Return an error message for an invalid argument set, or None when the args are usable."""
    if not args.host or not args.host.strip():
        return "host must be a non-empty IP or hostname"
    if not (0 < args.port < 65536):
        return f"port must be in 1..65535 (got {args.port})"
    for name, val in (("duration", args.duration),
                      ("connect-timeout", args.connect_timeout),
                      ("read-timeout", args.read_timeout)):
        if not math.isfinite(val) or val <= 0:
            return f"--{name} must be a positive finite number (got {val})"
    return None


def run_probe(args) -> int:
    err = validate_args(args)
    if err:
        print(f"ARG ERROR: {err}", file=sys.stderr)
        return 2

    analyzer = StreamAnalyzer()
    framer = LineFramer()
    connection_established = False

    # Open the raw-out file BEFORE connecting so a bad path fails fast without a dangling socket.
    raw_fp = None
    if args.raw_out:
        try:
            raw_fp = open(args.raw_out, "w", encoding="ascii", newline="\n")
        except OSError as e:
            print(f"RAW-OUT ERROR: cannot create {args.raw_out}: {e}", file=sys.stderr)
            return 2

    # An overall deadline bounds the entire capture (connect + read), independent of per-read stalls.
    overall_deadline = time.monotonic() + args.connect_timeout + args.duration + 1.0

    print(f"Connecting to {args.host}:{args.port} (timeout {args.connect_timeout}s)...")
    sock = None
    try:
        try:
            sock = socket.create_connection((args.host, args.port), timeout=args.connect_timeout)
        except OSError as e:
            print(f"CONNECT FAILED: {e}")
            return _report(analyzer, connection_established, framer, args)
        connection_established = True
        sock.settimeout(args.read_timeout)

        capture_deadline = time.monotonic() + args.duration
        while time.monotonic() < capture_deadline and time.monotonic() < overall_deadline:
            try:
                chunk = sock.recv(8192)
            except socket.timeout:
                print("  (read stalled: no data within read-timeout)")
                break
            except OSError as e:
                print(f"  (read error: {e})")
                break
            if not chunk:
                print("  (connection closed by receiver)")
                break
            analyzer.bytes_received += len(chunk)
            for raw in framer.feed(chunk):
                text, non_ascii = decode_counting_non_ascii(raw)
                line = text.strip()
                if not line:
                    continue
                if raw_fp:
                    raw_fp.write(line + "\n")
                analyzer.feed_line(line, non_ascii=non_ascii, now=time.monotonic())
    finally:
        if sock is not None:
            try:
                sock.close()
            except OSError:
                pass
        if raw_fp:
            raw_fp.close()

    return _report(analyzer, connection_established, framer, args)


def _report(analyzer: StreamAnalyzer, connection_established: bool, framer: LineFramer, args) -> int:
    a = analyzer
    elapsed = a.elapsed or args.duration
    print("\n===== Emlid Reach NMEA stream summary (no coordinates) =====")
    print(f"sentences: {a.total_lines}   elapsed: {elapsed:.1f}s   "
          f"rate: {a.total_lines / elapsed:.2f}/s" if elapsed > 0 else
          f"sentences: {a.total_lines}")
    print(f"bytes received: {a.bytes_received}")
    print(f"valid NMEA frames: {a.valid_frames}   checksum errors: {a.bad_checksum}   "
          f"non-'$' lines: {a.non_dollar}")
    if a.non_ascii_bytes:
        print(f"non-ASCII bytes: {a.non_ascii_bytes} across {a.corrupt_lines} line(s) "
              f"(replaced with '?', not dropped silently)")
    if framer.oversized_dropped:
        print(f"over-long un-terminated segments dropped: {framer.oversized_dropped}")
    print(f"max inter-sentence gap: {a.max_gap * 1000:.0f} ms")
    if a.talker_counts:
        print("talkers: " + ", ".join(f"{k}={v}" for k, v in sorted(a.talker_counts.items())))
    if a.type_counts:
        print("sentence types (per second):")
        for k, v in sorted(a.type_counts.items(), key=lambda kv: -kv[1]):
            print(f"   {k:<5} {v:>5}  {v / elapsed:.2f}/s" if elapsed > 0 else f"   {k:<5} {v:>5}")
    if a.gga_quality:
        print("GGA fix quality:")
        for q, v in sorted(a.gga_quality.items()):
            print(f"   {q} = {FIX_QUALITY.get(q, 'unknown')}: {v}")
        print(f"last correction age (GGA field 14): {a.last_corr_age}  station: {a.last_station}")
    if a.etc_states:
        print("ETC tilt state field: " + ", ".join(f"{k}={v}" for k, v in a.etc_states.items()))

    missing_std = [s for s in EXPECTED_STANDARD if s not in a.type_counts]
    missing_emlid = [s for s in EXPECTED_EMLID if s not in a.type_counts]
    if missing_std:
        print(f"NOTE: expected standard sentences not seen: {', '.join(missing_std)}")
    if missing_emlid:
        print(f"NOTE: Emlid sentences not seen (ok if not enabled): {', '.join(missing_emlid)}")

    # Five INDEPENDENT determinations, each reported on its own line.
    pos_obs = a.positioning_observations()
    print("\n----- determinations -----")
    print(f"  1. connection established    : {'YES' if connection_established else 'NO'}")
    print(f"  2. bytes received            : {'YES' if a.bytes_received > 0 else 'NO'} ({a.bytes_received} bytes)")
    print(f"  3. valid NMEA frames         : {'YES' if a.valid_frames > 0 else 'NO'} "
          f"({a.valid_frames} good, {a.bad_checksum} bad)")
    print(f"  4. positioning observations  : {'YES' if pos_obs > 0 else 'NO'} ({pos_obs} GGA with a fix)")
    print(f"  5. RTK state                 : {a.rtk_state()}")

    good_fix = pos_obs > 0
    ok = good_fix and a.bad_checksum == 0 and a.valid_frames > 0
    print(f"\nVERDICT: {'live position stream OK' if ok else 'NO trustworthy live fix'}")
    return 0 if ok else 1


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
    return run_probe(args)


if __name__ == "__main__":
    sys.exit(main())
