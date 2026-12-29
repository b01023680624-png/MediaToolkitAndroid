package com.mediatoolkit.android.core

import java.util.Locale

data class TrackPresetRules(
    val maxVideoHeight: Int = 0, // 0 = Best available, 2160, 1080, 720, 480
    val audioOnly: Boolean = false,
    val preferredAudioLangs: String = "",   // comma-separated e.g. "en,ar" (blank = best/first)
    val preferredSubLangs: String = "all"   // "all" (default), "none", or comma-separated e.g. "ar,en"
) {
    fun isSubsDisabled(): Boolean {
        val clean = preferredSubLangs.trim().lowercase(Locale.US)
        return clean == "none" || clean == "off" || clean == "no"
    }

    fun isAllSubs(): Boolean {
        val clean = preferredSubLangs.trim().lowercase(Locale.US)
        return clean.isBlank() || clean == "all"
    }

    fun summary(): String {
        val vPart = when {
            audioOnly -> "Audio Only"
            maxVideoHeight > 0 -> "Up to ${maxVideoHeight}p"
            else -> "Best Video"
        }
        val aPart = if (preferredAudioLangs.isBlank()) "Default Audio" else "Audio: $preferredAudioLangs"
        val sPart = when {
            isSubsDisabled() -> "No Subs"
            isAllSubs() -> "All Subs"
            else -> "Subs: ${preferredSubLangs.trim()}"
        }
        return "$vPart • $aPart • $sPart"
    }

    fun applyTo(probe: StreamProbeResult): Triple<Int, Set<Int>, Set<Int>> {
        // 1. Video selection
        val videoIdx: Int = when {
            audioOnly || probe.videos.isEmpty() -> -1
            maxVideoHeight <= 0 -> 0 // probe.videos is already sorted best-first
            else -> {
                val underCap = probe.videos.indices.firstOrNull { i ->
                    val h = probe.videos[i].height
                    h in 1..maxVideoHeight
                }
                // If all streams exceed maxVideoHeight (or height unknown), pick the lowest-res available or index 0
                underCap ?: probe.videos.indices.minByOrNull { i ->
                    val h = probe.videos[i].height
                    if (h > 0) kotlin.math.abs(h - maxVideoHeight) else Int.MAX_VALUE
                } ?: 0
            }
        }

        // 2. Audio selection
        val audioTokens = parseLangTokens(preferredAudioLangs)
        val audioSet: Set<Int> = when {
            probe.audios.isEmpty() -> emptySet()
            audioTokens.isEmpty() -> setOf(0)
            audioTokens.contains("all") -> probe.audios.indices.toSet()
            else -> {
                val matched = probe.audios.indices.filter { i ->
                    matchesAnyToken(probe.audios[i], audioTokens)
                }.toSet()
                matched.ifEmpty { setOf(0) }
            }
        }

        // 3. Subtitle selection (includes ALL subtitles by default unless explicitly set to "none")
        val subTokens = parseLangTokens(preferredSubLangs)
        val subSet: Set<Int> = when {
            probe.subtitles.isEmpty() || isSubsDisabled() -> emptySet()
            isAllSubs() || subTokens.contains("all") -> probe.subtitles.indices.toSet()
            else -> probe.subtitles.indices.filter { i ->
                matchesAnyToken(probe.subtitles[i], subTokens)
            }.toSet()
        }

        return Triple(videoIdx, audioSet, subSet)
    }

    companion object {
        private fun parseLangTokens(raw: String): List<String> =
            raw.split(",", ";", " ")
                .map { it.trim().lowercase(Locale.US) }
                .filter { it.isNotBlank() }

        private val ISO_TO_NAME = mapOf(
            "en" to "english", "eng" to "english",
            "ar" to "arabic", "ara" to "arabic",
            "fr" to "french", "fra" to "french", "fre" to "french",
            "es" to "spanish", "spa" to "spanish",
            "de" to "german", "deu" to "german", "ger" to "german",
            "it" to "italian", "ita" to "italian",
            "pt" to "portuguese", "por" to "portuguese",
            "ru" to "russian", "rus" to "russian",
            "ja" to "japanese", "jpn" to "japanese",
            "ko" to "korean", "kor" to "korean",
            "zh" to "chinese", "zho" to "chinese", "chi" to "chinese",
            "tr" to "turkish", "tur" to "turkish",
            "hi" to "hindi", "hin" to "hindi"
        )

        private fun matchesAnyToken(track: StreamTrack, tokens: List<String>): Boolean {
            val lang = track.language.trim().lowercase(Locale.US)
            val name = track.name.trim().lowercase(Locale.US)
            val group = track.groupId.trim().lowercase(Locale.US)
            return tokens.any { tok ->
                val langHit = lang.isNotBlank() && (
                    lang == tok ||
                        lang.startsWith("$tok-") ||
                        lang.startsWith("${tok}_") ||
                        (tok.length == 2 && lang.length == 3 && lang.startsWith(tok))
                    )
                if (langHit) return@any true

                if (tok.length <= 3) {
                    val wordRe = Regex("(^|[^a-z0-9])${Regex.escape(tok)}([^a-z0-9]|$)")
                    val mappedName = ISO_TO_NAME[tok]
                    (name.isNotBlank() && (wordRe.containsMatchIn(name) || (mappedName != null && name.contains(mappedName)))) ||
                        (group.isNotBlank() && (wordRe.containsMatchIn(group) || (mappedName != null && group.contains(mappedName))))
                } else {
                    (name.isNotBlank() && name.contains(tok)) ||
                        (group.isNotBlank() && group.contains(tok)) ||
                        (lang.isNotBlank() && ISO_TO_NAME[lang.substringBefore("-").substringBefore("_")] == tok)
                }
            }
        }
    }
}

data class BatchEntry(
    val rawCommand: String,
    val inlineName: String = "",
    val parsed: ParsedCommand,
    val refererUrl: String = "",
    val sourceHint: String = ""
) {
    /** Best pre-filled custom name from inline `Name | ...` or `--save-name`. */
    fun detectedName(): String = inlineName.ifBlank { parsed.saveName }
}

fun compactUrlForDisplay(rawUrl: String): String {
    val clean = rawUrl.trim().substringBefore("?").substringBefore("#")
    val noScheme = clean.removePrefix("https://").removePrefix("http://").trimEnd('/')
    if (noScheme.length <= 58) return noScheme
    val host = noScheme.substringBefore("/")
    val path = noScheme.substringAfter("/", "")
    if (path.isBlank()) return noScheme.take(58) + "…"
    val tail = path.takeLast((54 - host.length).coerceAtLeast(16))
    return "$host/…$tail"
}

object BatchCommandSplitter {
    private val NEW_CMD_START_RE = Regex(
        """^(?:N_m3u8DL-RE(?:\.exe)?|curl(?:\.exe)?|https?://)""",
        RegexOption.IGNORE_CASE
    )
    private val INLINE_NAMED_RE = Regex(
        """^([^|\n]{1,120}?)\s*\|\s*(.+)$""",
        setOf(RegexOption.DOT_MATCHES_ALL)
    )

    private fun looksLikeNamedStart(line: String): Boolean {
        val pipeIdx = line.indexOf('|')
        if (pipeIdx <= 0 || pipeIdx > 120) return false
        val rhs = line.substring(pipeIdx + 1).trim()
        return NEW_CMD_START_RE.containsMatchIn(rhs)
    }

    /**
     * Splits pasted multi-episode text into individual URLs or commands.
     * Supports:
     * - One URL per line
     * - Inline named lines: `My Movie | https://...` or `Ep 01 | N_m3u8DL-RE ...`
     * - Multiple N_m3u8DL-RE / curl commands separated by blank lines or starting on new lines
     * - Multi-line shell commands joined with trailing `\` or `^`
     */
    fun splitBatchInput(raw: String): List<String> =
        parseBatchEntries(raw).map { it.rawCommand }

    fun parseBatchEntries(raw: String): List<BatchEntry> {
        val normalized = raw.replace("\r\n", "\n").trim()
        if (normalized.isBlank()) return emptyList()

        val items = mutableListOf<String>()
        val current = StringBuilder()

        fun flush() {
            val text = current.toString().trim()
            if (text.isNotBlank()) items += text
            current.clear()
        }

        var continuedPrev = false
        for (rawLine in normalized.lines()) {
            val trimmed = rawLine.trim()
            if (trimmed.isBlank()) {
                flush()
                continuedPrev = false
                continue
            }
            if (!continuedPrev && current.isNotEmpty() &&
                (NEW_CMD_START_RE.containsMatchIn(trimmed) || looksLikeNamedStart(trimmed))
            ) {
                flush()
            }
            if (current.isNotEmpty()) current.append('\n')
            current.append(trimmed)
            continuedPrev = trimmed.endsWith("\\") || trimmed.endsWith("^")
        }
        flush()

        val out = mutableListOf<BatchEntry>()
        for (entry in items) {
            var inlineName = ""
            var cmdPart = entry
            val m = INLINE_NAMED_RE.matchEntire(entry)
            if (m != null) {
                val lhs = m.groupValues[1].trim()
                val rhs = m.groupValues[2].trim()
                val testParsed = CommandParser.parsePastedCommand(rhs)
                if (testParsed.url.isNotBlank() && !lhs.startsWith("http://", true) && !lhs.startsWith("https://", true)) {
                    inlineName = lhs
                    cmdPart = rhs
                }
            }
            val parsed = CommandParser.parsePastedCommand(cmdPart)
            if (parsed.url.isBlank()) continue

            val hdrMap = CommandParser.parseHeadersMap(parsed.headers)
            val ref = hdrMap.entries.firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value?.trim().orEmpty()
                .ifBlank { hdrMap.entries.firstOrNull { it.key.equals("Origin", ignoreCase = true) }?.value?.trim().orEmpty() }
            val hint = if (ref.startsWith("http://", true) || ref.startsWith("https://", true)) {
                "Page: ${compactUrlForDisplay(ref)}"
            } else {
                "URL: ${compactUrlForDisplay(parsed.url)}"
            }
            out += BatchEntry(
                rawCommand = cmdPart,
                inlineName = inlineName,
                parsed = parsed,
                refererUrl = ref,
                sourceHint = hint
            )
        }
        return out
    }
}
