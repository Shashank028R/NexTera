# Phase 13: Chat
Chat screen with streaming replies, Markdown, image attach, voice input, stop generating, multiple conversations saved in Room (search, rename, delete). Voice and text share one history. "Do this" in chat starts a TaskRunner task with live progress in the thread. Summarize old turns to save quota. Model picker with 429 fallback.
Pass: follow-up questions keep context after restart; a task started from chat completes. Stop.
