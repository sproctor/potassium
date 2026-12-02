package com.seanproctor.potassium.internal

import com.seanproctor.potassium.internal.utils.OS
import com.seanproctor.potassium.internal.utils.Target

/**
 * Whether [fileName] is a Skiko AWT runtime jar that carries the native library for [target].
 *
 * Skiko used to publish one runtime jar per platform (`skiko-awt-runtime-linux-x64`). Since
 * Skiko 0.156 (Compose 1.13) `compose.desktop.currentOs` resolves to a single
 * `skiko-awt-runtime-all` jar holding every platform's natives instead. Both must be unpacked:
 * the launcher sets `skiko.library.path` to the app dir, and Skiko then loads only from there,
 * with no fallback to extracting from the jar.
 *
 * Names may carry a version and a content-hash suffix (`skiko-awt-runtime-all-0.156.1-<hash>.jar`),
 * and other Skiko flavours (`skiko-ganesh-awt-runtime-all`) follow the same pattern.
 */
internal fun isSkikoRuntimeJarFor(
    fileName: String,
    target: Target,
): Boolean {
    if (!fileName.endsWith(".jar") || !fileName.startsWith("skiko-")) return false
    return "-awt-runtime-all" in fileName || "-awt-runtime-${target.id}" in fileName
}

internal enum class SkikoEntryAction {
    /** Extract next to the app jars so Skiko finds it on `skiko.library.path`. */
    UNPACK,

    /** Another platform's native (or its checksum): never loaded, so leave it out. */
    DROP,

    /** Not a Skiko native: copy into the rewritten jar unchanged. */
    KEEP,
}

/**
 * What to do with jar entry [entryName] when unpacking the Skiko natives for [target].
 * A native's `.sha256` companion follows the native itself.
 */
internal fun skikoEntryAction(
    entryName: String,
    target: Target,
): SkikoEntryAction {
    val fileName = entryName.substringAfterLast("/").removeSuffix(".sha256")
    val currentNatives =
        when (target.os) {
            OS.MacOS -> setOf("libskiko-macos-${target.arch.id}.dylib")
            OS.Windows -> setOf("skiko-windows-${target.arch.id}.dll", "icudtl.dat")
            OS.Linux -> setOf("libskiko-linux-${target.arch.id}.so")
        }
    return when {
        fileName in currentNatives -> SkikoEntryAction.UNPACK
        fileName.isSkikoNative() -> SkikoEntryAction.DROP
        else -> SkikoEntryAction.KEEP
    }
}

private fun String.isSkikoNative(): Boolean =
    when {
        startsWith("libskiko-") -> endsWith(".so") || endsWith(".dylib")
        startsWith("skiko-") -> endsWith(".dll")
        else -> false
    }
