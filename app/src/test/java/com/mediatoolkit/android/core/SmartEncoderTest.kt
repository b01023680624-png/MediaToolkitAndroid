package com.mediatoolkit.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SmartEncoderTest {

    @Test
    fun parsesInspectOutputFromRealMkvSample() {
        // Real inspect output matching the user's 4.8 GB 2h18m54s MKV with 2 WebVTT subtitles
        val lines = listOf(
            "Input #0, matroska,webm, from 'inspect.mkv':",
            "  Duration: 02:18:54.68, start: 0.000000, bitrate: 4969 kb/s",
            "  Stream #0:0: Video: h264 (High), yuv420p(tv, bt709, progressive), 1920x1080, 24 fps, 24 tbr, 1k tbn (default)",
            "  Stream #0:1: Audio: aac (LC), 48000 Hz, stereo, fltp (default)",
            "  Stream #0:2(en): Subtitle: webvtt (default)",
            "  Stream #0:3(es): Subtitle: webvtt"
        )
        val probe = SmartEncoder.parseInspectOutput(lines)
        assertEquals(8334.68, probe.durationSec, 0.05)
        assertEquals(4969, probe.totalBitrateKbps)
        assertEquals(1920, probe.width)
        assertEquals(1080, probe.height)
        assertEquals("h264", probe.videoCodec)
        assertEquals(1, probe.audioStreams)
        assertEquals(2, probe.subtitleStreams)
    }

    @Test
    fun parsesFfmpegProgressLineAndComputesPercentAndEta() {
        val line = "frame= 2400 fps= 48 q=26.0 size=  24576KiB time=01:09:27.34 bitrate= 480.0kbits/s speed=2.00x"
        val upd = SmartEncoder.parseProgressLine(line, totalDurationSec = 8334.68)
        assertNotNull(upd)
        assertEquals(50.0f, upd!!.percent, 0.5f)
        assertEquals(2.0, upd.speedFactor, 0.01)
        assertEquals(24576L * 1024L, upd.outSizeBytes)
        // Remaining ~4167s at 2.0x speed -> ~2084s ETA
        assertTrue(upd.etaSeconds in 2070L..2100L)
        assertTrue(upd.summaryLine().contains("2.00x"))
        assertTrue(upd.summaryLine().contains("ETA"))
    }

    @Test
    fun computesTargetBitrateAndBuildsPreservingFfmpegArgs() {
        val probe = MediaProbeSummary(
            durationSec = 8334.68,
            totalBitrateKbps = 4969,
            width = 1920,
            height = 1080,
            videoCodec = "h264",
            audioStreams = 1,
            subtitleStreams = 2
        )

        // 1500 MB target over 2h19m (~8335s) minus 160 kbps audio -> ~1300 kbps video
        val targetKbps = SmartEncoder.computeTargetVideoBitrateKbps(
            targetSizeMb = 1500,
            durationSec = probe.durationSec,
            audioChoice = AudioEncodeChoice.COPY,
            audioStreamCount = 1
        )
        assertTrue("Expected ~1250-1400 kbps, got $targetKbps", targetKbps in 1200..1450)

        // Default HEVC Balanced preset preserves all audio & subtitle tracks in MKV
        val cfg = SmartCompressConfig.fromPreset(CompressPresetId.HEVC_1080_BALANCED)
        val args = SmartEncoder.buildFfmpegArgs(
            inputFile = File("/tmp/in.mkv"),
            outputFile = File("/tmp/out.mkv"),
            config = cfg,
            probe = probe,
            hardwareEncoderName = null
        )
        assertTrue(args.contains("libx265"))
        assertTrue(args.contains("-g"))
        assertTrue(args.contains("120"))
        assertTrue(args.contains("-map"))
        assertTrue(args.contains("0:a?"))
        assertTrue(args.contains("0:s?"))
        assertTrue(args.contains("-c:a"))
        assertTrue(args.contains("copy"))
        assertTrue(args.contains("-c:s"))
        assertFalse(args.contains("hevc_mediacodec"))

        // Hardware HEVC args include hevc_mediacodec + -ndk_codec 1 + -bitrate_mode vbr + -g 120
        val hwArgs = SmartEncoder.buildFfmpegArgs(
            inputFile = File("/tmp/in.mkv"),
            outputFile = File("/tmp/out.mkv"),
            config = SmartCompressConfig.fromPreset(CompressPresetId.HW_HEVC_FAST),
            probe = probe,
            hardwareEncoderName = "hevc_mediacodec"
        )
        assertTrue(hwArgs.contains("hevc_mediacodec"))
        assertTrue(hwArgs.contains("-ndk_codec"))
        assertTrue(hwArgs.contains("-bitrate_mode"))
        assertTrue(hwArgs.contains("vbr"))
        assertTrue(hwArgs.contains("-g"))
        assertTrue(hwArgs.contains("120"))

        // Hardware AV1 args include av1_mediacodec with lower bitrate than HEVC
        val av1Args = SmartEncoder.buildFfmpegArgs(
            inputFile = File("/tmp/in.mkv"),
            outputFile = File("/tmp/out.mkv"),
            config = SmartCompressConfig.fromPreset(CompressPresetId.HW_AV1_FAST),
            probe = probe,
            hardwareEncoderName = "av1_mediacodec"
        )
        assertTrue(av1Args.contains("av1_mediacodec"))
        assertTrue(av1Args.contains("vbr"))
        val hevcKbps = SmartEncoder.computeHwBitrateKbps(SmartCompressConfig.fromPreset(CompressPresetId.HW_HEVC_FAST), probe, isAv1 = false)
        val av1Kbps = SmartEncoder.computeHwBitrateKbps(SmartCompressConfig.fromPreset(CompressPresetId.HW_AV1_FAST), probe, isAv1 = true)
        assertTrue("Expected AV1 bitrate ($av1Kbps) < HEVC bitrate ($hevcKbps)", av1Kbps < hevcKbps)

        // 10s sample estimation: 2 MB per 10s over 8335s -> ~1.67 GB
        val estFull = SmartEncoder.estimateFullSizeFromSample(2L * 1024L * 1024L, 10.0, 8335.0)
        assertTrue(estFull in 1_650_000_000L..1_800_000_000L)
    }
}
