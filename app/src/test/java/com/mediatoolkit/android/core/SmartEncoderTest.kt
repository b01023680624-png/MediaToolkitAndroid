package com.mediatoolkit.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SmartEncoderTest {

    @Test
    fun parsesInspectOutputAndColorMetadataFromRealMkvSample() {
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
        assertEquals("tv", probe.colorRange)
        assertEquals("bt709", probe.colorPrimaries)
        assertEquals("bt709", probe.colorTrc)
        assertEquals("bt709", probe.colorSpace)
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
        assertTrue(upd.etaSeconds in 2070L..2100L)
        assertTrue(upd.summaryLine().contains("2.00x"))
        assertTrue(upd.summaryLine().contains("ETA"))
    }

    @Test
    fun fixABAndCArgsPreserveColorLockHwHevcHqAndX265CinemaSharp() {
        val probe = MediaProbeSummary(
            durationSec = 8334.68,
            totalBitrateKbps = 4969,
            width = 1920,
            height = 1080,
            videoCodec = "h264",
            colorRange = "tv",
            colorPrimaries = "bt709",
            colorTrc = "bt709",
            colorSpace = "bt709",
            audioStreams = 1,
            subtitleStreams = 2
        )

        // Target size bitrate calculation: 1500 MB over 2h19m (~8335s)
        val targetKbps = SmartEncoder.computeTargetVideoBitrateKbps(
            targetSizeMb = 1500,
            durationSec = probe.durationSec,
            audioChoice = AudioEncodeChoice.COPY,
            audioStreamCount = 1
        )
        assertTrue("Expected ~1250-1400 kbps, got $targetKbps", targetKbps in 1200..1450)

        // Fix B + Fix A: Hardware HEVC HQ (~2350 kbps VBR + 10-bit + B-frames + BT.709 color lock)
        val hwHqCfg = SmartCompressConfig.fromPreset(CompressPresetId.HW_HEVC_HQ)
        val hwHqArgs = SmartEncoder.buildFfmpegArgs(
            inputFile = File("/tmp/in.mkv"),
            outputFile = File("/tmp/out.mkv"),
            config = hwHqCfg,
            probe = probe,
            hardwareEncoderName = "hevc_mediacodec",
            use10Bit = true,
            enableHwBFrames = true
        )
        assertTrue(hwHqArgs.contains("hevc_mediacodec"))
        assertTrue(hwHqArgs.contains("-ndk_codec"))
        assertTrue(hwHqArgs.contains("-bitrate_mode"))
        assertTrue(hwHqArgs.contains("vbr"))
        assertTrue(hwHqArgs.contains("-g"))
        assertTrue(hwHqArgs.contains("120"))
        assertTrue(hwHqArgs.contains("p010le"))
        assertTrue(hwHqArgs.contains("main10"))
        assertTrue(hwHqArgs.contains("-bf"))
        assertTrue(hwHqArgs.contains("-color_primaries"))
        assertTrue(hwHqArgs.contains("bt709"))
        assertTrue(hwHqArgs.contains("-color_range"))
        assertTrue(hwHqArgs.contains("tv"))
        assertTrue(hwHqArgs.contains("0:s?"))

        val hqKbps = SmartEncoder.computeHwBitrateKbps(hwHqCfg, probe, isAv1 = false)
        val fastKbps = SmartEncoder.computeHwBitrateKbps(SmartCompressConfig.fromPreset(CompressPresetId.HW_HEVC_FAST), probe, isAv1 = false)
        assertTrue("Expected HW HQ ($hqKbps) > HW Compact ($fastKbps)", hqKbps > fastKbps)

        // Fix C + Fix A: x265 10-Bit Cinema Sharp (yuv420p10le + no-sao + deblock -1,-1 + AQ3 + BT.709 VUI)
        val cinemaCfg = SmartCompressConfig.fromPreset(CompressPresetId.HEVC_10BIT_CINEMA)
        val cinemaArgs = SmartEncoder.buildFfmpegArgs(
            inputFile = File("/tmp/in.mkv"),
            outputFile = File("/tmp/out.mkv"),
            config = cinemaCfg,
            probe = probe,
            hardwareEncoderName = null,
            use10Bit = true
        )
        assertTrue(cinemaArgs.contains("libx265"))
        assertTrue(cinemaArgs.contains("yuv420p10le"))
        assertTrue(cinemaArgs.contains("main10"))
        val x265ParamIdx = cinemaArgs.indexOf("-x265-params")
        assertTrue(x265ParamIdx >= 0)
        val x265Params = cinemaArgs[x265ParamIdx + 1]
        assertTrue(x265Params.contains("no-sao=1"))
        assertTrue(x265Params.contains("deblock=-1,-1"))
        assertTrue(x265Params.contains("aq-mode=3"))
        assertTrue(x265Params.contains("colorprim=bt709"))
        assertTrue(x265Params.contains("transfer=bt709"))
        assertTrue(x265Params.contains("colormatrix=bt709"))
        assertTrue(x265Params.contains("range=limited"))
        assertFalse(cinemaArgs.contains("hevc_mediacodec"))

        // Hardware AV1 lower bitrate than HEVC
        val av1Kbps = SmartEncoder.computeHwBitrateKbps(SmartCompressConfig.fromPreset(CompressPresetId.HW_AV1_FAST), probe, isAv1 = true)
        assertTrue("Expected AV1 bitrate ($av1Kbps) < HW HQ ($hqKbps)", av1Kbps < hqKbps)

        // 10s sample estimation
        val estFull = SmartEncoder.estimateFullSizeFromSample(2L * 1024L * 1024L, 10.0, 8335.0)
        assertTrue(estFull in 1_650_000_000L..1_800_000_000L)
    }

    @Test
    fun smartCompressConfigSerializesAndRestoresCustomOptionsCleanly() {
        val custom = SmartCompressConfig(
            presetId = CompressPresetId.CUSTOM,
            codec = VideoCodecChoice.HEVC_X265,
            crf = 21,
            targetSizeMb = 1650,
            speedPreset = "medium",
            maxHeight = 720,
            container = "mkv",
            audioChoice = AudioEncodeChoice.OPUS_96,
            keepAllStreams = true,
            prefer10Bit = true,
            cinemaSharpTuning = true
        )
        val json = custom.toJson()
        val restored = SmartCompressConfig.fromJson(json)
        assertEquals(CompressPresetId.CUSTOM, restored.presetId)
        assertEquals(VideoCodecChoice.HEVC_X265, restored.codec)
        assertEquals(21, restored.crf)
        assertEquals(1650, restored.targetSizeMb)
        assertEquals("medium", restored.speedPreset)
        assertEquals(720, restored.maxHeight)
        assertEquals(AudioEncodeChoice.OPUS_96, restored.audioChoice)
        assertTrue(restored.prefer10Bit)
        assertTrue(restored.cinemaSharpTuning)

        // Fallback when JSON is empty uses fallbackPresetId
        val fallback = SmartCompressConfig.fromJson("", CompressPresetId.HEVC_10BIT_CINEMA.name)
        assertEquals(CompressPresetId.HEVC_10BIT_CINEMA, fallback.presetId)
        assertEquals(VideoCodecChoice.HEVC_X265, fallback.codec)
    }
}
