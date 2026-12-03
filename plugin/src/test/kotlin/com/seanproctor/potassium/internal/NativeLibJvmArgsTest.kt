package com.seanproctor.potassium.internal

import org.junit.Assert.assertEquals
import org.junit.Test

class NativeLibJvmArgsTest {
    private val nativeDir = "\$APPDIR/../Frameworks"

    @Test
    fun `points every lookup at the extracted natives`() {
        assertEquals(
            listOf(
                "-Dapp.id=demo",
                "-Djava.library.path=$nativeDir",
                "-Djna.boot.library.path=$nativeDir",
                "-Djna.library.path=$nativeDir",
                "-Djna.nounpack=true",
                "-Djna.nosys=true",
            ),
            withNativeLibJvmArgs(listOf("-Dapp.id=demo"), nativeDir, ":", setJavaLibraryPath = true),
        )
    }

    @Test
    fun `keeps the app's own library path after the extracted natives`() {
        val args =
            withNativeLibJvmArgs(
                listOf("-Djava.library.path=\$APPDIR/vendor", "-Xmx1g"),
                nativeDir,
                ";",
                setJavaLibraryPath = true,
            )
        assertEquals(listOf("-Xmx1g"), args.filter { !it.startsWith("-Djava.library.path=") && !it.contains("jna") })
        assertEquals(
            listOf("-Djava.library.path=$nativeDir;\$APPDIR/vendor"),
            args.filter { it.startsWith("-Djava.library.path=") },
        )
    }

    @Test
    fun `does not repeat a path the app already sets`() {
        val args =
            withNativeLibJvmArgs(listOf("-Djava.library.path=$nativeDir"), nativeDir, ":", setJavaLibraryPath = true)
        assertEquals(
            listOf("-Djava.library.path=$nativeDir"),
            args.filter { it.startsWith("-Djava.library.path=") },
        )
    }

    @Test
    fun `the app's own jna switches win`() {
        val args = withNativeLibJvmArgs(listOf("-Djna.nosys=false"), nativeDir, ":", setJavaLibraryPath = false)
        assertEquals(listOf("-Djna.nosys=false"), args.filter { it.startsWith("-Djna.nosys=") })
        assertEquals(listOf("-Djna.nounpack=true"), args.filter { it.startsWith("-Djna.nounpack=") })
    }

    @Test
    fun `leaves java library path to the JVM when the natives are in the runtime`() {
        val runtimeLib = "\$APPDIR/../runtime/lib"
        assertEquals(
            listOf(
                "-Djna.boot.library.path=$runtimeLib",
                "-Djna.library.path=$runtimeLib",
                "-Djna.nounpack=true",
                "-Djna.nosys=true",
            ),
            withNativeLibJvmArgs(emptyList(), runtimeLib, ":", setJavaLibraryPath = false),
        )
        val withAppPath =
            withNativeLibJvmArgs(
                listOf("-Djava.library.path=\$APPDIR/resources"),
                runtimeLib,
                ":",
                setJavaLibraryPath = false,
            )
        assertEquals(
            listOf("-Djava.library.path=\$APPDIR/resources"),
            withAppPath.filter { it.startsWith("-Djava.library.path=") },
        )
    }
}
