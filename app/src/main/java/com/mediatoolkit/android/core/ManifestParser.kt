package com.mediatoolkit.android.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.StringReader
import java.net.URI
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory

object ManifestParser {

    fun resolveUrl(baseUrl: String, relative: String): String {
        val rel = relative.trim()
        if (rel.isEmpty()) return baseUrl
        if (rel.startsWith("http://", true) || rel.startsWith("https://", true)) return rel
        return try {
            URI(baseUrl).resolve(rel).toString()
        } catch (_: Exception) {
            rel
        }
    }

    fun parseAttributes(attrLine: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        val regex = Regex("""([A-Z0-9-]+)=("([^"]*)"|([^,]*))""")
        for (m in regex.findAll(attrLine)) {
            val key = m.groupValues[1]
            val valStr = if (m.groupValues[2].startsWith("\"")) m.groupValues[3] else m.groupValues[4]
            map[key] = valStr.trim()
        }
        return map
    }

    fun parseManifest(content: String, baseUrl: String): StreamProbeResult {
        val trimmed = content.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        return if (trimmed.startsWith("#EXTM3U", ignoreCase = true)) {
            parseHlsMasterOrMedia(trimmed, baseUrl)
        } else if (trimmed.contains("<MPD", ignoreCase = true)) {
            parseDashMpd(trimmed, baseUrl)
        } else {
            throw IllegalArgumentException("Unrecognized manifest format (expected HLS #EXTM3U or DASH <MPD>).")
        }
    }

    // ── HLS (.m3u8) Master & Media Playlist Parser ────────────────────────────────

    fun parseHlsMasterOrMedia(content: String, baseUrl: String): StreamProbeResult {
        val lines = content.lines().map { it.trim() }
        val isMaster = lines.any { it.startsWith("#EXT-X-STREAM-INF:") || it.startsWith("#EXT-X-MEDIA:") }

        if (!isMaster) {
            val resolved = parseHlsMediaPlaylist(content, baseUrl, isSubtitle = false)
            val single = StreamTrack(
                kind = TrackKind.VIDEO,
                index = 0,
                groupId = "default",
                name = "Direct HLS Stream (${resolved.segments.size} segments)",
                mediaUrl = baseUrl,
                preResolved = resolved
            )
            return StreamProbeResult("HLS", baseUrl, videos = listOf(single))
        }

        val videos = mutableListOf<StreamTrack>()
        val audios = mutableListOf<StreamTrack>()
        val subtitles = mutableListOf<StreamTrack>()
        var idxCounter = 0

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            when {
                line.startsWith("#EXT-X-MEDIA:") -> {
                    val attrs = parseAttributes(line.substringAfter(":"))
                    val type = attrs["TYPE"]?.uppercase().orEmpty()
                    val uri = attrs["URI"].orEmpty()
                    if (uri.isNotBlank() && (type == "AUDIO" || type == "SUBTITLES" || type == "CLOSED-CAPTIONS")) {
                        val absUri = resolveUrl(baseUrl, uri)
                        val groupId = attrs["GROUP-ID"].orEmpty()
                        val name = attrs["NAME"].orEmpty()
                        val lang = attrs["LANGUAGE"].orEmpty()
                        val channels = attrs["CHANNELS"]?.substringBefore("/").orEmpty()
                        val chars = attrs["CHARACTERISTICS"].orEmpty()
                        val role = chars.split(",")
                            .map { it.trim().substringAfterLast(".") }
                            .filter { it.isNotBlank() }
                            .joinToString(", ")
                        if (type == "AUDIO") {
                            audios += StreamTrack(
                                kind = TrackKind.AUDIO,
                                index = idxCounter++,
                                groupId = groupId,
                                language = lang,
                                name = name,
                                channels = channels,
                                role = role,
                                mediaUrl = absUri
                            )
                        } else {
                            val ext = when {
                                absUri.contains(".srt", true) -> "srt"
                                else -> "vtt"
                            }
                            subtitles += StreamTrack(
                                kind = TrackKind.SUBTITLE,
                                index = idxCounter++,
                                groupId = groupId,
                                language = lang,
                                name = name,
                                role = role,
                                extension = ext,
                                mediaUrl = absUri
                            )
                        }
                    }
                }

                line.startsWith("#EXT-X-STREAM-INF:") -> {
                    val attrs = parseAttributes(line.substringAfter(":"))
                    // Find next non-empty, non-comment URI line
                    var uri = ""
                    var j = i + 1
                    while (j < lines.size) {
                        val cand = lines[j]
                        if (cand.isNotBlank() && !cand.startsWith("#")) {
                            uri = cand
                            i = j
                            break
                        }
                        j++
                    }
                    if (uri.isNotBlank()) {
                        val bw = attrs["BANDWIDTH"]?.toLongOrNull()
                            ?: attrs["AVERAGE-BANDWIDTH"]?.toLongOrNull()
                            ?: 0L
                        val res = attrs["RESOLUTION"].orEmpty()
                        val codecs = attrs["CODECS"].orEmpty()
                        val fps = attrs["FRAME-RATE"].orEmpty()
                        videos += StreamTrack(
                            kind = TrackKind.VIDEO,
                            index = idxCounter++,
                            resolution = res,
                            bandwidthBps = bw,
                            codecs = codecs,
                            frameRate = fps,
                            mediaUrl = resolveUrl(baseUrl, uri)
                        )
                    }
                }
            }
            i++
        }

        val sortedVideos = videos
            .distinctBy { "${it.mediaUrl}|${it.resolution}|${it.bandwidthBps}" }
            .sortedWith(compareByDescending<StreamTrack> { it.height }.thenByDescending { it.bandwidthBps })
        val sortedAudios = audios
            .distinctBy { "${it.mediaUrl}|${it.groupId}|${it.language}|${it.name}" }
            .sortedWith(compareByDescending<StreamTrack> { it.bandwidthBps }.thenBy { it.language.lowercase() }.thenBy { it.name.lowercase() })
        val sortedSubs = subtitles
            .distinctBy { "${it.mediaUrl}|${it.language}|${it.name}" }
            .sortedWith(compareBy<StreamTrack> { it.language.lowercase() }.thenBy { it.name.lowercase() })

        return StreamProbeResult("HLS", baseUrl, sortedVideos, sortedAudios, sortedSubs)
    }

    fun parseHlsMediaPlaylist(content: String, baseUrl: String, isSubtitle: Boolean = false): ResolvedMediaPlaylist {
        val lines = content.lines().map { it.trim() }
        var initUrl = ""
        var curKeyMethod = ""
        var curKeyUri = ""
        var curKeyIv = ""
        var mediaSequence = 0
        val segments = mutableListOf<SegmentItem>()
        var segIdx = 0

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    mediaSequence = line.substringAfter(":").trim().toIntOrNull() ?: 0
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    val attrs = parseAttributes(line.substringAfter(":"))
                    val uri = attrs["URI"].orEmpty()
                    if (uri.isNotBlank() && initUrl.isBlank()) {
                        initUrl = resolveUrl(baseUrl, uri)
                    }
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    val attrs = parseAttributes(line.substringAfter(":"))
                    val method = attrs["METHOD"]?.uppercase().orEmpty()
                    if (method == "NONE") {
                        curKeyMethod = ""
                        curKeyUri = ""
                        curKeyIv = ""
                    } else if (method == "AES-128") {
                        curKeyMethod = "AES-128"
                        curKeyUri = attrs["URI"]?.let { resolveUrl(baseUrl, it) }.orEmpty()
                        curKeyIv = attrs["IV"].orEmpty()
                    }
                    // SAMPLE-AES / SAMPLE-AES-CTR / data: PSSH tags are handled by mp4decrypt --key
                }
                line.isNotBlank() && !line.startsWith("#") -> {
                    val absUrl = resolveUrl(baseUrl, line)
                    val ivHex = if (curKeyMethod == "AES-128") {
                        curKeyIv.ifBlank {
                            String.format("%032x", mediaSequence + segIdx)
                        }
                    } else ""
                    segments += SegmentItem(
                        index = segIdx,
                        url = absUrl,
                        keyMethod = curKeyMethod,
                        keyUri = curKeyUri,
                        keyIvHex = ivHex
                    )
                    segIdx++
                }
            }
            i++
        }

        return ResolvedMediaPlaylist(
            initUrl = initUrl,
            segments = segments,
            isSubtitle = isSubtitle
        )
    }

    // ── DASH (.mpd) XML Parser ────────────────────────────────────────────────────

    private fun parseIsoDurationSeconds(iso: String): Double {
        if (iso.isBlank()) return 0.0
        val m = Regex("""PT(?:(\d+(?:\.\d+)?)H)?(?:(\d+(?:\.\d+)?)M)?(?:(\d+(?:\.\d+)?)S)?""", RegexOption.IGNORE_CASE)
            .find(iso.trim()) ?: return 0.0
        val h = m.groupValues[1].toDoubleOrNull() ?: 0.0
        val min = m.groupValues[2].toDoubleOrNull() ?: 0.0
        val s = m.groupValues[3].toDoubleOrNull() ?: 0.0
        return h * 3600.0 + min * 60.0 + s
    }

    private fun childElements(parent: Element, tagName: String): List<Element> {
        val list = mutableListOf<Element>()
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val n = children.item(i)
            if (n.nodeType == Node.ELEMENT_NODE) {
                val el = n as Element
                val local = el.localName ?: el.tagName.substringAfter(":")
                if (local.equals(tagName, ignoreCase = true)) {
                    list += el
                }
            }
        }
        return list
    }

    private fun firstChildElement(parent: Element, tagName: String): Element? =
        childElements(parent, tagName).firstOrNull()

    private fun expandDashTemplate(
        template: String,
        repId: String,
        bandwidth: Long,
        number: Long? = null,
        time: Long? = null
    ): String {
        var out = template
            .replace("\$RepresentationID\$", repId)
            .replace("\$Bandwidth\$", bandwidth.toString())
        if (number != null) {
            out = Regex("\\\$Number(?:%0?(\\d+)d)?\\\$").replace(out) { m ->
                val width = m.groupValues[1].toIntOrNull()
                if (width != null && width > 0) number.toString().padStart(width, '0') else number.toString()
            }
        }
        if (time != null) {
            out = Regex("\\\$Time(?:%0?(\\d+)d)?\\\$").replace(out) { m ->
                val width = m.groupValues[1].toIntOrNull()
                if (width != null && width > 0) time.toString().padStart(width, '0') else time.toString()
            }
        }
        return out.replace("$$", "$")
    }

    fun parseDashMpd(xmlContent: String, baseUrl: String): StreamProbeResult {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }
        val doc = factory.newDocumentBuilder().parse(InputSource(StringReader(xmlContent)))
        val mpd = doc.documentElement
        val mpdDurationSec = parseIsoDurationSeconds(mpd.getAttribute("mediaPresentationDuration"))
        val mpdBaseUrl = firstChildElement(mpd, "BaseURL")?.textContent?.trim()?.let {
            resolveUrl(baseUrl, it)
        } ?: baseUrl

        val videos = mutableListOf<StreamTrack>()
        val audios = mutableListOf<StreamTrack>()
        val subtitles = mutableListOf<StreamTrack>()
        var idxCounter = 0

        val periods = childElements(mpd, "Period")
        for (period in periods) {
            val periodDurSec = parseIsoDurationSeconds(period.getAttribute("duration"))
                .takeIf { it > 0.0 } ?: mpdDurationSec
            val periodBase = firstChildElement(period, "BaseURL")?.textContent?.trim()?.let {
                resolveUrl(mpdBaseUrl, it)
            } ?: mpdBaseUrl

            for (adapt in childElements(period, "AdaptationSet")) {
                val adaptMime = adapt.getAttribute("mimeType").lowercase()
                val adaptContent = adapt.getAttribute("contentType").lowercase()
                val adaptLang = adapt.getAttribute("lang").trim()
                val adaptCodecs = adapt.getAttribute("codecs").trim()
                val adaptFps = adapt.getAttribute("frameRate").trim()
                val adaptLabel = firstChildElement(adapt, "Label")?.textContent?.trim().orEmpty()
                val adaptRole = firstChildElement(adapt, "Role")?.getAttribute("value")?.trim().orEmpty()
                val adaptBase = firstChildElement(adapt, "BaseURL")?.textContent?.trim()?.let {
                    resolveUrl(periodBase, it)
                } ?: periodBase
                val adaptSegTpl = firstChildElement(adapt, "SegmentTemplate")
                val adaptChannels = firstChildElement(adapt, "AudioChannelConfiguration")
                    ?.getAttribute("value")?.trim().orEmpty()

                for (rep in childElements(adapt, "Representation")) {
                    val repId = rep.getAttribute("id").trim()
                    val mime = rep.getAttribute("mimeType").lowercase().ifBlank { adaptMime }
                    val codecs = rep.getAttribute("codecs").trim().ifBlank { adaptCodecs }
                    val bw = rep.getAttribute("bandwidth").toLongOrNull() ?: 0L
                    val width = rep.getAttribute("width").toIntOrNull() ?: 0
                    val height = rep.getAttribute("height").toIntOrNull() ?: 0
                    val fps = rep.getAttribute("frameRate").trim().ifBlank { adaptFps }
                    val channels = firstChildElement(rep, "AudioChannelConfiguration")
                        ?.getAttribute("value")?.trim()?.ifBlank { adaptChannels } ?: adaptChannels

                    val kind = when {
                        adaptContent == "audio" || mime.startsWith("audio/") -> TrackKind.AUDIO
                        adaptContent == "text" || mime.startsWith("text/") || mime.contains("ttml") || mime.contains("vtt") -> TrackKind.SUBTITLE
                        else -> TrackKind.VIDEO
                    }

                    val repBase = firstChildElement(rep, "BaseURL")?.textContent?.trim()?.let {
                        resolveUrl(adaptBase, it)
                    } ?: adaptBase

                    val segTpl = firstChildElement(rep, "SegmentTemplate") ?: adaptSegTpl
                    val segList = firstChildElement(rep, "SegmentList")
                    val resolved = resolveDashTrackSegments(
                        segTpl = segTpl,
                        segList = segList,
                        repBaseUrl = repBase,
                        repId = repId,
                        bandwidth = bw,
                        periodDurationSec = periodDurSec,
                        isSubtitle = kind == TrackKind.SUBTITLE
                    )

                    val resolution = if (width > 0 && height > 0) "${width}x${height}" else ""
                    val ext = when {
                        kind == TrackKind.SUBTITLE && (mime.contains("vtt") || repBase.contains(".vtt", true)) -> "vtt"
                        kind == TrackKind.SUBTITLE && (mime.contains("srt") || repBase.contains(".srt", true)) -> "srt"
                        kind == TrackKind.SUBTITLE && mime.contains("ttml") -> "ttml"
                        else -> ""
                    }

                    val track = StreamTrack(
                        kind = kind,
                        index = idxCounter++,
                        groupId = repId,
                        resolution = resolution,
                        bandwidthBps = bw,
                        codecs = codecs,
                        frameRate = fps,
                        language = adaptLang,
                        name = adaptLabel,
                        channels = channels,
                        role = adaptRole,
                        extension = ext,
                        mediaUrl = repBase,
                        preResolved = resolved
                    )
                    when (kind) {
                        TrackKind.VIDEO -> videos += track
                        TrackKind.AUDIO -> audios += track
                        TrackKind.SUBTITLE -> subtitles += track
                    }
                }
            }
        }

        val sortedVideos = videos.sortedWith(compareByDescending<StreamTrack> { it.height }.thenByDescending { it.bandwidthBps })
        val sortedAudios = audios.sortedWith(compareByDescending<StreamTrack> { it.bandwidthBps }.thenBy { it.language.lowercase() })
        val sortedSubs = subtitles.sortedWith(compareBy<StreamTrack> { it.language.lowercase() }.thenBy { it.name.lowercase() })
        return StreamProbeResult("DASH", baseUrl, sortedVideos, sortedAudios, sortedSubs)
    }

    private fun resolveDashTrackSegments(
        segTpl: Element?,
        segList: Element?,
        repBaseUrl: String,
        repId: String,
        bandwidth: Long,
        periodDurationSec: Double,
        isSubtitle: Boolean
    ): ResolvedMediaPlaylist {
        if (segTpl != null) {
            val initTpl = segTpl.getAttribute("initialization").trim()
            val mediaTpl = segTpl.getAttribute("media").trim()
            val timescale = segTpl.getAttribute("timescale").toLongOrNull()?.takeIf { it > 0 } ?: 1L
            val startNum = segTpl.getAttribute("startNumber").toLongOrNull() ?: 1L
            val segDur = segTpl.getAttribute("duration").toLongOrNull() ?: 0L

            val initUrl = if (initTpl.isNotBlank()) {
                resolveUrl(repBaseUrl, expandDashTemplate(initTpl, repId, bandwidth))
            } else ""

            val segments = mutableListOf<SegmentItem>()
            val timeline = firstChildElement(segTpl, "SegmentTimeline")
            if (timeline != null && mediaTpl.isNotBlank()) {
                var curTime = 0L
                var num = startNum
                var idx = 0
                for (sEl in childElements(timeline, "S")) {
                    val tAttr = sEl.getAttribute("t").toLongOrNull()
                    if (tAttr != null) curTime = tAttr
                    val dAttr = sEl.getAttribute("d").toLongOrNull() ?: 0L
                    val rAttr = sEl.getAttribute("r").toLongOrNull() ?: 0L
                    val repeatCount = if (rAttr >= 0) rAttr + 1 else 1L
                    for (k in 0 until repeatCount) {
                        val rel = expandDashTemplate(mediaTpl, repId, bandwidth, number = num, time = curTime)
                        segments += SegmentItem(index = idx++, url = resolveUrl(repBaseUrl, rel))
                        curTime += dAttr
                        num++
                    }
                }
            } else if (segDur > 0 && periodDurationSec > 0.0 && mediaTpl.isNotBlank()) {
                val segDurSec = segDur.toDouble() / timescale.toDouble()
                val count = Math.ceil(periodDurationSec / segDurSec).toInt().coerceIn(1, 50000)
                for (i in 0 until count) {
                    val num = startNum + i
                    val rel = expandDashTemplate(mediaTpl, repId, bandwidth, number = num, time = i * segDur)
                    segments += SegmentItem(index = i, url = resolveUrl(repBaseUrl, rel))
                }
            }
            return ResolvedMediaPlaylist(initUrl = initUrl, segments = segments, isSubtitle = isSubtitle)
        }

        if (segList != null) {
            val initAttr = firstChildElement(segList, "Initialization")?.getAttribute("sourceURL").orEmpty()
            val initUrl = if (initAttr.isNotBlank()) resolveUrl(repBaseUrl, initAttr) else ""
            val segs = childElements(segList, "SegmentURL").mapIndexedNotNull { idx, el ->
                val m = el.getAttribute("media").trim()
                if (m.isNotBlank()) SegmentItem(idx, resolveUrl(repBaseUrl, m)) else null
            }
            return ResolvedMediaPlaylist(initUrl = initUrl, segments = segs, isSubtitle = isSubtitle)
        }

        // Single-file BaseURL representation
        return ResolvedMediaPlaylist(
            initUrl = "",
            segments = listOf(SegmentItem(0, repBaseUrl)),
            isSubtitle = isSubtitle
        )
    }
}

class ManifestFetcher {
    val smartDns = SmartDns(DnsMode.SYSTEM_IPV4_FIRST)

    @Volatile
    var forceMultiTcpHttp1: Boolean = true

    private val sharedDispatcher = Dispatcher().apply {
        maxRequests = 96
        maxRequestsPerHost = 32
    }

    private val sharedPool = ConnectionPool(32, 3, TimeUnit.MINUTES)
    private val tunedSockets = TunedSocketFactory(receiveBufferBytes = 256 * 1024)

    val client: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(sharedDispatcher)
        .connectionPool(sharedPool)
        .dns(smartDns)
        .socketFactory(tunedSockets)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .build()

    // Multi-TCP HTTP/1.1 segment client (matches PC N_m3u8DL-RE):
    // Opens one independent TCP socket per worker thread instead of cramming all threads into
    // a single HTTP/2 connection (eliminates mobile/VPN Head-of-Line blocking & speed drops!).
    val segmentClientHttp1: OkHttpClient = client.newBuilder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(55, TimeUnit.SECONDS)
        .build()

    // Standard HTTP/2 + HTTP/1.1 segment client (optional toggle in Settings)
    val segmentClient: OkHttpClient = client.newBuilder()
        .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(55, TimeUnit.SECONDS)
        .build()

    fun activeSegmentClient(): OkHttpClient =
        if (forceMultiTcpHttp1) segmentClientHttp1 else segmentClient

    suspend fun fetchText(url: String, headers: Map<String, String>): Pair<String, String> =
        withContext(Dispatchers.IO) {
            val reqBuilder = Request.Builder().url(url)
            if (headers.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                reqBuilder.header(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
                )
            }
            for ((k, v) in headers) {
                reqBuilder.header(k, v)
            }
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw RuntimeException("HTTP ${resp.code} fetching manifest: ${resp.message}")
                }
                val finalUrl = resp.request.url.toString()
                val body = resp.body?.string() ?: throw RuntimeException("Empty manifest response.")
                finalUrl to body
            }
        }

    suspend fun probeStreams(url: String, headerLines: List<String>): StreamProbeResult {
        val headers = CommandParser.parseHeadersMap(headerLines)
        val (finalUrl, body) = fetchText(url, headers)
        return ManifestParser.parseManifest(body, finalUrl)
    }
}
