package com.mediatoolkit.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase3FeaturesTest {

    // ------------------------------------------------------------------
    // #7 Auto-Select Presets & Batch Command Splitting
    // ------------------------------------------------------------------

    @Test
    fun trackPresetRulesSelectsCappedVideoAndPreferredLanguages() {
        val probe = StreamProbeResult(
            manifestType = "DASH",
            sourceUrl = "https://cdn.example.com/ep01.mpd",
            videos = listOf(
                StreamTrack(TrackKind.VIDEO, 0, resolution = "3840x2160", bandwidthBps = 15_000_000L),
                StreamTrack(TrackKind.VIDEO, 1, resolution = "1920x1080", bandwidthBps = 6_000_000L),
                StreamTrack(TrackKind.VIDEO, 2, resolution = "1280x720", bandwidthBps = 3_000_000L)
            ),
            audios = listOf(
                StreamTrack(TrackKind.AUDIO, 0, language = "fr", name = "French"),
                StreamTrack(TrackKind.AUDIO, 1, language = "en-US", name = "English"),
                StreamTrack(TrackKind.AUDIO, 2, language = "ar", name = "Arabic")
            ),
            subtitles = listOf(
                StreamTrack(TrackKind.SUBTITLE, 0, language = "es", name = "Spanish"),
                StreamTrack(TrackKind.SUBTITLE, 1, language = "ar", name = "Arabic")
            )
        )

        val rules = TrackPresetRules(
            maxVideoHeight = 1080,
            audioOnly = false,
            preferredAudioLangs = "en, ar",
            preferredSubLangs = "ar"
        )
        val (vid, auds, subs) = rules.applyTo(probe)
        assertEquals(1, vid) // 1920x1080, skips 4K
        assertEquals(setOf(1, 2), auds) // English + Arabic
        assertEquals(setOf(1), subs) // Arabic subtitle

        val audioOnlyRules = TrackPresetRules(audioOnly = true, preferredAudioLangs = "ja", preferredSubLangs = "all")
        val (vid2, auds2, subs2) = audioOnlyRules.applyTo(probe)
        assertEquals(-1, vid2)
        assertEquals(setOf(0), auds2) // fallback to first audio when no match
        assertEquals(setOf(0, 1), subs2)

        // Default TrackPresetRules includes ALL subtitles automatically
        val defaultRules = TrackPresetRules()
        val (vid3, auds3, subs3) = defaultRules.applyTo(probe)
        assertEquals(0, vid3)
        assertEquals(setOf(0), auds3)
        assertEquals(setOf(0, 1), subs3)
        assertTrue(defaultRules.summary().contains("All Subs"))

        // Explicit "none" disables subtitles cleanly
        val noSubRules = TrackPresetRules(preferredSubLangs = "none")
        val (_, _, subs4) = noSubRules.applyTo(probe)
        assertTrue(subs4.isEmpty())
        assertTrue(noSubRules.summary().contains("No Subs"))
    }

    @Test
    fun batchCommandSplitterHandlesUrlsAndMultiLineCommands() {
        val raw = """
            https://cdn.example.com/ep01/master.m3u8
            https://cdn.example.com/ep02/master.mpd

            N_m3u8DL-RE "https://cdn.example.com/ep03/master.mpd" \
              --header "Referer: https://site.test" \
              --key 0123456789abcdef0123456789abcdef:fedcba9876543210fedcba9876543210 \
              --save-name "Ep 03"

            curl 'https://cdn.example.com/ep04/index.m3u8' -H 'Origin: https://site.test'
            not a url line
        """.trimIndent()

        val items = BatchCommandSplitter.splitBatchInput(raw)
        assertEquals(4, items.size)
        assertEquals("https://cdn.example.com/ep01/master.m3u8", CommandParser.parsePastedCommand(items[0]).url)
        assertEquals("https://cdn.example.com/ep02/master.mpd", CommandParser.parsePastedCommand(items[1]).url)
        val p3 = CommandParser.parsePastedCommand(items[2])
        assertEquals("https://cdn.example.com/ep03/master.mpd", p3.url)
        assertEquals("Ep 03", p3.saveName)
        assertEquals(1, p3.keys.size)
        assertEquals("https://cdn.example.com/ep04/index.m3u8", CommandParser.parsePastedCommand(items[3]).url)
    }

    // ------------------------------------------------------------------
    // #2 LogSharer Automatic Secret & Token Redaction
    // ------------------------------------------------------------------

    @Test
    fun logSharerRedactsHeadersKeysAndExpiringUrlTokens() {
        val sensitive = """
            Authorization: Bearer super_secret_jwt_123
            Cookie: session=abc999; cf_clearance=xyz
            Running --key 0123456789abcdef0123456789abcdef:fedcba9876543210fedcba9876543210
            URL: https://cdn.example.com/vod/ep1.m3u8?exp=1700000000&hmac=deadbeef&id=42&token=secret99
            WARN: Segment 507 failed: timeout
        """.trimIndent()

        val clean = LogSharer.redactSensitiveText(sensitive)
        assertFalse(clean.contains("super_secret_jwt_123"))
        assertFalse(clean.contains("abc999"))
        assertFalse(clean.contains("0123456789abcdef0123456789abcdef"))
        assertFalse(clean.contains("deadbeef"))
        assertFalse(clean.contains("secret99"))
        assertTrue(clean.contains("[REDACTED]"))
        assertTrue(clean.contains("id=42"))
        assertTrue(clean.contains("WARN: Segment 507 failed: timeout"))
    }

    // ------------------------------------------------------------------
    // #8 MediaLibraryManager MIME & Audio Helpers
    // ------------------------------------------------------------------

    @Test
    fun mediaLibraryHelpersClassifyMimeAndAudioFiles() {
        assertEquals("video/mp4", MediaLibraryManager.guessMime("mp4"))
        assertEquals("video/x-matroska", MediaLibraryManager.guessMime("mkv"))
        assertEquals("audio/mpeg", MediaLibraryManager.guessMime("mp3"))
        assertEquals("audio/mp4", MediaLibraryManager.guessMime("m4a"))

        val mp3Item = LibraryMediaItem("1", "song.mp3", "", "", 1024L, 0L, "audio/mpeg", "mp3")
        val mp4Item = LibraryMediaItem("2", "movie.mp4", "", "", 1024L, 0L, "video/mp4", "mp4")
        assertTrue(mp3Item.isAudioOnly())
        assertFalse(mp4Item.isAudioOnly())
    }
}
