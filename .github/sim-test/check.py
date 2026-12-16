#!/usr/bin/env python3
"""Checks the simulator test logs (one per scenario, written by ios/Shasha/App/SimTest.swift).

Results go out as GitHub annotations and to the run summary ($GITHUB_STEP_SUMMARY), which can be
read on the public run page without signing in. Exit 1 if any check failed.
"""
import json
import os
import sys

OUT = sys.argv[1] if len(sys.argv) > 1 else "/tmp/simtest"
SCENARIOS = ["resume", "pauseplay", "seekbar", "skip", "zero", "pauseearly", "skipearly", "norange"]
summary = []
failed = False


def note(level, scenario, text):
    global failed
    if level == "error":
        failed = True
    print(f"::{level} title=sim {scenario}::{text}")
    icon = {"error": "❌", "warning": "⚠️", "notice": "✅"}[level]
    summary.append(f"- {icon} **{scenario}**: {text}")


def fmt(x):
    return "-" if x is None else (f"{x:.2f}" if isinstance(x, float) else str(x))


def check(name):
    path = os.path.join(OUT, f"{name}.log")
    if not os.path.exists(path):
        note("error", name, "no log (the app didn't run the scenario)")
        return
    rows = [json.loads(l) for l in open(path, encoding="utf-8") if l.strip()]
    opened = next((r for r in rows if r["kind"] == "open"), None)
    if not opened:
        note("error", name, "the player never opened")
        return
    start = float(opened["start"])
    # From the moment the player has its engine (before that the time bar isn't set up yet).
    ticks = [r for r in rows if r["kind"] == "tick" and "eng" in r]
    acts = [r for r in rows if r["kind"] == "act"]
    if not any(r["kind"] == "done" for r in rows):
        note("error", name, f"didn't finish ({len(ticks)} samples)")
    if not ticks:
        note("error", name, "no samples")
        return
    errors_before = failed

    # 1. The time bar never below the resume spot minus 15 s.
    if start > 0:
        low = [r for r in ticks if r["model"] < start - 15]
        if low:
            r = low[0]
            note("error", name, f"time bar showed {r['model']:.1f} s (below {start - 15:.0f}) at t={r['t']:.2f} s, "
                                f"{len(low)} samples; raw={fmt(r.get('raw'))} state={r['state']}")

    # 2. Picture hidden at most ~6 s; never hidden when starting from 0.
    held = [r for r in ticks if r.get("hold")]
    hidden_for = (held[-1]["t"] - held[0]["t"] + 0.25) if held else 0.0
    if start == 0 and held:
        note("error", name, f"picture hidden for {hidden_for:.1f} s on a start from 0")
    elif hidden_for > 6.5:
        note("error", name, f"picture hidden for {hidden_for:.1f} s (t={held[0]['t']:.1f}–{held[-1]['t']:.1f})")
    hold_end = held[-1]["t"] + 0.25 if held else 0.0

    # 3. Not stuck loading after the hold (more than 3 s in a row), and not loading/failed at the end.
    run_start = None
    worst = 0.0
    for r in ticks:
        if r["t"] < hold_end:
            continue
        if r["state"] == "loading":
            run_start = r["t"] if run_start is None else run_start
            worst = max(worst, r["t"] - run_start)
        else:
            run_start = None
    if worst > 3:
        note("error", name, f"stuck on loading for {worst:.1f} s after the picture showed")
    last = ticks[-1]
    if last["state"] in ("loading",) or last["state"].startswith("failed"):
        note("error", name, f"ended in state {last['state']}")

    # 4. The time bar doesn't jump back or forward by itself (only around our own button presses).
    def near_act(t):
        return any(a["t"] - 0.3 <= t <= a["t"] + 1.5 for a in acts)

    jumps = []
    for a, b in zip(ticks, ticks[1:]):
        d = b["model"] - a["model"]
        if (d < -1.5 or d > 3) and not near_act(b["t"]):
            jumps.append((b["t"], a["model"], b["model"]))
    if jumps:
        t, x, y = jumps[0]
        note("error", name, f"time bar jumped {x:.1f}→{y:.1f} s at t={t:.2f} by itself ({len(jumps)} jumps)")

    # 5. While playing after the hold, the time bar moves (no freeze over 3 s).
    frozen = 0.0
    since = None
    for a, b in zip(ticks, ticks[1:]):
        if b["t"] < hold_end + 1 or not b.get("wants") or b["state"] != "playing":
            since = None
            continue
        if abs(b["model"] - a["model"]) < 0.01:
            since = a["t"] if since is None else since
            frozen = max(frozen, b["t"] - since)
        else:
            since = None
    if frozen > 3:
        note("error", name, f"time bar frozen {frozen:.1f} s while 'playing'")

    # 6. After the hold: VLC's raw clock vs the time shown.
    after = [r for r in ticks if r["t"] >= hold_end and "raw" in r]
    dips = [r for r in after if start > 0 and r["raw"] < start - 15]
    offset_used = [r for r in after if r.get("offset", 0) > 0]
    off = [r for r in after if abs(r["raw"] + r.get("offset", 0) - r["model"]) > 2]
    if dips:
        note("warning", name, f"VLC's own clock was below the resume spot in {len(dips)} samples after the hold "
                              f"(first t={dips[0]['t']:.2f}, raw={dips[0]['raw']:.1f}, shown={dips[0]['model']:.1f})")
    if offset_used:
        note("warning", name, f"backup correction (clockOffset={offset_used[0]['offset']:.1f}) used from t={offset_used[0]['t']:.2f}")
    if off:
        r = off[0]
        note("warning", name, f"time shown {r['model']:.1f} ≠ VLC raw {r['raw']:.1f} + offset {r.get('offset', 0):.1f} "
                              f"in {len(off)} samples (first t={r['t']:.2f})")

    # 7. Where it ended up vs where it should be (the shown time moves with real time).
    playing = [r for r in after if r["state"] == "playing"]
    if playing and acts == [] and start > 0:
        first, lastp = playing[0], playing[-1]
        rate = (lastp["model"] - first["model"]) / max(lastp["t"] - first["t"], 0.1)
        if not 0.85 <= rate <= 1.15:
            note("error", name, f"time bar ran at {rate:.2f}× real time after the hold")

    if failed == errors_before:
        note("notice", name, f"OK: hidden {hidden_for:.1f} s, ended at {last['model']:.1f} s ({last['state']}), "
                             f"raw {fmt(last.get('raw'))}, offset {fmt(last.get('offset'))}")

    # A compact timeline for the summary: every second, and every sample around the hold's end.
    lines = ["| t | state | shown | engine | VLC raw | hold | offset | target | vlcState |", "|---|---|---|---|---|---|---|---|---|"]
    last_t = -9
    for r in ticks:
        around = abs(r["t"] - hold_end) < 2.5 or any(abs(r["t"] - a["t"]) < 2 for a in acts)
        if r["t"] - last_t >= 1 or around:
            last_t = r["t"]
            lines.append(f"| {r['t']:.2f} | {r['state']} | {fmt(r['model'])} | {fmt(r.get('eng'))} | {fmt(r.get('raw'))} | "
                         f"{'yes' if r.get('hold') else ''} | {fmt(r.get('offset'))} | {fmt(r.get('target'))} | {fmt(r.get('vlcState'))} |")
    for a in acts:
        lines.append(f"| {a['t']:.2f} | **{a['action']}** | before {fmt(a.get('before'))} | | | | | | |")
    timelines.append((name, start, lines))


timelines = []
for s in SCENARIOS:
    check(s)

with open(os.environ.get("GITHUB_STEP_SUMMARY", "/dev/stdout"), "a", encoding="utf-8") as f:
    f.write("## iOS simulator: VLC resume test\n\n" + "\n".join(summary) + "\n\n")
    for name, start, lines in timelines:
        f.write(f"<details><summary>{name} (start {start:.0f} s)</summary>\n\n" + "\n".join(lines) + "\n\n</details>\n\n")

sys.exit(1 if failed else 0)
