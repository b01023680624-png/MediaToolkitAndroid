package com.mediatoolkit.android.core

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader

data class NativeToolStatus(
    val name: String,
    val available: Boolean,
    val path: String,
    val versionLine: String
)

class NativeTools(private val context: Context) {

    val nativeLibDir: File
        get() = File(context.applicationInfo.nativeLibraryDir)

    val ffmpegBinary: File
        get() = File(nativeLibDir, "libffmpeg.so")

    val mp4DecryptBinary: File
        get() = File(nativeLibDir, "libmp4decrypt.so")

    suspend fun checkToolStatuses(): List<NativeToolStatus> = withContext(Dispatchers.IO) {
        listOf(
            probeBinary("FFmpeg (ARM64)", ffmpegBinary, listOf("-version")),
            probeBinary("mp4decrypt (ARM64)", mp4DecryptBinary, emptyList())
        )
    }

    private fun probeBinary(name: String, bin: File, args: List<String>): NativeToolStatus {
        if (!bin.exists()) {
            return NativeToolStatus(name, false, bin.absolutePath, "Binary not bundled in APK")
        }
        return try {
            val pb = buildProcess(bin, args)
            val proc = pb.start()
            val firstLine = BufferedReader(InputStreamReader(proc.inputStream)).use { br ->
                br.readLine()?.trim().orEmpty()
            }
            proc.waitFor()
            NativeToolStatus(
                name = name,
                available = true,
                path = bin.absolutePath,
                versionLine = firstLine.ifBlank { "Ready (${bin.length() / (1024 * 1024)} MB)" }
            )
        } catch (e: Exception) {
            NativeToolStatus(name, false, bin.absolutePath, "Error: ${e.message}")
        }
    }

    private fun buildProcess(bin: File, args: List<String>): ProcessBuilder {
        val cmd = mutableListOf(bin.absolutePath)
        cmd.addAll(args)
        return ProcessBuilder(cmd).apply {
            redirectErrorStream(true)
            val env = environment()
            val libPath = nativeLibDir.absolutePath
            val existing = env["LD_LIBRARY_PATH"].orEmpty()
            env["LD_LIBRARY_PATH"] = if (existing.isBlank()) libPath else "$libPath:$existing"
        }
    }

    suspend fun runProcess(
        bin: File,
        args: List<String>,
        onLog: (String) -> Unit,
        isCanceled: () -> Boolean
    ): Int = withContext(Dispatchers.IO) {
        if (!bin.exists()) {
            throw IllegalStateException("Bundled tool not found: ${bin.name}")
        }
        val proc = buildProcess(bin, args).start()
        try {
            BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    if (isCanceled()) {
                        proc.destroyForcibly()
                        return@withContext -1
                    }
                    line?.takeIf { it.isNotBlank() }?.let { onLog(it) }
                }
            }
            proc.waitFor()
        } catch (e: Exception) {
            proc.destroyForcibly()
            throw e
        }
    }

    suspend fun runMp4Decrypt(
        keys: List<String>,
        inputFile: File,
        outputFile: File,
        onLog: (String) -> Unit,
        isCanceled: () -> Boolean
    ): Boolean {
        val args = mutableListOf<String>()
        for (raw in keys) {
            val k = CommandParser.normalizeKey(raw)
            if (k.isNotBlank()) {
                args += "--key"
                args += k
            }
        }
        args += inputFile.absolutePath
        args += outputFile.absolutePath

        onLog("Running mp4decrypt on ${inputFile.name}...")
        val code = runProcess(mp4DecryptBinary, args, onLog, isCanceled)
        return code == 0 && outputFile.isFile && outputFile.length() > 0L
    }

    suspend fun runFfmpegMux(
        tracks: List<TrackTask>,
        outputFile: File,
        muxFormat: String,
        onLog: (String) -> Unit,
        isCanceled: () -> Boolean
    ): Boolean {
        val fmt = if (muxFormat.equals("mkv", ignoreCase = true)) "mkv" else "mp4"
        val args = mutableListOf("-hide_banner", "-y")
        val maps = mutableListOf<String>()
        val meta = mutableListOf<String>()

        var audioIdx = 0
        var subIdx = 0
        tracks.forEachIndexed { idx, track ->
            args += "-i"
            args += track.savedFile
            when (track.kind) {
                TrackKind.VIDEO -> {
                    maps += "-map"
                    maps += "$idx:v:0?"
                }
                TrackKind.AUDIO -> {
                    maps += "-map"
                    maps += "$idx:a:0?"
                    if (track.language.isNotBlank()) {
                        meta += "-metadata:s:a:$audioIdx"
                        meta += "language=${track.language}"
                    }
                    audioIdx++
                }
                TrackKind.SUBTITLE -> {
                    maps += "-map"
                    maps += "$idx:s:0?"
                    if (track.language.isNotBlank()) {
                        meta += "-metadata:s:s:$subIdx"
                        meta += "language=${track.language}"
                    }
                    subIdx++
                }
            }
        }

        args.addAll(maps)
        args += listOf("-c:v", "copy", "-c:a", "copy")
        if (subIdx > 0) {
            args += "-c:s"
            args += if (fmt == "mp4") "mov_text" else "copy"
        }
        args.addAll(meta)
        if (fmt == "mp4") {
            args += listOf("-movflags", "+faststart")
        }
        args += outputFile.absolutePath

        onLog("Running FFmpeg lossless mux -> ${outputFile.name}...")
        val code = runProcess(ffmpegBinary, args, onLog, isCanceled)
        return code == 0 && outputFile.isFile && outputFile.length() > 0L
    }
}
