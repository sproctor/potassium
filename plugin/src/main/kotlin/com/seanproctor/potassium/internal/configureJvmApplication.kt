/*
 * Copyright 2020-2022 JetBrains s.r.o. and respective authors and developers.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE.txt file.
 */

@file:Suppress("TooManyFunctions")

package com.seanproctor.potassium.internal

import com.seanproctor.potassium.dsl.AotCacheCompatibility
import com.seanproctor.potassium.dsl.AotCacheSettings
import com.seanproctor.potassium.dsl.PackagingBackend
import com.seanproctor.potassium.dsl.TargetFormat
import com.seanproctor.potassium.internal.utils.Arch
import com.seanproctor.potassium.internal.utils.OS
import com.seanproctor.potassium.internal.utils.currentOS
import com.seanproctor.potassium.internal.utils.dependsOn
import com.seanproctor.potassium.internal.utils.detachedDependency
import com.seanproctor.potassium.internal.utils.dir
import com.seanproctor.potassium.internal.utils.file
import com.seanproctor.potassium.internal.utils.ioFile
import com.seanproctor.potassium.internal.utils.ioFileOrNull
import com.seanproctor.potassium.internal.utils.javaExecutable
import com.seanproctor.potassium.internal.utils.jdkArch
import com.seanproctor.potassium.internal.utils.provider
import com.seanproctor.potassium.internal.validation.validateMacBundleName
import com.seanproctor.potassium.internal.validation.validatePackageVersion
import com.seanproctor.potassium.internal.validation.validatePublishProviders
import com.seanproctor.potassium.tasks.AbstractCheckNativeDistributionRuntime
import com.seanproctor.potassium.tasks.AbstractElectronBuilderPackageTask
import com.seanproctor.potassium.tasks.AbstractExtractNativeLibsTask
import com.seanproctor.potassium.tasks.AbstractGenerateAotCacheTask
import com.seanproctor.potassium.tasks.AbstractJLinkTask
import com.seanproctor.potassium.tasks.AbstractJPackageTask
import com.seanproctor.potassium.tasks.AbstractJarsFlattenTask
import com.seanproctor.potassium.tasks.AbstractNotarizationTask
import com.seanproctor.potassium.tasks.AbstractPatchCaCertificatesTask
import com.seanproctor.potassium.tasks.AbstractProguardTask
import com.seanproctor.potassium.tasks.AbstractRunAppXTask
import com.seanproctor.potassium.tasks.AbstractRunAsyncTask
import com.seanproctor.potassium.tasks.AbstractRunDistributableTask
import com.seanproctor.potassium.tasks.AbstractStripNativeLibsFromJarsTask
import com.seanproctor.potassium.tasks.AbstractSuggestModulesTask
import com.seanproctor.potassium.tasks.AbstractUnpackDefaultApplicationResourcesTask
import org.gradle.api.DefaultTask
import org.gradle.api.file.Directory
import org.gradle.api.file.DuplicatesStrategy
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.Sync
import org.gradle.api.tasks.TaskProvider
import org.gradle.jvm.tasks.Jar

private val defaultJvmArgs: List<String> =
    buildList {
        add("-D$CONFIGURE_SWING_GLOBALS=true")
        if (currentOS == OS.MacOS) {
            // The decorated-window module uses reflection on java.desktop internals
            // (sun.awt.AWTAccessor) to obtain the native NSWindow pointer.
            // These --add-opens ensure setAccessible works in modular JDKs.
            add("--add-opens=java.desktop/sun.awt=ALL-UNNAMED")
            add("--add-opens=java.desktop/sun.lwawt=ALL-UNNAMED")
            add("--add-opens=java.desktop/sun.lwawt.macosx=ALL-UNNAMED")
        }
    }
internal const val POTASSIUM_TASK_GROUP = "potassium"

// todo: multiple launchers
// todo: file associations
// todo: use workers
internal fun JvmApplicationContext.configureJvmApplication() {
    if (app.isDefaultConfigurationEnabled) {
        configureDefaultApp()
    }

    if (app.nativeDistributions.cleanupNativeLibs) {
        registerCleanNativeLibsTransform(project)
    }

    validatePackageVersion()
    validateMacBundleName()
    validatePublishProviders()
    val commonTasks = configureCommonJvmDesktopTasks()
    configurePackagingTasks(commonTasks)
    copy(buildType = app.buildTypes.release).configurePackagingTasks(commonTasks)
}

@Suppress("LongParameterList")
internal class CommonJvmDesktopTasks(
    val unpackDefaultResources: TaskProvider<AbstractUnpackDefaultApplicationResourcesTask>,
    val checkRuntime: TaskProvider<AbstractCheckNativeDistributionRuntime>,
    val suggestRuntimeModules: TaskProvider<AbstractSuggestModulesTask>,
    val prepareAppResources: TaskProvider<Sync>,
    val prepareDistributableAppResources: TaskProvider<Sync>,
    val extractNativeLibs: TaskProvider<AbstractExtractNativeLibsTask>,
    val createRuntimeImage: TaskProvider<AbstractJLinkTask>,
    val patchCaCertificates: TaskProvider<AbstractPatchCaCertificatesTask>?,
)

@Suppress("LongMethod")
private fun JvmApplicationContext.configureCommonJvmDesktopTasks(): CommonJvmDesktopTasks {
    val unpackDefaultResources =
        tasks.register<AbstractUnpackDefaultApplicationResourcesTask>(
            taskNameAction = "unpack",
            taskNameObject = "DefaultPotassiumJvmApplicationResources",
        ) {}

    val checkRuntime =
        tasks.register<AbstractCheckNativeDistributionRuntime>(
            taskNameAction = "check",
            taskNameObject = "runtime",
        ) {
            jdkHome.set(app.javaHomeProvider)
            checkJdkVendor.set(PotassiumProperties.checkJdkVendor(project.providers))
        }

    val suggestRuntimeModules =
        tasks.register<AbstractSuggestModulesTask>(
            taskNameAction = "suggest",
            taskNameObject = "runtimeModules",
        ) {
            dependsOn(checkRuntime)
            javaHome.set(app.javaHomeProvider)
            modules.set(provider { app.nativeDistributions.modules })

            useAppRuntimeFiles { (jarFiles, mainJar) ->
                files.from(jarFiles)
                launcherMainJar.set(mainJar)
            }
        }

    // Packaged apps ship their native libraries pre-extracted and load them from the app image
    // rather than unpacking them from JARs at runtime: they get signed with the app, sandboxed apps
    // may not load code from elsewhere, and loaders configured to look in one place
    // (skiko.library.path) find them there. Store builds always do; direct builds unless
    // nativeDistributions.extractNativeLibs is false.
    val extractNativeLibs =
        run {
            val osName =
                when (currentOS) {
                    OS.Windows -> "windows"
                    OS.Linux -> "linux"
                    OS.MacOS -> "macos"
                }
            val archName =
                when (targetArch) {
                    Arch.X64 -> "x64"
                    Arch.Arm64 -> "arm64"
                }

            tasks.register<AbstractExtractNativeLibsTask>(
                taskNameAction = "extract",
                taskNameObject = "nativeLibs",
            ) {
                targetOs.set(osName)
                targetArch.set(archName)
                outputDir.set(appTmpDir.dir("native-libs"))
                keepInJarsFile.set(appTmpDir.map { it.file("native-libs-kept-in-jars.txt") })

                // Use original JARs (without cleanupNativeLibs transform) so we always
                // get the native libs for the current arch even if cleanup is also enabled.
                useAppRuntimeFiles { (runtimeJars, _) ->
                    inputJars.from(runtimeJars)
                }
            }
        }

    val prepareAppResources =
        tasks.register<Sync>(
            taskNameAction = "prepare",
            taskNameObject = "appResources",
        ) {
            val appResourcesRootDir = app.nativeDistributions.appResourcesRootDir
            if (appResourcesRootDir.isPresent) {
                from(appResourcesRootDir.dir("common"))
                from(appResourcesRootDir.dir(currentOS.id))
                from(appResourcesRootDir.dir(targetTarget.id))
            }

            into(jvmTmpDirForTask())
        }

    // Resources of the packaged app: the user's appResources plus the extracted native libs.
    // `run` keeps using prepareAppResources, which loads natives from the JARs as usual.
    val prepareDistributableAppResources =
        tasks.register<Sync>(
            taskNameAction = "prepare",
            taskNameObject = "distributableAppResources",
        ) {
            val appResourceDirs = appResourceSourceDirs()
            appResourceDirs.forEach { from(it) }

            dependsOn(extractNativeLibs)
            // Copied last, so a file of the same name in appResources is reported here rather than
            // one of the two being shipped (and moved into the runtime) silently. An identical copy
            // in appResources is fine: it is shipped in place of the extracted one.
            from(extractNativeLibs.flatMap { it.outputDir }) { spec ->
                spec.duplicatesStrategy = DuplicatesStrategy.FAIL
                spec.eachFile { details ->
                    if (isShippedAsAppResource(details.file, appResourceDirs.map { it.get().asFile })) {
                        details.exclude()
                    }
                }
            }

            into(jvmTmpDirForTask())
        }

    val createRuntimeImage =
        tasks.register<AbstractJLinkTask>(
            taskNameAction = "create",
            taskNameObject = "runtimeImage",
        ) {
            dependsOn(checkRuntime)
            javaHome.set(app.javaHomeProvider)
            modules.set(provider { app.nativeDistributions.modules })
            includeAllModules.set(provider { app.nativeDistributions.includeAllModules })
            javaRuntimePropertiesFile.set(checkRuntime.flatMap { it.javaRuntimePropertiesFile })
            destinationDir.set(appTmpDir.dir("runtime"))
        }

    // Natives named like a file of the runtime are not extracted (see AbstractExtractNativeLibsTask).
    extractNativeLibs.configure {
        it.runtimeImage.set(createRuntimeImage.flatMap { jlink -> jlink.destinationDir })
    }

    val patchCaCertificates =
        if (!app.nativeDistributions.trustedCertificates.isEmpty) {
            tasks.register<AbstractPatchCaCertificatesTask>(
                taskNameAction = "patch",
                taskNameObject = "CaCertificates",
            ) {
                dependsOn(createRuntimeImage)
                runtimeImageDir.set(createRuntimeImage.flatMap { it.destinationDir })
                javaHome.set(app.javaHomeProvider)
                certificates.from(app.nativeDistributions.trustedCertificates)
                destinationDir.set(appTmpDir.dir("runtime-patched"))
            }
        } else {
            null
        }

    return CommonJvmDesktopTasks(
        unpackDefaultResources,
        checkRuntime,
        suggestRuntimeModules,
        prepareAppResources,
        prepareDistributableAppResources,
        extractNativeLibs,
        createRuntimeImage,
        patchCaCertificates,
    )
}

@Suppress("LongMethod")
private fun JvmApplicationContext.configurePackagingTasks(commonTasks: CommonJvmDesktopTasks) {
    val runProguard =
        if (buildType.proguard.isEnabled.orNull == true) {
            tasks.register<AbstractProguardTask>(
                taskNameAction = "proguard",
                taskNameObject = "Jars",
            ) {
                configureProguardTask(this, commonTasks.unpackDefaultResources)
            }
        } else {
            null
        }

    val hasStoreFormats = app.nativeDistributions.hasStoreFormats
    val extractForDirect = app.nativeDistributions.extractNativeLibs
    val allEbFormats =
        app.nativeDistributions.currentOsTargetFormats
            .filter { it.backend == PackagingBackend.ELECTRON_BUILDER }
    val nonStoreFormats = allEbFormats.filter { !it.isStoreFormat }
    val storeFormats = allEbFormats.filter { it.isStoreFormat }

    // Strip the extracted native libs from the JARs so they are not shipped twice.
    val stripNativeLibsFromJars =
        tasks.register<AbstractStripNativeLibsFromJarsTask>(
            taskNameAction = "strip",
            taskNameObject = "nativeLibsFromJars",
        ) {
            outputDir.set(appTmpDir.dir("stripped-jars"))
            keepInJarsFile.set(commonTasks.extractNativeLibs.flatMap { it.keepInJarsFile })
            if (runProguard != null) {
                dependsOn(runProguard)
                inputJars.from(project.fileTree(runProguard.flatMap { it.destinationDir }))
                mainJarName.set(runProguard.flatMap { it.mainJarBaseName })
            } else {
                useAppRuntimeFiles { (runtimeJars, mainJar) ->
                    inputJars.from(runtimeJars)
                    mainJarName.set(mainJar.map { it.asFile.name })
                }
            }
        }

    // === Non-sandboxed pipeline (direct distribution formats: DMG, ZIP, NSIS, etc.) ===

    val createDistributable =
        tasks.register<AbstractJPackageTask>(
            taskNameAction = "create",
            taskNameObject = "distributable",
            args = listOf(TargetFormat.JpackageImage),
        ) {
            configurePackageTask(
                this,
                createRuntimeImage = commonTasks.createRuntimeImage,
                prepareAppResources =
                    if (extractForDirect) {
                        commonTasks.prepareDistributableAppResources
                    } else {
                        commonTasks.prepareAppResources
                    },
                checkRuntime = commonTasks.checkRuntime,
                unpackDefaultResources = commonTasks.unpackDefaultResources,
                extractNativeLibs = commonTasks.extractNativeLibs,
                stripNativeLibs = if (extractForDirect) stripNativeLibsFromJars else null,
                runProguard = runProguard,
                patchCaCertificates = commonTasks.patchCaCertificates,
                sandboxed = false,
            )
        }

    val generateAotCache =
        if (app.nativeDistributions.enableAotCache) {
            tasks.register<AbstractGenerateAotCacheTask>(
                taskNameAction = "generate",
                taskNameObject = "AotCache",
            ) {
                dependsOn(createDistributable)
                distributableDir.set(createDistributable.flatMap { it.destinationDir })
                javaHome.set(app.javaHomeProvider)
                javaRuntimePropertiesFile.set(commonTasks.checkRuntime.flatMap { it.javaRuntimePropertiesFile })
                applyAotCacheSettings(app.nativeDistributions.aotCache)
                if (currentOS == OS.MacOS) {
                    val mac = app.nativeDistributions.macOS
                    val defaultResources = commonTasks.unpackDefaultResources
                    macRuntimeEntitlementsFile.set(
                        mac.runtimeEntitlementsFile.orElse(defaultResources.get { defaultEntitlements }),
                    )
                }
            }
        } else {
            null
        }

    val nonStoreNotarizeTasks = mutableListOf<TaskProvider<AbstractNotarizationTask>>()

    // All of the current OS's non-store formats are built in ONE electron-builder invocation
    // (e.g. packageLinux builds deb + rpm + appimage together) — except MSI, see below.
    val batchableNonStoreFormats = nonStoreFormats.filter { it.isCompatibleWithCurrentOS }
    // MSI gets its own invocation so its app image can carry a `package-type` marker: `--prepackaged`
    // feeds one directory to every target in an invocation, so a marker written for the batch would
    // stamp NSIS and portable identically. That marker is how the updater tells an MSI install apart
    // at runtime — nothing else in the installed payload differs — and therefore how it avoids
    // updating an MSI install with the NSIS installer.
    val msiFormats = batchableNonStoreFormats.filter { it == TargetFormat.Msi }
    val currentOsNonStoreFormats = batchableNonStoreFormats - msiFormats.toSet()
    val nonStorePackageTask: TaskProvider<AbstractElectronBuilderPackageTask>? =
        if (currentOsNonStoreFormats.isNotEmpty()) {
            val packageTask =
                tasks.register<AbstractElectronBuilderPackageTask>(
                    taskNameAction = "package",
                    taskNameObject = currentOS.name,
                    args = listOf(currentOsNonStoreFormats),
                ) {
                    configureElectronBuilderPackageTask(
                        this,
                        outputDirName = currentOS.name.lowercase(java.util.Locale.ROOT),
                        createDistributable = createDistributable,
                        unpackDefaultResources = commonTasks.unpackDefaultResources,
                    )
                    generateAotCache?.let { dependsOn(it) }
                }

            // Notarization is per-artifact, so register one notarize task per macOS format, all
            // pointing at the single package task's shared output directory.
            for (targetFormat in currentOsNonStoreFormats.filter { it.isCompatibleWith(OS.MacOS) }) {
                val notarizeTask =
                    tasks.register<AbstractNotarizationTask>(
                        taskNameAction = "notarize",
                        taskNameObject = targetFormat.name,
                        args = listOf(targetFormat),
                    ) {
                        dependsOn(packageTask)
                        inputDir.set(packageTask.flatMap { it.destinationDir })
                        configureCommonNotarizationSettings(this)
                    }
                nonStoreNotarizeTasks.add(notarizeTask)
            }

            packageTask
        } else {
            null
        }

    val msiPackageTask: TaskProvider<AbstractElectronBuilderPackageTask>? =
        if (msiFormats.isNotEmpty()) {
            tasks.register<AbstractElectronBuilderPackageTask>(
                taskNameAction = "package",
                taskNameObject = TargetFormat.Msi.name,
                args = listOf(msiFormats),
            ) {
                configureElectronBuilderPackageTask(
                    this,
                    // Its own output directory: two package tasks writing one directory would
                    // give Gradle overlapping outputs, and keeps this invocation clear of the
                    // batched one's update manifest.
                    outputDirName = TargetFormat.Msi.outputDirName,
                    createDistributable = createDistributable,
                    unpackDefaultResources = commonTasks.unpackDefaultResources,
                )
                packageTypeMarker.set(TargetFormat.Msi.id)
                generateAotCache?.let { dependsOn(it) }
            }
        } else {
            null
        }

    // === Sandboxed pipeline (store formats: PKG, AppX, Flatpak) ===

    val storeNotarizeTasks = mutableListOf<TaskProvider<AbstractNotarizationTask>>()

    val storePackageFormats =
        if (hasStoreFormats) {
            val createSandboxedDistributable =
                tasks.register<AbstractJPackageTask>(
                    taskNameAction = "create",
                    taskNameObject = "sandboxedDistributable",
                    args = listOf(TargetFormat.JpackageImage),
                ) {
                    configurePackageTask(
                        this,
                        createRuntimeImage = commonTasks.createRuntimeImage,
                        prepareAppResources = commonTasks.prepareDistributableAppResources,
                        checkRuntime = commonTasks.checkRuntime,
                        unpackDefaultResources = commonTasks.unpackDefaultResources,
                        extractNativeLibs = commonTasks.extractNativeLibs,
                        stripNativeLibs = stripNativeLibsFromJars,
                        runProguard = runProguard,
                        patchCaCertificates = commonTasks.patchCaCertificates,
                        sandboxed = true,
                    )
                }

            val generateSandboxedAotCache =
                if (app.nativeDistributions.enableAotCache) {
                    tasks.register<AbstractGenerateAotCacheTask>(
                        taskNameAction = "generate",
                        taskNameObject = "sandboxedAotCache",
                    ) {
                        dependsOn(createSandboxedDistributable)
                        distributableDir.set(createSandboxedDistributable.flatMap { it.destinationDir })
                        javaHome.set(app.javaHomeProvider)
                        javaRuntimePropertiesFile.set(commonTasks.checkRuntime.flatMap { it.javaRuntimePropertiesFile })
                        applyAotCacheSettings(app.nativeDistributions.aotCache)
                        if (currentOS == OS.MacOS) {
                            val mac = app.nativeDistributions.macOS
                            val defaultResources = commonTasks.unpackDefaultResources
                            macRuntimeEntitlementsFile.set(
                                mac.runtimeEntitlementsFile.orElse(
                                    defaultResources.get { defaultSandboxRuntimeEntitlements },
                                ),
                            )
                        }
                    }
                } else {
                    null
                }

            // Store formats (PKG/AppX/Flatpak) need their own sandboxed app and signing, so they
            // can't share the batched non-store invocation — they stay one task per format.
            storeFormats.map { targetFormat ->
                val packageFormat =
                    tasks.register<AbstractElectronBuilderPackageTask>(
                        taskNameAction = "package",
                        taskNameObject = targetFormat.name,
                        args = listOf(listOf(targetFormat)),
                    ) {
                        configureElectronBuilderPackageTask(
                            this,
                            outputDirName = targetFormat.outputDirName,
                            createDistributable = createSandboxedDistributable,
                            unpackDefaultResources = commonTasks.unpackDefaultResources,
                        )
                        generateSandboxedAotCache?.let { dependsOn(it) }
                    }

                if (targetFormat.isCompatibleWith(OS.MacOS)) {
                    val notarizeTask =
                        tasks.register<AbstractNotarizationTask>(
                            taskNameAction = "notarize",
                            taskNameObject = targetFormat.name,
                            args = listOf(targetFormat),
                        ) {
                            dependsOn(packageFormat)
                            inputDir.set(packageFormat.flatMap { it.destinationDir })
                            configureCommonNotarizationSettings(this)
                        }
                    storeNotarizeTasks.add(notarizeTask)
                }

                packageFormat
            }
        } else {
            emptyList()
        }

    val packageFormats = listOfNotNull(nonStorePackageTask, msiPackageTask) + storePackageFormats
    val allNotarizeTasks = nonStoreNotarizeTasks + storeNotarizeTasks

    val notarizeForCurrentOS =
        if (allNotarizeTasks.isNotEmpty()) {
            tasks.register<DefaultTask>(
                taskNameAction = "notarize",
                taskNameObject = "distributionForCurrentOS",
            ) {
                dependsOn(allNotarizeTasks)
            }
        } else {
            null
        }

    val packageForCurrentOS =
        tasks.register<DefaultTask>(
            taskNameAction = "package",
            taskNameObject = "distributionForCurrentOS",
        ) {
            dependsOn(packageFormats)
            notarizeForCurrentOS?.let { dependsOn(it) }
        }

    if (buildType === app.buildTypes.default) {
        // todo: remove
        tasks.register<DefaultTask>("package") {
            dependsOn(packageForCurrentOS)

            doLast {
                it.logger.error(
                    "'${it.name}' task is deprecated and will be removed in next releases. " +
                        "Use '${packageForCurrentOS.get().name}' task instead",
                )
            }
        }
    }

    val flattenJars =
        tasks.register<AbstractJarsFlattenTask>(
            taskNameAction = "flatten",
            taskNameObject = "Jars",
        ) {
            configureFlattenJars(this, runProguard)
        }

    tasks.register<Jar>(
        taskNameAction = "package",
        taskNameObject = "uberJarForCurrentOS",
    ) {
        configurePackageUberJarForCurrentOS(this, flattenJars)
    }

    // runDistributable always uses the non-sandboxed distributable (most relevant for local dev/test)
    val runDistributable =
        tasks.register<AbstractRunDistributableTask>(
            taskNameAction = "run",
            taskNameObject = "distributable",
            args = listOf(createDistributable),
        )
    if (generateAotCache != null) {
        runDistributable.dependsOn(generateAotCache)
    }

    // runAppX: sideload and launch AppX package for local testing (Windows only)
    if (currentOS == OS.Windows && hasStoreFormats) {
        val appxPackageTask =
            storePackageFormats.firstOrNull { task ->
                task.map { TargetFormat.AppX in it.targetFormats }.orNull == true
            }
        if (appxPackageTask != null) {
            val appxSettings = app.nativeDistributions.windows.appx
            tasks.register<AbstractRunAppXTask>(
                taskNameAction = "run",
                taskNameObject = "appX",
            ) {
                dependsOn(appxPackageTask)
                appxDir.set(appxPackageTask.flatMap { it.destinationDir })
                identityName.set(
                    project.provider {
                        appxSettings.identityName
                            ?: error("appx.identityName must be set to use runAppX")
                    },
                )
                applicationId.set(
                    project.provider {
                        appxSettings.applicationId ?: "App"
                    },
                )
            }
        }
    }

    tasks.register<JavaExec>(taskNameAction = "run") {
        configureRunTask(this, commonTasks.prepareAppResources, runProguard)
    }

    tasks.register<AbstractRunAsyncTask>(taskNameAction = "run", taskNameObject = "async") {
        configureRunAsyncTask(this, commonTasks.prepareAppResources, runProguard)
    }
}

/**
 * Maps the `aotCache { }` DSL onto the training task.
 *
 * [AotCacheCompatibility.COMPATIBILITY] (the default) disables the cached adapter code, which is
 * generated for the build machine CPU and crashes with an illegal instruction on narrower CPUs.
 */
private fun AbstractGenerateAotCacheTask.applyAotCacheSettings(settings: AotCacheSettings) {
    adapterCaching.set(settings.compatibility == AotCacheCompatibility.NATIVE)
    extraTrainingJvmArgs.set(settings.extraTrainingJvmArgs.toList())
}

private fun JvmApplicationContext.configureProguardTask(
    proguard: AbstractProguardTask,
    unpackDefaultResources: TaskProvider<AbstractUnpackDefaultApplicationResourcesTask>,
): AbstractProguardTask =
    proguard.apply {
        val settings = buildType.proguard
        mainClass.set(app.mainClass)
        proguardVersion.set(settings.version)
        proguardFiles.from(
            proguardVersion.map { proguardVersion ->
                project.detachedDependency(
                    groupId = "com.guardsquare",
                    artifactId = "proguard-gradle",
                    version = proguardVersion,
                )
            },
        )
        configurationFiles.from(settings.configurationFiles)
        // ProGuard uses -dontobfuscate option to turn off obfuscation, which is enabled by default
        // We want to disable obfuscation by default, because often
        // it is not needed, but makes troubleshooting much harder.
        // If obfuscation is turned off by default,
        // enabling (`isObfuscationEnabled.set(true)`) seems much better,
        // than disabling obfuscation disabling (`dontObfuscate.set(false)`).
        // That's why a task property is follows ProGuard design,
        // when our DSL does the opposite.
        dontobfuscate.set(settings.obfuscate.map { !it })
        dontoptimize.set(settings.optimize.map { !it })

        joinOutputJars.set(settings.joinOutputJars)

        dependsOn(unpackDefaultResources)
        defaultProguardRulesFile.set(unpackDefaultResources.flatMap { it.resources.defaultProguardRules })

        // When obfuscation is on, inject framework name-preservation rules. Compose and the
        // Kotlin(x) runtimes are resolved by their original names at runtime (Compose compiler,
        // reflection, serialization), so renaming them crashes the app (e.g.
        // ClassNotFoundException: androidx.compose.runtime.Composer). Only the application's own
        // packages stay obfuscated. Not added when obfuscate is off, so shrinking is unaffected.
        configurationFiles.from(
            settings.obfuscate.flatMap { obfuscate ->
                if (obfuscate) {
                    unpackDefaultResources
                        .flatMap { it.resources.obfuscationSafetyRules }
                        .map { listOf(it) }
                } else {
                    project.provider { emptyList<RegularFile>() }
                }
            },
        )

        maxHeapSize.set(settings.maxHeapSize)
        destinationDir.set(appTmpDir.dir("proguard"))
        javaHome.set(app.javaHomeProvider)

        useAppRuntimeFiles { files ->
            inputFiles.from(files.allRuntimeJars)
            mainJar.set(files.mainJar)
            mainJarBaseName.set(files.mainJar.map { it.asFile.name })
        }
    }

@Suppress("LongParameterList")
private fun JvmApplicationContext.configurePackageTask(
    packageTask: AbstractJPackageTask,
    createRuntimeImage: TaskProvider<AbstractJLinkTask>? = null,
    prepareAppResources: TaskProvider<Sync>? = null,
    checkRuntime: TaskProvider<AbstractCheckNativeDistributionRuntime>? = null,
    unpackDefaultResources: TaskProvider<AbstractUnpackDefaultApplicationResourcesTask>,
    extractNativeLibs: TaskProvider<AbstractExtractNativeLibsTask>,
    stripNativeLibs: TaskProvider<AbstractStripNativeLibsFromJarsTask>?,
    runProguard: TaskProvider<AbstractProguardTask>?,
    patchCaCertificates: TaskProvider<AbstractPatchCaCertificatesTask>? = null,
    sandboxed: Boolean = false,
) {
    packageTask.enabled = packageTask.targetFormat.isCompatibleWithCurrentOS

    createRuntimeImage?.let { createRuntimeImage ->
        packageTask.dependsOn(createRuntimeImage)
        if (patchCaCertificates != null) {
            packageTask.dependsOn(patchCaCertificates)
            packageTask.runtimeImage.set(patchCaCertificates.flatMap { it.destinationDir })
        } else {
            packageTask.runtimeImage.set(createRuntimeImage.flatMap { it.destinationDir })
        }
    }

    prepareAppResources?.let { prepareResources ->
        packageTask.dependsOn(prepareResources)
        val resourcesDir = packageTask.project.layout.dir(prepareResources.map { it.destinationDir })
        packageTask.appResourcesDir.set(resourcesDir)
    }
    packageTask.appResourceSourceDirs.from(appResourceSourceDirs())

    checkRuntime?.let { checkRuntime ->
        packageTask.dependsOn(checkRuntime)
        packageTask.javaRuntimePropertiesFile.set(checkRuntime.flatMap { it.javaRuntimePropertiesFile })
    }

    this.configurePlatformSettings(packageTask, unpackDefaultResources, sandboxed)

    app.nativeDistributions.let { executables ->
        packageTask.packageName.set(packageNameProvider)
        packageTask.appName.set(project.provider { executables.appName })
        packageTask.macBundleName.set(resolvedMacBundleNameProvider())
        // For Windows: jpackage's --description becomes the FileDescription in the .exe
        // version resource (shown as "Name" in Task Manager), so it must be the human app
        // name, not the description. Falls back to packageName when appName is unset.
        // (This matches the behavior of GraalVM native-image and electron-builder.)
        packageTask.packageDescription.set(
            project.provider { executables.appName ?: packageNameProvider.get() },
        )
        packageTask.packageCopyright.set(executables.copyright)
        packageTask.packageVendor.set(executables.vendor)
        // jpackage app-image: use the jpackage-safe version.
        packageTask.packageVersion.set(jpackageVersion())
    }

    val dirSuffix = if (sandboxed) "-sandboxed" else ""
    packageTask.destinationDir.set(
        app.nativeDistributions.outputBaseDir.map {
            it.dir("$appDirName/${packageTask.targetFormat.outputDirName}$dirSuffix")
        },
    )
    packageTask.javaHome.set(app.javaHomeProvider)

    if (stripNativeLibs != null) {
        // The packaged app runs from the stripped JARs (built from ProGuard's output when it runs);
        // their native libs ship pre-extracted in the app image instead.
        packageTask.dependsOn(stripNativeLibs)
        // Wire through declared output properties only (outputDir, mainJarName)
        // to avoid serializing task references in the configuration cache.
        val strippedOutputDir = stripNativeLibs.flatMap { it.outputDir }
        packageTask.files.from(
            strippedOutputDir.map { dir ->
                dir.asFileTree.matching { it.exclude(AbstractStripNativeLibsFromJarsTask.MAIN_JAR_META_FILE) }
            },
        )
        packageTask.launcherMainJar.set(stripNativeLibs.flatMap { it.mainJarInOutputDir })
        // Strip task already mangles filenames for deduplication
        packageTask.mangleJarFilesNames.set(false)
        packageTask.extractedNativeLibsDir.set(extractNativeLibs.flatMap { it.outputDir })
    } else if (runProguard != null) {
        packageTask.dependsOn(runProguard)
        packageTask.files.from(project.fileTree(runProguard.flatMap { it.destinationDir }))
        packageTask.launcherMainJar.set(runProguard.flatMap { it.mainJarInDestinationDir })
        packageTask.mangleJarFilesNames.set(false)
    } else {
        packageTask.useAppRuntimeFiles { (runtimeJars, mainJar) ->
            files.from(runtimeJars)
            launcherMainJar.set(mainJar)
        }
    }

    packageTask.launcherMainClass.set(app.mainClass)
    packageTask.launcherJvmArgs.set(
        provider {
            val appIdArg = "-D$APP_ID=${resolvedAppIdProvider().get()}"
            val appVersionArgs =
                resolvedAppVersion()?.let { listOf("-D$APP_VERSION=$it") }.orEmpty()
            // Pin the Wayland app_id to the executable name, which is also the .desktop file's
            // basename, so Wayland desktops can associate the window with the launcher entry and
            // show its icon. X11 is unaffected: XToolkit derives WM_CLASS on its own, which is
            // what the generated StartupWMClass matches (see docs/targets/linux.md).
            val awtAppIdArgs =
                if (currentOS == OS.Linux) {
                    // resolvedAppIdProvider() is exactly the Linux executable-name chain
                    // (linux.packageName > packageName > project.name).
                    listOf("-D$AWT_APP_ID=${resolvedAppIdProvider().get()}")
                } else {
                    emptyList()
                }
            var args = defaultJvmArgs + appIdArg + appVersionArgs + awtAppIdArgs + app.jvmArgs
            val splash = app.nativeDistributions.splashImage
            if (splash != null) {
                args = args + "-splash:\$APPDIR/resources/$splash"
            }
            if (stripNativeLibs != null) {
                // Where AbstractJPackageTask moves the extracted native libs.
                val nativeLibPath =
                    when (currentOS) {
                        OS.MacOS -> "\$APPDIR/../Frameworks"
                        OS.Linux -> "\$APPDIR/../runtime/lib"
                        OS.Windows -> "\$APPDIR/../runtime/bin"
                    }
                args =
                    withNativeLibJvmArgs(
                        args,
                        nativeLibPath,
                        java.io.File.pathSeparator,
                        javaLibraryPathDefault = javaLibraryPathDefault(currentOS, sandboxed),
                    )
            }
            args
        },
    )
    packageTask.launcherArgs.set(provider { app.args })
}

private fun JvmApplicationContext.configureElectronBuilderPackageTask(
    packageTask: AbstractElectronBuilderPackageTask,
    outputDirName: String,
    createDistributable: TaskProvider<AbstractJPackageTask>,
    unpackDefaultResources: TaskProvider<AbstractUnpackDefaultApplicationResourcesTask>,
) {
    packageTask.enabled = packageTask.targetFormats.any { it.isCompatibleWithCurrentOS }
    packageTask.dependsOn(createDistributable)
    packageTask.appImageRoot.set(createDistributable.flatMap { it.destinationDir })

    packageTask.destinationDir.set(
        app.nativeDistributions.outputBaseDir.map {
            it.dir("$appDirName/$outputDirName")
        },
    )

    packageTask.packageName.set(packageNameProvider)
    packageTask.macBundleName.set(resolvedMacBundleNameProvider())
    packageTask.executableName.set(
        project.provider {
            val dist = app.nativeDistributions
            val platformName =
                when (currentOS) {
                    OS.Linux -> dist.linux.packageName
                    OS.Windows -> dist.windows.packageName
                    OS.MacOS -> dist.macOS.packageName
                }
            platformName ?: dist.packageName ?: error(
                "No packageName configured for ${currentOS.name}. " +
                    "Set nativeDistributions { packageName = \"...\" } " +
                    "or the platform-specific packageName.",
            )
        },
    )
    // electron-builder receives the full version and applies its own per-target sanitization
    // (NSIS/MSI strip the pre-release suffix, DEB/RPM convert `-` to `~`, etc.).
    packageTask.packageVersion.set(resolvedPackageVersion())
    packageTask.linuxIconFile.set(
        app.nativeDistributions.linux.iconFile
            .orElse(unpackDefaultResources.get { linuxIcon }),
    )
    packageTask.windowsIconFile.set(
        app.nativeDistributions.windows.iconFile
            .orElse(unpackDefaultResources.get { windowsIcon }),
    )
    val startupWMClass =
        app.nativeDistributions.linux.startupWMClass
            ?.takeIf { it.isNotBlank() }
            ?: app.mainClass?.replace('.', '-')
    if (startupWMClass != null) {
        packageTask.startupWMClass.set(startupWMClass)
    }
    packageTask.customNodePath.set(PotassiumProperties.electronBuilderNodePath(project.providers))
    packageTask.publishMode.set(PotassiumProperties.electronBuilderPublishMode(project.providers))
    packageTask.appxStoreLogo.set(app.nativeDistributions.windows.appx.storeLogo)
    packageTask.appxSquare44x44Logo.set(app.nativeDistributions.windows.appx.square44x44Logo)
    packageTask.appxSquare150x150Logo.set(app.nativeDistributions.windows.appx.square150x150Logo)
    packageTask.appxWide310x150Logo.set(app.nativeDistributions.windows.appx.wide310x150Logo)
    packageTask.distributions = app.nativeDistributions
    packageTask.targetArch.set(app.javaHomeProvider.map { jdkArch(java.io.File(it)).id })

    if (currentOS == OS.MacOS) {
        val mac = app.nativeDistributions.macOS
        packageTask.nonValidatedMacSigningSettings = mac.signing
        packageTask.nonValidatedMacBundleID.set(mac.bundleID)
        // PKG is always treated as App Store — ignore the deprecated user setting for store formats.
        packageTask.macAppStore.set(packageTask.targetFormats.any { it.isStoreFormat })
        val sandboxed = packageTask.targetFormats.any { it.isStoreFormat }
        val defaultAppEntitlements =
            if (sandboxed) {
                unpackDefaultResources.get { defaultSandboxEntitlements }
            } else {
                unpackDefaultResources.get { defaultEntitlements }
            }
        val defaultRuntimeEntitlements =
            if (sandboxed) {
                unpackDefaultResources.get { defaultSandboxRuntimeEntitlements }
            } else {
                unpackDefaultResources.get { defaultEntitlements }
            }
        packageTask.macEntitlementsFile.set(
            mac.entitlementsFile.orElse(defaultAppEntitlements),
        )
        packageTask.macRuntimeEntitlementsFile.set(
            mac.runtimeEntitlementsFile.orElse(defaultRuntimeEntitlements),
        )
    }
}

internal fun JvmApplicationContext.configureCommonNotarizationSettings(notarizationTask: AbstractNotarizationTask) {
    val notarization = app.nativeDistributions.macOS.notarization
    notarizationTask.nonValidatedNotarizationSettings = notarization
    notarizationTask.onlyIf {
        val hasAppleId =
            !notarization.appleID.orNull.isNullOrEmpty() &&
                !notarization.password.orNull.isNullOrEmpty() &&
                !notarization.teamID.orNull.isNullOrEmpty()
        val hasKeychainProfile = !notarization.keychainProfile.orNull.isNullOrEmpty()
        val hasApiKey =
            !notarization.apiKey.orNull.isNullOrEmpty() &&
                !notarization.apiKeyId.orNull.isNullOrEmpty() &&
                !notarization.apiIssuer.orNull.isNullOrEmpty()
        val configured = hasAppleId || hasKeychainProfile || hasApiKey
        if (!configured) {
            it.logger.info("Notarization skipped: macOS notarization settings are not configured")
        }
        configured
    }
}

private fun <T : Any> TaskProvider<AbstractUnpackDefaultApplicationResourcesTask>.get(
    fn: AbstractUnpackDefaultApplicationResourcesTask.DefaultResourcesProvider.() -> Provider<T>,
) = flatMap { fn(it.resources) }

internal fun JvmApplicationContext.configurePlatformSettings(
    packageTask: AbstractJPackageTask,
    defaultResources: TaskProvider<AbstractUnpackDefaultApplicationResourcesTask>,
    sandboxed: Boolean = false,
) {
    packageTask.dependsOn(defaultResources)

    when (currentOS) {
        OS.Linux -> {
            app.nativeDistributions.linux.also { linux ->
                packageTask.iconFile.set(linux.iconFile.orElse(defaultResources.get { linuxIcon }))
                packageTask.fileAssociations.set(linux.fileAssociations)
            }
        }
        OS.Windows -> {
            app.nativeDistributions.windows.also { win ->
                packageTask.winConsole.set(win.console)
                packageTask.iconFile.set(win.iconFile.orElse(defaultResources.get { windowsIcon }))
                packageTask.fileAssociations.set(win.fileAssociations)
            }
        }
        OS.MacOS -> {
            app.nativeDistributions.macOS.also { mac ->
                packageTask.macPackageName.set(mac.packageName)
                packageTask.macDockName.set(
                    if (mac.setDockNameSameAsPackageName) {
                        provider {
                            mac.dockName
                                ?: mac.packageName
                                ?: packageNameProvider.get()
                        }
                    } else {
                        provider {
                            mac.dockName ?: packageNameProvider.get()
                        }
                    },
                )
                // The jpackage task always builds a JpackageImage, so targetFormat.isStoreFormat
                // is always false. Use the sandboxed flag instead: sandboxed distributable feeds
                // store formats (PKG) and must pass --mac-app-store to jpackage so it searches
                // for the correct certificate type ("3rd Party Mac Developer Application").
                packageTask.macAppStore.set(sandboxed)
                packageTask.macAppCategory.set(mac.appCategory)
                packageTask.macMinimumSystemVersion.set(mac.minimumSystemVersion)
                val defaultAppEntitlements =
                    if (sandboxed) {
                        defaultResources.get { defaultSandboxEntitlements }
                    } else {
                        defaultResources.get { defaultEntitlements }
                    }
                val defaultRuntimeEntitlements =
                    if (sandboxed) {
                        defaultResources.get { defaultSandboxRuntimeEntitlements }
                    } else {
                        defaultResources.get { defaultEntitlements }
                    }
                packageTask.macEntitlementsFile.set(
                    mac.entitlementsFile.orElse(defaultAppEntitlements),
                )
                packageTask.macRuntimeEntitlementsFile.set(
                    mac.runtimeEntitlementsFile.orElse(defaultRuntimeEntitlements),
                )
                packageTask.packageBuildVersion.set(jpackageVersion())
                packageTask.nonValidatedMacBundleID.set(mac.bundleID)
                packageTask.macProvisioningProfile.set(mac.provisioningProfile)
                packageTask.macRuntimeProvisioningProfile.set(mac.runtimeProvisioningProfile)
                packageTask.macOsSdkVersion.set(mac.macOsSdkVersion)
                packageTask.macExtraPlistKeysRawXml.set(mac.infoPlistSettings.extraKeysRawXml)
                packageTask.nonValidatedMacSigningSettings = app.nativeDistributions.macOS.signing
                packageTask.iconFile.set(mac.iconFile.orElse(defaultResources.get { macIcon }))
                packageTask.fileAssociations.set(mac.fileAssociations)
                packageTask.urlProtocols.set(app.nativeDistributions.protocols)
                packageTask.macLayeredIcons.set(mac.layeredIconDir)
                packageTask.macLaunchAgents.set(mac.launchAgents.agents)
            }
        }
    }
}

private fun JvmApplicationContext.configureRunTask(
    exec: JavaExec,
    prepareAppResources: TaskProvider<Sync>,
    runProguard: Provider<AbstractProguardTask>?,
) {
    exec.dependsOn(prepareAppResources)

    exec.mainClass.set(app.mainClass)
    exec.executable(javaExecutable(app.javaHome))
    exec.jvmArgs = runJvmArgs(prepareAppResources)
    exec.args = app.args

    if (runProguard != null) {
        exec.dependsOn(runProguard)
        exec.classpath = project.fileTree(runProguard.flatMap { it.destinationDir })
    } else {
        exec.useAppRuntimeFiles { (runtimeJars, _) ->
            classpath = runtimeJars
        }
    }
}

private fun JvmApplicationContext.configureRunAsyncTask(
    task: AbstractRunAsyncTask,
    prepareAppResources: TaskProvider<Sync>,
    runProguard: Provider<AbstractProguardTask>?,
) {
    task.dependsOn(prepareAppResources)

    task.mainClass.set(app.mainClass)
    task.javaExecutable.set(javaExecutable(app.javaHome))
    task.jvmArgs.set(runJvmArgs(prepareAppResources))
    task.args.set(app.args)
    // Same directory JavaExec runs `run` in.
    task.workingDir.set(project.layout.projectDirectory)
    task.runDir.set(project.layout.buildDirectory.dir("potassium/run-async/${task.name}"))

    if (runProguard != null) {
        task.dependsOn(runProguard)
        task.classpath.from(project.fileTree(runProguard.flatMap { it.destinationDir }))
    } else {
        task.useAppRuntimeFiles { (runtimeJars, _) ->
            classpath.from(runtimeJars)
        }
    }
}

/** JVM args shared by `run` and `runAsync`. */
private fun JvmApplicationContext.runJvmArgs(prepareAppResources: TaskProvider<Sync>): List<String> =
    arrayListOf<String>().apply {
        addAll(defaultJvmArgs)
        add("-D$APP_ID=${resolvedAppIdProvider().get()}")
        resolvedAppVersion()?.let { add("-D$APP_VERSION=$it") }

        if (currentOS == OS.MacOS) {
            val dockName =
                app.nativeDistributions.appName
                    ?: app.nativeDistributions.packageName
                    ?: project.name
            add("-Dapple.awt.application.name=$dockName")
            val file = app.nativeDistributions.macOS.iconFile.ioFileOrNull
            if (file != null) add("-Xdock:icon=$file")
        }

        addAll(app.jvmArgs)
        val appResourcesDir = prepareAppResources.get().destinationDir
        add("-D$APP_RESOURCES_DIR=${appResourcesDir.absolutePath}")

        app.nativeDistributions.splashImage?.let { splash ->
            val splashFile = appResourcesDir.resolve(splash)
            if (splashFile.exists()) {
                add("-splash:${splashFile.absolutePath}")
            }
        }

        // Dev mode AOT: ./gradlew run -Paot=train|on|auto|off
        val aotCacheDir =
            project.layout.buildDirectory
                .dir("potassium/aot-cache")
                .get()
                .asFile
        val devAotCache = java.io.File(aotCacheDir, "dev.aot")
        when (project.findProperty("aot")?.toString()) {
            "train" -> {
                aotCacheDir.mkdirs()
                add("-XX:AOTCacheOutput=${devAotCache.absolutePath}")
            }
            "on" -> {
                if (devAotCache.exists()) {
                    add("-XX:AOTCache=${devAotCache.absolutePath}")
                }
            }
            "auto" -> {
                if (devAotCache.exists()) {
                    add("-XX:AOTCache=${devAotCache.absolutePath}")
                } else {
                    aotCacheDir.mkdirs()
                    add("-XX:AOTCacheOutput=${devAotCache.absolutePath}")
                }
            }
            // "off" or absent → no-op
        }
    }

private fun JvmApplicationContext.configureFlattenJars(
    flattenJars: AbstractJarsFlattenTask,
    runProguard: Provider<AbstractProguardTask>?,
) {
    if (runProguard != null) {
        flattenJars.dependsOn(runProguard)
        flattenJars.inputFiles.from(runProguard.flatMap { it.destinationDir })
    } else {
        flattenJars.useAppRuntimeFiles { (runtimeJars, _) ->
            inputFiles.from(runtimeJars)
        }
    }

    flattenJars.flattenedJar.set(appTmpDir.file("flattenJars/flattened.jar"))
}

private fun JvmApplicationContext.configurePackageUberJarForCurrentOS(
    jar: Jar,
    flattenJars: Provider<AbstractJarsFlattenTask>,
) {
    jar.dependsOn(flattenJars)
    jar.from(project.zipTree(flattenJars.flatMap { it.flattenedJar }))

    app.mainClass?.let { jar.manifest.attributes["Main-Class"] = it }
    jar.manifest.attributes["Multi-Release"] = "true"
    jar.duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    jar.archiveAppendix.set(targetTarget.id)
    jar.archiveBaseName.set(packageNameProvider)
    jar.archiveVersion.set(resolvedPackageVersion())
    jar.archiveClassifier.set(buildType.classifier)
    jar.destinationDirectory.set(
        jar.project.layout.buildDirectory
            .dir("potassium/jars"),
    )

    jar.doLast {
        jar.logger.lifecycle("The jar is written to ${jar.archiveFile.ioFile.canonicalPath}")
    }
}

/**
 * What follows the extracted natives in `java.library.path`, or null to leave the property at the
 * JVM's default. Store builds on Linux and Windows also keep `$APPDIR/resources`, which their
 * `java.library.path` used to be, for natives shipped as app resources.
 */
internal fun javaLibraryPathDefault(
    os: OS,
    sandboxed: Boolean,
): List<String>? {
    val jvmDefault =
        when (os) {
            // Contents/Frameworks is not searched by System.loadLibrary.
            OS.MacOS -> MACOS_DEFAULT_JAVA_LIBRARY_PATH
            OS.Linux -> LINUX_DEFAULT_JAVA_LIBRARY_PATH
            // The default includes PATH, which the launcher config cannot express.
            OS.Windows -> null
        }
    return if (sandboxed && os != OS.MacOS) {
        listOf("\$APPDIR/resources") + jvmDefault.orEmpty()
    } else {
        jvmDefault
    }
}

/**
 * Whether the app's own resources already hold [nativeLib] unchanged: a file of the same name and
 * content in one of [appResourceDirs]. A different file of that name is a clash and fails the build.
 */
internal fun isShippedAsAppResource(
    nativeLib: java.io.File,
    appResourceDirs: List<java.io.File>,
): Boolean {
    val content by lazy { nativeLib.readBytes() }
    return appResourceDirs.any { dir ->
        val resource = dir.resolve(nativeLib.name)
        resource.isFile && resource.length() == nativeLib.length() && resource.readBytes().contentEquals(content)
    }
}

/** The app's own `appResources` folders that apply to this build (common, OS, OS and architecture). */
private fun JvmApplicationContext.appResourceSourceDirs(): List<Provider<Directory>> {
    val appResourcesRootDir = app.nativeDistributions.appResourcesRootDir
    if (!appResourcesRootDir.isPresent) return emptyList()
    return listOf(
        appResourcesRootDir.dir("common"),
        appResourcesRootDir.dir(currentOS.id),
        appResourcesRootDir.dir(targetTarget.id),
    )
}
