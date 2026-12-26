package com.mediatoolkit.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedTrackerTest {

    @Test
    fun measuresRealTimeSpeedAndDropsToZeroOnStall() {
        val tracker = SpeedTracker(windowMs = 3000L, bucketMs = 250L)
        val t0 = 10_000L

        // Stream 1 MB/sec (250 KB every 250ms) for 3 seconds
        for (step in 0 until 12) {
            tracker.recordBytes(250_000L, nowMs = t0 + step * 250L)
        }
        val steadySpeed = tracker.bytesPerSecond(nowMs = t0 + 3000L)
        assertTrue("Expected ~1,000,000 B/s, got $steadySpeed", steadySpeed in 850_000L..1_150_000L)
        assertEquals(3_000_000L, tracker.totalBytes())

        // Simulate complete network stall for 3.5 seconds -> speed MUST drop to 0 B/s (not fake cumulative avg!)
        val stalledSpeed = tracker.bytesPerSecond(nowMs = t0 + 6500L)
        assertEquals(0L, stalledSpeed)
    }

    @Test
    fun weightedProgressReflectsVideoSizeInsteadOfTreatingSubtitleEqually() {
        val tracks = listOf(
            TrackTask("v0", TrackKind.VIDEO, "Video", "", "", "mp4", status = TrackStatus.RUNNING, progress = 50f),
            TrackTask("a0", TrackKind.AUDIO, "Audio", "", "", "m4a", status = TrackStatus.PENDING, progress = 0f),
            TrackTask("s0", TrackKind.SUBTITLE, "Sub 1", "en", "", "vtt", status = TrackStatus.PENDING, progress = 0f),
            TrackTask("s1", TrackKind.SUBTITLE, "Sub 2", "es", "", "vtt", status = TrackStatus.PENDING, progress = 0f)
        )
        // Video at 50% (weight 80 of 103 total including mux) should be ~38-40%, NOT ~10%!
        val pctHalfVideo = DownloadEngine.computeOverallProgress(tracks, autoMux = true, muxDone = false)
        assertTrue("Expected ~38-42%, got $pctHalfVideo", pctHalfVideo in 36f..43f)

        // Video at 100% should be ~78% (not 20%)
        val tracksVidDone = tracks.mapIndexed { i, t ->
            if (i == 0) t.copy(status = TrackStatus.COMPLETED, progress = 100f) else t
        }
        val pctVidDone = DownloadEngine.computeOverallProgress(tracksVidDone, autoMux = true, muxDone = false)
        assertTrue("Expected ~75-82%, got $pctVidDone", pctVidDone in 74f..83f)
    }
}
