# Changelog

## v0.7.2

**Released: 2026-12-03**

### Bug Fixes

- **Apps built with Compose 1.13 start again** — Skiko 0.156 (Compose 1.13) moved its natives from the per-platform `skiko-awt-runtime-<os>-<arch>` jar into one `skiko-awt-runtime-all` jar. Potassium found the Skiko native by that jar name, so it was no longer unpacked while the launcher still pointed `skiko.library.path` at the app directory, and the packaged app failed at startup with `LibraryLoadException: Failed to load library …/libskiko-linux-x64.so`.
- **Native library stripping works with the configuration cache** — a package task reading the stripped main JAR captured the strip task itself, so builds with the configuration cache enabled failed to store it (`cannot serialize object of type 'AbstractStripNativeLibsFromJarsTask'`). This affected store formats before; it would now affect every build.
- **Failed deb/rpm updates are reported instead of passing silently** (potassium-updater) — the detached script that installs a deb or rpm update discarded the output of `pkexec dpkg -i` / `pkexec rpm -U`, ignored its exit status and relaunched the app, so a failed install looked like an update that did nothing. One cause was a `sudo apt upgrade` waiting at its prompt elsewhere, which holds the dpkg lock and makes dpkg exit at once. The installer's output now goes to `potassium-install.log` in the app data directory. When it exits non-zero, the script records the attempted version and exit status, still relaunching the app, and the new `consumeInstallFailure()` returns them with the end of the output so the app can tell the user why it is still on the old version. The script also removes the package's download directory once empty, when the updater created it. See [Auto Update → Failed Installs](auto-update.md#failed-installs).
- **The update marker no longer names a version the installed file may not hold** (potassium-updater) — `installAndRestart()` / `installAndQuit()` recorded the version of the last download *started*, whichever file they were given, so after a failed download, or with an installer the app got some other way, `consumeUpdateEvent()` could report the wrong version. The version is now recorded only when installing the file `downloadUpdate()` delivered.

### Changes

- **Every build ships pre-extracted native libraries** — the native library handling of the store pipeline now applies to direct distributables too: natives for the target are extracted from every dependency JAR by content (not by JAR name) and stripped from the JARs. On Linux and Windows they go into the bundled runtime's library directory (`lib/runtime/lib`, `runtime\bin`), which `System.loadLibrary` searches first; a native named like a file of the runtime is not extracted, and when the two differ (such as the MSVC DLLs JavaCPP bundles) it stays in its JAR so the library loads its own copy. On macOS they go into `Contents/Frameworks/`, signed there. Only the extracted natives are moved (Mac App Store builds still move every dylib in the resources), and those the app also ships in `appResources` are copied, so the app's own files stay where it put them. `jna.*` and `skiko.library.path` point there, and so does `java.library.path`, followed by the JVM's default directories on Linux (including `${LD_LIBRARY_PATH}`, which the JDK 25 launcher expands at startup) and macOS (store builds used to replace it with `$APPDIR/resources` or `Frameworks` alone); on Windows, whose default includes `PATH`, `java.library.path` is left alone in direct builds unless the app sets it; store builds on Linux and Windows keep `$APPDIR/resources` in it as before; your own `java.library.path`/`jna.*` JVM args are merged in rather than overridden. The build now fails if Skiko is on the classpath without a native for the target, if two JARs contain different natives of the same name, or if `appResources` holds a different file named like an extracted native (an identical copy is fine). Skiko's `icudtl.dat` is no longer shipped twice on Windows. Set `potassium { extractNativeLibs = false }` to leave natives in their JARs in direct builds. Tasks renamed: `extractNativeLibsForSandboxing` → `extractNativeLibs`, `prepareSandboxedAppResources` → `prepareDistributableAppResources`. See [Sandboxing → Native Libraries](sandboxing.md#native-libraries-all-builds).
- **`AbstractJPackageTask` inputs removed** — `sandboxingEnabled` and `packageFromUberJar` are gone (native library handling no longer depends on them); a build script that sets either must drop it. `extractedNativeLibsDir` is new.
- **electron-builder 26.18.1** — the latest v26 release (was 26.17.0). Its fixes are to features Potassium builds don't use (asar, pnpm, snap, Squirrel.Windows, GitLab publishing, NSIS `useZip`) or to electron-updater, so packages should come out the same. The 27.0.0 alphas are not adopted yet: they still add breaking changes, among them requiring a Windows `publisherName` to be a distinguished name (Potassium falls back to the bare `vendor`) and building MSIs with WiX 3.
- **Gradle 9.5 or newer, Kotlin 2.3 or newer** — both artifacts are built with Kotlin 2.5.0 (was 2.4.10) but compiled for Kotlin 2.3 and declare the 2.3 stdlib. The plugin needs Gradle 9.5 or newer (9.5 bundles Kotlin 2.3), and an app that uses potassium-updater needs Kotlin 2.3 or newer. Also kotlinx-serialization 1.13.0 (internal to potassium-updater), Batik 1.20 and ASM 9.11.1. The plugin no longer depends on KotlinPoet, which it never used. The plugin no longer calls the Kotlin Gradle plugin's `ensureParentDirsCreated()`, which Kotlin 2.5 deprecates for removal in 2.7.

## v0.7.1

**Released: 2026-10-02**

### Improvements

- **`runAsync` launches the app without holding the build** — `run` keeps the Gradle build open until the app exits, and IDEs that run one Gradle build at a time (Android Studio) queue every other task behind it. The new `runAsync` (and `runReleaseAsync`) starts the app with the same JVM, flags and classpath as `run`, waits two seconds to catch a JVM that fails to start, and finishes. The app's output goes to `build/potassium/run-async/<task>/output.log`. Running the task again stops the instance it started before launching a new one. See [Gradle Tasks → Development](getting-started.md#development).

### Bug Fixes

- **JVM arguments containing `#` survive the AOT training run** — the `@argfile` that launches the AOT cache training run left arguments containing `#` unquoted, and the Java launcher reads an unquoted `#` as the start of a comment. An argument such as `-Dfoo=a#b` was dropped entirely. Such arguments are now quoted.

## v0.7.0

**Released: 2026-10-02**

### Improvements

- **AppImages run without `libfuse2`** — AppImages are now built on the static type2-runtime (electron-builder's `appimage` toolset 1.0.3) instead of the legacy runtime, which linked the system's `libfuse2`. Current distributions (Ubuntu 22.04+, Fedora 36+) don't install `libfuse2` by default, so the old images failed to start there until users installed it. The new runtime needs only a `fusermount`/`fusermount3` binary. It supports gzip and zstd compression but not xz, so `CompressionLevel.Maximum` now builds a zstd image. The warning about slow AppImage startup with `Maximum` has been removed. See [Linux → AppImage Runtime](targets/linux.md#runtime).
- **electron-builder 26.17.0** — picks up upstream fixes that apply to Potassium builds: blockmap generation no longer fails with `ERR_REQUIRE_ESM` on Node.js older than 20.19; appx manifests and MSI file, shortcut and file-association entries XML-escape their values, so a publisher or product name containing `&`, `<` or quotes no longer breaks the build; and the NSIS single-instance check runs PowerShell with `-NoProfile -NonInteractive`. The updater changes in electron-updater 6.8.10 (multipart range-response parsing and blockmap-cache consistency) don't apply to potassium-updater: it issues single-range requests and replaces its cached artifact and blockmap together.
- **Much faster differential downloads when many chunks changed** (potassium-updater) — the differential downloader fetched changed chunks one HTTP range request at a time and paused for a second after every 100 requests, so an update touching many scattered chunks spent most of its time waiting on round trips. Now:
    - Changed chunks separated by less than 256 KiB of unchanged data are merged into one range.
    - Up to six ranges download at once, written into place in the new file.
    - The fixed pause is gone.
    - A range that fails transiently (a dropped connection, HTTP 429 or 5xx) is retried with backoff, honoring `Retry-After`, instead of abandoning the whole delta. An expired redirect target is re-resolved through the original URL.
    - A delta that would download 90% or more of the file becomes a single streamed full download.

    On a local test server adding 50 ms of latency per request, 1,000 ranges took 101 s before and 16 s after, without the merge step. With it, the same alternating-chunk plan becomes a single request.
- **Windows installer settings for MSI, start menu folder for NSIS** — the MSI target only passed `upgradeCode` and `perMachine` to electron-builder, so the installer always ran one-click without a wizard, launched the app when it finished, and put the shortcut in the Start Menu root. A new `windows { msi { } }` block sets `oneClick`, `runAfterFinish`, `createDesktopShortcut`, `createStartMenuShortcut`, `menuCategory` and `shortcutName`. The NSIS targets gain `menuCategory` and `shortcutName`. For both, `windows.menuGroup` is now the default `menuCategory`, so projects that set it get their Start Menu folder back. See [Windows → MSI Installer](targets/windows.md#msi-installer). (Ported from Nucleus `7e7363cb` and `82c6131f`.)

### Bug Fixes

- **Linux updates relaunch even when the app's working directory is gone** (potassium-updater) — the detached AppImage/deb/rpm update script inherited the app's working directory and passed it to the relaunched app. If that directory had been deleted since the app started (a terminal's directory that was later removed, for instance), the new JVM aborted during startup with "Could not determine current working directory". The update itself was applied, but the app never came back. The script now changes to the original directory if it still exists, otherwise `$HOME`, otherwise `/`, before installing and relaunching.
- **Sharp 16px and 32px macOS icons from a PNG `iconFile`** — the `.icns` generated from a PNG stored the 16px and 32px 1x sizes as PNG in `icp4`/`icp5` entries. macOS renders PNG data in those entries as noise, so the icon looked corrupt in Finder list views and the DMG title bar. Those sizes are now written as ARGB `ic04`/`ic05` entries, byte-for-byte what Apple's `iconutil` produces (the same fix electron-builder shipped in its icons toolset 1.2.3). Supplied `.icns` files are passed through unchanged.
- **Update scripts are written to a private directory** (potassium-updater) — the detached script that applies an update went to `<temp>/<appId>/`, a predictable path that on Linux sits in the shared `/tmp`. Another local user could create that directory first, own the directory the script was written into, and replace the script before it ran as the app's user. Each update now gets a fresh owner-only (0700) directory from `Files.createTempDirectory`, which the script removes when it exits, whether or not the update succeeded. The macOS DMG mount point moves into the same directory. (Ported from Nucleus `adfe3986`.)
- **`GenericProvider` requires `https`** (potassium-updater) — it accepted any base URL, so an update served over plain `http` could have its manifest, SHA-512 checksums and artifact replaced together by anyone on the network path, which the checksums can't detect. The constructor now throws `IllegalArgumentException` unless the URL is `https`; `http` is still allowed for loopback hosts (`localhost`, `[::1]` and `127.x.x.x` IPv4 literals, but not names such as `127.example.com`), for local testing. **Behavior change:** apps pointing `GenericProvider` at an `http` server must switch to `https`. (Ported from Nucleus `a428a944`.)
- **GraalVM native packages include `appResourcesRootDir`** — only the JVM `run` task and jpackage packages copied the app resources, so native packages lacked sidecar files such as Dawn's `dxil.dll`, and `runWithNativeAgent` ran without them. The resources are now copied next to the native executable, into `Contents/MacOS/` on macOS. They are copied before the generated executable and libraries, so a generated file wins a name clash. Resource libraries are processed with the generated ones: on macOS, dylibs (including ones in subdirectories) are stripped, patched to `minimumSystemVersion` and re-signed; on Linux, top-level `.so` files get the `$ORIGIN` rpath and are stripped. `runWithNativeAgent` also sets `compose.application.resources.dir` like `run` does. See [GraalVM → Application Resources](graalvm/runtime-bootstrap.md#application-resources-appresourcesrootdir). (Ported from Nucleus `a30f7297`; its runtime half, which sets the property in the native image, lives in the upstream `graalvm-runtime` library and isn't available to Potassium apps.)
- **Developer ID signing covers GraalVM dylibs** — re-signing a macOS bundle only covered `Contents/runtime` and `Contents/Frameworks`, but a GraalVM native image ships its dylibs in `Contents/MacOS/` and `Contents/MacOS/lib/`. Those kept their ad-hoc signature, so notarization would reject the bundle. Every library and executable in `Contents/MacOS/` except the main binary is now signed with the Developer ID identity too. (Ported from Nucleus `76a10c06`; its other two changes, the executable-type marker and `fontconfig.bfc` locations, don't apply to Potassium.)

## v0.6.1

**Released: 2026-09-12**

### Improvements

- **Default ProGuard version bumped to 7.10.0** — the `proguard { version }` default moves from 7.9.1 to 7.10.0. Set `version` explicitly to stay on an older release.

## v0.6.0

**Released: 2026-08-30**

An icon release: every path by which a packaged app's icon reaches the desktop — the bundled icon set, the launcher-to-window match, and the caches the desktop keeps — had a gap that showed users a generic icon.

### New Features

- **`AppImageIntegration`** (potassium-updater) — installs the running AppImage's own `.desktop` entry and icons into the user's XDG data directory, with `Exec=` rewritten to launch the image, so desktops that resolve icons only through installed entries (GNOME ignores per-window icons entirely) show the app's icon instead of a generic one. `status()` reports `NotAppImage` / `NotIntegrated` / `Integrated` / `Stale` / `ExternallyManaged` so the app can ask for consent once, refresh silently when the image moves or updates, and stay out of the way of deb/rpm installs and integration tools like Gear Lever or appimaged. See [Auto Update → AppImage Desktop Integration](auto-update.md#appimage-desktop-integration).
- **`macOS.iconFile` accepts a PNG** — supply a large PNG (1024px recommended) and Potassium converts it into an `.icns` carrying the complete ten-representation set (16/32/128/256/512 at 1x and 2x). An icns is typed PNG payloads behind 8-byte headers, so the writer is pure JVM and needs no macOS tooling on the build host — the macOS counterpart of what `prepareLinuxIconSet` already did for the hicolor sizes. See [macOS → General macOS Settings](targets/macos.md#general-macos-settings).

### Bug Fixes

- **Wayland desktops match windows to the launcher entry** — the packaged Linux launcher now passes `-Dawt.app.id=<executableName>`, which the JetBrains Runtime's Wayland toolkit reads as the window `app_id`. Its fallback is `sun.java.command` — the dotted main class plus whatever arguments the app was launched with — which may not match the installed `.desktop` file's basename, and an unmatched window gets a generic icon. The executable name is the basename electron-builder gives the generated `.desktop` file, so the match holds by construction. X11/XWayland is unchanged: `XToolkit` derives `WM_CLASS` itself, which the auto-derived `StartupWMClass` already matches. A new docs section covers both matching paths and the X11 caveat. See [Linux → Window ↔ launcher matching](targets/linux.md#window--launcher-matching-the-icon-of-a-running-app).
- **macOS icons no longer go generic after an update** — Finder and the Dock cache icons by bundle record, and replacing the bundle in place is exactly when that cache goes stale, so a ZIP or DMG self-update could leave the app showing a generic icon until the caches were rebuilt by hand. Both update scripts now bump the bundle's mtime and refresh its Launch Services record with `lsregister -f` after the swap and before relaunch. Both steps are best-effort — the update has already succeeded by then, so a failed refresh never aborts the script.
- **deb/rpm installs refresh the hicolor icon cache** — the generated after-install script ran `update-mime-database` and `update-desktop-database` but never `gtk-update-icon-cache`. A dpkg file trigger papers over this on Debian and Ubuntu; distributions and image-build environments without that trigger were left with a stale `icon-theme.cache` and a generic launcher icon until something else rebuilt it. The refresh is guarded exactly like the neighboring database updates, so hosts without the tool or without a cache are unaffected.

### Improvements

- **A supplied `.icns` is validated instead of shipped blind** — hand-converted icon files routinely lack the small non-retina representations, which renders blurry or empty in Finder list views, and the gap was only ever discovered by end users. A supplied `.icns` still passes through to jpackage unchanged, but is now parsed at build time and missing representations are reported. The validator counts `iconutil`'s ARGB `ic04`/`ic05` and the legacy RGB types as satisfying their slots, so files produced by Apple tooling do not warn, and a malformed container (bad magic, or a declared length that disagrees with the file) is reported rather than trusted.

## v0.5.0

**Released: 2026-08-14**

### New Features

- **`macOS.bundleName`** — names the `.app` bundle directory across every macOS artifact. Defaults to `appName`, then `macOS.packageName` / `packageName`. See [macOS → Bundle Name](targets/macos.md#bundle-name).
- **`aotCache { }`** — the AOT cache settings block behind `enableAotCache`, adding a `compatibility` profile and `extraTrainingJvmArgs`. See [Configuration → AOT Cache](configuration.md#aot-cache-jdk-25).

### Bug Fixes

- **Every macOS artifact ships the same `.app` bundle name** — electron-builder stages the bundle inside a DMG under its sanitized product name but archives the prepackaged directory verbatim into the ZIP, so an app with `appName = "My App"` and `packageName = "MyApp"` shipped `My App.app` in the DMG and `MyApp.app` in the ZIP. The ZIP-based updater then removed the installed `My App.app`, extracted `MyApp.app` beside it and failed to relaunch, leaving no application at the installed path. The name is now resolved once and fed to jpackage's output, the GraalVM bundle and electron-builder's `productName`. Only the directory is renamed: the launcher stays at `Contents/MacOS/<packageName>` and `CFBundleName` still uses `appName`.
- **macOS ZIP updates never leave the machine without an application** — the update script removed the installed bundle before extracting, so a truncated download or a failed `ditto` destroyed the install. It now extracts into a staging directory beside the installed app, locates the `.app` inside the archive instead of guessing its name, keeps the installed path when both bundles share a `CFBundleIdentifier` (so Dock tiles, login items and aliases keep resolving), and swaps with rollback. It also refuses to replace a bundle at the adopted name that belongs to a different application.
- **ProGuard resolves the JDK's classes on JMOD-less JDKs** — every `-libraryjars` entry came from `$JAVA_HOME/jmods`, which JDKs built with run-time image linking (JEP 493, JDK 25+) drop entirely; Temurin 25 is one of them. With no library jars ProGuard could not resolve `java.lang.Object` and aborted after several hundred thousand warnings. It now falls back to extracting the run-time image with `jimage`, and a JDK offering neither fails with a one-line diagnostic.
- **Obfuscated builds no longer crash at runtime** — the per-module JNI keep rules left every native module that was not listed unprotected (`UnsatisfiedLinkError` on first call) and did not preserve the Compose and Kotlin(x) names (`ClassNotFoundException: androidx.compose.runtime.Composer` on first recomposition). Generic rules now cover any class declaring native methods, and framework name-preservation rules are injected whenever `proguard { obfuscate = true }`.
- **RPM installs find their launcher configuration** — fpm emits no `%dir` entries for the app's own tree, and the jpackage launcher discovers its directories by scanning `rpm -ql` for paths ending in `/app` and `/runtime`, so the launcher died with `Error opening "<app>.cfg"` on Fedora and RHEL. The generated RPM config now passes `--rpm-auto-add-directories`.
- **Linux app images with many dependencies start reliably** — the jpackage launcher serializes the expanded classpath to its child over a pipe with a single unlooped `read()`, and a large payload short-reads and SIGSEGVs in `setenv()` (JDK-8380085). The classpath is now collapsed into a pathing jar, shrinking the payload to a few KB.
- **Non-ASCII application names on Windows** — the generated `.rc` now declares UTF-8 so `rc.exe` stops turning Hebrew, Arabic and CJK names into mojibake in the version resource, and `FileDescription` / `ProductName` carry the app name rather than the description, which is what Task Manager shows as the process name.
- **Deep links register on Windows and GraalVM macOS** — `protocol(...)` only reached electron-builder, whose `protocols` field is honoured on macOS and Linux but ignored by the NSIS target. URL schemes are now written to the registry by an NSIS include and to `CFBundleURLTypes` in the GraalVM `Info.plist`. Values interpolated into the NSIS script are escaped, so a name containing `$` or `"` registers correctly.
- **`cleanupNativeLibs` works in Kotlin Multiplatform projects** — KMP runtime classpaths resolve project dependencies to their classes/resources directories rather than jars, which made artifact selection ambiguous and failed the build. The jar variant is now requested explicitly.
- **Applying `org.jetbrains.compose` alongside Potassium** — Potassium ships its own fork of the Compose Desktop packaging and registers the same task names, so configuring both failed with `Cannot add task '...' as a task with that name already exists`. The conflict is now reported up front, naming the block to remove; the Compose plugin itself can stay applied.
- **Update manifests cannot direct a download outside its staging directory** — the artifact name comes from the manifest's `url` field, which is remote input, and a value such as `../victim` resolved outside the directory the updater downloads into. Names that are not a single path component are now rejected.

### Improvements

- **Notarization resumes instead of re-uploading** — a `notarize<Format>` task now checks the submission recorded by an earlier run before uploading anything. `xcrun notarytool submit --wait` polls Apple for minutes and is the step most likely to be lost to a dropped connection or a killed process, and re-running it abandoned a submission that was often about to be accepted. An already-accepted submission is stapled without re-uploading, one still in progress is waited for, and one Apple rejected fails the build with its log rather than silently paying for a second round trip on identical bytes. The record is keyed by the artifact's SHA-512, so a rebuilt artifact is always submitted fresh, and it is deleted once notarization completes.
- **Notarization credentials stay out of build logs** — a failed notarization printed a ready-to-run `xcrun notarytool log` command with the authentication arguments filled in, and a failed log fetch echoed the whole command line, putting the Apple ID, team ID, keychain profile, or API key and issuer identifiers into logs that CI retains. The manual command is now printed with a credentials placeholder, and the log fetch redacts those values. (The app-specific password was never on the command line; it is fed through stdin.)
- **The macOS app image no longer rewrites every jar** — jars were re-zipped unconditionally and their entries restamped with the build time, so an untouched dependency came out byte-different on every build and differential updates had to refetch it whole. Only jars carrying a native library are rewritten now, and those keep their entry timestamps.
- **Update downloads are staged in a private directory** — previously a predictable path in the shared system temp directory, which is a pre-created-file and symlink hazard on multi-user machines. Each download now gets a fresh owner-only directory.
- **`UpdaterConfig` is validated and frozen when the updater is constructed** — a missing `provider` failed at the first network call instead of at construction, and mutating the config afterwards silently changed a live updater's behaviour.

### Behavior Changes

- **The `.app` bundle directory may be renamed.** It now follows `macOS.bundleName` > `appName` > `packageName`, where the raw app image previously used `macOS.packageName`. If you set `macOS.packageName` and it differs from `appName`, the build warns and names the `macOS.bundleName` value that restores the previous name. Existing installs are updated in place as long as the `CFBundleIdentifier` is unchanged.
- **AOT caches are CPU-portable by default.** The JDK 25+ cache also stores machine code generated for the training machine's CPU features, and no JDK before 27 validates those features when loading it — so a cache built in CI crashed with an illegal instruction on narrower CPUs. The cache now holds class metadata only, trading roughly 6% of the startup win for a cache that runs anywhere. Restore the previous behaviour with `aotCache { compatibility = AotCacheCompatibility.NATIVE }`.
- **A `compose.desktop.application { }` block alongside `potassium { }` now fails the build.** Configuring it initializes Compose Desktop's own packaging, which registers the same task names Potassium does, and the build failed with `Cannot add task '...' as a task with that name already exists`. That is now reported up front instead. This affects the Compose Hot Reload workaround the docs previously suggested: pass `-PmainClass=...` to `hotRun` rather than declaring a minimal Compose block. The Compose plugin itself stays applied — Potassium extends it.
- **jpackage's `--description` now carries the application name.** On Windows that string becomes the `.exe` version resource's `FileDescription`, which Task Manager shows as the process name; it previously showed the `description` text. This matches what electron-builder and GraalVM native-image already produced.

## v0.4.1

**Released: 2026-08-04**

### Bug Fixes

- **Update scripts now quote every interpolated path** — installer, launcher, and cleanup paths were interpolated into the generated scripts unquoted, so an apostrophe in a path (`C:\Users\O'Brien\...`, an ordinary Windows profile) aborted the whole update after the app had already exited, leaving nothing installed and nothing relaunched. Because the downloaded artifact's file name comes from the update manifest, a hostile manifest could also inject shell or PowerShell statements. Paths are now emitted as properly escaped single-quoted literals on all platforms (`$(…)` in a path is no longer executed by the Linux/macOS scripts either).
- **Windows update could prompt to uninstall** — after a silent NSIS update, the relaunch step picked the first `.exe` in the install directory, which could be the NSIS uninstaller (showing "Are you sure you want to uninstall?" — and removing the app on OK). The relaunch now uses the exact path of the previously running launcher, taken from the running process rather than by picking an executable out of the install directory, and the NSIS installer is invoked in update mode (`/S --updated`). The relaunched app receives no installer arguments. (A directory scan remains as a fallback for launches that report no command path, and it now skips the uninstaller.)
- **Failed installs no longer report a phantom update** — the post-update marker is written before the installer runs; if the install fails or is cancelled after the app exits, the next launch used to report `wasJustUpdated() == true` anyway. An update is now reported only once the running version differs from the one recorded when the marker was written. The marker is preserved in the meantime, so reopening the old app while an install is still in progress no longer discards the event for the update that then lands.
- **AppX/MSIX detection no longer misfires on an ordinary install** — any install path containing a `\WindowsApps\` segment anywhere (for example `D:\WindowsApps\MyApp\`) was reported as a packaged app, which is not self-updatable, silently disabling updates for it. Detection is now anchored to the Program Files package root Windows actually stages packages in, honoring `ProgramFiles` / `ProgramFiles(x86)` / `ProgramW6432`.
- **Whitespace in the app version no longer breaks update-event tracking** — the post-update marker is trimmed when read, so a `currentVersion` carrying stray whitespace never matched it: the stale-marker guard was defeated, and a value ending in a newline split the record across lines and lost the event entirely. Values are now trimmed when written, and a malformed line no longer fails the whole read.
- **macOS DMG updates install silently and relaunch** — a DMG update was handed to Finder with `open`, which only mounts the image and leaves the install to the user dragging the bundle, so `installAndRestart()` never relaunched and the update could be abandoned half-done. The DMG is now mounted, the `.app` copied over the installed bundle, and the image detached, matching how ZIP updates already worked. This also makes DMG-only self-update viable for apps that set `executableType = InstallType.DMG`.
- **`wasJustUpdated()` and `consumeUpdateEvent()` never throw** — both parse the marker file, and a torn write from a crash mid-update (e.g. a truncated `1.`) made `Version.fromString` throw out of a call that apps make during startup, crashing every launch until the file was removed by hand. An unreadable or malformed marker is now reported as "not updated".

### Improvements

- **Update script renamed and moved into a per-app directory** — the script the updater writes to apply an update is now `<temp>/<appId>/updater.sh` (`updater.ps1` on Windows), replacing the inherited `nucleus-update` name at the root of the shared system temp directory. Two apps updating at the same moment no longer overwrite each other's script, which previously let one app's update run the other's installer or silently no-op. The script is created and removed within a single update, so nothing needs migrating.
- **electron-builder 26.15.7** — picks up the upstream NSIS fix that pins the payload archive to an install-time-decodable 7z filter (modern 7za auto-applied `BCJ2`/`ARM64` branch filters the NSIS extractor silently skips, which could drop executables from the installed app), plus snap template extraction and `electronLanguages` locale fixes.

### Behavior Changes

- **`executableType` is validated against the running platform** — setting it to a format that cannot exist on the current OS (for example `InstallType.MSI` in a cross-platform app's shared configuration) now throws `IllegalArgumentException` when the updater is constructed, instead of turning every update check on the other platforms into a `NoMatchingFileException`. Platform-independent formats (ZIP, TAR, 7z) and an unset value are accepted everywhere.

- **MSI installs are identified positively and no longer updated with the NSIS installer** — every Windows format installs an identical payload, so an MSI install was indistinguishable from an NSIS one and would "update" by installing the NSIS build alongside itself: two entries in Apps & Features, and the running app still on the old version. The packager now builds MSI in its own electron-builder invocation so its app image can carry `resources/package-type = msi`, which the updater reads to recognize the install and hold back — MSI reports `isUpdateSupported() == false` and is treated as a managed-deployment format (Intune/GPO/SCCM), since electron-builder publishes no `.msi` entries in `latest.yml` and per-machine MSI upgrades require elevation. Opt in explicitly with `executableType = InstallType.MSI` plus a manifest listing the `.msi`.

    **Two build-side consequences:** the `.msi` is written to its own `msi/` output directory instead of alongside the other Windows artifacts, so publishing workflows that glob the Windows output directory need to pick up both; and requesting MSI adds a second electron-builder invocation. Installs made by earlier versions carry no marker and behave as before.

- **Evidence-based Windows install-type detection** — the updater now recognizes portable builds (`PORTABLE_EXECUTABLE_FILE` env) and AppX/MSIX (`WindowsApps` install path), which are not self-updatable, instead of treating every Windows install as NSIS. Everything else still resolves to NSIS; nothing is inferred from what an install lacks, since MSI was the only format that needed such an inference and now carries a marker.

## v0.4.0

**Released: 2026-08-02**

### New Features

- **Differential (delta) updates** — `potassium-updater` now downloads updates differentially using electron-builder blockmaps and HTTP range requests, fetching only the chunks that changed. Supported for AppImage (embedded blockmap, diffs against the running AppImage), macOS ZIP, and Windows NSIS (sidecar blockmaps, diffing against the previously downloaded artifact kept in a per-app cache). Any failure falls back automatically to a full download, and every download — differential or full — is still verified against the manifest's whole-file SHA-512. Opt out with `disableDifferentialDownload = true`.
- **Universal macOS ZIP blockmap** — `build-macos-universal` now generates an electron-builder-compatible `.zip.blockmap` for the ditto-built universal ZIP (via `app-builder`), so universal macOS updates can also be downloaded differentially.
- **Differential first updates on Windows** — the packager publishes electron-builder's updater-cache directory name into the app's resources (`updater-cache-dir`), and the updater diffs against the installer copy the NSIS install seeds at `%LOCALAPPDATA%\<name>-updater\installer.exe` when its own cache is empty — so even the very first update on a machine downloads only the changed blocks.

### Bug Fixes

- **Stale DMG blockmap after notarization** — stapling rewrites the DMG, invalidating the `.dmg.blockmap` electron-builder generated before notarization; the stale sidecar is now deleted instead of being published.

## v0.3.1

**Released: 2026-06-28**

### New Features

- **Release-channel auto-detection** — the updater derives the channel from `currentVersion` when none is configured (`alpha`/`beta` pre-release identifiers select those channels, everything else uses `latest`).

### Improvements

- **Notarization diagnostics** — `notarytool` output (and the Apple notarization log, when retrievable) is surfaced directly in the build failure instead of a bare exit code.

## v0.3.0

**Released: 2026-06-26**

### New Features

- **Multi-architecture releases** — CI builds x64 and arm64 for all targets, Linux ships per-arch update manifests (`latest-linux.yml` / `latest-linux-arm64.yml`), and the new `publish-s3-release` action merges per-arch manifests for multi-arch S3 publishing.

### Bug Fixes

- **Linux arch suffix in manifest names** — manifest filename resolution is centralized in `PlatformInfo`, fixing the arm64 suffix.

### Improvements

- Update marker file renamed to `potassium-update-event`.
- New Potassium branding for the documentation site.

## v0.2.1

**Released: 2026-06-25**

First release of the combined repository.

- **`potassium-updater` merged in** as the `:updater` subproject (previously a separate repository), sharing one version with the packager plugin.
- **Single version model** — the release version derives from the git tag, and update manifests are owned by electron-builder.
- **Channel is the single pre-release control** — `allowPrerelease` removed.
- **Per-install app id** — `UpdateMarker` derives a stable per-install default id instead of using a shared constant.

---

Potassium began as a fork of [kdroidFilter's Nucleus](https://github.com/kdroidFilter/Nucleus). Changes from before the fork (the Nucleus v1.x line) are recorded in the upstream repository's changelog and releases.
