#!/usr/bin/env python3
"""Print the interval estimate of every treadmill trace in a sensor-log ZIP, to compare with what was really run.

  python3 tools/cardio_intervals_report.py <watchcoach-sensor-logs-....zip>
"""
import json, sys, zipfile

with zipfile.ZipFile(sys.argv[1]) as z:
    reports = sorted(n for n in z.namelist() if n.startswith("cardio/") and n.endswith("intervals.json"))
    if not reports:
        print("no treadmill traces in this file")
    for name in reports:
        r = json.loads(z.read(name))
        print(name.split("/")[1], f"{r.get('samples', 0)} samples", r.get("error", ""))
        for s in r.get("segments", []):
            clock = lambda t: f"{t // 60}:{t % 60:02d}"
            speed = "" if s["estimatedKmh"] is None else f"about {s['estimatedKmh']} km/h"
            print(f"  {clock(s['fromSeconds']):>6} - {clock(s['toSeconds']):<6} {s['gait']:<5} "
                  f"{s['stepsPerMinute']:>3} spm  {speed:<15} {s['averageBpm'] or ''}")
