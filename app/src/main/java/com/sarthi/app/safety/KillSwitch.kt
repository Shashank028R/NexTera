package com.sarthi.app.safety

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicLong

/**
 * Coordinates the STOP kill switch: immediately cancels active and queued actions
 * and increments a generation counter so queued actions know they were aborted.
 */
class KillSwitchController {
    private val generation = AtomicLong(0L)
    private val activeJobs = CopyOnWriteArraySet<Job>()
    private val stopListeners = CopyOnWriteArraySet<() -> Unit>()

    private val _lastStopTimestampMs = MutableStateFlow(0L)
    val lastStopTimestampMs: StateFlow<Long> = _lastStopTimestampMs.asStateFlow()

    fun currentGeneration(): Long = generation.get()

    fun registerJob(job: Job) {
        activeJobs.add(job)
        job.invokeOnCompletion { activeJobs.remove(job) }
    }

    fun addStopListener(listener: () -> Unit) {
        stopListeners.add(listener)
    }

    fun removeStopListener(listener: () -> Unit) {
        stopListeners.remove(listener)
    }

    fun triggerStop() {
        generation.incrementAndGet()
        _lastStopTimestampMs.value = System.currentTimeMillis()
        activeJobs.forEach { job ->
            job.cancel(CancellationException("Stopped by kill switch"))
        }
        activeJobs.clear()
        stopListeners.forEach { listener ->
            runCatching { listener() }
        }
    }

    fun isCancelledSince(startGeneration: Long): Boolean = generation.get() != startGeneration
}
