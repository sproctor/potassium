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
    ): File = jarWithContent(name, entries.associateWith { it })

    private fun jarWithContent(
        name: String,
        entries: Map<String, String>,
    ): File {
        val file = tmp.root.resolve(name)
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((entry, content) in entries) {
                zip.putNextEntry(ZipEntry(entry))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        return file
    }

    private var keptInJars: List<String> = emptyList()

    private fun extract(
        os: String,
        arch: String,
        vararg jars: File,
        runtimeImage: File? = null,
    ): Set<String> {
        val project = ProjectBuilder.builder().withProjectDir(tmp.newFolder()).build()
        val out = tmp.newFolder()
        val keepFile = tmp.newFolder().resolve("kept.txt")
        val task = project.tasks.register("extractNativeLibs", AbstractExtractNativeLibsTask::class.java).get()
        task.inputJars.from(*jars)
        task.targetOs.set(os)
        task.targetArch.set(arch)
        task.outputDir.set(out)
        task.keepInJarsFile.set(keepFile)
        if (runtimeImage != null) task.runtimeImage.set(runtimeImage)
        task.extract()
        keptInJars = keepFile.readLines().filter { it.isNotEmpty() }
        return out.list().orEmpty().toSet()
    }

    private fun runtimeImage(
        libDir: String,
        files: Map<String, String>,
    ): File {
        val image = tmp.newFolder()
        image.resolve(libDir).mkdirs()
        files.forEach { (name, content) -> image.resolve("$libDir/$name").writeText(content) }
        return image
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

    @Test
    fun `takes icudtl dat only from skiko's own jar`() {
        val files =
            extract(
                "windows",
                "x64",
                jar("skiko-awt.jar", *skikoClasses),
                jar("cef.jar", "icudtl.dat", "com/example/Cef.class"),
                jar("all.jar", *skikoAll),
            )
        assertEquals(setOf("skiko-windows-x64.dll", "icudtl.dat"), files)
    }

    @Test
    fun `accepts the same native in two jars when identical`() {
        val native = "com/sun/jna/linux-x86-64/libjnidispatch.so"
        val files =
            extract(
                "linux",
                "x64",
                jarWithContent("jna-a.jar", mapOf(native to "same")),
                jarWithContent("jna-b.jar", mapOf(native to "same")),
            )
        assertEquals(setOf("libjnidispatch.so"), files)
    }

    @Test
    fun `fails when two jars ship different natives of the same name`() {
        val native = "com/sun/jna/linux-x86-64/libjnidispatch.so"
        val error =
            assertThrows(GradleException::class.java) {
                extract(
                    "linux",
                    "x64",
                    jarWithContent("jna-a.jar", mapOf(native to "one")),
                    jarWithContent("jna-b.jar", mapOf(native to "two")),
                )
            }
        assertTrue(error.message.orEmpty().contains("jna-a.jar"))
        assertTrue(error.message.orEmpty().contains("jna-b.jar"))
    }

    @Test
    fun `leaves a native that differs from the runtime's file in its jar`() {
        val dll = "org/bytedeco/javacpp/windows-x86_64/msvcp140.dll"
        val files =
            extract(
                "windows",
                "x64",
                jarWithContent(
                    "javacpp-windows-x86_64.jar",
                    mapOf(
                        dll to "javacpp's",
                        "org/bytedeco/javacpp/windows-x86_64/jnijavacpp.dll" to "jni",
                    ),
                ),
                runtimeImage = runtimeImage("bin", mapOf("msvcp140.dll" to "the JDK's")),
            )
        assertEquals(setOf("jnijavacpp.dll"), files)
        assertEquals(listOf("msvcp140.dll"), keptInJars)
    }

    @Test
    fun `skips a native identical to the runtime's file`() {
        val files =
            extract(
                "linux",
                "x64",
                jarWithContent("lib.jar", mapOf("natives/linux_x64/libzip.so" to "same")),
                runtimeImage = runtimeImage("lib", mapOf("libzip.so" to "same")),
            )
        assertEquals(emptySet<String>(), files)
        assertEquals(emptyList<String>(), keptInJars)
    }

    @Test
    fun `treats names differing only in case as one file on Windows`() {
        val error =
            assertThrows(GradleException::class.java) {
                extract(
                    "windows",
                    "x64",
                    jarWithContent("jna-a.jar", mapOf("win32-x86-64/jnidispatch.dll" to "one")),
                    jarWithContent("jna-b.jar", mapOf("win32-x86-64/JNIDISPATCH.dll" to "two")),
                )
            }
        assertTrue(error.message.orEmpty().contains("jna-b.jar"))
        val files =
            extract(
                "windows",
                "x64",
                jarWithContent("jna-a.jar", mapOf("win32-x86-64/jnidispatch.dll" to "same")),
                jarWithContent("jna-b.jar", mapOf("win32-x86-64/JNIDISPATCH.dll" to "same")),
            )
        assertEquals(setOf("jnidispatch.dll"), files)
    }

    @Test
    fun `keeps names differing only in case apart on Linux`() {
        val files =
            extract(
                "linux",
                "x64",
                jarWithContent("a.jar", mapOf("natives/linux_x64/libfoo.so" to "one")),
                jarWithContent("b.jar", mapOf("natives/linux_x64/libFOO.so" to "two")),
            )
        assertEquals(setOf("libfoo.so", "libFOO.so"), files)
    }
}
