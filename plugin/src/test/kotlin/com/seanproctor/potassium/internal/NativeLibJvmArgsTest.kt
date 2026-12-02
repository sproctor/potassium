package com.seanproctor.potassium.internal

import org.junit.Assert.assertEquals
import org.junit.Test

class NativeLibJvmArgsTest {
    private val nativeDir = "\$APPDIR/resources"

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
            withNativeLibJvmArgs(listOf("-Dapp.id=demo"), nativeDir, ":"),
        )
    }

    @Test
    fun `keeps the app's own library path after the extracted natives`() {
        val args =
            withNativeLibJvmArgs(
                listOf("-Djava.library.path=\$APPDIR/vendor", "-Xmx1g"),
                nativeDir,
                ";",
            )
        assertEquals(listOf("-Xmx1g"), args.filter { !it.startsWith("-Djava.library.path=") && !it.contains("jna") })
        assertEquals(
            listOf("-Djava.library.path=$nativeDir;\$APPDIR/vendor"),
            args.filter { it.startsWith("-Djava.library.path=") },
        )
    }

    @Test
    fun `does not repeat a path the app already sets`() {
        val args = withNativeLibJvmArgs(listOf("-Djava.library.path=$nativeDir"), nativeDir, ":")
        assertEquals(
            listOf("-Djava.library.path=$nativeDir"),
            args.filter { it.startsWith("-Djava.library.path=") },
        )
    }

    @Test
    fun `the app's own jna switches win`() {
        val args = withNativeLibJvmArgs(listOf("-Djna.nosys=false"), nativeDir, ":")
        assertEquals(listOf("-Djna.nosys=false"), args.filter { it.startsWith("-Djna.nosys=") })
        assertEquals(listOf("-Djna.nounpack=true"), args.filter { it.startsWith("-Djna.nounpack=") })
    }
}
