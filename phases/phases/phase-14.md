# Phase 14: Screen share and complex tasks
- MediaProjection with the system consent each session, foreground service type mediaProjection, visible sharing indicator and one-tap stop.
- Send frames to Live only when the screen changes, at most 1 per second, downscaled. Never send frames from blocked (banking/UPI/password) apps or password screens; pause automatically.
- TaskRunner combines frames with the accessibility tree, checks each step's result, replans when something unexpected appears, asks when unsure.
- "Watch and guide" mode: explain what to tap without acting.
- Context compression and session resumption for long sessions.
Phone test: 10-minute session; a 10+ step task across two apps; an unexpected popup; open a blocked app while sharing.
Pass: recovers or asks, and no blocked-app frames are sent (verify by frame counter). Stop.
