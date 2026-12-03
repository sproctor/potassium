package com.seanproctor.potassium.tasks

import org.gradle.testfixtures.ProjectBuilder
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class StripNativeLibsFromJarsTaskTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun jar(
        name: String,
        vararg entries: String,
    ): File {
        val file = tmp.newFolder().resolve(name)
        ZipOutputStream(file.outputStream()).use { zip ->
            for (entry in entries) {
                zip.putNextEntry(ZipEntry(entry))
                zip.write(entry.toByteArray())
                zip.closeEntry()
            }
        }
        return file
    }

    private fun strip(
        vararg jars: File,
        keepInJars: List<String> = emptyList(),
    ): Map<String, Set<String>> {
        val project = ProjectBuilder.builder().withProjectDir(tmp.newFolder()).build()
        val out = tmp.newFolder()
        val task = project.tasks.register("strip", AbstractStripNativeLibsFromJarsTask::class.java).get()
        task.inputJars.from(*jars)
        task.mainJarName.set(jars.first().name)
        task.outputDir.set(out)
        task.keepInJarsFile.set(tmp.newFolder().resolve("kept.txt").apply { writeText(keepInJars.joinToString("\n")) })
        task.strip()
        return out
            .listFiles { f -> f.name.endsWith(".jar") }
            .orEmpty()
            .associate { f ->
                f.name to
                    ZipFile(f).use { z ->
                        z
                            .entries()
                            .asSequence()
                            .map { it.name }
                            .toSet()
                    }
            }
    }

    @Test
    fun `strips natives everywhere and icudtl dat from skiko's jar only`() {
        val result =
            strip(
                jar("app.jar", "com/example/Main.class"),
                jar("skiko-runtime-all.jar", "libskiko-linux-x64.so", "skiko-windows-x64.dll", "icudtl.dat"),
                jar("cef.jar", "icudtl.dat", "libcef.so"),
            )

        // Output names are mangled; match each output to its input by name prefix
        fun entriesOf(input: String) = result.entries.single { it.key.startsWith(input) }.value
        assertEquals(setOf("com/example/Main.class"), entriesOf("app"))
        assertEquals(emptySet<String>(), entriesOf("skiko-runtime-all"))
        assertEquals(setOf("icudtl.dat"), entriesOf("cef"))
    }

    @Test
    fun `leaves natives on the keep list in their jars`() {
        val result =
            strip(
                jar("javacpp.jar", "windows-x86_64/msvcp140.dll", "windows-x86_64/jnijavacpp.dll"),
                keepInJars = listOf("MSVCP140.dll"),
            )
        assertEquals(listOf(setOf("windows-x86_64/msvcp140.dll")), result.values.toList())
    }
}
