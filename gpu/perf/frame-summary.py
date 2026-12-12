#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later

"""Summarize a workload slice of gpu-host.log recorded with --frame-samples."""

import argparse
import collections
import math
import re
import statistics
from pathlib import Path


FRAME = re.compile(r"frame sample: at=(\d+) before=([\d.]+)ms draw=([\d.]+)ms budget=([\d.]+)ms")
SUBMIT = re.compile(r" ([\w-]+/\d+)=(\d+)x([\d.]+)ms,max=([\d.]+)ms,over5=(\d+)")


def describe(label, values):
    if not values:
        print(f"{label}: unavailable")
        return
    ordered = sorted(values)
    p95 = ordered[math.ceil(0.95 * len(ordered)) - 1]
    print(f"{label}: n={len(values)}, p50={statistics.median(values):.3f} ms, "
          f"p95={p95:.3f} ms, max={ordered[-1]:.3f} ms")


def summarize(path, seconds, client):
    frames, first_use = [], []
    submits = collections.defaultdict(lambda: [0, 0.0, 0.0, 0])
    display_timeouts = 0
    with path.open(encoding="utf-8", errors="replace") as log:
        for line in log:
            if frame := FRAME.search(line):
                timestamp, before, draw, budget = frame.groups()
                frames.append((int(timestamp), float(before), float(draw), float(budget)))
            if "submit timing:" in line and (not client or client in line.split(" in ", 1)[0].split()):
                for kind, count, total, longest, slow in SUBMIT.findall(line):
                    stats = submits[kind]
                    stats[0] += int(count)
                    stats[1] += float(total)
                    stats[2] = max(stats[2], float(longest))
                    stats[3] += int(slow)
            if wait := re.search(r"first-use wait: ([\d.]+)ms", line):
                first_use.append(float(wait[1]))
            display_timeouts += "no copy of surface" in line
    describe("Swap to host picture", [before + draw for _, before, draw, _ in frames])
    describe("Before present", [before for _, before, _, _ in frames])
    describe("Host draw", [draw for _, _, draw, _ in frames])
    describe("Pipeline wait before first use", first_use)
    if len(frames) > 1:
        elapsed = (frames[-1][0] - frames[0][0]) / 1e9
        if elapsed > 0:
            print(f"Host pictures during the sampled interval: {(len(frames) - 1) / elapsed:.2f} per second")
    if frames:
        budgets = ", ".join(f"{value:.2f}" for value in sorted({budget for *_, budget in frames}))
        print(f"Frame budgets: {budgets} ms")
    print(f"Host copy timeout messages: {display_timeouts}")
    if not submits:
        print("0x105 timing: unavailable")
    for kind, (count, total, longest, slow) in sorted(submits.items(), key=lambda item: -item[1][1]):
        rate = f", over 5 ms/min={60 * slow / seconds:.1f}" if seconds else ""
        print(f"0x105 {kind}: n={count}, total={total:.3f} ms, max={longest:.3f} ms, over 5 ms={slow}{rate}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=Path)
    parser.add_argument("--seconds", type=float, help="measured duration of this workload slice")
    parser.add_argument("--client", help="limit 0x105 timings to a process name, e.g. backboardd")
    args = parser.parse_args()
    if args.seconds is not None and (not math.isfinite(args.seconds) or args.seconds <= 0):
        parser.error("--seconds must be a positive finite duration")
    summarize(args.log, args.seconds, args.client)


if __name__ == "__main__":
    main()
