package com.seanproctor.potassium.internal

import com.seanproctor.potassium.internal.utils.OS
import org.junit.Assert.assertEquals
import org.junit.Test

class NativeLibJvmArgsTest {
    private val frameworks = "\$APPDIR/../Frameworks"
    private val runtimeLib = "\$APPDIR/../runtime/lib"
    private val runtimeBin = "\$APPDIR/../runtime/bin"

    private fun List<String>.javaLibraryPath() = filter { it.startsWith("-Djava.library.path=") }

    @Test
    fun `points every lookup at the extracted natives`() {
        assertEquals(
            listOf(
                "-Dapp.id=demo",
                "-Djava.library.path=$frameworks",
                "-Djna.boot.library.path=$frameworks",
                "-Djna.library.path=$frameworks",
                "-Djna.nounpack=true",
                "-Djna.nosys=true",
            ),
            withNativeLibJvmArgs(listOf("-Dapp.id=demo"), frameworks, ":", javaLibraryPathDefault = emptyList()),
        )
    }

    @Test
    fun `keeps the app's own library path after the extracted natives`() {
        val args =
            withNativeLibJvmArgs(
                listOf("-Djava.library.path=\$APPDIR/vendor", "-Xmx1g"),
                runtimeBin,
                ";",
                javaLibraryPathDefault = null,
            )
        assertEquals(listOf("-Xmx1g"), args.filter { !it.startsWith("-Djava.library.path=") && !it.contains("jna") })
        assertEquals(listOf("-Djava.library.path=$runtimeBin;\$APPDIR/vendor"), args.javaLibraryPath())
    }

    @Test
    fun `does not repeat a path the app already sets`() {
        val args =
            withNativeLibJvmArgs(
                listOf("-Djava.library.path=$frameworks"),
                frameworks,
                ":",
                javaLibraryPathDefault = emptyList(),
            )
        assertEquals(listOf("-Djava.library.path=$frameworks"), args.javaLibraryPath())
    }

    @Test
    fun `the app's own jna switches win`() {
        val args = withNativeLibJvmArgs(listOf("-Djna.nosys=false"), runtimeLib, ":", javaLibraryPathDefault = null)
        assertEquals(listOf("-Djna.nosys=false"), args.filter { it.startsWith("-Djna.nosys=") })
        assertEquals(listOf("-Djna.nounpack=true"), args.filter { it.startsWith("-Djna.nounpack=") })
    }

    @Test
    fun `keeps the JVM's default directories after the extracted natives on Linux`() {
        val args =
            withNativeLibJvmArgs(emptyList(), runtimeLib, ":", javaLibraryPathDefault = LINUX_DEFAULT_JAVA_LIBRARY_PATH)
        assertEquals(
            listOf(
                "-Djava.library.path=$runtimeLib:\${LD_LIBRARY_PATH}:/usr/java/packages/lib:/usr/lib64:/lib64:/lib:/usr/lib",
            ),
            args.javaLibraryPath(),
        )
    }

    @Test
    fun `leaves java library path unset when its default cannot be written down`() {
        assertEquals(
            listOf(
                "-Djna.boot.library.path=$runtimeBin",
                "-Djna.library.path=$runtimeBin",
                "-Djna.nounpack=true",
                "-Djna.nosys=true",
            ),
            withNativeLibJvmArgs(emptyList(), runtimeBin, ";", javaLibraryPathDefault = null),
        )
    }

    @Test
    fun `keeps the JVM's default directories after Frameworks on macOS`() {
        val args =
            withNativeLibJvmArgs(emptyList(), frameworks, ":", javaLibraryPathDefault = MACOS_DEFAULT_JAVA_LIBRARY_PATH)
        assertEquals(
            listOf(
                "-Djava.library.path=$frameworks:/Library/Java/Extensions:/Network/Library/Java/Extensions:" +
                    "/System/Library/Java/Extensions:/usr/lib/java:.",
            ),
            args.javaLibraryPath(),
        )
    }

    @Test
    fun `store builds on Windows keep the resources directory and leave out PATH`() {
        val args =
            withNativeLibJvmArgs(emptyList(), runtimeBin, ";", javaLibraryPathDefault(OS.Windows, sandboxed = true))
        assertEquals(listOf("-Djava.library.path=$runtimeBin;\$APPDIR/resources"), args.javaLibraryPath())
    }

    @Test
    fun `direct builds on Windows leave java library path unset`() {
        assertEquals(null, javaLibraryPathDefault(OS.Windows, sandboxed = false))
    }

    @Test
    fun `store builds on Linux keep the resources directory before the JVM defaults`() {
        assertEquals(
            listOf("\$APPDIR/resources") + LINUX_DEFAULT_JAVA_LIBRARY_PATH,
            javaLibraryPathDefault(OS.Linux, sandboxed = true),
        )
        assertEquals(LINUX_DEFAULT_JAVA_LIBRARY_PATH, javaLibraryPathDefault(OS.Linux, sandboxed = false))
    }

    @Test
    fun `macOS builds use the JVM defaults whether sandboxed or not`() {
        assertEquals(MACOS_DEFAULT_JAVA_LIBRARY_PATH, javaLibraryPathDefault(OS.MacOS, sandboxed = true))
        assertEquals(MACOS_DEFAULT_JAVA_LIBRARY_PATH, javaLibraryPathDefault(OS.MacOS, sandboxed = false))
    }

    @Test
    fun `keeps empty entries of the app's library path as the working directory`() {
        val args =
            withNativeLibJvmArgs(
                listOf("-Djava.library.path=:/opt/vendor"),
                runtimeLib,
                ":",
                javaLibraryPathDefault = null,
            )
        assertEquals(listOf("-Djava.library.path=$runtimeLib:.:/opt/vendor"), args.javaLibraryPath())
    }
}
