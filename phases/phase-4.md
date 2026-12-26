# Phase 4: Live voice
Build LiveClient over the Live API WebSocket (check current URL and setup fields).
- Mic: PCM 16kHz mono, VOICE_COMMUNICATION source with echo canceller. Playback: PCM 24kHz.
- Enable input/output transcription, context window compression and session resumption; handle GoAway and reconnect.
- Declare tools: start_task(goal), stop_task(), task_status(), plus simple actions (open_app, back, home). Long work goes to TaskRunner asynchronously; report progress back to the session.
- Foreground service (type microphone), started while the app is visible. RECORD_AUDIO and notification permissions.
- Handle interruption by flushing playback. Voice "yes" must NOT satisfy a safety confirmation.
- Default: reply in the user's language (Hindi, English or mixed).
Phone test: 10-turn chat in Hindi and English; "install VLC" by voice; say "stop" mid-task; stay connected 20 minutes; toggle Wi-Fi.
Pass: replies start quickly, no self-interruption, reconnects with context. Stop.
