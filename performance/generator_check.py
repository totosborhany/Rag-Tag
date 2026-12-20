#!/usr/bin/env python3
"""
Diagnostic used in performance-testing.md (W1 plateau analysis): runs only the W1 api_mix
workload at one level for a short duration and prints one RESULT line.
Run one copy with 50 VUs, then two copies in parallel with 25 VUs each; if two processes
deliver clearly more throughput, the single Python generator (GIL) was the bottleneck.

  python3 performance/generator_check.py 50 15
  python3 performance/generator_check.py 25 15 & python3 performance/generator_check.py 25 15 & wait
"""
import os
import sys, time
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import loadtest as L
vus, dur = int(sys.argv[1]), int(sys.argv[2])
t = L.Target('http://127.0.0.1:8090'); rec = L.Recorder()
L.w1_api_mix(t, rec, [vus], dur, 3, None, [])
ts = [r['t_offset_s'] for r in rec.rows]
lat = sorted(r['latency_ms'] for r in rec.rows)
print(f"RESULT n={len(rec.rows)} span={max(ts)-min(ts):.1f} rps={len(rec.rows)/(max(ts)-min(ts)):.1f} p50={lat[len(lat)//2]:.2f} errors={sum(1 for r in rec.rows if r['status']>=400 or r['status']==0)}")
