
import org.gradle.api.tasks.testing.logging.TestLogEvent
import org.gradle.nativeplatform.platform.internal.DefaultNativePlatform
import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.compose.reload.gradle.AbstractComposeHotRun
import org.jetbrains.compose.reload.gradle.ComposeHotRun
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.Constructor
import java.io.FileReader
import java.security.MessageDigest
import java.util.Properties

val versionProperties = Properties()
versionProperties.load(
    FileReader(
        project.projectDir
            .toPath()
            .resolve("src/desktopMain/resources/nemessixpaste-version.properties")
            .toFile(),
    ),
)
group = "com.destroyedteam.nemessixpaste"
version = versionProperties.getProperty("version")

plugins {
    alias(libs.plugins.atomicfu)
    alias(libs.plugins.compose.compiler)
    // compose plugin 1.10.0 is not compatible with it, temporarily commented out
    // alias(libs.plugins.compose.hot.reload)
    alias(libs.plugins.conveyor)
    alias(libs.plugins.download)
    alias(libs.plugins.jetbrainsCompose)
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.ktlint)
}

buildscript {
    repositories {
        mavenCentral()
    }
    dependencies {
        classpath(libs.yaml)
    }
}

composeCompiler {
    stabilityConfigurationFiles.add(rootProject.layout.projectDirectory.file("compose-stability.conf"))
}

ktlint {
    verbose = true
    android = false
    ignoreFailures = false
    filter {
        exclude { element ->
            val path = element.path
            path.contains("\\generated\\") ||
                path.contains("/generated/") ||
                path.contains("\\commonMain\\kotlin\\androidx\\") ||
                path.contains("/commonMain/kotlin/androidx/") ||
                path.endsWith("Database.kt") ||
                path.endsWith("DatabaseImpl.kt")
        }
    }
}

kotlin {
    jvm("desktop") {}

    sourceSets {
        commonMain.dependencies {
            implementation(project(":shared"))
            implementation(libs.awesome.brans)
            implementation(libs.coil.compose)
            implementation(libs.coil.svg)
            implementation(libs.compose.components.resources)
            implementation(libs.compose.components.uiToolingPreview)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.runtime)
            implementation(libs.compose.ui)
            implementation(libs.cryptography.core)
            implementation(libs.filekit)
            implementation(libs.icons.material.symbols.rounded)
            implementation(libs.icons.material.symbols.rounded.filled)
            implementation(libs.koin.compose)
            implementation(libs.koin.core)
            implementation(libs.koin.viewmodel)
            implementation(libs.kotlin.logging)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.coroutines.swing)
            implementation(libs.kotlinx.datetime)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.ksoup)
            implementation(libs.ktor.client.content.negotiation)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.cio)
            implementation(libs.ktor.client.logging)
            implementation(libs.ktor.client.websockets)
            implementation(libs.ktor.network)
            implementation(libs.ktor.serialization.kotlinx.json)
            implementation(libs.ktor.server.compression)
            implementation(libs.ktor.server.content.negotiation)
            implementation(libs.ktor.server.core)
            implementation(libs.ktor.server.status.pages)
            implementation(libs.ktor.server.websockets)
            implementation(libs.lifecycle.common)
            implementation(libs.lifecycle.runtime)
            implementation(libs.lifecycle.runtime.compose)
            implementation(libs.lifecycle.viewmodel)
            implementation(libs.lifecycle.viewmodel.compose)
            implementation(libs.material.desktop)
            implementation(libs.navigation.compose)
            implementation(libs.okio)
            implementation(libs.richeditor)
            implementation(libs.semver)
        }

        val desktopMain = getByName("desktopMain")

        desktopMain.dependencies {
            implementation(compose.desktop.currentOs)
            implementation(libs.caffeine)
            implementation(libs.compose.shimmer)
            implementation(libs.conveyor.control)
            implementation(libs.cryptography.provider.jdk)
            implementation(libs.hikaricp)
            implementation(libs.imageio.core)
            implementation(libs.imageio.jpeg)
            implementation(libs.jmdns)
            implementation(libs.jna)
            implementation(libs.jna.platform)
            implementation(libs.jnativehook)
            implementation(libs.ktor.server.cio)
            implementation(libs.ktor.server.netty)
            implementation(libs.logback.classic)
            implementation(libs.mcp.server)
            implementation(libs.metadata.extractor)
            implementation(libs.native.tray)
            implementation(libs.ph.css)
            implementation(libs.sqlite.driver)
            implementation(libs.tesseract.platform)
            implementation(libs.webp.imageio)
            implementation(libs.zxing.core)
        }

        commonTest.dependencies {
            implementation(libs.koin.test)
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.io.mockk)
            implementation(libs.ktor.client.mock)
            implementation(libs.ktor.server.test.host)
            implementation(libs.turbine)
        }

        configurations.configureEach {
            exclude(group = "io.opentelemetry")
            exclude(group = "io.opentelemetry.semconv")
            exclude(group = "net.java.dev.jna", module = "jna-jpms")
            exclude(group = "net.java.dev.jna", module = "jna-platform-jpms")
            exclude(group = "org.seleniumhq.selenium", module = "selenium-firefox-driver")
            exclude(group = "org.seleniumhq.selenium", module = "selenium-edge-driver")
            exclude(group = "org.seleniumhq.selenium", module = "selenium-ie-driver")
            exclude(group = "org.seleniumhq.selenium", module = "selenium-manager")
        }
    }
}

dependencies {
    // Use the configurations created by the Conveyor plugin to tell Gradle/Conveyor where to find the artifacts for each platform.
    macAmd64(libs.compose.desktop.macos.x64)
    macAarch64(libs.compose.desktop.macos.arm64)
    windowsAmd64(libs.compose.desktop.windows.x64)
    linuxAmd64(libs.compose.desktop.linux.x64)
    linuxAarch64(libs.compose.desktop.linux.arm64)
}

// Force Conveyor platform configurations to align transitive dependency versions with the main build.
// Without this, platform configs (macAmd64, windowsAmd64, etc.) resolve independently and may
// include older transitive versions (e.g., kotlinx-serialization-core 1.7.3 instead of 1.10.0),
// causing AbstractMethodError / NoSuchMethodError at runtime in MSIX packages.
afterEvaluate {
    val conveyorPlatformConfigs =
        listOf(
            "macAmd64",
            "macAarch64",
            "windowsAmd64",
            "windowsAarch64",
            "linuxAmd64",
            "linuxAmd64Muslc",
            "linuxAarch64",
            "linuxAarch64Muslc",
        )
    val serializationVersion =
        libs.versions.kotlinx.serialization
            .get()
    val kotlinVersion =
        libs.versions.kotlin
            .asProvider()
            .get()
    configurations.matching { it.name in conveyorPlatformConfigs }.configureEach {
        resolutionStrategy {
            force("org.jetbrains.kotlinx:kotlinx-serialization-core:$serializationVersion")
            force("org.jetbrains.kotlinx:kotlinx-serialization-core-jvm:$serializationVersion")
            force(
                libs.kotlinx.coroutines.core
                    .get()
                    .toString(),
            )
            force("org.jetbrains.kotlin:kotlin-stdlib:$kotlinVersion")
        }
        // Exclude AndroidX artifacts that duplicate JetBrains Compose Multiplatform ones.
        // The platform configs pull in androidx.* originals, while the main build uses
        // org.jetbrains.* re-published versions, causing duplicate classes on the classpath.
        exclude(group = "androidx.compose.runtime")
        exclude(group = "androidx.lifecycle")
        exclude(group = "androidx.savedstate")
    }
}

tasks.register<Copy>("copyDevProperties") {
    val targetPath = "src/desktopMain/resources/development.properties"
    val targetFile = layout.projectDirectory.file(targetPath).asFile
    from("src/desktopMain/resources/development.properties.template")
    into("src/desktopMain/resources")
    rename { "development.properties" }
    onlyIf("Target properties file does not exist") {
        !targetFile.exists()
    }
}

tasks.register("verifyChangelogVersion") {
    group = "verification"
    description =
        "Fails the build when the bundled product changelog (whats-new/*.md) " +
        "has no entry for the current app version, so releasing without release notes is impossible."

    val appVersion = versionProperties.getProperty("version")
    val changelogDir = layout.projectDirectory.dir("src/desktopMain/resources/whats-new")
    // At least Simplified Chinese and English must be kept in sync with the version.
    val requiredChangelogs = listOf("zh.md", "en.md")
    val headerRegex = Regex("""^#\s*\[([^]]+)]\s*-\s*.+$""")

    inputs.property("appVersion", appVersion)
    requiredChangelogs.forEach { inputs.file(changelogDir.file(it)) }

    doLast {
        val problems = mutableListOf<String>()
        requiredChangelogs.forEach { name ->
            val file = changelogDir.file(name).asFile
            if (!file.exists()) {
                problems.add("missing changelog file: ${file.path}")
                return@forEach
            }
            val latest =
                file
                    .readLines()
                    .firstNotNullOfOrNull { line ->
                        headerRegex
                            .find(line.trim())
                            ?.groupValues
                            ?.get(1)
                            ?.trim()
                    }
            when {
                latest == null ->
                    problems.add("$name has no version header in the form '# [version] - date'")
                latest != appVersion ->
                    problems.add("$name latest entry is [$latest] but app version is [$appVersion]")
            }
        }
        if (problems.isNotEmpty()) {
            throw GradleException(
                buildString {
                    appendLine("Changelog version check failed for app version [$appVersion].")
                    appendLine("Add a '# [$appVersion] - <date>' section to each file under")
                    appendLine("src/desktopMain/resources/whats-new/ before building:")
                    problems.forEach { appendLine("  - $it") }
                },
            )
        }
    }
}

tasks.named("desktopProcessResources") {
    dependsOn("copyDevProperties", "verifyChangelogVersion")
}

private fun initJvmArgs(
    jvmArgs: (Array<String>) -> Unit,
    buildFullPlatform: Boolean = false,
) {
    // Add system properties that need to be set for all platforms
    val appEnv = project.findProperty("appEnv")?.toString() ?: "DEVELOPMENT"
    val globalListener = project.findProperty("globalListener")?.toString() ?: "true"
    jvmArgs(
        arrayOf(
            "-DappEnv=$appEnv",
            "-Djava.net.preferIPv4Stack=true",
            "-Djava.net.preferIPv6Addresses=false",
            "-DglobalListener=$globalListener",
            "-Dio.netty.maxDirectMemory=268435456",
            "-Xms64m",
            "-Xmx512m",
            "-XX:+UseG1GC",
            "-XX:G1PeriodicGCInterval=60000",
            "-XX:MinHeapFreeRatio=15",
            "-XX:MaxHeapFreeRatio=30",
            "-XX:SoftRefLRUPolicyMSPerMB=100",
        ),
    )

    // Open modules required for all platforms
    jvmArgs(arrayOf("--add-opens", "java.desktop/sun.awt=ALL-UNNAMED"))
    jvmArgs(arrayOf("--add-opens", "java.desktop/java.awt.peer=ALL-UNNAMED"))

    val os: OperatingSystem = DefaultNativePlatform.getCurrentOperatingSystem()

    if (os.isMacOsX || buildFullPlatform) {
        jvmArgs(arrayOf("--add-opens", "java.desktop/sun.lwawt=ALL-UNNAMED"))
        jvmArgs(arrayOf("--add-opens", "java.desktop/sun.lwawt.macosx=ALL-UNNAMED"))
        jvmArgs(
            arrayOf(
                "-Dapple.awt.enableTemplateImages=true",
                "-Dmac.bundleID=com.destroyedteam.nemessixpaste",
            ),
        )
    }

    if (os.isLinux || buildFullPlatform) {
        jvmArgs(arrayOf("--add-opens", "java.desktop/sun.awt.X11=ALL-UNNAMED"))
        jvmArgs(arrayOf("-Dlinux.force.trayType=AppIndicator"))
    }
}

tasks.withType<ComposeHotRun>().configureEach {
    initJvmArgs(this::jvmArgs)
}

// Keep the generated Kotlin resource namespace stable while the Gradle/Maven
// product group moves to the fork-owned identity. It is an internal source API,
// not an installed application identifier.
compose.resources {
    packageOfResClass = "com.destroyedteam.nemessixpaste.app.generated.resources"
}

// Compose's local distributable path must ship the same CLI as Conveyor/CI.
// Stage generated binaries outside source resources, and build only the host target.
val hostCliTarget =
    run {
        val os = DefaultNativePlatform.getCurrentOperatingSystem()
        val arm64 = System.getProperty("os.arch").let { it.contains("arm") || it.contains("aarch64") }
        when {
            os.isMacOsX -> if (arm64) "macosArm64" else "macosX64"
            os.isWindows -> "mingwX64"
            os.isLinux -> if (arm64) "linuxArm64" else "linuxX64"
            else -> throw GradleException("No packaged CLI target for ${os.name}")
        }
    }
val stagePackagedResources =
    tasks.register<Sync>("stagePackagedResources") {
        group = "distribution"
        dependsOn(":cli:assembleDist${hostCliTarget.replaceFirstChar { it.uppercase() }}")
        from(layout.projectDirectory.dir("resources"))
        if (hostCliTarget == "mingwX64") {
            from(layout.projectDirectory.file("script/win_start.bat")) {
                into("common/bin")
                rename { "start.bat" }
            }
        } else if (hostCliTarget.startsWith("linux")) {
            from(layout.projectDirectory.file("script/linux_start.sh")) {
                into("common/bin")
                rename { "start.sh" }
            }
        }
        from(project(":cli").layout.projectDirectory.dir("dist/$hostCliTarget")) {
            include("nemessixpaste-cli", "nemessixpaste-cli.exe")
            into("common/bin")
            filePermissions { unix("rwxr-xr-x") }
        }
        into(layout.buildDirectory.dir("generated/packagedResources"))
        doLast {
            val binary =
                destinationDir.resolve(
                    "common/bin/nemessixpaste-cli${if (hostCliTarget == "mingwX64") ".exe" else ""}",
                )
            check(binary.isFile && binary.length() > 0) { "Packaged CLI missing: $binary" }
        }
    }

// jpackage copies resource files without preserving their POSIX execute bit,
// even though both the CLI dist and Compose's staging directory retain 0755.
// Restore it in the app image before archiving, installer packaging or signing.
tasks.matching { it.name in setOf("createDistributable", "createReleaseDistributable") }.configureEach {
    doLast {
        val os = DefaultNativePlatform.getCurrentOperatingSystem()
        if (os.isMacOsX || os.isLinux) {
            val buildType = if (name == "createReleaseDistributable") "main-release" else "main"
            val executables =
                if (os.isMacOsX) {
                    listOf("NemessixPaste.app/Contents/app/resources/bin/nemessixpaste-cli")
                } else {
                    listOf(
                        "NemessixPaste/lib/app/resources/bin/nemessixpaste-cli",
                        "NemessixPaste/lib/app/resources/bin/start.sh",
                    )
                }
            executables.forEach { resourcePath ->
                val binary =
                    layout.buildDirectory
                        .file("compose/binaries/$buildType/app/$resourcePath")
                        .get()
                        .asFile
                check(binary.isFile && binary.setExecutable(true, false)) {
                    "Cannot make packaged executable runnable: $binary"
                }
            }
        }
    }
}

compose.desktop {

    val buildFullPlatform: Boolean = System.getenv("BUILD_FULL_PLATFORM")?.lowercase() == "true"

    application {

        val os: OperatingSystem = DefaultNativePlatform.getCurrentOperatingSystem()

        buildTypes.release.proguard {
            configurationFiles.from("compose-desktop.pro")
        }

        mainClass = "com.destroyedteam.nemessixpaste.NemessixPaste"

        if (os.isMacOsX || buildFullPlatform) {
            if (!buildFullPlatform) {
                val compileSwiftTask =
                    tasks.register<Exec>("compileSwift") {
                        group = "build"
                        description = "Compile Swift code and output the dylib to generated directory."

                        onlyIf {
                            DefaultNativePlatform.getCurrentOperatingSystem().isMacOsX
                        }

                        val currentArch = System.getProperty("os.arch")
                        val targetArch =
                            when {
                                currentArch.contains("arm") || currentArch.contains("aarch64") -> "arm64-apple-macos11"
                                else -> "x86_64-apple-macos10.15"
                            }

                        val archDir =
                            when {
                                currentArch.contains("arm") || currentArch.contains("aarch64") -> "darwin-aarch64"
                                else -> "darwin-x86-64"
                            }

                        val inputFile = layout.projectDirectory.file("src/desktopMain/swift/MacosApi.swift").asFile

                        val outputDir =
                            layout.buildDirectory
                                .dir("generated/swift/$archDir")
                                .get()
                                .asFile
                        val outputFile = File(outputDir, "libMacosApi.dylib")

                        commandLine(
                            "swiftc",
                            "-emit-library",
                            inputFile.absolutePath,
                            "-target",
                            targetArch,
                            "-o",
                            outputFile.absolutePath,
                        )

                        inputs.file(inputFile)
                        outputs.file(outputFile)

                        doFirst {
                            outputDir.mkdirs()
                        }
                    }

                tasks.named<ProcessResources>("desktopProcessResources") {
                    dependsOn(compileSwiftTask)

                    from(
                        compileSwiftTask.map {
                            layout.buildDirectory.dir("generated/swift").get()
                        },
                    ) {
                        include("**/*.dylib")
                        into("")
                    }
                }

                tasks.named("desktopJar") {
                    dependsOn("desktopProcessResources")
                }

                tasks.named("desktopTest") {
                    dependsOn("desktopProcessResources")
                }

                tasks.findByName("ktlintCommonMainSourceSetCheck")?.let {
                    compileSwiftTask.configure {
                        dependsOn(it)
                    }
                }
            } else {
                // If it is to build the full platform
                // then the GitHub action will prepare the dylibs files compiled under
                // the Intel and ARM architectures to the dylib directory
                val copyDylibsTask =
                    tasks.register<Copy>("copyDylibs") {
                        from("dylib/")
                        into(layout.buildDirectory.dir("generated/swift"))

                        doFirst {
                            destinationDir.mkdirs()
                        }
                    }

                tasks.named<ProcessResources>("desktopProcessResources") {
                    dependsOn(copyDylibsTask)

                    from(
                        copyDylibsTask.map {
                            layout.buildDirectory.dir("generated/swift").get()
                        },
                    ) {
                        include("**/*.dylib")
                        into("")
                    }
                }

                tasks.named("desktopJar") {
                    dependsOn("desktopProcessResources")
                }

                tasks.named("desktopTest") {
                    dependsOn("desktopProcessResources")
                }
            }
        }

        // Build and stage the shared Rust `nemessix-core` native library into JNA's
        // platform resource directory (`darwin-aarch64`, `win32-x86-64`, `linux-aarch64`, etc.).
        val rustCrateDir =
            rootProject.layout.projectDirectory
                .dir("crates/nemessix-core")
                .asFile
        val rustJnaArchDir =
            run {
                val arch = System.getProperty("os.arch").lowercase()
                val isArm = arch.contains("arm") || arch.contains("aarch64")
                when {
                    os.isMacOsX -> if (isArm) "darwin-aarch64" else "darwin-x86-64"
                    os.isWindows -> if (isArm) "win32-aarch64" else "win32-x86-64"
                    os.isLinux -> if (isArm) "linux-aarch64" else "linux-x86-64"
                    else -> "unknown"
                }
            }
        val rustLibFileName =
            when {
                os.isMacOsX -> "libnemessix_core.dylib"
                os.isWindows -> "nemessix_core.dll"
                else -> "libnemessix_core.so"
            }
        val rustCorePrebuiltDir =
            providers
                .gradleProperty("rustCorePrebuiltDir")
                .orNull
                ?.takeIf { it.isNotBlank() }
                ?.let { rootProject.file(it) }
                ?: layout.projectDirectory.dir("rust-core").asFile
        val requireAllRustCoreTargets =
            providers
                .gradleProperty("requireAllRustCoreTargets")
                .map { it.equals("true", ignoreCase = true) }
                .getOrElse(false)
        val rustCoreTargetMap =
            mapOf(
                "darwin-aarch64" to "darwin-aarch64/libnemessix_core.dylib",
                "macos-arm64" to "darwin-aarch64/libnemessix_core.dylib",
                "darwin-x86-64" to "darwin-x86-64/libnemessix_core.dylib",
                "macos-x64" to "darwin-x86-64/libnemessix_core.dylib",
                "win32-x86-64" to "win32-x86-64/nemessix_core.dll",
                "windows-x64" to "win32-x86-64/nemessix_core.dll",
                "win32-aarch64" to "win32-aarch64/nemessix_core.dll",
                "windows-arm64" to "win32-aarch64/nemessix_core.dll",
                "linux-x86-64" to "linux-x86-64/libnemessix_core.so",
                "linux-x64" to "linux-x86-64/libnemessix_core.so",
                "linux-aarch64" to "linux-aarch64/libnemessix_core.so",
                "linux-arm64" to "linux-aarch64/libnemessix_core.so",
            )
        val explicitRequiredRustCoreTargets =
            providers
                .gradleProperty("requiredRustCoreTargets")
                .orNull
                ?.split(",")
                ?.map { it.trim().lowercase() }
                ?.filter { it.isNotEmpty() }
                ?.map { raw ->
                    rustCoreTargetMap[raw]
                        ?: throw GradleException(
                            "Unsupported target '$raw' in -PrequiredRustCoreTargets. " +
                                "Supported values: ${rustCoreTargetMap.keys.sorted().joinToString(", ")}",
                        )
                }?.distinct()
                .orEmpty()
        val prebuiltHostRustLib = File(rustCorePrebuiltDir, "$rustJnaArchDir/$rustLibFileName")
        val hasPrebuiltHostRustLib = prebuiltHostRustLib.isFile && prebuiltHostRustLib.length() > 0L
        val hostBuiltRustLibDir =
            layout.buildDirectory
                .dir("generated/rust-host/$rustJnaArchDir")
                .get()
                .asFile
        val hostBuiltRustLibFile = File(hostBuiltRustLibDir, rustLibFileName)
        val buildNemessixCoreTask =
            tasks.register<Exec>("buildNemessixCore") {
                group = "build"
                description = "Compile crates/nemessix-core shared library for the host platform"
                workingDir = rustCrateDir
                val cargoExe =
                    listOf(
                        File(System.getProperty("user.home"), ".cargo/bin/cargo${if (os.isWindows) ".exe" else ""}"),
                    ).firstOrNull { it.isFile }?.absolutePath ?: "cargo"
                commandLine(cargoExe, "build", "--release")
                inputs.file(File(rustCrateDir, "Cargo.toml"))
                inputs.file(File(rustCrateDir, "Cargo.lock"))
                inputs.dir(File(rustCrateDir, "src"))
                outputs.file(hostBuiltRustLibFile)
                doLast {
                    val built = File(rustCrateDir, "target/release/$rustLibFileName")
                    check(built.isFile) { "Rust build succeeded but $built was not found" }
                    hostBuiltRustLibDir.mkdirs()
                    built.copyTo(hostBuiltRustLibFile, overwrite = true)
                }
            }
        val stagedRustRootDir =
            layout.buildDirectory
                .dir("generated/rust")
                .get()
                .asFile
        val allowedRustLibNames =
            listOf(
                "libnemessix_core.dylib",
                "nemessix_core.dll",
                "libnemessix_core.so",
            )
        val requiredReleaseRustCoreTargets =
            listOf(
                "darwin-aarch64/libnemessix_core.dylib",
                "darwin-x86-64/libnemessix_core.dylib",
                "win32-x86-64/nemessix_core.dll",
                "linux-x86-64/libnemessix_core.so",
                "linux-aarch64/libnemessix_core.so",
            )
        val effectiveRequiredRustCoreTargets =
            buildList {
                if (requireAllRustCoreTargets) {
                    addAll(requiredReleaseRustCoreTargets)
                }
                addAll(explicitRequiredRustCoreTargets)
            }.distinct()
        val stageNemessixCoreTask =
            tasks.register("stageNemessixCore") {
                group = "build"
                description = "Stage prebuilt and/or host-compiled nemessix-core libraries for JNA loading"
                if (!hasPrebuiltHostRustLib) {
                    dependsOn(buildNemessixCoreTask)
                    inputs.file(hostBuiltRustLibFile)
                }
                inputs.property("requireAllRustCoreTargets", requireAllRustCoreTargets)
                inputs.property("effectiveRequiredRustCoreTargets", effectiveRequiredRustCoreTargets)
                inputs.property("rustJnaArchDir", rustJnaArchDir)
                inputs.property("rustLibFileName", rustLibFileName)
                inputs.property("hasPrebuiltHostRustLib", hasPrebuiltHostRustLib)
                inputs.files(
                    fileTree(rustCorePrebuiltDir) {
                        include(
                            "*/libnemessix_core.dylib",
                            "*/nemessix_core.dll",
                            "*/libnemessix_core.so",
                        )
                    },
                )
                outputs.dir(stagedRustRootDir)
                doLast {
                    stagedRustRootDir.deleteRecursively()
                    stagedRustRootDir.mkdirs()
                    if (rustCorePrebuiltDir.isDirectory) {
                        rustCorePrebuiltDir
                            .listFiles()
                            ?.filter { it.isDirectory }
                            ?.forEach { archDir ->
                                allowedRustLibNames.forEach { libName ->
                                    val candidate = File(archDir, libName)
                                    if (candidate.isFile && candidate.length() > 0L) {
                                        val destDir = File(stagedRustRootDir, archDir.name)
                                        destDir.mkdirs()
                                        candidate.copyTo(File(destDir, libName), overwrite = true)
                                    }
                                }
                            }
                    }
                    val stagedHostLib = File(stagedRustRootDir, "$rustJnaArchDir/$rustLibFileName")
                    if (!stagedHostLib.isFile || stagedHostLib.length() == 0L) {
                        check(hostBuiltRustLibFile.isFile && hostBuiltRustLibFile.length() > 0L) {
                            "Host Rust library was not staged or built: $hostBuiltRustLibFile"
                        }
                        stagedHostLib.parentFile.mkdirs()
                        hostBuiltRustLibFile.copyTo(stagedHostLib, overwrite = true)
                    }
                    if (effectiveRequiredRustCoreTargets.isNotEmpty()) {
                        val missingTargets =
                            effectiveRequiredRustCoreTargets.filter { relPath ->
                                val targetFile = File(stagedRustRootDir, relPath)
                                !targetFile.isFile || targetFile.length() == 0L
                            }
                        check(missingTargets.isEmpty()) {
                            "Missing required nemessix-core libraries in $stagedRustRootDir: " +
                                missingTargets.joinToString(", ")
                        }
                    }
                }
            }
        tasks.named<ProcessResources>("desktopProcessResources") {
            dependsOn(stageNemessixCoreTask)
            from(
                stageNemessixCoreTask.map {
                    layout.buildDirectory.dir("generated/rust").get()
                },
            ) {
                include("**/*.dylib", "**/*.dll", "**/*.so")
                into("")
            }
        }
        tasks.named("desktopJar") {
            dependsOn("desktopProcessResources")
        }
        tasks.named("desktopTest") {
            dependsOn("desktopProcessResources")
        }

        nativeDistributions {

            appResourcesRootDir.set(layout.dir(stagePackagedResources.map { it.destinationDir }))
            packageName = "NemessixPaste"
            packageVersion = version.toString()

            // If we want to use arthas attach application in production environment,
            // we need to use
            // includeAllModules = true
            // Compose's static module analysis misses classes reached through
            // JDBC/Hikari at runtime (notably javax.naming.NamingException).
            // Keep this list aligned with :app:suggestRuntimeModules and add
            // java.naming explicitly so a packaged app can initialize its DB.
            modules(
                "java.instrument",
                "java.management",
                "java.naming",
                "java.net.http",
                "java.sql",
                "jdk.charsets",
                "jdk.javadoc",
                "jdk.jfr",
                "jdk.security.auth",
                "jdk.unsupported",
            )
            if (os.isWindows) {
                // Reached by assistive technology at runtime, not static jdeps.
                // Without this module, enabling JAB can prevent the app starting.
                modules("jdk.accessibility")
            }

            val appEnv = project.findProperty("appEnv")?.toString() ?: "DEVELOPMENT"

            val jvmArgsLambda: (Array<String>) -> Unit = { args ->
                args.forEach {
                    jvmArgs(it)
                }
            }

            initJvmArgs(jvmArgsLambda, buildFullPlatform)

            if (appEnv != "DEVELOPMENT") {
                tasks.withType<Jar> {
                    exclude("development.properties**")
                }
            }

            // Add download info of jbr on all platforms
            val jbrYamlFile =
                project.projectDir
                    .toPath()
                    .resolve("jbr.yaml")
                    .toFile()
            val jbrReleases = loadJbrReleases(jbrYamlFile)
            val jbrDir = project.projectDir.resolve("jbr")
            if (!jbrDir.exists()) {
                jbrDir.mkdirs()
            }

            if (os.isMacOsX || buildFullPlatform) {
                targetFormats(TargetFormat.Dmg)

                macOS {
                    // JDK 21 jpackage rejects a zero major even for app images.
                    // Only its intermediate input uses 1.0.0; the finalizer below
                    // restores the actual release version before ad-hoc signing.
                    packageVersion = if (version.toString().startsWith("0.")) "1.0.0" else version.toString()
                    packageBuildVersion = versionProperties.getProperty("macosBuild", "1")
                    iconFile.set(layout.projectDirectory.file("src/desktopMain/resources/branding/NemessixPaste.icns"))
                    bundleID = "com.destroyedteam.nemessixpaste"
                    appCategory = "public.app-category.utilities"
                    infoPlist {
                        dockName = "NemessixPaste"
                        extraKeysRawXml = """
                        <key>LSUIElement</key>
                        <true/>
                        <key>NSAccessibilityUsageDescription</key>
                        <string>This application needs accessibility permissions to enhance your interaction with the system.</string>
                        <key>LSMinimumSystemVersion</key>
                        <string>10.15.0</string>
                    """
                    }

                    val process = Runtime.getRuntime().exec(arrayOf("uname", "-m"))
                    val result =
                        process.inputStream
                            .bufferedReader()
                            .use { it.readText() }
                            .trim()

                    if (result == "x86_64" || buildFullPlatform) {
                        getJbrReleases(
                            "osx-x64",
                            jbrReleases,
                            jbrDir,
                        )
                    }

                    if (result == "arm64" || buildFullPlatform) {
                        getJbrReleases(
                            "osx-aarch64",
                            jbrReleases,
                            jbrDir,
                        )
                    }
                }
            }

            if (os.isWindows || buildFullPlatform) {
                windows {
                    targetFormats(TargetFormat.Msi)
                    iconFile.set(layout.projectDirectory.file("src/desktopMain/resources/branding/NemessixPaste.ico"))
                    menu = true
                    menuGroup = "NemessixPaste"
                    shortcut = true
                    dirChooser = true
                    perUserInstall = true
                    upgradeUuid = "8d3e4f9a-6b2c-51e7-9a40-3c8f1d7e2b65"

                    val architecture = System.getProperty("os.arch")

                    if (architecture.contains("64")) {
                        getJbrReleases(
                            "windows-x64",
                            jbrReleases,
                            jbrDir,
                        )
                    } else {
                        throw IllegalArgumentException("Unsupported architecture: $architecture")
                    }
                }
            }

            if (os.isLinux || buildFullPlatform) {
                linux {
                    targetFormats(TargetFormat.Deb)
                    val iconPath = "src/desktopMain/composeResources/drawable/application_icon.png"
                    iconFile.set(layout.projectDirectory.file(iconPath))
                    appCategory = "Utility"
                    menuGroup = "Utility"
                    debMaintainer = "DestroyedTeam <opensource@destroyedteam.com>"
                    description = "Local-first cross-device clipboard manager with end-to-end encrypted sync"

                    val architecture = System.getProperty("os.arch")

                    if (architecture == "amd64" || architecture == "x86_64" || buildFullPlatform) {
                        getJbrReleases(
                            "linux-x64",
                            jbrReleases,
                            jbrDir,
                        )
                    }

                    if (architecture.contains("aarch64") || architecture.contains("arm") || buildFullPlatform) {
                        getJbrReleases(
                            "linux-aarch64",
                            jbrReleases,
                            jbrDir,
                        )
                    }
                }
            }
        }
    }
}

if (DefaultNativePlatform.getCurrentOperatingSystem().isMacOsX) {
    tasks.matching { it.name in setOf("createDistributable", "createReleaseDistributable") }.configureEach {
        val buildType = if (name == "createReleaseDistributable") "main-release" else "main"
        val finalizer = rootProject.layout.projectDirectory.file("scripts/macos-bundle-version.py")
        inputs.file(finalizer)
        inputs.file(layout.projectDirectory.file("openssl.yaml"))
        inputs.property("productVersion", version.toString())
        inputs.property("macosBuild", versionProperties.getProperty("macosBuild", "1"))
        val macSigningIdentity = providers.gradleProperty("macSigningIdentity").orElse("-")
        inputs.property("macSigningIdentity", macSigningIdentity)
        doLast {
            val cryptoTarget = checkNotNull(currentOpenSslTarget())
            val crypto = loadOpenSslReleases(projectDir.resolve("openssl.yaml")).openssl.targets.getValue(cryptoTarget)
            val bundle =
                layout.buildDirectory
                    .dir("compose/binaries/$buildType/app/NemessixPaste.app")
                    .get()
                    .asFile
            val process =
                ProcessBuilder(
                    "python3",
                    finalizer.asFile.absolutePath,
                    "--image",
                    bundle.absolutePath,
                    "--version",
                    version.toString(),
                    "--build",
                    versionProperties.getProperty("macosBuild", "1"),
                    "--crypto-input",
                    projectDir.resolve("openssl/$cryptoTarget/${crypto.libName}").absolutePath,
                    "--crypto-sha256",
                    crypto.sha256,
                    "--signing-identity",
                    macSigningIdentity.get(),
                ).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            check(process.waitFor() == 0) { "macOS version finalization failed: $output" }
            logger.lifecycle(output)
        }
    }
}

if (DefaultNativePlatform.getCurrentOperatingSystem().isLinux) {
    tasks.matching { it.name in setOf("packageDeb", "packageReleaseDeb") }.configureEach {
        val buildType = if (name == "packageReleaseDeb") "main-release" else "main"
        val finalizer = rootProject.layout.projectDirectory.file("scripts/linux-deb-finalize.py")
        val iconFile = layout.projectDirectory.file("src/desktopMain/composeResources/drawable/application_icon.png")
        inputs.file(finalizer)
        inputs.file(iconFile)
        inputs.file(layout.projectDirectory.file("openssl.yaml"))
        inputs.property("productVersion", version.toString())
        inputs.property("prerelease", versionProperties.getProperty("prerelease", ""))
        doLast {
            val cryptoTarget = checkNotNull(currentOpenSslTarget())
            val crypto = loadOpenSslReleases(projectDir.resolve("openssl.yaml")).openssl.targets.getValue(cryptoTarget)
            val rustCoreTarget =
                when (cryptoTarget) {
                    "linux-arm64" -> "linux-aarch64"
                    "linux-x64" -> "linux-x86-64"
                    else -> cryptoTarget
                }
            val debDir =
                layout.buildDirectory
                    .dir("compose/binaries/$buildType/deb")
                    .get()
                    .asFile
            val debFile =
                debDir
                    .listFiles { f -> f.isFile && f.name.endsWith(".deb") }
                    ?.singleOrNull()
                    ?: throw GradleException("Expected exactly one .deb in $debDir")
            val prerelease = versionProperties.getProperty("prerelease", "").trim()
            val releaseVersion = if (prerelease.isNotEmpty()) "$version-$prerelease" else version.toString()
            val process =
                ProcessBuilder(
                    "python3",
                    finalizer.asFile.absolutePath,
                    "--deb",
                    debFile.absolutePath,
                    "--icon",
                    iconFile.asFile.absolutePath,
                    "--version",
                    releaseVersion,
                    "--crypto-sha256",
                    crypto.sha256,
                    "--rust-core-target",
                    rustCoreTarget,
                ).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            check(process.waitFor() == 0) { "Linux .deb finalization failed: $output" }
            logger.lifecycle(output)
        }
    }
}

tasks.withType<Test> {
    useJUnitPlatform {
        // Fast tier by default: suites tagged @IntegrationTest (real processes,
        // full handshakes, wall-clock timing) only run with -PintegrationTests,
        // which release/beta CI builds pass. See com.destroyedteam.nemessixpaste.test.IntegrationTest.
        if (!providers.gradleProperty("integrationTests").isPresent) {
            excludeTags("integration")
        }
    }
    systemProperty("appEnv", "TEST")
    systemProperty("project.root", rootProject.rootDir.absolutePath)
    testLogging {
        events = setOf(TestLogEvent.PASSED, TestLogEvent.SKIPPED, TestLogEvent.FAILED)
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showExceptions = true
        showCauses = true
        showStackTraces = true
    }
    jvmArgs(
        "--add-opens",
        "java.base/java.net=ALL-UNNAMED",
        "--add-opens",
        "java.base/java.lang.reflect=ALL-UNNAMED",
    )
}

afterEvaluate {
    tasks.withType<ComposeHotRun>().configureEach {
        val os: OperatingSystem = DefaultNativePlatform.getCurrentOperatingSystem()
        if (os.isMacOsX) {
            tasks.findByName("compileSwift")?.let {
                dependsOn(it)
            }
        }
    }

    tasks.findByName("desktopRun")?.apply {
        dependsOn("desktopProcessResources")
    }
}

// region Work around temporary Compose bugs.
configurations.all {
    // Check if the configuration is either Resolvable or Consumable
    // In Gradle 9, only these types allow attribute modification; the legacy
    // "archives" configuration reports consumable but deprecates attribute calls
    if (name != "archives" && (isCanBeResolved || isCanBeConsumed)) {
        attributes {
            // https://github.com/JetBrains/compose-jb/issues/1404#issuecomment-1146894731
            attribute(Attribute.of("ui", String::class.java), "awt")
        }
    }
}

fun getJbrReleases(
    arch: String,
    jbrReleases: JbrReleases,
    downDir: File,
) {
    val jbrDetails = jbrReleases.jbr[arch]!!
    val fileName = jbrDetails.url.substringAfterLast("/")
    downJbrReleases(jbrDetails.url, jbrDetails.sha512, fileName, downDir)
}

fun downJbrReleases(
    url: String,
    sha512: String,
    fileName: String,
    downDir: File,
) {
    val file = downDir.resolve(fileName)

    if (!file.exists()) {
        download.run {
            src { url }
            dest { downDir }
            overwrite(true)
            tempAndMove(true)
        }
        verifyChecksum.run {
            src { file }
            algorithm("SHA-512")
            checksum(sha512)
        }
    }
}

fun loadJbrReleases(file: File): JbrReleases {
    val yaml = Yaml(Constructor(JbrReleases::class.java, LoaderOptions()))
    file.inputStream().use {
        val jbrReleases = yaml.load<JbrReleases>(it)
        return jbrReleases
    }
}

data class JbrReleases(
    var jbr: Map<String, JbrDetails> = mutableMapOf(),
)

data class JbrDetails(
    var url: String = "",
    var sha512: String = "",
)

// Downloads the pinned libcrypto binaries (openssl.yaml) and stages each at
// openssl/<target>/<runtime lib name>. conveyor.conf adds those files as bare
// per-machine inputs; Conveyor moves shared libraries from inputs into the JVM
// native-library directory and signs them. Packaging-only: dev/test resolve
// libcrypto from the environment and never run this task. The checksum chain
// ends at the downloaded file; the staging step is a local lossless copy.
tasks.register("prepareOpenSslLibs") {
    group = "build"
    description = "Download pinned libcrypto binaries and stage them per platform for Conveyor bundling."

    val openSslYamlFile = project.projectDir.resolve("openssl.yaml")
    val openSslDir = project.projectDir.resolve("openssl")

    // Optional target subset (-PopenSslTargets=linux-x64,linux-arm64) so
    // machine-scoped CI builds (e.g. the linux-only beta) don't couple their
    // success to the reachability of the other platforms' binaries.
    val requestedTargets = providers.gradleProperty("openSslTargets")

    inputs.file(openSslYamlFile)
    inputs.property("openSslTargets", requestedTargets.orElse(""))
    outputs.dir(openSslDir)

    doLast {
        val allTargets = loadOpenSslReleases(openSslYamlFile).openssl.targets
        val selectedTargets =
            requestedTargets.orNull?.split(",")?.map(String::trim)?.let { names ->
                names.forEach { name ->
                    if (name !in allTargets) {
                        throw GradleException("Unknown OpenSSL target '$name'; openssl.yaml defines ${allTargets.keys}")
                    }
                }
                allTargets.filterKeys(names::contains)
            } ?: allTargets
        openSslDir.mkdirs()
        // Drop leftovers from earlier versions (stale entries keyed by the full
        // target set, so a filtered run never deletes other targets' files).
        val expectedDownloads = allTargets.map { (_, details) -> details.url.substringAfterLast("/") }.toSet()
        openSslDir.listFiles()?.forEach { entry ->
            if (entry.isFile && entry.name !in expectedDownloads) {
                entry.delete()
            }
            if (entry.isDirectory && entry.name !in allTargets) {
                entry.deleteRecursively()
            }
        }
        selectedTargets.forEach { (target, details) ->
            stageOpenSslTarget(openSslDir, target, details)
        }
    }
}

// Development-run parity with packaged builds: development runs (`app:run`,
// `desktopRun`, every hot-reload entry point) stage the current platform's
// pinned libcrypto first — JBR-style automatic download — and point the run
// JVM at it through the nemessixpaste.libcrypto.path override, so pairing v3
// works in development without a system OpenSSL. The same current-platform
// staging task is also reused below by macOS Compose native packaging. Only
// DEVELOPMENT run tasks receive the override; `-PappEnv=PRODUCTION` or BETA
// resolves the bundled library and ignores overrides. An explicit override —
// `-Dnemessixpaste.libcrypto.path=...` on the Gradle invocation, or
// NEMESSIXPASTE_LIBCRYPTO_PATH in the environment — wins for development runs and
// skips the download entirely, so an offline machine with its own libcrypto
// still starts.
val devRunAppEnv: String = project.findProperty("appEnv")?.toString() ?: "DEVELOPMENT"
val devLibcryptoPropertyOverride: String? = System.getProperty("nemessixpaste.libcrypto.path")
val devLibcryptoOverridden: Boolean =
    devLibcryptoPropertyOverride != null || System.getenv("NEMESSIXPASTE_LIBCRYPTO_PATH") != null

// Lazy so openssl.yaml is only parsed when a development run task is actually
// configured, never for tests or unrelated builds; null on platforms
// openssl.yaml defines no binary for.
val devOpenSslLibFile: File? by lazy {
    currentOpenSslTarget()?.let { target ->
        project.projectDir
            .resolve("openssl")
            .resolve(target)
            .resolve(
                loadOpenSslReleases(project.projectDir.resolve("openssl.yaml"))
                    .openssl.targets
                    .getValue(target)
                    .libName,
            )
    }
}

val prepareDevOpenSslLib =
    tasks.register("prepareDevOpenSslLib") {
        group = "build"
        description =
            "Download and stage the pinned libcrypto for current-platform runs and native packaging."

        val openSslYamlFile = project.projectDir.resolve("openssl.yaml")
        val openSslDir = project.projectDir.resolve("openssl")
        val target = currentOpenSslTarget()

        inputs.file(openSslYamlFile)
        inputs.property("openSslTarget", target ?: "")
        if (target != null) {
            outputs.dir(openSslDir.resolve(target))
        }

        doLast {
            if (target == null) {
                throw GradleException(
                    "openssl.yaml defines no libcrypto binary for this platform " +
                        "(os.name=${System.getProperty("os.name")}, os.arch=${System.getProperty("os.arch")})",
                )
            }
            val details =
                loadOpenSslReleases(openSslYamlFile).openssl.targets[target]
                    ?: throw GradleException("openssl.yaml does not define target '$target'")
            stageOpenSslTarget(openSslDir, target, details)
        }
    }

// Wires one development run task: stage-before-launch plus the override
// property — or, when the developer supplied an explicit override, just
// forward it to the launched JVM without downloading anything.
fun JavaExec.wireDevLibcrypto() {
    if (devRunAppEnv != "DEVELOPMENT") {
        return
    }
    if (devLibcryptoOverridden) {
        // An environment variable reaches the child process on its own; a
        // Gradle -D property does not, so forward it (app-side priority stays
        // property > environment > platform candidates).
        devLibcryptoPropertyOverride?.let { systemProperty("nemessixpaste.libcrypto.path", it) }
        return
    }
    val libFile = devOpenSslLibFile
    if (libFile == null) {
        logger.warn(
            "openssl.yaml defines no libcrypto binary for this platform; pairing v3 needs " +
                "a system OpenSSL 3 or a nemessixpaste.libcrypto.path override to load.",
        )
        return
    }
    dependsOn(prepareDevOpenSslLib)
    systemProperty("nemessixpaste.libcrypto.path", libFile.absolutePath)
}

tasks.withType<JavaExec>().configureEach {
    if (name == "run" || name == "desktopRun") {
        wireDevLibcrypto()
    }
}

// Hot-reload entry points: the sync variants are JavaExec subclasses and feed
// the argfiles the async variants launch from, so wiring them carries the
// override property into both; the async tasks additionally need the staging
// dependency themselves because they do not depend on their underlying run
// task.
tasks.withType<AbstractComposeHotRun>().configureEach {
    wireDevLibcrypto()
}

// ComposeHotAsyncRun is internal to the hot-reload plugin, so the async
// variants are matched by name instead of type.
tasks.matching { it.name.startsWith("hot") && it.name.endsWith("Async") }.configureEach {
    if (devRunAppEnv == "DEVELOPMENT" && !devLibcryptoOverridden && devOpenSslLibFile != null) {
        dependsOn(prepareDevOpenSslLib)
    }
}

// Downloads (with SHA-256 self-healing) and stages one openssl.yaml target at
// openssl/<target>/<libName>. Shared by the packaging task (all targets) and
// the development-run task (current platform only).
fun stageOpenSslTarget(
    openSslDir: File,
    target: String,
    details: OpenSslTarget,
) {
    openSslDir.mkdirs()
    val libFile = openSslDir.resolve(details.url.substringAfterLast("/"))
    if (!libFile.exists() || sha256Hex(libFile) != details.sha256) {
        download.run {
            src { details.url }
            dest { openSslDir }
            overwrite(true)
            tempAndMove(true)
        }
    }
    val actualSha256 = sha256Hex(libFile)
    if (actualSha256 != details.sha256) {
        throw GradleException(
            "SHA-256 mismatch for ${libFile.name}: expected ${details.sha256}, got $actualSha256",
        )
    }
    val targetDir = openSslDir.resolve(target)
    targetDir.mkdirs()
    targetDir.listFiles()?.forEach { staged ->
        if (staged.name != details.libName) {
            staged.delete()
        }
    }
    libFile.copyTo(targetDir.resolve(details.libName), overwrite = true)
}

// The openssl.yaml target key for the machine running the build. Explicit
// os/arch mapping: combinations openssl.yaml has no binary for (e.g. Windows
// ARM64) return null instead of silently borrowing another target's library.
fun currentOpenSslTarget(): String? {
    val os = DefaultNativePlatform.getCurrentOperatingSystem()
    val arch =
        when (System.getProperty("os.arch").lowercase()) {
            "aarch64", "arm64" -> "arm64"
            "amd64", "x86_64", "x64" -> "x64"
            else -> return null
        }
    return when {
        os.isMacOsX -> "macos-$arch"
        os.isLinux -> "linux-$arch"
        os.isWindows && arch == "x64" -> "windows-x64"
        else -> null
    }
}

// Native Compose packages must include the same pinned OpenSSL as Conveyor.
// Mutate the runtime as the last action of its own task so the library/license
// are snapshotted and jpackage subsequently copies them into the app image.
tasks.matching { it.name in setOf("createRuntimeImage", "createReleaseRuntimeImage") }.configureEach {
    val buildType = if (name == "createReleaseRuntimeImage") "main-release" else "main"
    val libDirectory = if (DefaultNativePlatform.getCurrentOperatingSystem().isWindows) "bin" else "lib"
    val currentOpenSslLib =
        providers.provider {
            devOpenSslLibFile
                ?: throw GradleException("openssl.yaml has no libcrypto binary for this host architecture")
        }
    val packagedOpenSslLib =
        layout.buildDirectory.file(currentOpenSslLib.map { "compose/tmp/$buildType/runtime/$libDirectory/${it.name}" })
    val openSslLicense = layout.projectDirectory.file("third-party/licenses/openssl/LICENSE.txt")
    val packagedOpenSslLicense = layout.buildDirectory.file("compose/tmp/$buildType/runtime/legal/openssl/LICENSE.txt")

    dependsOn(prepareDevOpenSslLib)
    inputs.file(currentOpenSslLib)
    inputs.file(openSslLicense)
    outputs.file(packagedOpenSslLib)
    outputs.file(packagedOpenSslLicense)

    doLast {
        val sourceLib = currentOpenSslLib.get()
        val destinationLib = packagedOpenSslLib.get().asFile
        val destinationLicense = packagedOpenSslLicense.get().asFile
        destinationLib.parentFile.mkdirs()
        sourceLib.copyTo(destinationLib, overwrite = true)
        check(sha256Hex(sourceLib) == sha256Hex(destinationLib)) {
            "Packaged libcrypto does not match its pinned staged input"
        }
        destinationLicense.parentFile.mkdirs()
        openSslLicense.asFile.copyTo(destinationLicense, overwrite = true)
    }
}

fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

fun loadOpenSslReleases(file: File): OpenSslReleases {
    val yaml = Yaml(Constructor(OpenSslReleases::class.java, LoaderOptions()))
    file.inputStream().use {
        return yaml.load(it)
    }
}

data class OpenSslReleases(
    var openssl: OpenSslConfig = OpenSslConfig(),
)

data class OpenSslConfig(
    var version: String = "",
    var targets: Map<String, OpenSslTarget> = mutableMapOf(),
)

data class OpenSslTarget(
    var url: String = "",
    var sha256: String = "",
    var libName: String = "",
)
