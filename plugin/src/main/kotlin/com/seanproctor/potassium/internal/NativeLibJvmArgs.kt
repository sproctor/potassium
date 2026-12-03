package com.seanproctor.potassium.internal

/** JNA's search paths, which must include the directory the native libs are extracted to. */
private val JNA_PATH_PROPERTIES = listOf("jna.boot.library.path", "jna.library.path")

private const val JAVA_LIBRARY_PATH = "java.library.path"

/** JNA switches that stop it from unpacking or preferring a system copy; a user's own value wins. */
private val NATIVE_LIB_FLAGS = listOf("jna.nounpack" to "true", "jna.nosys" to "true")

/**
 * The JVM's default `java.library.path` on Linux (OpenJDK's `os_linux.cpp`: `LD_LIBRARY_PATH`, then
 * `/usr/java/packages/lib` plus `DEFAULT_LIBPATH`). Setting the property replaces it, so it is appended
 * to keep those directories. `LD_LIBRARY_PATH` is read when the app starts: the jpackage launcher
 * expands `${VAR}` in its configuration (JDK 25 does; an unset variable, or a launcher that does not
 * expand it, leaves a directory name that never exists, which the lookup skips).
 */
internal val LINUX_DEFAULT_JAVA_LIBRARY_PATH =
    listOf("\${LD_LIBRARY_PATH}", "/usr/java/packages/lib", "/usr/lib64", "/lib64", "/lib", "/usr/lib")

/**
 * The JVM's default `java.library.path` on macOS (OpenJDK's `os_bsd.cpp`), except
 * `$HOME/Library/Java/Extensions`, which the launcher configuration cannot express.
 */
internal val MACOS_DEFAULT_JAVA_LIBRARY_PATH =
    listOf(
        "/Library/Java/Extensions",
        "/Network/Library/Java/Extensions",
        "/System/Library/Java/Extensions",
        "/usr/lib/java",
        ".",
    )

/**
 * Adds the JVM args that make the packaged app load its native libraries from [nativeLibPath],
 * where they were extracted at build time, instead of unpacking them from JARs at runtime.
 *
 * Native libs are extracted flat (no platform subdirectories), so one directory entry is enough
 * for every lookup mechanism. JNA args are harmless when JNA is not on the classpath.
 *
 * `java.library.path` gets [nativeLibPath] first, so libraries that search it themselves (rather
 * than through `System.loadLibrary`) find the natives too, followed by the app's own value from
 * [args] if it sets one, else [javaLibraryPathDefault]. When [javaLibraryPathDefault] is null and the
 * app sets no `java.library.path`, the property is left unset, keeping a JVM default that cannot be
 * written down at build time (on Windows it includes `PATH`).
 *
 * A search path the app sets itself in [args] (e.g. `-Djava.library.path=$APPDIR/resources` for
 * natives shipped as app resources) is not overridden: [nativeLibPath] is put in front of it,
 * joined with [pathSeparator], and the app's own arg is dropped so the property is set once.
 */
internal fun withNativeLibJvmArgs(
    args: List<String>,
    nativeLibPath: String,
    pathSeparator: String,
    javaLibraryPathDefault: List<String>?,
): List<String> {
    fun prefix(property: String) = "-D$property="

    fun userValue(property: String) =
        args.lastOrNull { it.startsWith(prefix(property)) }?.removePrefix(prefix(property))

    val result = args.toMutableList()

    fun setPath(
        property: String,
        rest: List<String>,
    ) {
        result.removeAll { it.startsWith(prefix(property)) }
        val entries = (listOf(nativeLibPath) + rest).distinct()
        result += prefix(property) + entries.joinToString(pathSeparator)
    }

    // An empty entry in java.library.path means the working directory; keep it as "."
    val appJavaLibraryPath = userValue(JAVA_LIBRARY_PATH)?.split(pathSeparator)?.map { it.ifEmpty { "." } }
    val javaLibraryPathRest = appJavaLibraryPath ?: javaLibraryPathDefault
    if (javaLibraryPathRest != null) {
        setPath(JAVA_LIBRARY_PATH, javaLibraryPathRest)
    }
    for (property in JNA_PATH_PROPERTIES) {
        setPath(property, userValue(property)?.split(pathSeparator).orEmpty().filter { it.isNotEmpty() })
    }
    for ((property, value) in NATIVE_LIB_FLAGS) {
        if (args.none { it.startsWith(prefix(property)) }) {
            result += prefix(property) + value
        }
    }
    return result
}
