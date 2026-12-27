# Phase 18: Models, providers and keys
- Provider interface for Gemini and OpenAI (chat, tool calls, images). Voice stays on Gemini Live; an OpenAI voice mode is optional and later.
- Key manager: add, label, test, disable, delete. Android Keystore encryption; show only last 4 characters.
- Model picker per job (voice, planner, chat, research).
- On 429: respect retry delay, then try the next model, then the next provider the user configured, and say which is in use. Ask before switching to a paid provider. Never repeat an already executed action after switching.
- Gemini limits are per project, so extra keys from one project share quota. Do not build rotation across extra free accounts or projects to get around limits.
- Quota meter and cheaper defaults: fewer planner calls, smaller prompts.
Tests: simulated 429, invalid key, all exhausted (clear message), provider switch mid-chat.
