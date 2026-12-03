package com.seanproctor.potassium.internal

/** JNA's search paths, which must include the directory the native libs are extracted to. */
private val JNA_PATH_PROPERTIES = listOf("jna.boot.library.path", "jna.library.path")

private const val JAVA_LIBRARY_PATH = "java.library.path"

/** JNA switches that stop it from unpacking or preferring a system copy; a user's own value wins. */
private val NATIVE_LIB_FLAGS = listOf("jna.nounpack" to "true", "jna.nosys" to "true")

/**
 * Adds the JVM args that make the packaged app load its native libraries from [nativeLibPath],
 * where they were extracted at build time, instead of unpacking them from JARs at runtime.
 *
 * Native libs are extracted flat (no platform subdirectories), so one directory entry is enough
 * for every lookup mechanism. JNA args are harmless when JNA is not on the classpath.
 *
 * `java.library.path` is set only when [setJavaLibraryPath] is true (macOS, where the natives live in
 * `Contents/Frameworks`). Elsewhere they live in the runtime's own library directory, which
 * `System.loadLibrary` searches first, and the JVM's default `java.library.path` is kept.
 *
 * A search path the app sets itself in [args] (e.g. `-Djava.library.path=$APPDIR/resources` for
 * natives shipped as app resources) is not overridden: [nativeLibPath] is put in front of it,
 * joined with [pathSeparator], and the app's own arg is dropped so the property is set once.
 */
internal fun withNativeLibJvmArgs(
    args: List<String>,
    nativeLibPath: String,
    pathSeparator: String,
    setJavaLibraryPath: Boolean,
): List<String> {
    fun prefix(property: String) = "-D$property="

    val pathProperties =
        if (setJavaLibraryPath) {
            listOf(
                JAVA_LIBRARY_PATH,
            ) + JNA_PATH_PROPERTIES
        } else {
            JNA_PATH_PROPERTIES
        }
    val result = args.toMutableList()
    for (property in pathProperties) {
        val userValue = args.lastOrNull { it.startsWith(prefix(property)) }?.removePrefix(prefix(property))
        result.removeAll { it.startsWith(prefix(property)) }
        val entries =
            (listOf(nativeLibPath) + userValue?.split(pathSeparator).orEmpty())
                .filter { it.isNotEmpty() }
                .distinct()
        result += prefix(property) + entries.joinToString(pathSeparator)
    }
    for ((property, value) in NATIVE_LIB_FLAGS) {
        if (args.none { it.startsWith(prefix(property)) }) {
            result += prefix(property) + value
        }
    }
    return result
}
