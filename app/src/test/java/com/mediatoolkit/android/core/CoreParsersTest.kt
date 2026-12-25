package com.mediatoolkit.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreParsersTest {

    @Test
    fun parseFullNm3u8dlCommandAndSanitizeFilename() {
        val cmd = """
            N_m3u8DL-RE "https://vod-adaptive-ak.vimeocdn.com/v2/playlist.m3u8?sf=fmp4"
            -H "Origin: https://embed.vhx.tv"
            -H "Referer: https://embed.vhx.tv/"
            --key 02470997b6ca0d76b3e0064775e10e2f:11223344556677889900aabbccddeeff
            --save-name "Othello (2022): Full Play"
            -M format=mkv
            --thread-count 10
        """.trimIndent()

        val parsed = CommandParser.parsePastedCommand(cmd)
        assertTrue(parsed.detected)
        assertEquals("https://vod-adaptive-ak.vimeocdn.com/v2/playlist.m3u8?sf=fmp4", parsed.url)
        assertEquals(2, parsed.headers.size)
        assertEquals(1, parsed.keys.size)
        assertEquals("Othello (2022) - Full Play", parsed.saveName)
        assertFalse(parsed.saveName.contains(":"))
        assertEquals("mkv", parsed.muxFormat)
        assertEquals(10, parsed.threadCount)
    }

    @Test
    fun parseCurlCommandExtractsHeadersAndUrl() {
        val cmd = """curl 'https://cdn.example.com/master.mpd' -H 'Referer: https://site.example/' -A 'CustomAgent/1.0'"""
        val parsed = CommandParser.parsePastedCommand(cmd)
        assertTrue(parsed.detected)
        assertEquals("curl", parsed.sourceKind)
        assertEquals("https://cdn.example.com/master.mpd", parsed.url)
        assertTrue(parsed.headers.any { it.startsWith("Referer:") })
        assertTrue(parsed.headers.any { it == "User-Agent: CustomAgent/1.0" })
    }

    @Test
    fun parseHlsMasterAndMediaPlaylist() {
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio-high",NAME="Original",LANGUAGE="en",CHANNELS="2",URI="audio/high.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio-low",NAME="Original",LANGUAGE="en",CHANNELS="2",URI="audio/low.m3u8"
            #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="British English",LANGUAGE="en-GB",CHARACTERISTICS="public.accessibility.describes-music-and-sound",URI="subs/en.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=4790000,RESOLUTION=1920x1080,FRAME-RATE=25.0,CODECS="avc1.640028",AUDIO="audio-high",SUBTITLES="subs"
            video/1080p.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2194000,RESOLUTION=1280x720,FRAME-RATE=25.0,CODECS="avc1.640020"
            video/720p.m3u8
        """.trimIndent()

        val probe = ManifestParser.parseManifest(master, "https://cdn.example.com/stream/master.m3u8")
        assertEquals("HLS", probe.manifestType)
        assertEquals(2, probe.videos.size)
        assertEquals("1920x1080", probe.videos[0].resolution)
        assertEquals("https://cdn.example.com/stream/video/1080p.m3u8", probe.videos[0].mediaUrl)
        assertEquals(2, probe.audios.size)
        assertEquals(1, probe.subtitles.size)
        assertTrue(probe.subtitles[0].displayLabel().contains("describes-music-and-sound"))

        val media = """
            #EXTM3U
            #EXT-X-MEDIA-SEQUENCE:0
            #EXT-X-MAP:URI="init.mp4"
            #EXT-X-KEY:METHOD=SAMPLE-AES-CTR,URI="data:text/plain;base64,AAAA"
            #EXTINF:6.0,
            seg1.m4s
            #EXTINF:6.0,
            seg2.m4s
        """.trimIndent()
        val resolved = ManifestParser.parseHlsMediaPlaylist(media, "https://cdn.example.com/stream/video/1080p.m3u8")
        assertEquals("https://cdn.example.com/stream/video/init.mp4", resolved.initUrl)
        assertEquals(2, resolved.segments.size)
        assertEquals("https://cdn.example.com/stream/video/seg2.m4s", resolved.segments[1].url)
    }

    @Test
    fun parseDashMpdWithSegmentTimelineRepeats() {
        val mpd = """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD mediaPresentationDuration="PT12S">
              <Period>
                <AdaptationSet mimeType="video/mp4" codecs="avc1.640028">
                  <SegmentTemplate timescale="1000" initialization="init_${'$'}RepresentationID${'$'}.mp4" media="chunk_${'$'}RepresentationID${'$'}_${'$'}Number%03d${'$'}.m4s" startNumber="1">
                    <SegmentTimeline>
                      <S t="0" d="4000" r="2"/>
                    </SegmentTimeline>
                  </SegmentTemplate>
                  <Representation id="v1080" width="1920" height="1080" bandwidth="4800000" frameRate="25"/>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/mp4" lang="en">
                  <AudioChannelConfiguration value="2"/>
                  <SegmentTemplate timescale="1000" initialization="init_a.mp4" media="a_${'$'}Number${'$'}.m4s" startNumber="1" duration="4000"/>
                  <Representation id="audio-a3fd3a7c-d275-4e0e-85d1-7566e57163bf" bandwidth="255000" codecs="mp4a.40.2"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        val probe = ManifestParser.parseManifest(mpd, "https://cdn.example.com/dash/manifest.mpd")
        assertEquals("DASH", probe.manifestType)
        assertEquals(1, probe.videos.size)
        val vidSegs = probe.videos[0].preResolved!!
        assertEquals("https://cdn.example.com/dash/init_v1080.mp4", vidSegs.initUrl)
        assertEquals(3, vidSegs.segments.size)
        assertEquals("https://cdn.example.com/dash/chunk_v1080_003.m4s", vidSegs.segments[2].url)

        assertEquals(1, probe.audios.size)
        val aud = probe.audios[0]
        assertTrue(aud.displayLabel().contains("255 Kbps"))
        assertTrue(aud.detailSummaryLine().contains("audio-a3fd3a7c-d275-4e0e-85d1-7566e57163bf"))
        assertEquals(3, aud.preResolved!!.segments.size)
    }
}
