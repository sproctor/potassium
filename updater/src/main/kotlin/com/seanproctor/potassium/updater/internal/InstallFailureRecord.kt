package com.seanproctor.potassium.updater.internal

import java.io.File
import java.io.RandomAccessFile

/**
 * The record a detached install script leaves when the installer it ran failed, and the log of
 * that installer's output. The script discards the app's own output and relaunches whatever is
 * installed, so without these the next launch could not tell a failed install from no install.
 *
 * Both files live in the platform-specific application data directory resolved by [AppDirs]. The
 * script writes them; this side only reads and clears them. The record holds `key=value` lines:
 * the version the install tried to reach (empty when it was not known), the version that was
 * running when it tried, the exit status, and whether the log holds this install's output.
 */
internal object InstallFailureRecord {
    private const val RECORD_FILE_NAME = "potassium-install-failure"
    private const val LOG_FILE_NAME = "potassium-install.log"
    const val KEY_VERSION = "version"
    const val KEY_RUNNING_VERSION = "runningVersion"
    const val KEY_EXIT_CODE = "exitCode"

    /** `0` when the log could not be written, so whatever it holds is from an earlier install. */
    const val KEY_LOGGED = "logged"

    /** Enough of the installer's output to show its error, which comes last. */
    private const val MAX_OUTPUT_BYTES = 16 * 1024

    data class Entry(
        val version: String?,
        val runningVersion: String,
        val exitCode: Int,
        val output: String,
    )

    fun recordFile(): File = File(AppDirs.dataDir(), RECORD_FILE_NAME)

    fun logFile(): File = File(AppDirs.dataDir(), LOG_FILE_NAME)

    /** The recorded failure, or null when there is none or it cannot be parsed. Never throws. */
    fun read(): Entry? {
        val file = recordFile()
        if (!file.isFile) return null
        return try {
            val props =
                file
                    .readLines()
                    .filter { it.isNotBlank() && it.contains('=') }
                    .associate { line ->
                        val (key, value) = line.split("=", limit = 2)
                        key.trim() to value.trim()
                    }
            val exitCode = props[KEY_EXIT_CODE]?.toIntOrNull() ?: return null
            // Without it there is no telling whether the failure still applies.
            val runningVersion = props[KEY_RUNNING_VERSION]?.takeIf { it.isNotEmpty() } ?: return null
            Entry(
                version = props[KEY_VERSION]?.takeIf { it.isNotEmpty() },
                runningVersion = runningVersion,
                exitCode = exitCode,
                output = if (props[KEY_LOGGED] == "0") "" else readOutputTail(),
            )
        } catch (
            @Suppress("TooGenericExceptionCaught") _: Exception,
        ) {
            null
        }
    }

    /** Clears the record. The log stays for diagnosis until the next install replaces it. */
    fun delete() {
        recordFile().delete()
    }

    /** The end of the log, or empty when there is none or it cannot be read. Never throws. */
    private fun readOutputTail(): String =
        try {
            readOutputTailOrThrow()
        } catch (
            @Suppress("TooGenericExceptionCaught") _: Exception,
        ) {
            // The failure itself is still worth reporting without the installer's output.
            ""
        }

    private fun readOutputTailOrThrow(): String {
        val log = logFile()
        if (!log.isFile) return ""
        RandomAccessFile(log, "r").use { raf ->
            val start = (raf.length() - MAX_OUTPUT_BYTES).coerceAtLeast(0)
            val bytes = ByteArray((raf.length() - start).toInt())
            raf.seek(start)
            raf.readFully(bytes)
            // A cut into the middle of a UTF-8 sequence would decode as U+FFFD; skip to the next
            // character's first byte (continuation bytes are 10xxxxxx).
            val first = if (start == 0L) 0 else bytes.indexOfFirst { it.toInt() and 0xC0 != 0x80 }
            if (first < 0) return ""
            return String(bytes, first, bytes.size - first, Charsets.UTF_8).trim()
        }
    }
}
