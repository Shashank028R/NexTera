# Phase 10: Latency
Fix the largest costs in the audit first. Candidates:
- Keep one Live session warm while the UI/bubble is open; close when idle. Send mic audio in 20-40ms chunks; play output as it arrives.
- Lowest thinking level for conversation and simple steps; higher only for planning or recovery.
- Simple commands go straight from a Live tool call to the executor, no planner.
- Replace fixed delays with accessibility-event "screen settled" detection plus timeout.
- Send a compact or changed-only screen tree; screenshot only when needed.
- Move tree walking and encoding off the main thread; reuse HTTP connections.
- Speak a short acknowledgement before long work.
Targets (network permitting): first audio under 1.5s, simple action under 2s.
Pass: same benchmark as phase 9, before/after table, no lower success rate. Stop.
