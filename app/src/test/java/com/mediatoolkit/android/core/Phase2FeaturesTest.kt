package com.mediatoolkit.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Phase2FeaturesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // ------------------------------------------------------------------
    // #10 In-App Updater version comparison
    // ------------------------------------------------------------------

    @Test
    fun appUpdaterVersionComparisonHandlesSemverAndBuildSuffixes() {
        assertEquals(listOf(1, 1, 0), AppUpdater.parseVersionTuple("v1.1.0-build.5"))
        assertEquals(listOf(2, 0, 1), AppUpdater.parseVersionTuple("V2.0.1"))

        assertTrue(AppUpdater.isRemoteNewer("1.0.0", "v1.0.0-build.2", "v1.1.0-build.3"))
        assertTrue(AppUpdater.isRemoteNewer("1.1.0", "v1.1.0-build.3", "v1.1.0-build.4"))
        assertFalse(AppUpdater.isRemoteNewer("1.1.0", "v1.1.0-build.4", "v1.1.0-build.4"))
        assertFalse(AppUpdater.isRemoteNewer("1.2.0", "v1.2.0-build.1", "v1.1.0-build.9"))
        assertFalse(AppUpdater.isRemoteNewer("1.1.0", "", "v1.1.0-build.3"))
        assertFalse(AppUpdater.isRemoteNewer("1.1.0", "", ""))
    }

    // ------------------------------------------------------------------
    // #7 Speed, Downloaded Size, and ETA formatting
    // ------------------------------------------------------------------

    @Test
    fun formatUtilsFormatsBytesSpeedAndEta() {
        assertEquals("0 B", FormatUtils.formatBytes(0L))
        assertEquals("512 B", FormatUtils.formatBytes(512L))
        assertEquals("1.5 KB", FormatUtils.formatBytes(1536L))
        assertEquals("2.5 MB", FormatUtils.formatBytes((2.5 * 1024 * 1024).toLong()))

        assertEquals("", FormatUtils.formatSpeed(0L))
        assertEquals("4.0 MB/s", FormatUtils.formatSpeed(4L * 1024L * 1024L))

        assertEquals("", FormatUtils.formatEta(0L))
        assertEquals("01:05", FormatUtils.formatEta(65L))
        assertEquals("1:01:05", FormatUtils.formatEta(3665L))
    }

    // ------------------------------------------------------------------
    // #6 Smart Duplicate Detection (URL token stripping, queue + persisted history)
    // ------------------------------------------------------------------

    @Test
    fun downloadHistoryNormalizesVolatileTokensAndTitles() {
        val u1 = "https://cdn.example.com/exp=1700000000/hmac=abc123/vod/ep01/master.m3u8?exp=1700000000&hmac=abc123&psid=xyz&id=42"
        val u2 = "https://cdn.example.com/exp=1799999999/hmac=zzz999/vod/ep01/master.m3u8?id=42&token=fresh&rh=777&pathsig=aaa"
        assertEquals(DownloadHistory.normalizeStreamUrl(u1), DownloadHistory.normalizeStreamUrl(u2))
        assertEquals("https://cdn.example.com/vod/ep01/master.m3u8?id=42", DownloadHistory.normalizeStreamUrl(u1))

        assertEquals("my awesome episode", DownloadHistory.normalizeTitle("My_Awesome-Episode.mp4"))
        assertEquals("", DownloadHistory.normalizeTitle("master"))
        assertEquals("", DownloadHistory.normalizeTitle("stream_20261225_101500"))
    }

    @Test
    fun downloadHistoryDetectsQueueAndPersistedHistoryDuplicates() {
        val histFile = File(tempFolder.root, "download_history.json")
        val history = DownloadHistory(histFile)

        val job = DownloadJobState(
            jobId = "job-1",
            title = "Episode 05",
            sourceUrl = "https://cdn.example.com/vod/ep05/master.mpd?exp=111&hmac=aaa",
            headers = emptyList(),
            keys = emptyList(),
            saveName = "Episode 05",
            muxFormat = "mp4",
            autoMux = true,
            threadCount = 6,
            retryCount = 3,
            tracks = emptyList(),
            status = JobStatus.COMPLETED,
            outputPath = "Downloads/MediaToolkit/Episode 05.mp4"
        )
        history.recordJob(job)
        assertEquals(1, history.count())

        // Match against active queue first
        val queueMatch = history.findDuplicate(
            url = "https://cdn.example.com/vod/ep05/master.mpd?exp=999&hmac=bbb",
            saveName = "Different Name",
            queueJobs = listOf(job)
        )
        assertNotNull(queueMatch)
        assertEquals("queue", queueMatch?.source)
        assertEquals("job-1", queueMatch?.jobId)

        // Reload from disk with empty queue — still catches duplicate via persisted history!
        val reloaded = DownloadHistory(histFile)
        val histMatch = reloaded.findDuplicate(
            url = "https://cdn.example.com/vod/ep05/master.mpd?token=newtoken",
            saveName = "Episode 05",
            queueJobs = emptyList()
        )
        assertNotNull(histMatch)
        assertEquals("history", histMatch?.source)
        assertTrue(histMatch!!.bannerText().contains("Already added before"))

        // Unrelated item returns null
        val noMatch = reloaded.findDuplicate(
            url = "https://cdn.example.com/vod/ep06/master.mpd",
            saveName = "Episode 06",
            queueJobs = emptyList()
        )
        assertNull(noMatch)

        reloaded.clear()
        assertEquals(0, reloaded.count())
    }

    // ------------------------------------------------------------------
    // #4 Critical-Phase Protection & #2/#1 Stable Track Matching
    // ------------------------------------------------------------------

    @Test
    fun stableMatchKeyIgnoresExpiredUrlsAndCriticalPhaseFlagsCorrectly() {
        val t1 = StreamTrack(
            kind = TrackKind.VIDEO,
            index = 0,
            groupId = "v1080",
            resolution = "1920x1080",
            bandwidthBps = 5_000_000L,
            codecs = "avc1.640028",
            mediaUrl = "https://cdn.example.com/v.m3u8?exp=111"
        )
        val t2 = t1.copy(mediaUrl = "https://cdn.example.com/v.m3u8?exp=999")
        assertEquals(t1.stableMatchKey(), t2.stableMatchKey())

        val baseJob = DownloadJobState(
            jobId = "j2",
            title = "Test",
            sourceUrl = "https://cdn.example.com/m.mpd",
            headers = emptyList(),
            keys = emptyList(),
            saveName = "Test",
            muxFormat = "mp4",
            autoMux = true,
            threadCount = 4,
            retryCount = 3,
            tracks = emptyList(),
            status = JobStatus.RUNNING,
            activePhase = "downloading"
        )
        assertFalse(baseJob.isCriticalPhase)
        assertEquals("", baseJob.criticalPhaseLabel)

        val decryptingJob = baseJob.copy(activePhase = "decrypting")
        assertTrue(decryptingJob.isCriticalPhase)
        assertEquals("Decrypting", decryptingJob.criticalPhaseLabel)

        val muxingJob = baseJob.copy(activePhase = "muxing")
        assertTrue(muxingJob.isCriticalPhase)
        assertEquals("Muxing", muxingJob.criticalPhaseLabel)

        val pausedMux = muxingJob.copy(status = JobStatus.PAUSED)
        assertFalse(pausedMux.isCriticalPhase)
    }
}
