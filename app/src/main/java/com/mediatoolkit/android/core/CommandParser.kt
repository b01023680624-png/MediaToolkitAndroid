package com.mediatoolkit.android.core

object CommandParser {

    private val ILLEGAL_FS_CHARS = Regex("[<>:\"/\\\\|?*\\x00-\\x1F]")

    fun sanitizeFilename(name: String): String {
        var cleaned = name.trim()
        if (cleaned.isEmpty()) return ""
        cleaned = cleaned.replace(Regex("\\s*:\\s*"), " - ")
        cleaned = ILLEGAL_FS_CHARS.replace(cleaned, "_")
        cleaned = cleaned.replace(Regex("\\s+"), " ").trim().trimEnd('.', ' ')
        return cleaned.ifBlank { "media_download" }
    }

    fun normalizeKey(raw: String): String {
        var s = raw.trim().removeSurrounding("\"").removeSurrounding("'")
        if (s.startsWith("--key", ignoreCase = true)) {
            s = s.substring(5).trim().removePrefix("=").trim()
        }
        return s.removeSurrounding("\"").removeSurrounding("'")
    }

    fun looksLikeCliCommand(text: String): Boolean {
        val s = text.trim()
        if (s.isEmpty()) return false
        val low = s.lowercase()
        if (Regex("^[\"']?([^\"'\\s]*[/\\\\])?(n_m3u8dl-re(\\.exe)?|curl(\\.exe)?)[\"']?\\s+").containsMatchIn(low)) {
            return true
        }
        val flags = listOf(" -h ", " --header ", " --key ", " --save-name ", " -m ", " --mux-after-done ", " --thread-count ")
        return flags.any { low.contains(it) } && (low.contains("http://") || low.contains("https://") || low.contains(".m3u8") || low.contains(".mpd"))
    }

    fun shellSplit(input: String): List<String> {
        val cleaned = input.trim().replace(Regex("\\s*(\\\\|\\^|`)\\s*\\r?\\n\\s*"), " ")
        val tokens = mutableListOf<String>()
        val cur = StringBuilder()
        var inSingle = false
        var inDouble = false
        var i = 0
        while (i < cleaned.length) {
            val c = cleaned[i]
            when {
                c == '\'' && !inDouble -> inSingle = !inSingle
                c == '"' && !inSingle -> inDouble = !inDouble
                c == '\\' && inDouble && i + 1 < cleaned.length && (cleaned[i + 1] == '"' || cleaned[i + 1] == '\\') -> {
                    cur.append(cleaned[i + 1])
                    i++
                }
                c.isWhitespace() && !inSingle && !inDouble -> {
                    if (cur.isNotEmpty()) {
                        tokens += cur.toString()
                        cur.clear()
                    }
                }
                else -> cur.append(c)
            }
            i++
        }
        if (cur.isNotEmpty()) tokens += cur.toString()
        return tokens
    }

    fun parsePastedCommand(rawText: String): ParsedCommand {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return ParsedCommand(detected = false)

        if (!looksLikeCliCommand(trimmed)) {
            val bare = trimmed.removeSurrounding("\"").removeSurrounding("'")
            if (bare.startsWith("http://", ignoreCase = true) || bare.startsWith("https://", ignoreCase = true)) {
                return ParsedCommand(detected = false, url = bare)
            }
            return ParsedCommand(detected = false)
        }

        val tokens = shellSplit(trimmed)
        if (tokens.isEmpty()) return ParsedCommand(detected = false)

        var idx = 0
        val firstLow = tokens[0].lowercase()
        var sourceKind = "n_m3u8dl_re"
        if (firstLow.endsWith("curl") || firstLow.endsWith("curl.exe")) {
            sourceKind = "curl"
            idx = 1
        } else if (firstLow.endsWith("n_m3u8dl-re") || firstLow.endsWith("n_m3u8dl-re.exe")) {
            sourceKind = "n_m3u8dl_re"
            idx = 1
        }

        var url = ""
        val headers = mutableListOf<String>()
        val keys = mutableListOf<String>()
        var saveName = ""
        var muxFormat = ""
        var threadCount: Int? = null
        var retryCount: Int? = null
        var subFormat = ""

        fun nextVal(): String? = if (idx + 1 < tokens.size) {
            idx++
            tokens[idx]
        } else null

        while (idx < tokens.size) {
            val tok = tokens[idx]
            val low = tok.lowercase()

            when {
                tok == "-H" || low == "--header" -> {
                    nextVal()?.trim()?.takeIf { it.isNotEmpty() }?.let { headers += it }
                }
                low.startsWith("--header=") -> {
                    tok.substringAfter("=").trim().takeIf { it.isNotEmpty() }?.let { headers += it }
                }
                low == "--key" -> {
                    nextVal()?.let { normalizeKey(it) }?.takeIf { it.isNotEmpty() }?.let { keys += it }
                }
                low.startsWith("--key=") -> {
                    normalizeKey(tok.substringAfter("=")).takeIf { it.isNotEmpty() }?.let { keys += it }
                }
                low == "--save-name" -> {
                    nextVal()?.let { saveName = sanitizeFilename(it) }
                }
                low.startsWith("--save-name=") -> {
                    saveName = sanitizeFilename(tok.substringAfter("="))
                }
                tok == "-M" || low == "--mux-after-done" -> {
                    nextVal()?.let { spec ->
                        val m = Regex("format=([a-z0-9]+)", RegexOption.IGNORE_CASE).find(spec)
                        if (m != null) muxFormat = m.groupValues[1].lowercase()
                    }
                }
                low.startsWith("--mux-after-done=") -> {
                    val m = Regex("format=([a-z0-9]+)", RegexOption.IGNORE_CASE).find(tok.substringAfter("="))
                    if (m != null) muxFormat = m.groupValues[1].lowercase()
                }
                low == "--thread-count" -> {
                    nextVal()?.toIntOrNull()?.let { threadCount = it.coerceIn(1, 32) }
                }
                low == "--download-retry-count" -> {
                    nextVal()?.toIntOrNull()?.let { retryCount = it.coerceIn(0, 15) }
                }
                low == "--sub-format" -> {
                    nextVal()?.uppercase()?.let { subFormat = it }
                }
                // curl specific helpers
                sourceKind == "curl" && (tok == "-A" || low == "--user-agent") -> {
                    nextVal()?.let { headers += "User-Agent: $it" }
                }
                sourceKind == "curl" && (tok == "-e" || low == "--referer") -> {
                    nextVal()?.let { headers += "Referer: $it" }
                }
                sourceKind == "curl" && (tok == "-b" || low == "--cookie") -> {
                    nextVal()?.let { headers += "Cookie: $it" }
                }
                // Skip known value-bearing flags we don't need directly in Phase 1
                low in setOf(
                    "--save-dir", "--tmp-dir", "--decryption-engine", "--decryption-binary-path",
                    "--ffmpeg-binary-path", "--key-text-file", "--custom-proxy", "--max-speed",
                    "-sv", "--select-video", "-sa", "--select-audio", "-ss", "--select-subtitle",
                    "-dv", "--drop-video", "-da", "--drop-audio", "-ds", "--drop-subtitle",
                    "--del-after-done", "--no-date-info", "--auto-select", "--use-system-proxy",
                    "-x", "--proxy", "-X", "--request", "-d", "--data", "--data-raw"
                ) -> {
                    // Consume flag's value if the next token does not look like another flag
                    if (idx + 1 < tokens.size && !tokens[idx + 1].startsWith("-")) {
                        idx++
                    }
                }
                !tok.startsWith("-") -> {
                    if (url.isEmpty() && (tok.startsWith("http://", true) || tok.startsWith("https://", true))) {
                        url = tok
                    }
                }
            }
            idx++
        }

        return ParsedCommand(
            detected = url.isNotBlank(),
            sourceKind = sourceKind,
            url = url,
            headers = headers,
            keys = keys,
            saveName = saveName,
            muxFormat = if (muxFormat in listOf("mp4", "mkv")) muxFormat else "",
            threadCount = threadCount,
            retryCount = retryCount,
            subFormat = subFormat
        )
    }

    fun parseHeadersMap(lines: List<String>): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (line in lines) {
            val idx = line.indexOf(':')
            if (idx > 0) {
                val k = line.substring(0, idx).trim()
                val v = line.substring(idx + 1).trim()
                if (k.isNotEmpty() && v.isNotEmpty()) {
                    map[k] = v
                }
            }
        }
        return map
    }
}
