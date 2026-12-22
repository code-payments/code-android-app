import org.gradle.api.initialization.ProjectDescriptor

pluginManagement {
    includeBuild("build-logic")
    repositories {
        mavenLocal()
        google()
        // Google's Central mirror; see dependencyResolutionManagement.
        maven(url = "https://maven-central.storage-download.googleapis.com/maven2/")
        // Ahead of mavenCentral() so portal-only plugins (foojay) never probe Central.
        gradlePluginPortal()
        mavenCentral()
        maven(url = "https://jitpack.io") {
            content {
                includeGroupByRegex("com\\.github\\..*")
                includeGroupByRegex("com\\.gitlab\\..*")
                includeGroupByRegex("com\\.bitbucket\\..*")
            }
        }
    }
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "dagger.hilt.android.plugin") {
                useModule("com.google.dagger:hilt-android-gradle-plugin:${requested.version}")
            }
        }
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

// The contract packages are consumed at the versions pinned in gradle/libs.versions.toml,
// which means trying a proto change would mean publishing one. Point protoLocalRoot at the
// directory holding ocp-client-protocol/ and flipcash2-client-protocol/ to build against
// those checkouts instead:
//
//     # local.properties
//     protoLocalRoot=/Users/you/dev/bmcreations/code
//
// Gradle substitutes com.flipcash:ocp-client-protocol and com.flipcash:flipcash2-client-protocol
// for the included builds on its own, because the coordinates match. The version in
// libs.versions.toml is ignored while this is on.
//
// local.properties is untracked and CI never writes it, so release builds always resolve the
// pinned versions from Maven Central.
//
// protoLocalPackages picks which package(s) to substitute, e.g. protoLocalPackages=flipcash2
// (comma-separated, ocp/flipcash2 or the full directory names, case-insensitive), and is
// required whenever protoLocalRoot is set — there's no "both" default. A contract sync touches
// one package at a time, so defaulting to "both" would feed the build whatever unrelated
// in-progress state the other package's checkout happens to be on. Use
// protoLocalPackages=ocp,flipcash2 to select both explicitly.
val localProperties = java.util.Properties().apply {
    val f = File(settingsDir, "local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val protoLocalRoot = localProperties.getProperty("protoLocalRoot")?.trim()?.takeIf { it.isNotEmpty() }

if (protoLocalRoot != null) {
    val repoAliases = linkedMapOf(
        "ocp-client-protocol" to setOf("ocp", "ocp-client-protocol"),
        "flipcash2-client-protocol" to setOf("flipcash2", "flipcash2-client-protocol"),
    )
    val requestedPackages = localProperties.getProperty("protoLocalPackages")
        ?.split(",")
        ?.map { it.trim() }
        ?.filter { it.isNotEmpty() }
        ?.takeIf { it.isNotEmpty() }
        ?: throw GradleException(
            "protoLocalRoot is set but protoLocalPackages is missing. Add it to local.properties, " +
                "e.g. protoLocalPackages=ocp,flipcash2. Valid values (comma-separated): ocp, " +
                "flipcash2, ocp-client-protocol, flipcash2-client-protocol."
        )

    val selectedRepos = requestedPackages.map { token ->
        repoAliases.entries.firstOrNull { (_, aliases) -> aliases.any { it.equals(token, ignoreCase = true) } }?.key
            ?: throw GradleException(
                "protoLocalPackages has an unrecognised entry '$token'. Valid values: " +
                    "ocp, flipcash2, ocp-client-protocol, flipcash2-client-protocol."
            )
    }.distinct()

    selectedRepos.forEach { repo ->
        val dir = File(protoLocalRoot, repo)
        require(dir.isDirectory) {
            "protoLocalRoot=$protoLocalRoot has no $repo checkout in it"
        }
        includeBuild(dir)
    }
    logger.lifecycle("Contract packages: building $selectedRepos from $protoLocalRoot, not the pinned versions")
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.PREFER_SETTINGS
    repositories {
        mavenLocal()
        google()
        // Maven Central answers CI downloads with 429 Too Many Requests. Google's mirror of
        // Central serves the same files, so every Central lookup tries it first. An artifact
        // the mirror lacks (e.g. one published minutes ago) 404s and falls through to
        // mavenCentral(). The same mirror sits ahead of Central in pluginManagement below,
        // the root buildscript, build-logic and buildSrc.
        maven(url = "https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        maven(url = "https://plugins.gradle.org/m2/")
        // A 429 from Central fails resolution instead of falling through, so modules that only live
        // on another repository are pinned to it with exclusiveContent and never probe Central.
        exclusiveContent {
            forRepository { maven(url = "https://maven.fpregistry.io/releases") }
            filter { includeGroup("com.fingerprint.android") }
        }
        exclusiveContent {
            forRepository { maven(url = "https://jitpack.io") }
            filter { includeGroup("com.github.fingerprintjs") }
        }
        maven(url = "https://jitpack.io") {
            content {
                includeGroupByRegex("com\\.github\\..*")
                includeGroupByRegex("com\\.gitlab\\..*")
                includeGroupByRegex("com\\.bitbucket\\..*")
            }
        }
        maven(url = "https://central.sonatype.com/repository/maven-snapshots/")
        // Node.js for Kotlin/JS (`flipcash.kmp.js`). KGP adds this repository to the project, which
        // PREFER_SETTINGS ignores, so it is declared here.
        exclusiveContent {
            forRepository {
                ivy(url = "https://nodejs.org/dist") {
                    name = "Node.js distributions"
                    patternLayout { artifact("v[revision]/[artifact](-v[revision]-[classifier]).[ext]") }
                    metadataSources { artifact() }
                }
            }
            filter { includeModule("org.nodejs", "node") }
        }
    }
}

rootProject.name = "Flipcash"

include(
    // app containers
    ":apps:desktop",
    ":apps:flipcash:app",
    ":apps:flipcash:scripted",
    ":apps:flipcash:benchmark",

    // flipcash modules
    ":apps:flipcash:core",
    ":apps:flipcash:core-ui",
    ":apps:flipcash:card-expand",
    ":apps:flipcash:startup-contract",
    ":apps:flipcash:shared:device-link",
    ":libs:test-utils",
    // shared flipcash coordinators/controllers/viewmodels/services
    ":apps:flipcash:shared:amount-entry",
    ":apps:flipcash:shared:accesskey",
    ":apps:flipcash:shared:analytics",
    ":apps:flipcash:shared:analytics:test-fixtures",
    ":apps:flipcash:shared:appsettings",
    ":apps:flipcash:shared:authentication",
    ":apps:flipcash:shared:activityfeed",
    ":apps:flipcash:shared:transaction-history",
    ":apps:flipcash:shared:blocklist",
    ":apps:flipcash:shared:bills",
    ":apps:flipcash:shared:bill-customization",
    ":apps:flipcash:shared:chat",
    ":apps:flipcash:shared:chat-ui",
    ":apps:flipcash:shared:common-ui",
    ":apps:flipcash:shared:contacts",
    ":apps:flipcash:shared:currency-creator",
    ":apps:flipcash:shared:payments",
    ":apps:flipcash:shared:onramp:coinbase",
    ":apps:flipcash:shared:onramp:deeplinks",
    ":apps:flipcash:shared:appupdates",
    ":apps:flipcash:shared:google-play-billing",
    ":apps:flipcash:shared:region-selection:core",
    ":apps:flipcash:shared:region-selection:ui",
    ":apps:flipcash:shared:featureflags",
    ":apps:flipcash:shared:ksp",
    ":apps:flipcash:shared:menu",
    ":apps:flipcash:shared:notifications",
    ":apps:flipcash:shared:funding",
    ":apps:flipcash:shared:permissions",
    ":apps:flipcash:shared:push",
    ":apps:flipcash:shared:persistence:db",
    ":apps:flipcash:shared:persistence:provider",
    ":apps:flipcash:shared:persistence:sources",
    ":apps:flipcash:shared:phone",
    ":apps:flipcash:shared:router",
    ":apps:flipcash:shared:session",
    ":apps:flipcash:shared:shareable",
    ":apps:flipcash:shared:invite",
    ":apps:flipcash:shared:tokens",
    ":apps:flipcash:shared:tokens:core",
    ":apps:flipcash:shared:theme",
    ":apps:flipcash:shared:profile",
    ":apps:flipcash:shared:blob",
    ":apps:flipcash:shared:tipping",
    ":apps:flipcash:shared:userflags",
    ":apps:flipcash:shared:workers",
    ":apps:flipcash:shared:web",
    // flipcash features
    ":apps:flipcash:features:login",
    ":apps:flipcash:features:scanner",
    ":apps:flipcash:features:cash",
    ":apps:flipcash:features:balance",
    ":apps:flipcash:features:menu",
    ":apps:flipcash:features:purchase",
    ":apps:flipcash:features:lab",
    ":apps:flipcash:features:appupdates",
    ":apps:flipcash:features:deposit",
    ":apps:flipcash:features:currency-creator",
    ":apps:flipcash:features:messenger",
    ":apps:flipcash:features:invite",
    ":apps:flipcash:features:device-logs",
    ":apps:flipcash:features:notification-status",
    ":apps:flipcash:features:myaccount",
    ":apps:flipcash:features:backupkey",
    ":apps:flipcash:features:shareapp",
    ":apps:flipcash:features:withdrawal",
    ":apps:flipcash:features:contact-verification",
    ":apps:flipcash:features:tokens",
    ":apps:flipcash:features:transactions",
    ":apps:flipcash:features:bill-customization",
    ":apps:flipcash:features:discovery",
    ":apps:flipcash:features:search",
    ":apps:flipcash:features:user-profile",
    ":apps:flipcash:features:userflags",
    ":apps:flipcash:features:chat-list",
    ":apps:flipcash:features:tipping",

    // Internal libs
    ":libs:analytics-events",
    ":libs:biometrics",
    ":libs:code-detection",
    ":libs:codes:kikcode",
    ":libs:coroutines",
    ":libs:coroutines:test-fixtures",
    ":libs:parcelable",
    ":libs:currency-math:test-fixtures",
    ":libs:crypto:kin",
    ":libs:crypto:solana",
    ":libs:currency",
    ":libs:currency-math",
    ":libs:currency-math:discrete-curve",
    ":libs:datetime",
    ":libs:device-link",
    ":libs:emojis",
    ":libs:encryption:base58",
    ":libs:encryption:chat-cipher",
    ":libs:encryption:ed25519",
    ":libs:encryption:ed25519-native",
    ":libs:encryption:hmac",
    ":libs:encryption:keys",
    ":libs:encryption:mnemonic",
    ":libs:encryption:sha256",
    ":libs:encryption:sha512",
    ":libs:encryption:utils",

    ":libs:locale:bindings",
    ":libs:locale:impl",
    ":libs:locale:public",

    ":libs:logging",
    ":libs:logging:grpc",
    ":libs:messaging",
    ":libs:models",

    ":libs:network:coinbase:onramp",

    ":libs:network:connectivity:bindings",
    ":libs:network:connectivity:impl",
    ":libs:network:connectivity:public",

    ":libs:network:jwt",

    ":libs:permissions:bindings",
    ":libs:permissions:impl",
    ":libs:permissions:public",

    ":libs:quickresponse",
    ":libs:reporting",
    ":libs:search",
    ":libs:text-format",

    ":libs:vibrator:bindings",
    ":libs:vibrator:impl",
    ":libs:vibrator:public",

    ":libs:wire-canonical",

    // Services definition for app and lib access
    ":services:opencode",
    ":services:opencode-model",
    ":services:opencode-intents",
    ":services:opencode-solana",
    ":services:opencode-transport",
    ":services:opencode-client",
    ":services:opencode-compose",
    ":services:flipcash",
    ":services:flipcash:test-fixtures",
    ":services:flipcash-compose",
    ":services:flipcash-chat",
    ":services:flipcash-client",

    // common UI
    ":ui:biometrics",
    ":ui:core",
    ":ui:components",
    ":ui:navigation",
    ":ui:resources",
    ":ui:resources:test-fixtures",
    ":ui:scanner",
    ":ui:testing",
    ":ui:theme",

    // cross-platform shared core (Kotlin Multiplatform → Android + iOS XCFramework)
    ":kmp:shared-core",

    // 3rd party imported dependencies
    ":vendor:kik:scanner",
    ":vendor:tipkit:tipkit",
    ":vendor:tipkit:tipkit-m2",
)

// ---- Cross-module aggregation wiring (single source of truth) ----
// The root build script can no longer discover modules by iterating `subprojects`
// (Isolated Projects forbids it), so the module sets used for coverage and the
// aggregate unit-test task are derived here from the actual included projects and
// handed to the root project via extra properties. New modules are picked up
// automatically; only modules that break the usual conventions need to be listed
// in the small denylists below (their plugin type isn't knowable until project
// configuration, which IP forbids the root from inspecting).
// Only real modules, not the intermediate container projects that Gradle
// auto-creates for nested paths (e.g. `:apps:flipcash:shared`) — those have no
// build script and must not receive a `kover(project(...))` / test dependency.
// Modules converted to Kotlin Multiplatform (src/commonMain or src/androidMain). They expose
// `testAndroidHostTest`, not `testDebugUnitTest`, so a module converted in the desktop stack lands
// here by its layout instead of by an entry in kmpUnitTestModules.
val kmpLayoutModules = mutableSetOf<String>()
// Modules with none of the unit-test source sets their plugin compiles. The `flipcash.android.library`
// and `flipcash.kmp.app.library` conventions turn the unit-test variant off for these, so they have
// no `testDebugUnitTest` / `testAndroidHostTest` for `flipcashTestDebug` to depend on. The directory
// lists match `HostTestSources.kt` in build-logic; change them together. A name missing here leaves
// that module's tests out of `flipcashTestDebug` (silently skipped); a name only here fails it with
// "task not found". build-logic's HostTestSourcesDriftTest fails when the lists differ.
val androidUnitTestSourceDirs = listOf("test", "testDebug", "testRelease")
val kmpHostTestSourceDirs = listOf("androidHostTest", "androidUnitTest", "commonTest")
val noAndroidUnitTestSources = mutableSetOf<String>()
val noKmpHostTestSources = mutableSetOf<String>()
val includedProjectPaths = buildList {
    fun collect(descriptor: ProjectDescriptor) {
        val hasBuildScript = descriptor.projectDir.resolve("build.gradle.kts").exists() ||
            descriptor.projectDir.resolve("build.gradle").exists()
        if (descriptor.path != ":" && hasBuildScript) {
            add(descriptor.path)
            if (descriptor.projectDir.resolve("src/commonMain").exists() ||
                descriptor.projectDir.resolve("src/androidMain").exists()
            ) {
                kmpLayoutModules.add(descriptor.path)
            }
            fun hasAny(dirs: List<String>) = dirs.any { descriptor.projectDir.resolve("src/$it").exists() }
            if (!hasAny(androidUnitTestSourceDirs)) noAndroidUnitTestSources.add(descriptor.path)
            if (!hasAny(kmpHostTestSourceDirs)) noKmpHostTestSources.add(descriptor.path)
        }
        descriptor.children.forEach(::collect)
    }
    collect(rootProject)
}

// Coverage: every module under these paths applies a `flipcash.android.*`
// convention plugin (which pulls in Kover); :apps:flipcash:app applies Kover
// directly. The denylist holds the modules under those paths that have no Kover.
val koverPaths = listOf(":apps:flipcash", ":libs", ":ui", ":services:flipcash", ":services:opencode")
val nonKoverModules = setOf(
    ":apps:flipcash:benchmark",      // com.android.test — no Kover
    ":apps:flipcash:shared:ksp",     // pure-JVM helper — no Kover
)
val koverModules = includedProjectPaths.filter { path ->
    koverPaths.any { path == it || path.startsWith("$it:") } && path !in nonKoverModules
}

// Aggregate unit tests: :apps:flipcash, service modules, :libs (host-JVM cross-platform vector
// gates + pure-JVM lib tests), and :kmp. Android library modules expose `testDebugUnitTest`;
// KMP modules (`com.android.kotlin.multiplatform.library` + `withHostTest {}`) expose
// `testAndroidHostTest`; pure-JVM modules expose `test`; `:benchmark` is androidTest-only and the
// `:kmp:shared-core` umbrella has no tests of its own. Each entry matches itself and its children,
// not siblings that share a prefix: `:services:opencode` does not match `:services:opencode-model`,
// so the split-out opencode modules are listed on their own.
val unitTestPaths = listOf(
    ":apps:flipcash",
    ":services:flipcash",
    ":services:opencode",
    ":services:opencode-model",
    ":services:opencode-solana",
    ":libs",
    ":kmp",
)
val jvmUnitTestModules = setOf(":apps:flipcash:shared:ksp")
// KMP modules run their host tests via `testAndroidHostTest`, not `testDebugUnitTest`.
val kmpUnitTestModules = setOf(
    ":libs:codes:kikcode",
    ":libs:currency-math:discrete-curve",
    ":libs:encryption:base58",
    ":libs:encryption:sha256",
    ":libs:encryption:sha512",
    ":libs:encryption:hmac",
    ":libs:text-format",
    // ed25519's androidHostTest is a JNI vector test that needs a host-native lib
    // (macOS .dylib / Linux .so); it can't load on the Linux CI runner. Its ed25519.json
    // parity is gated via the iOS cinterop path (macOS) instead — so it's excluded here.
    ":libs:encryption:utils",
    ":libs:analytics-events",
    ":libs:reporting",
)
// ed25519 and mnemonic excluded: both pull in the JNI-backed Ed25519Kmp Android actual for their
// host vector tests, which can't load on the Linux CI runner (see kmpUnitTestModules). chat-cipher
// has no host test for the same reason, plus libsodium's Android binding; its vectors run on the
// iOS simulator in the SharedCore tests workflow and as a device test. device-link is the same:
// its protocol tests need libsodium, so they run on jvm and the iOS simulator.
val noUnitTestModules = setOf(
    ":apps:flipcash:benchmark",
    ":kmp:shared-core",
    ":libs:device-link",
    ":libs:encryption:chat-cipher",
    ":libs:encryption:ed25519",
    ":libs:encryption:mnemonic",
)
val unitTestCandidates = includedProjectPaths.filter { path ->
    unitTestPaths.any { path == it || path.startsWith("$it:") } && path !in noUnitTestModules
}
val kmpModules = unitTestCandidates.filter {
    it in kmpUnitTestModules || (it in kmpLayoutModules && it !in jvmUnitTestModules)
}
val kmpHostTestModules = kmpModules.filter { it !in noKmpHostTestSources }
val androidUnitTestModules = unitTestCandidates.filter {
    it !in jvmUnitTestModules && it !in kmpModules && it !in noAndroidUnitTestSources
}

// Forced dependency versions for the per-project configuration below. The
// version catalog isn't registered on projects yet at `beforeProject` time, so
// the coordinates are resolved here from the catalog's TOML (keeping them in sync
// with `gradle/libs.versions.toml`) and captured as plain strings.
val versionsToml = rootDir.resolve("gradle/libs.versions.toml").readText()
fun catalogVersion(key: String): String =
    Regex("""(?m)^\s*${Regex.escape(key)}\s*=\s*"([^"]+)"""")
        .find(versionsToml)?.groupValues?.get(1)
        ?: error("Version '$key' not found in gradle/libs.versions.toml")
val kotlinVersion = catalogVersion("kotlin")
val serializationVersion = catalogVersion("kotlinx-serialization")

// Per-project configuration that previously lived in the root build script's
// `allprojects { }` block, plus handing the aggregation lists above to the root
// project. Isolated Projects forbids a project (the root) configuring other
// projects, so this runs via the isolated `gradle.lifecycle.beforeProject` hook,
// which applies per-project setup to every project (including the root) without
// crossing project boundaries.
//
// The action is isolated (serialized), so it must not capture a reference to this
// settings script. Everything it needs is therefore copied into local `val`s in
// the block below — captured by value rather than via the script object.
run {
    val koverModulesForRoot = koverModules.toList()
    val androidUnitTestForRoot = androidUnitTestModules.toList()
    val jvmUnitTestForRoot = jvmUnitTestModules.toList()
    val kmpUnitTestForRoot = kmpHostTestModules.toList()
    val forcedDependencies = listOf(
        "org.jetbrains.kotlinx:kotlinx-serialization-core:$serializationVersion",
        "org.jetbrains.kotlinx:kotlinx-serialization-json:$serializationVersion",
        "org.jetbrains.kotlin:kotlin-metadata-jvm:$kotlinVersion",
    )
    // Robolectric reaches into JDK internals that the module system closes off by
    // default on Java 9+. From 4.17 it uses jdk.internal.access.SharedSecrets to set
    // up FileDescriptor, which throws IllegalAccessException on our Java 21 toolchain
    // unless that package is opened; the rest mirror Robolectric's own test config so
    // shadows that reflect into java.nio, java.text and the AWT font stack keep working.
    // This has to live here rather than in a convention plugin: :libs:encryption:utils
    // runs Robolectric from androidHostTest and applies the AGP/KMP plugins directly,
    // so no flipcash convention plugin sees it.
    // The service modules the Android app wires up directly (Hilt/Metro, Room, resources). They
    // and their subprojects (test fixtures) keep their app dependencies; everything else under
    // :services: is checked.
    val appFacingServices = setOf(
        ":services:flipcash",
        ":services:flipcash-compose",
        ":services:opencode",
        ":services:opencode-compose",
    )
    val robolectricJvmArgs = listOf(
        "--add-opens=java.base/java.lang=ALL-UNNAMED",
        "--add-opens=java.base/java.lang.reflect=ALL-UNNAMED",
        "--add-opens=java.base/java.io=ALL-UNNAMED",
        "--add-opens=java.base/java.net=ALL-UNNAMED",
        "--add-opens=java.base/java.nio=ALL-UNNAMED",
        "--add-opens=java.base/java.security=ALL-UNNAMED",
        "--add-opens=java.base/java.text=ALL-UNNAMED",
        "--add-opens=java.base/java.util=ALL-UNNAMED",
        "--add-opens=java.base/jdk.internal.access=ALL-UNNAMED",
        "--add-opens=java.desktop/java.awt.font=ALL-UNNAMED",
    )
    gradle.lifecycle.beforeProject {
        if (path == ":") {
            extra["flipcash.koverModules"] = koverModulesForRoot
            extra["flipcash.androidUnitTestModules"] = androidUnitTestForRoot
            extra["flipcash.jvmUnitTestModules"] = jvmUnitTestForRoot
            extra["flipcash.kmpUnitTestModules"] = kmpUnitTestForRoot
        }

        configurations.configureEach {
            exclude(mapOf("group" to "org.jetbrains.kotlin", "module" to "kotlin-stdlib-jdk7"))
            // material-icons-extended ships 11,105 classes (~36 MB) and is pulled transitively by
            // rinku-compose-ext even though it uses none of them. The 40 icons this app uses beyond
            // material-icons-core live in :ui:core.
            exclude(mapOf("group" to "org.jetbrains.compose.material", "module" to "material-icons-extended"))
            exclude(mapOf("group" to "androidx.compose.material", "module" to "material-icons-extended"))
            exclude(mapOf("group" to "androidx.compose.material", "module" to "material-icons-extended-android"))
            resolutionStrategy.force(*forcedDependencies.toTypedArray())
        }
        tasks.matching { task -> task.name.contains("kapt") }.configureEach {
            enabled = false
        }
        tasks.withType(org.gradle.api.tasks.testing.Test::class.java).configureEach {
            jvmArgs(robolectricJvmArgs)
        }
        // Every service module except the app-facing ones must stay free of apps/, ui/, DI,
        // Room, analytics and Firebase (ServiceBoundaryConventionPlugin). Applied after
        // evaluation, once the module's plugins block has put build-logic on its classpath.
        if (path.startsWith(":services:") && appFacingServices.none { path == it || path.startsWith("$it:") }) {
            afterEvaluate { pluginManager.apply("flipcash.service.boundary") }
        }
    }
}
