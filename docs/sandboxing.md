# Sandboxing

Potassium automatically manages a **store build pipeline** for store formats. When your target formats include PKG, AppX, or Flatpak, the plugin splits the build into two parallel pipelines: one for direct-distribution formats (DMG, NSIS, DEB...) and one for store formats that require special handling (sandboxing on macOS/Linux).

## Store Formats

| Format | OS | Sandbox Type |
|--------|----|--------------|
| PKG | macOS | [App Sandbox](https://developer.apple.com/documentation/security/app-sandbox) |
| AppX | Windows | [MSIX packaging](https://learn.microsoft.com/en-us/windows/msix/overview) (full trust — not sandboxed) |
| Flatpak | Linux | [Flatpak sandbox](https://docs.flatpak.org/en/latest/sandbox-permissions.html) |

The plugin automatically classifies the store formats — `Pkg` (macOS), `AppX` (Windows), and `Flatpak` (Linux) — as requiring the sandboxed pipeline:

```kotlin
// Each platform mixes direct (non-sandboxed) and store (sandboxed) formats freely.
macOS { targetFormats(MacOSTargetFormat.Dmg, MacOSTargetFormat.Pkg) }      // Pkg → sandboxed
windows { targetFormats(WindowsTargetFormat.Nsis, WindowsTargetFormat.AppX) } // AppX → sandboxed
linux { targetFormats(LinuxTargetFormat.Deb, LinuxTargetFormat.Flatpak) }   // Flatpak → sandboxed
```

Both pipelines run in the same `./gradlew packageDistributionForCurrentOS` invocation. No extra configuration is needed.

## Native Libraries (All Builds)

Packaged apps ship their native libraries pre-extracted and load them from the app image instead of unpacking them from JARs at runtime. Natives unpacked at runtime are not covered by the app's signature, sandboxed apps cannot load them at all, and Skiko loads only from `skiko.library.path` once it is set. Store builds always do this; direct builds do it unless you [opt out](#opting-out-direct-builds).

### 1. Extract Native Libraries from JARs

The plugin scans every dependency JAR, whatever it is called, for `.dylib`, `.jnilib`, `.so`, and `.dll` files and extracts those built for the target OS and architecture (detected from the entry's path or its binary header). On Windows, Skiko's `icudtl.dat` is extracted from Skiko's JAR along with its DLL.

Natives are extracted flat, into one directory. If two JARs contain a native of the same file name with different content, the build fails, since only one copy could ship; identical copies are fine. If Skiko is on the runtime classpath but no Skiko native for the target is found, the build fails rather than producing an app that cannot start.

**Task:** `extractNativeLibs`

### 2. Strip Native Libraries from JARs

After extraction, the plugin rewrites JARs without the native library entries (and Skiko's JAR without `icudtl.dat`) to avoid duplication in the final package.

**Task:** `stripNativeLibsFromJars`

### 3. Prepare App Resources

A `Sync` task merges the user's `appResources` with the extracted native libraries into the resources directory of the app-image. If `appResources` already holds a native with identical content, that copy is shipped in place of the extracted one; a different file of the same name fails the build, since only one of them could be shipped (remove it from `appResources`, or [opt out](#opting-out-direct-builds)). (`run` keeps loading natives from the JARs and uses `prepareAppResources`.)

**Task:** `prepareDistributableAppResources`

### 4. Move Them Next to the Runtime

Once jpackage has built the app image, the extracted natives are moved out of the resources directory:

| Platform | Location | Path in the launcher config |
|----------|----------|-----------------------------|
| Linux | `lib/runtime/lib/` | `$APPDIR/../runtime/lib` |
| Windows | `runtime\bin\` | `$APPDIR/../runtime/bin` |
| macOS | `Contents/Frameworks/` (Apple convention) | `$APPDIR/../Frameworks` |

On Linux and Windows this is the bundled runtime's own library directory, which `System.loadLibrary` searches before `java.library.path`.

Only the extracted natives are moved, and a native the app also ships in its own `appResources` is copied instead, so the app's own files stay in its resources directory. Mac App Store builds are the exception: there every `.dylib` in the resources directory, and any `icudtl.dat`, is moved to `Contents/Frameworks/`.

A native named like a file the runtime already has is not extracted. If the two are identical, the runtime's copy serves both. If they differ (for example `msvcp140.dll` and `vcruntime140.dll`, which JavaCPP's Windows JAR bundles and the JDK ships too), the native is left in its JAR, not stripped, so the library keeps unpacking and loading its own copy at runtime as it did before; the build logs which natives were left.

### 5. Inject Native Library JVM Arguments

The app-image is configured with JVM arguments that point Skiko, JNA and `java.library.path` at that location. On Linux, `java.library.path` keeps the JVM's default directories after it, so libraries that search `java.library.path` themselves find the natives and system libraries are still found:

```
-Djava.library.path=$APPDIR/../runtime/lib:${LD_LIBRARY_PATH}:/usr/java/packages/lib:/usr/lib64:/lib64:/lib:/usr/lib
-Djna.boot.library.path=$APPDIR/../runtime/lib
-Djna.library.path=$APPDIR/../runtime/lib
-Djna.nounpack=true
-Djna.nosys=true
-Dskiko.library.path=$APPDIR/../runtime/lib
```

`${LD_LIBRARY_PATH}` is part of the JVM's default too. The jpackage launcher of JDK 25 fills it in when the app starts; when the variable is unset, or with an older launcher that does not expand variables (JDK 17), the entry stays as written and names no directory, so it is skipped.

On Windows the JVM's default `java.library.path` includes `PATH`, which the launcher configuration cannot express, so in direct builds `java.library.path` is left at its default and only the other properties point at `$APPDIR/../runtime/bin`. A library that searches `java.library.path` itself, rather than through `System.loadLibrary`, then needs the app to set `java.library.path` in `jvmArgs` (Potassium puts `runtime\bin` in front of it), or the [opt-out](#opting-out-direct-builds).

Store builds (AppX, Flatpak) on Windows and Linux also keep `$APPDIR/resources`, which their `java.library.path` used to be, so natives shipped as app resources are still found: on Windows `java.library.path` is `$APPDIR/../runtime/bin;$APPDIR/resources`, and on Linux `$APPDIR/resources` comes before the JVM's default directories.

On macOS, `Contents/Frameworks/` is not searched by `System.loadLibrary`, so `java.library.path` points there, followed by the JVM's default directories except `~/Library/Java/Extensions`:

```
-Djava.library.path=$APPDIR/../Frameworks:/Library/Java/Extensions:/Network/Library/Java/Extensions:/System/Library/Java/Extensions:/usr/lib/java:.
-Djna.boot.library.path=$APPDIR/../Frameworks
-Djna.library.path=$APPDIR/../Frameworks
-Djna.nounpack=true
-Djna.nosys=true
-Dskiko.library.path=$APPDIR/../Frameworks
```

If your `jvmArgs` set `java.library.path`, `jna.boot.library.path` or `jna.library.path` themselves, your entries are kept after the extracted directory; if they set `jna.nounpack` or `jna.nosys`, your value is used.

Libraries whose files are not recognised as native libraries (for example versioned `.so.N` files) stay in their JARs and load as before.

### 6. Sign Native Libraries (macOS)

On macOS, all `.dylib` files in the app's `Contents/Frameworks/` directory are individually code-signed so they pass Gatekeeper checks.

### Opting Out (Direct Builds)

Natives stripped from their JARs can only be loaded by libraries that look in the places above: `System.loadLibrary`, JNA, Skiko, or a library that searches `java.library.path` (on Windows, only in store builds or when the app sets `java.library.path`). A library that only loads its natives from its own JAR fails at runtime. For such apps, turn extraction off for direct builds:

```kotlin
potassium {
    extractNativeLibs = false
}
```

Natives then stay in their JARs and each library unpacks them at runtime, as under `run` (Skiko into `~/.skiko`). Store builds (PKG, AppX, Flatpak) still extract, since sandboxed apps cannot load natives unpacked at runtime.

## What the Sandboxed Pipeline Adds

When at least one store format is configured, Potassium builds a second app-image for the store formats. It shares the native library handling above and adds the store-specific parts: sandbox entitlements on macOS (see below), `<format>-sandboxed/` output directories, and its own AOT cache.

## macOS App Sandbox

### Entitlements

The plugin ships default entitlements for both sandboxed and non-sandboxed builds:

**Non-sandboxed** (DMG, ZIP — direct distribution):

```xml
<dict>
    <key>com.apple.security.cs.allow-jit</key>                        <true/>
    <key>com.apple.security.cs.allow-unsigned-executable-memory</key>  <true/>
    <key>com.apple.security.cs.disable-library-validation</key>        <true/>
</dict>
```

**Sandboxed app** (PKG — App Store):

```xml
<dict>
    <key>com.apple.security.app-sandbox</key>                         <true/>
    <key>com.apple.security.cs.allow-jit</key>                        <true/>
    <key>com.apple.security.cs.allow-unsigned-executable-memory</key>  <true/>
    <key>com.apple.security.cs.disable-library-validation</key>        <true/>
    <key>com.apple.security.network.client</key>                      <true/>
    <key>com.apple.security.files.user-selected.read-write</key>      <true/>
</dict>
```

**Sandboxed runtime** (JVM runtime binaries):

```xml
<dict>
    <key>com.apple.security.app-sandbox</key>                         <true/>
    <key>com.apple.security.cs.allow-jit</key>                        <true/>
    <key>com.apple.security.cs.allow-unsigned-executable-memory</key>  <true/>
    <key>com.apple.security.cs.disable-library-validation</key>        <true/>
</dict>
```

The runtime entitlements are more restrictive (no network, no file access) since only the app code should declare capabilities.

### Custom Entitlements

Override the defaults for additional capabilities (camera, microphone, etc.):

```kotlin
macOS {
    entitlementsFile.set(project.file("packaging/entitlements.plist"))
    runtimeEntitlementsFile.set(project.file("packaging/runtime-entitlements.plist"))
}
```

### Provisioning Profiles (Mac App Store)

Mac App Store builds require provisioning profiles:

```kotlin
macOS {
    provisioningProfile.set(project.file("packaging/MyApp.provisionprofile"))
    runtimeProvisioningProfile.set(project.file("packaging/MyApp_Runtime.provisionprofile"))
}
```

!!! note
    The `appStore` property is deprecated. PKG is always treated as an App Store format —
    sandbox entitlements and "3rd Party Mac Developer" certificates are applied automatically.

### AOT Cache and Sandboxing

When generating an AOT cache for a sandboxed build, the plugin temporarily strips the code signature from `jspawnhelper` during the training phase. macOS kills sandboxed forked processes, so the signature must be removed for AOT training and re-applied afterward with the runtime entitlements.

This is handled automatically — no configuration needed.

## Windows AppX

AppX packages use MSIX packaging for the Microsoft Store. Desktop Bridge apps run with full trust (`runFullTrust`) and are **not sandboxed** — they have the same system access as regular desktop apps. Capabilities are declared via the AppX manifest settings:

```kotlin
windows {
    appx {
        publisher = "CN=D541E802-6D30-446A-864E-2E8ABD2DAA5E"
        identityName = "MyCompany.MyApp"
        publisherDisplayName = "My Company"
        applicationId = "MyApp"
    }
}
```

See [Windows Targets](targets/windows.md#appx-windows-store-msix) for all AppX settings.

## Flatpak Sandbox

Flatpak apps are sandboxed by default. Use `finishArgs` to grant permissions:

```kotlin
linux {
    flatpak {
        finishArgs = listOf(
            "--share=ipc",
            "--socket=x11",
            "--socket=wayland",
            "--socket=pulseaudio",
            "--device=dri",
            "--filesystem=home",         // access home directory
            "--share=network",           // network access
        )
    }
}
```

See [Linux Targets](targets/linux.md#flatpak) for all Flatpak settings.

## CI Integration

The sandboxed pipeline runs transparently in CI. A single `./gradlew packageReleaseDistributionForCurrentOS` builds both sandboxed and non-sandboxed formats:

```yaml
- name: Setup Potassium
  uses: sproctor/potassium/.github/actions/setup-potassium@main
  with:
    java-version: '25'
    packaging-tools: 'true'
    flatpak: 'true'     # Flatpak sandbox support
    snap: 'true'
    setup-gradle: 'true'
    setup-node: 'true'

- name: Build packages
  run: ./gradlew packageReleaseDistributionForCurrentOS --stacktrace --no-daemon
```

The `setup-potassium` action installs all dependencies needed for sandboxed builds:

- **Linux:** Flatpak SDK/runtime, Snapcraft
- **macOS:** JBR 25 (for entitlements signing via `codesign`)
- **Windows:** No extra setup needed (AppX uses the built-in Windows SDK)

Sandboxed outputs go to `<format>-sandboxed/` subdirectories and are uploaded alongside non-sandboxed artifacts. The post-build jobs (universal macOS binary, MSIX bundle, publish) handle both transparently.

## Gradle Tasks

| Task | Description |
|------|-------------|
| `extractNativeLibs` | Extract `.dylib`/`.so`/`.dll` from dependency JARs (all builds) |
| `stripNativeLibsFromJars` | Rewrite JARs without native libraries (all builds) |
| `prepareDistributableAppResources` | Merge app resources + extracted native libs (all builds) |
| `createSandboxedDistributable` | Build the store app-image |
| `generateSandboxedAotCache` | AOT cache for the store distributable |
| `package<Pkg\|AppX\|Flatpak>` | Final packaging using the store distributable |

The last three are only registered when at least one store format is configured.
