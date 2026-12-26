package com.mediatoolkit.android.core

import java.util.concurrent.atomic.AtomicLong

/**
 * Thread-safe, lock-free-friendly real-time sliding-window throughput meter.
 *
 * Uses a ring buffer of fixed time buckets (default 12 x 250ms = 3.0s window) so:
 * - Speed updates smoothly as 16 KB socket chunks stream in (no 0 -> 40 MB/s spikes).
 * - Speed drops accurately to 0 B/s within 3 seconds if a connection stalls (unlike cumulative averages).
 * - Smoothed ETA reacts cleanly to real-time speed changes without jitter.
 */
class SpeedTracker(
    private val windowMs: Long = 3000L,
    private val bucketMs: Long = 250L
) {
    private val bucketCount: Int = (windowMs / bucketMs).toInt().coerceAtLeast(4)
    private val bucketStarts = LongArray(bucketCount) { Long.MIN_VALUE }
    private val bucketBytes = LongArray(bucketCount)
    private val totalBytesCounter = AtomicLong(0L)
    @Volatile
    private var firstByteMs: Long = 0L
    @Volatile
    private var emaSpeed: Double = 0.0

    fun recordBytes(bytes: Long, nowMs: Long = System.currentTimeMillis()) {
        if (bytes <= 0L) return
        totalBytesCounter.addAndGet(bytes)
        synchronized(this) {
            if (firstByteMs == 0L) firstByteMs = nowMs
            val bucketId = nowMs / bucketMs
            val idx = ((bucketId % bucketCount) + bucketCount).toInt() % bucketCount
            val bStart = bucketId * bucketMs
            if (bucketStarts[idx] != bStart) {
                bucketStarts[idx] = bStart
                bucketBytes[idx] = bytes
            } else {
                bucketBytes[idx] += bytes
            }
        }
    }

    fun totalBytes(): Long = totalBytesCounter.get()

    /**
     * Returns the true real-time speed (bytes/sec) over the active sliding window.
     */
    fun bytesPerSecond(nowMs: Long = System.currentTimeMillis()): Long {
        val rawSpeed = synchronized(this) {
            if (firstByteMs == 0L) return 0L
            val cutoff = nowMs - windowMs
            var sum = 0L
            for (i in 0 until bucketCount) {
                if (bucketStarts[i] >= cutoff) {
                    sum += bucketBytes[i]
                }
            }
            if (sum <= 0L) {
                emaSpeed = 0.0
                return 0L
            }
            // During the very first 3 seconds of downloading, divide by actual elapsed time (min 500ms)
            // so initial speed isn't artificially damped by empty buckets.
            val effectiveWindowMs = (nowMs - firstByteMs).coerceIn(500L, windowMs)
            (sum.toDouble() / (effectiveWindowMs.toDouble() / 1000.0))
        }
        // Light EMA smoothing (alpha = 0.45) to keep UI display rock-steady without hiding real changes
        emaSpeed = if (emaSpeed <= 0.0) rawSpeed else (0.45 * rawSpeed + 0.55 * emaSpeed)
        return emaSpeed.toLong().coerceAtLeast(0L)
    }

    fun reset() {
        totalBytesCounter.set(0L)
        synchronized(this) {
            firstByteMs = 0L
            emaSpeed = 0.0
            for (i in 0 until bucketCount) {
                bucketStarts[i] = Long.MIN_VALUE
                bucketBytes[i] = 0L
            }
        }
    }
}
