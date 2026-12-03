package com.seanproctor.potassium.internal

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * An app may ship a native in its own appResources that is also extracted from a JAR. An identical
 * copy is shipped once; a different one must fail the build (prepareDistributableAppResources).
 */
class AppResourceNativesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun file(
        dir: String,
        content: String,
    ) = tmp.root
        .resolve(dir)
        .apply { mkdirs() }
        .resolve("libjnidispatch.so")
        .apply { writeText(content) }

    @Test
    fun `an identical copy in any resource folder is shipped instead of the extracted one`() {
        val extracted = file("natives", "jna")
        file("linux", "jna")
        assertTrue(isShippedAsAppResource(extracted, listOf(tmp.root.resolve("common"), tmp.root.resolve("linux"))))
    }

    @Test
    fun `a different file of the same name is not`() {
        val extracted = file("natives", "jna")
        file("common", "something else")
        assertFalse(isShippedAsAppResource(extracted, listOf(tmp.root.resolve("common"))))
    }

    @Test
    fun `a native the app resources do not hold is not`() {
        val extracted = file("natives", "jna")
        assertFalse(isShippedAsAppResource(extracted, listOf(tmp.root.resolve("missing"))))
    }
}
