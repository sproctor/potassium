package com.seanproctor.potassium.tasks

import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The packaged app points `skiko.library.path` at the extracted natives, and Skiko loads only from
 * there. Natives must therefore be found by what the JARs contain, not by what the JARs are called:
 * Skiko 0.156 (Compose 1.13) moved them from `skiko-awt-runtime-<os>-<arch>` into one
 * `skiko-awt-runtime-all` JAR, and a name-based lookup shipped apps that died at startup.
 */
class ExtractNativeLibsTaskTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun jar(
        name: String,
        vararg entries: String,
    ): File {
        val file = tmp.root.resolve(name)
        ZipOutputStream(file.outputStream()).use { zip ->
            for (entry in entries) {
                zip.putNextEntry(ZipEntry(entry))
                zip.write(entry.toByteArray())
                zip.closeEntry()
            }
        }
        return file
    }

    private fun extract(
        os: String,
        arch: String,
        vararg jars: File,
    ): Set<String> {
        val project = ProjectBuilder.builder().withProjectDir(tmp.newFolder()).build()
        val out = tmp.newFolder()
        val task = project.tasks.register("extractNativeLibs", AbstractExtractNativeLibsTask::class.java).get()
        task.inputJars.from(*jars)
        task.targetOs.set(os)
        task.targetArch.set(arch)
        task.outputDir.set(out)
        task.extract()
        return out.list().orEmpty().toSet()
    }

    private val skikoClasses = arrayOf("org/jetbrains/skiko/Library.class")

    private val skikoAll =
        arrayOf(
            "libskiko-linux-x64.so",
            "libskiko-linux-x64.so.sha256",
            "libskiko-linux-arm64.so",
            "libskiko-macos-arm64.dylib",
            "skiko-windows-x64.dll",
            "icudtl.dat",
        )

    @Test
    fun `extracts the target's skiko native from the all-platforms jar`() {
        val files =
            extract(
                "linux",
                "x64",
                jar("skiko-awt-0.156.1.jar", *skikoClasses),
                jar("skiko-awt-runtime-all-0.156.1-ef621d8c.jar", *skikoAll),
            )
        assertEquals(setOf("libskiko-linux-x64.so"), files)
    }

    @Test
    fun `extracts new skiko flavours whatever the jar is called`() {
        val files =
            extract(
                "linux",
                "x64",
                jar("skiko-ganesh-awt-0.158.0.jar", *skikoClasses),
                jar("renamed.jar", "libskiko-ganesh-linux-x64.so", "libskiko-ganesh-macos-x64.dylib"),
            )
        assertEquals(setOf("libskiko-ganesh-linux-x64.so"), files)
    }

    @Test
    fun `extracts skiko's ICU data next to its DLL on Windows only`() {
        val windows = extract("windows", "x64", jar("skiko-awt.jar", *skikoClasses), jar("all.jar", *skikoAll))
        assertEquals(setOf("skiko-windows-x64.dll", "icudtl.dat"), windows)
    }

    @Test
    fun `extracts other libraries' natives too`() {
        val files =
            extract(
                "linux",
                "x64",
                jar(
                    "jna-5.19.1.jar",
                    "com/sun/jna/linux-x86-64/libjnidispatch.so",
                    "com/sun/jna/win32-x86-64/jnidispatch.dll",
                ),
                jar(
                    "sqlite-bundled-jvm.jar",
                    "natives/linux_x64/libsqliteJni.so",
                    "natives/osx_arm64/libsqliteJni.dylib",
                ),
            )
        assertEquals(setOf("libjnidispatch.so", "libsqliteJni.so"), files)
    }

    @Test
    fun `fails when skiko is on the classpath without a native for the target`() {
        val error =
            assertThrows(GradleException::class.java) {
                extract(
                    "linux",
                    "x64",
                    jar("skiko-awt.jar", *skikoClasses),
                    jar("macos-only.jar", "libskiko-macos-arm64.dylib"),
                )
            }
        assertTrue(error.message.orEmpty().contains("linux-x64"))
    }

    @Test
    fun `does not require skiko when it is not on the classpath`() {
        assertEquals(emptySet<String>(), extract("linux", "x64", jar("plain.jar", "com/example/Main.class")))
    }
}
