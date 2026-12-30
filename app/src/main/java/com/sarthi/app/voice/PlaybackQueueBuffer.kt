package com.sarthi.app.voice

import java.util.ArrayDeque

/**
 * Pure-Kotlin, thread-safe FIFO playback buffer supporting:
 * - Reply generation IDs (discards late chunks from interrupted/older replies immediately).
 * - Non-blocking pause snapshot keeping exact unplayed PCM bytes & byte offset.
 * - Instant resume from the exact paused offset without repeating already-played audio.
 * - Hard discard on confirmed interruption or user "stop".
 */
class PlaybackQueueBuffer(
    private val maxQueuedBytes: Int = DEFAULT_MAX_QUEUED_BYTES,
) {
    data class PcmChunk(
        val generation: Long,
        val bytes: ByteArray,
        val offset: Int = 0,
    ) {
        val remaining: Int get() = (bytes.size - offset).coerceAtLeast(0)
    }

    data class PauseSnapshot(
        val generation: Long,
        val bufferedBytes: Int,
        val epoch: Long,
    )

    private val lock = Object()
    private val queue = ArrayDeque<PcmChunk>()
    private var queuedBytes: Int = 0

    private var savedPausedChunks: List<PcmChunk> = emptyList()
    private var savedPausedGeneration: Long = -1L

    private var activeGeneration: Long = 1L
    private var epoch: Long = 1L
    private var paused: Boolean = false
    private var closed: Boolean = false
    private var pausedDiscardGeneration: Long = 0L

    fun currentGeneration(): Long = synchronized(lock) { activeGeneration }

    fun currentEpoch(): Long = synchronized(lock) { epoch }

    fun isPaused(): Boolean = synchronized(lock) { paused }

    fun bufferedBytes(): Int = synchronized(lock) {
        queuedBytes + savedPausedChunks.sumOf { it.remaining }
    }

    fun hasPausedAudio(): Boolean = synchronized(lock) {
        savedPausedChunks.any { it.remaining > 0 }
    }

    fun hasPlayableAudio(): Boolean = synchronized(lock) {
        !paused && queue.isNotEmpty()
    }

    fun startNewReplyGeneration(): Long = synchronized(lock) {
        activeGeneration += 1L
        paused = false
        savedPausedChunks = emptyList()
        savedPausedGeneration = -1L
        activeGeneration
    }

    /**
     * Enqueues PCM for [generation]. Returns false if dropped (late chunk from an older
     * or discarded generation, or engine stopped).
     */
    fun enqueue(generation: Long, bytes: ByteArray): Boolean = synchronized(lock) {
        if (closed || bytes.isEmpty()) return@synchronized false
        if (generation < activeGeneration || generation <= pausedDiscardGeneration) {
            return@synchronized false
        }
        if (generation > activeGeneration) {
            // Fresh reply arrived; advance cleanly only if not currently holding paused audio from same turn.
            activeGeneration = generation
        }
        // Bound memory so noisy long bursts can't OOM.
        while (queuedBytes + bytes.size > maxQueuedBytes && queue.isNotEmpty()) {
            val dropped = queue.removeFirst()
            queuedBytes = (queuedBytes - dropped.remaining).coerceAtLeast(0)
        }
        if (paused) {
            // Buffer late chunks for the paused generation so a false-alarm resume finishes seamlessly.
            savedPausedChunks = savedPausedChunks + PcmChunk(generation, bytes, 0)
            savedPausedGeneration = generation
            return@synchronized true
        }
        queue.addLast(PcmChunk(generation, bytes, 0))
        queuedBytes += bytes.size
        lock.notifyAll()
        true
    }

    /**
     * Returns the current head slice if unpaused and available, or waits up to [timeoutMs].
     * Does NOT hold any AudioTrack lock while waiting.
     */
    fun awaitHead(timeoutMs: Long = 50L): Pair<PcmChunk, Long>? = synchronized(lock) {
        if (closed) return@synchronized null
        if (paused || queue.isEmpty()) {
            if (timeoutMs > 0L) {
                runCatching { lock.wait(timeoutMs) }
            }
            if (closed || paused || queue.isEmpty()) return@synchronized null
        }
        queue.peekFirst()?.let { it to epoch }
    }

    /**
     * Marks [consumedBytes] played from the current head chunk ONLY if [expectedEpoch]
     * still matches (prevents advancing state after a concurrent pause/flush).
     */
    fun markConsumed(expectedEpoch: Long, consumedBytes: Int) = synchronized(lock) {
        if (epoch != expectedEpoch || consumedBytes <= 0) return@synchronized
        val head = queue.pollFirst() ?: return@synchronized
        val newOffset = (head.offset + consumedBytes).coerceAtMost(head.bytes.size)
        val delta = newOffset - head.offset
        queuedBytes = (queuedBytes - delta).coerceAtLeast(0)
        if (newOffset < head.bytes.size) {
            queue.addFirst(head.copy(offset = newOffset))
        }
    }

    /**
     * Immediately pauses playback and saves all unplayed audio chunks (starting at the
     * exact unplayed byte offset). Bumps [epoch] so any in-flight write slice stops at once.
     */
    fun pauseForBargeIn(): PauseSnapshot = synchronized(lock) {
        epoch += 1L
        val combined = ArrayList<PcmChunk>(savedPausedChunks.size + queue.size)
        // Keep any previously saved chunks only if same generation.
        if (savedPausedGeneration == activeGeneration) {
            combined.addAll(savedPausedChunks.filter { it.remaining > 0 })
        }
        while (queue.isNotEmpty()) {
            val c = queue.removeFirst()
            if (c.remaining > 0) combined.add(c)
        }
        queuedBytes = 0
        savedPausedChunks = combined
        savedPausedGeneration = activeGeneration
        paused = true
        val total = combined.sumOf { it.remaining }
        lock.notifyAll()
        PauseSnapshot(
            generation = activeGeneration,
            bufferedBytes = total,
            epoch = epoch,
        )
    }

    /**
     * Resumes playback from the exact saved unplayed byte offset.
     * Returns number of buffered bytes restored into the active queue.
     */
    fun resumePaused(): Int = synchronized(lock) {
        if (closed) return@synchronized 0
        var restoredBytes = 0
        val toRestore = savedPausedChunks.filter { it.remaining > 0 && it.generation > pausedDiscardGeneration }
        savedPausedChunks = emptyList()
        savedPausedGeneration = -1L
        for (chunk in toRestore) {
            queue.addLast(chunk)
            queuedBytes += chunk.remaining
            restoredBytes += chunk.remaining
        }
        paused = false
        epoch += 1L
        lock.notifyAll()
        restoredBytes
    }

    /**
     * Discards all queued AND paused audio immediately and advances the generation ID so
     * any late server chunks from the old reply are dropped.
     */
    fun discardAndAdvanceGeneration(): Pair<Long, Int> = synchronized(lock) {
        val dropped = queuedBytes + savedPausedChunks.sumOf { it.remaining }
        queue.clear()
        queuedBytes = 0
        savedPausedChunks = emptyList()
        savedPausedGeneration = -1L
        pausedDiscardGeneration = activeGeneration
        activeGeneration += 1L
        paused = false
        epoch += 1L
        lock.notifyAll()
        activeGeneration to dropped
    }

    fun close() = synchronized(lock) {
        closed = true
        queue.clear()
        queuedBytes = 0
        savedPausedChunks = emptyList()
        paused = false
        epoch += 1L
        lock.notifyAll()
    }

    companion object {
        // ~10 seconds of 24 kHz 16-bit mono PCM (48,000 bytes/sec).
        const val DEFAULT_MAX_QUEUED_BYTES = 480_000
    }
}
