/*
 * Copyright 2020-2022 JetBrains s.r.o. and respective authors and developers.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE.txt file.
 */

package com.seanproctor.potassium.tasks

import com.seanproctor.potassium.internal.NativeLibArchDetector
import com.seanproctor.potassium.internal.NativeLibArchDetector.NativeArch
import com.seanproctor.potassium.internal.NativeLibArchDetector.NativeOs
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import java.io.BufferedInputStream
import java.util.zip.ZipInputStream

/**
 * Extracts native libraries from dependency JARs and places them in an output directory
 * so they can be included in app resources (and signed automatically by the packaging plugin).
 *
 * Every packaged app loads its natives from there instead of unpacking them from JARs at runtime:
 * sandboxed apps (macOS App Sandbox, MSIX, Flatpak) cannot load code from temp directories, natives
 * unpacked at runtime are not covered by the app's signature, and Skiko loads only from
 * `skiko.library.path` once it is set. Libraries are found by scanning every JAR, whatever its
 * name, and matching each native's OS and architecture by path or binary header.
 *
 * Fails the build when Skiko is on the classpath but none of its natives for the target was found,
 * since the packaged app would otherwise fail at startup.
 */
@DisableCachingByDefault(because = "Extracts native libs from JARs; output depends on JAR content order")
abstract class AbstractExtractNativeLibsTask : AbstractPotassiumTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val inputJars: ConfigurableFileCollection

    @get:Input
    abstract val targetOs: Property<String>

    @get:Input
    abstract val targetArch: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @Suppress("NestedBlockDepth")
    @TaskAction
    fun extract() {
        val outDir = outputDir.get().asFile
        if (outDir.exists()) {
            outDir.deleteRecursively()
        }
        outDir.mkdirs()

        val expectedOs = mapOs(targetOs.get()) ?: return
        val expectedArch = mapArch(targetArch.get()) ?: return

        // File name -> JAR it was extracted from
        val extractedFiles = mutableMapOf<String, java.io.File>()
        var hasSkiko = false

        for (jarFile in inputJars.files) {
            if (!jarFile.name.endsWith(".jar") || !jarFile.exists()) continue

            var skikoDataEntry: String? = null
            var extractedSkikoNative = false
            ZipInputStream(BufferedInputStream(jarFile.inputStream())).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (entry.name.startsWith(SKIKO_PACKAGE_PATH)) {
                        hasSkiko = true
                    }
                    if (!entry.isDirectory && isSkikoDataFile(entry.name)) {
                        skikoDataEntry = entry.name
                    } else if (!entry.isDirectory && NativeLibArchDetector.isNativeLib(entry.name)) {
                        val info = detectInfo(entry.name, zis)
                        if (shouldExtract(info, expectedOs, expectedArch)) {
                            extractOnce(jarFile, entry.name, outDir, extractedFiles)
                            if (isSkikoNativeFileName(entry.name.substringAfterLast('/'))) {
                                extractedSkikoNative = true
                            }
                        }
                    }
                    entry = zis.nextEntry
                }
            }
            // On Windows, Skiko needs its ICU data file next to its DLL.
            val dataEntry = skikoDataEntry
            if (expectedOs == NativeOs.WINDOWS && extractedSkikoNative && dataEntry != null) {
                extractOnce(jarFile, dataEntry, outDir, extractedFiles)
            }
        }

        if (extractedFiles.isEmpty()) {
            logger.lifecycle("Native libs: no native libraries found to extract from dependency JARs")
        } else {
            logger.lifecycle("Native libs: extracted {} file(s) to {}", extractedFiles.size, outDir)
        }

        if (hasSkiko && extractedFiles.keys.none { isSkikoNativeFileName(it) }) {
            throw GradleException(
                "Skiko is on the runtime classpath, but no Skiko native library for " +
                    "${targetOs.get()}-${targetArch.get()} was found in any dependency JAR. The packaged app " +
                    "points skiko.library.path at its extracted natives and would fail at startup. " +
                    "Check that a Skiko runtime for this platform (e.g. compose.desktop.currentOs) " +
                    "is a runtime dependency.",
            )
        }
    }

    /**
     * Extracts [entryName] flat into [outDir]. A file of the same name already extracted from
     * another JAR is fine when identical; otherwise the build fails, since every native is stripped
     * from its JAR and the packaged app would load whichever copy was extracted first.
     */
    private fun extractOnce(
        jarFile: java.io.File,
        entryName: String,
        outDir: java.io.File,
        extractedFiles: MutableMap<String, java.io.File>,
    ) {
        // Always flatten to the output root. We already filter by target OS/arch so there are
        // no naming conflicts, and flattening is required for:
        //  1. macOS universal builds – lipo needs the same relative path in both the arm64 and
        //     x64 .app bundles.
        //  2. JNA boot library loading – jna.boot.library.path looks directly in the listed
        //     directories.
        //  3. Simplicity – a single library directory is enough for all native libs.
        val fileName = entryName.substringAfterLast('/')
        val destFile = outDir.resolve(fileName)
        val firstJar = extractedFiles[fileName]
        if (firstJar != null) {
            val candidate = outDir.resolve(".$fileName.candidate")
            // Re-open the JAR to read the entry bytes (we may have consumed some for header detection)
            extractEntry(jarFile, entryName, candidate)
            val identical = candidate.readBytes().contentEquals(destFile.readBytes())
            candidate.delete()
            if (!identical) {
                throw GradleException(
                    "Native libs: '$fileName' is in both ${firstJar.name} and ${jarFile.name} with different " +
                        "content. Only one can be shipped in the extracted native libs. Exclude one of the " +
                        "dependencies, or set potassium { extractNativeLibs = false } to leave native " +
                        "libraries in their JARs (direct builds only).",
                )
            }
            logger.info(
                "Native libs: '{}' in {} is identical to the copy from {}",
                fileName,
                jarFile.name,
                firstJar.name,
            )
            return
        }
        extractEntry(jarFile, entryName, destFile)
        extractedFiles[fileName] = jarFile
        logger.lifecycle("Native libs: extracted '{}' from {}", fileName, jarFile.name)
    }

    private fun detectInfo(
        entryName: String,
        zis: ZipInputStream,
    ): NativeLibArchDetector.NativeInfo {
        val pathInfo = NativeLibArchDetector.detectFromPath(entryName)
        if (pathInfo.os != NativeOs.UNKNOWN && pathInfo.arch != NativeArch.UNKNOWN) {
            return pathInfo
        }
        // Fall back to binary header detection
        @Suppress("MagicNumber")
        val header = ByteArray(64)
        val bytesRead = readFully(zis, header)
        if (bytesRead > 0) {
            return NativeLibArchDetector.detectFromHeader(header.copyOf(bytesRead))
        }
        return pathInfo
    }

    private fun shouldExtract(
        info: NativeLibArchDetector.NativeInfo,
        expectedOs: NativeOs,
        expectedArch: NativeArch,
    ): Boolean {
        // Must match target OS
        if (info.os != expectedOs && info.os != NativeOs.UNKNOWN) return false
        // Must match target arch (or be universal/unknown)
        if (info.arch != expectedArch &&
            info.arch != NativeArch.UNIVERSAL &&
            info.arch != NativeArch.UNKNOWN
        ) {
            return false
        }
        // Reject exotic OS/arch
        if (info.os == NativeOs.OTHER || info.arch == NativeArch.OTHER) return false
        // If both OS and arch are unknown, we can't determine — skip to be safe
        if (info.os == NativeOs.UNKNOWN && info.arch == NativeArch.UNKNOWN) return false
        return true
    }

    @Suppress("NestedBlockDepth")
    private fun extractEntry(
        jarFile: java.io.File,
        entryName: String,
        destFile: java.io.File,
    ) {
        ZipInputStream(BufferedInputStream(jarFile.inputStream())).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (entry.name == entryName) {
                    destFile.outputStream().use { out ->
                        zis.copyTo(out)
                    }
                    return
                }
                entry = zis.nextEntry
            }
        }
    }

    private fun mapOs(os: String): NativeOs? =
        when (os) {
            "windows" -> NativeOs.WINDOWS
            "linux" -> NativeOs.LINUX
            "macos" -> NativeOs.MACOS
            else -> null
        }

    private fun mapArch(arch: String): NativeArch? =
        when (arch) {
            "x64" -> NativeArch.X64
            "arm64" -> NativeArch.ARM64
            else -> null
        }

    private fun readFully(
        input: java.io.InputStream,
        buffer: ByteArray,
    ): Int {
        var totalRead = 0
        while (totalRead < buffer.size) {
            val read = input.read(buffer, totalRead, buffer.size - totalRead)
            if (read == -1) break
            totalRead += read
        }
        return totalRead
    }
}

/** Where Skiko's classes live; their presence means a Skiko native must be shipped. */
private const val SKIKO_PACKAGE_PATH = "org/jetbrains/skiko/"

/**
 * Whether [fileName] is a Skiko native library: `libskiko*.so`/`.dylib` or `skiko*.dll`, which
 * covers every Skiko flavour (`libskiko-linux-x64.so`, `skiko-ganesh-windows-x64.dll`, ...).
 */
internal fun isSkikoNativeFileName(fileName: String): Boolean =
    when {
        fileName.startsWith("libskiko") -> fileName.endsWith(".so") || fileName.endsWith(".dylib")
        fileName.startsWith("skiko") -> fileName.endsWith(".dll")
        else -> false
    }

/**
 * Skiko's ICU data file (`icudtl.dat`), which it needs next to its DLL on Windows only. It is not a
 * native library, so it is recognised by name, and only in a JAR that holds a Skiko native: it is
 * extracted from there for Windows and stripped from there on every OS.
 */
internal fun isSkikoDataFile(entryName: String): Boolean = entryName.substringAfterLast('/') == "icudtl.dat"
