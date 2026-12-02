package com.seanproctor.potassium.internal

import com.seanproctor.potassium.internal.utils.Arch
import com.seanproctor.potassium.internal.utils.OS
import com.seanproctor.potassium.internal.utils.Target
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The launcher sets `skiko.library.path` to the app dir and Skiko loads only from there, so a
 * runtime jar that is not recognised here ships without its native and the app dies at startup
 * with `LibraryLoadException`. Compose 1.13 (Skiko 0.156) replaced the per-platform runtime jar
 * with `skiko-awt-runtime-all`, which is how that happened.
 */
class SkikoUtilsTest {
    private val linuxX64 = Target(OS.Linux, Arch.X64)
    private val windowsX64 = Target(OS.Windows, Arch.X64)
    private val macArm64 = Target(OS.MacOS, Arch.Arm64)

    @Test
    fun `recognises the all-platforms runtime jar`() {
        assertTrue(isSkikoRuntimeJarFor("skiko-awt-runtime-all-0.156.1.jar", linuxX64))
        assertTrue(isSkikoRuntimeJarFor("skiko-awt-runtime-all-0.156.1.jar", windowsX64))
        assertTrue(isSkikoRuntimeJarFor("skiko-awt-runtime-all-0.156.1.jar", macArm64))
    }

    @Test
    fun `recognises a mangled or proguarded runtime jar name`() {
        assertTrue(
            isSkikoRuntimeJarFor("skiko-awt-runtime-all-0.156.1-ef621d8c908c8cac66c162b2f03d328a.jar", linuxX64),
        )
        assertTrue(isSkikoRuntimeJarFor("skiko-ganesh-awt-runtime-all-0.158.0.jar", linuxX64))
    }

    @Test
    fun `recognises the per-platform runtime jar only for its own platform`() {
        assertTrue(isSkikoRuntimeJarFor("skiko-awt-runtime-linux-x64-0.150.1.jar", linuxX64))
        assertFalse(isSkikoRuntimeJarFor("skiko-awt-runtime-linux-x64-0.150.1.jar", windowsX64))
        assertFalse(isSkikoRuntimeJarFor("skiko-awt-runtime-macos-x64-0.150.1.jar", macArm64))
    }

    @Test
    fun `ignores non-runtime skiko jars and non-jars`() {
        assertFalse(isSkikoRuntimeJarFor("skiko-awt-0.156.1.jar", linuxX64))
        assertFalse(isSkikoRuntimeJarFor("ui-skiko-desktop-1.13.0.jar", linuxX64))
        assertFalse(isSkikoRuntimeJarFor("skiko-awt-runtime-all-0.156.1.pom", linuxX64))
    }

    @Test
    fun `unpacks the current platform native and its checksum`() {
        assertEquals(SkikoEntryAction.UNPACK, skikoEntryAction("libskiko-linux-x64.so", linuxX64))
        assertEquals(SkikoEntryAction.UNPACK, skikoEntryAction("libskiko-linux-x64.so.sha256", linuxX64))
        assertEquals(SkikoEntryAction.UNPACK, skikoEntryAction("skiko-windows-x64.dll", windowsX64))
        assertEquals(SkikoEntryAction.UNPACK, skikoEntryAction("icudtl.dat", windowsX64))
        assertEquals(SkikoEntryAction.UNPACK, skikoEntryAction("libskiko-macos-arm64.dylib", macArm64))
    }

    @Test
    fun `drops other platforms natives and their checksums`() {
        assertEquals(SkikoEntryAction.DROP, skikoEntryAction("libskiko-linux-arm64.so", linuxX64))
        assertEquals(SkikoEntryAction.DROP, skikoEntryAction("libskiko-macos-x64.dylib.sha256", linuxX64))
        assertEquals(SkikoEntryAction.DROP, skikoEntryAction("skiko-windows-arm64.dll", linuxX64))
        assertEquals(SkikoEntryAction.DROP, skikoEntryAction("libskiko-linux-x64.so", windowsX64))
    }

    @Test
    fun `keeps everything else in the jar`() {
        assertEquals(SkikoEntryAction.KEEP, skikoEntryAction("META-INF/MANIFEST.MF", linuxX64))
        assertEquals(SkikoEntryAction.KEEP, skikoEntryAction("icudtl.dat", linuxX64))
        assertEquals(SkikoEntryAction.KEEP, skikoEntryAction("org/jetbrains/skiko/Library.class", linuxX64))
    }
}
