buildscript {
    repositories {
        google()
        // Google's Central mirror; see dependencyResolutionManagement in settings.gradle.kts.
        maven(url = "https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
        // JitPack only ever serves its own coordinate namespaces. Without this filter it
        // is queried for every artifact, and because it sits ahead of repo.gradle.org a
        // transient JitPack timeout fails the build before the tooling API is ever looked
        // for where it actually lives.
        maven(url = "https://jitpack.io") {
            content {
                includeGroupByRegex("com\\.github\\..*")
                includeGroupByRegex("com\\.gitlab\\..*")
                includeGroupByRegex("com\\.bitbucket\\..*")
            }
        }
        maven(url = "https://repo.gradle.org/gradle/libs-releases")
    }

    dependencies {
        // needed at configuration time by :libs:emojis build script
        classpath(libs.kotlinx.serialization.json)
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.parcelize) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.ksp) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.jetbrains.compose) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.metro) apply false
    alias(libs.plugins.google.services) apply false
    alias(libs.plugins.firebase.perf) apply false
    alias(libs.plugins.bugsnag.gradle) apply false
    alias(libs.plugins.secrets) apply false
    alias(libs.plugins.androidx.room) apply false
    alias(libs.plugins.screenshot) apply false
    alias(libs.plugins.kover)
    // KMP modules: shared-core umbrella + libs/* pilots
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.android.kotlin.multiplatform.library) apply false
    alias(libs.plugins.kmmbridge) apply false
    // `checkColourLiterals`: fails on colour literals outside ui/theme (light mode, PR 16).
    id("flipcash.colour.literals")
}

// NOTE: The per-project `allprojects { }` configuration that used to live here
// (kotlin-stdlib-jdk7 exclusion, serialization/metadata version forcing, and
// disabling stray kapt tasks) has moved to `settings.gradle.kts` as a
// `gradle.lifecycle.beforeProject { }` hook. Isolated Projects forbids the root
// project from configuring other projects, and that hook is its isolated
// replacement.

// `clean` comes from lifecycle-base and deletes the root build directory. Registering it by hand
// collides with Kotlin/JS (`flipcash.kmp.js`), which applies lifecycle-base to the root project
// for its Node and npm setup.
pluginManager.apply(LifecycleBasePlugin::class)

// ---- Coverage aggregation (Kover) ----
// The set of modules whose coverage is merged is computed in `settings.gradle.kts`
// (from the actual included projects) and handed over via this extra property,
// because Isolated Projects forbids the root from discovering them by iterating
// `subprojects`. `kover(project(path))` is just a dependency edge, which IP allows.
@Suppress("UNCHECKED_CAST")
val koverModules = rootProject.extra["flipcash.koverModules"] as List<String>

dependencies {
    koverModules.forEach { kover(project(it)) }
}

// ---- Aggregate unit-test task ----
// Replaces a `subprojects { afterEvaluate { rootProject.tasks... } }` wiring that
// Isolated Projects forbids. The module lists come from `settings.gradle.kts`; the
// task depends on each module's test task by *path* — a lazy, cross-project-safe
// dependency that never configures the other project at configuration time.
// Android modules expose `testDebugUnitTest`; KMP modules expose `testAndroidHostTest`;
// pure-JVM modules expose `test`.
@Suppress("UNCHECKED_CAST")
val androidUnitTestModules = rootProject.extra["flipcash.androidUnitTestModules"] as List<String>
@Suppress("UNCHECKED_CAST")
val jvmUnitTestModules = rootProject.extra["flipcash.jvmUnitTestModules"] as List<String>
@Suppress("UNCHECKED_CAST")
val kmpUnitTestModules = rootProject.extra["flipcash.kmpUnitTestModules"] as List<String>

tasks.register("flipcashTestDebug") {
    description = "Run testDebug for all Flipcash modules"
    dependsOn(androidUnitTestModules.map { "$it:testDebugUnitTest" })
    dependsOn(jvmUnitTestModules.map { "$it:test" })
    dependsOn(kmpUnitTestModules.map { "$it:testAndroidHostTest" })
    // build-logic's own tests, which cover the analytics catalogue generator.
    dependsOn(gradle.includedBuild("build-logic").task(":convention:test"))
    // EVENTS.md is generated from events.toml but checked in; fail when someone edits one alone.
    dependsOn(":libs:analytics-events:checkAnalyticsEventsPage")
    // The app's merged assets still carry the files it needs to start, such as the curve tables.
    dependsOn(":apps:flipcash:app:checkDebugCurveAssets")
    // Fails on colour literals outside ui/theme (-Pflipcash.colourLiterals.strict=false only warns).
    dependsOn("checkColourLiterals")
}

// ---- CI shards of flipcashTestDebug ----
// The pull_request "Unit tests" job runs `flipcashTestShard1..N` in parallel instead of
// `flipcashTestDebug`. `.github/ci/unit-test-shards.txt` assigns each module's test task and each
// extra check to one shard; `scripts/ci/check-unit-test-shards.py` fails CI when a task is in no
// shard or in two. Entries for modules that no longer have a test task are skipped here (so a stale
// line cannot break an unrelated build) and reported by that script.
val unitTestShardAssignments: Map<Int, List<String>> = providers
    .fileContents(layout.projectDirectory.file(".github/ci/unit-test-shards.txt"))
    .asText
    .orElse("")
    .get()
    .lineSequence()
    .map { it.substringBefore('#').trim() }
    .filter { it.isNotEmpty() }
    .map { it.split(Regex("\\s+")) }
    .filter { it.size == 2 && it[0].toIntOrNull() != null }
    .groupBy({ it[0].toInt() }, { it[1] })
val unitTestTaskNameByModule: Map<String, String> =
    androidUnitTestModules.associateWith { "testDebugUnitTest" } +
        jvmUnitTestModules.associateWith { "test" } +
        kmpUnitTestModules.associateWith { "testAndroidHostTest" }
unitTestShardAssignments.forEach { (shard, keys) ->
    tasks.register("flipcashTestShard$shard") {
        description = "CI shard $shard of flipcashTestDebug (see .github/ci/unit-test-shards.txt)"
        keys.forEach { key ->
            when (key) {
                "extra:build-logic-tests" ->
                    dependsOn(gradle.includedBuild("build-logic").task(":convention:test"))
                "extra:analytics-events-page" -> dependsOn(":libs:analytics-events:checkAnalyticsEventsPage")
                "extra:curve-assets" -> dependsOn(":apps:flipcash:app:checkDebugCurveAssets")
                "extra:colour-literals" -> dependsOn("checkColourLiterals")
                // jsNodeTest, kotlinStorePackageLock and generateEmojiList are CLI-level tasks that
                // exist per module; scripts/ci/unit-test-shard-args.sh adds them to this shard's command.
                "extra:js-node-tests" -> Unit
                else -> unitTestTaskNameByModule[key]?.let { dependsOn("$key:$it") }
            }
        }
    }
}
