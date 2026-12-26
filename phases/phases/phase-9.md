# Phase 9: Audit (no new features)
Read the whole codebase. Write docs/audit.md: what exists, which of phases 0-8 really pass on the phone, bugs, secrets in git history, gaps in the safety gate, and conflicts with phases 10-16.
Add timing logs (no content): end of speech -> first transcript -> first audio; screen read; model call; action; UI settle. Measure 5 common tasks, 3 runs each: voice reply, open app, Play Store search, settings toggle, 5-step task.
Pass: baseline table and prioritized bug list shown to the user. Fix only crashes and safety holes. Stop.
