import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.BuildConfigField
import com.bugsnag.gradle.dsl.debug
import com.bugsnag.gradle.dsl.release
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.parcelize")
    id("com.google.devtools.ksp")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("dagger.hilt.android.plugin")
    alias(libs.plugins.google.services)
    alias(libs.plugins.flipcash.robolectric.sdks)
    alias(libs.plugins.firebase.perf)
    alias(libs.plugins.bugsnag.gradle)
    alias(libs.plugins.secrets)
    id("org.jetbrains.kotlin.plugin.compose")
    alias(libs.plugins.kover)
    alias(libs.plugins.androidx.baselineprofile)
}

fun gitVersionCode(): Int {
    val result = providers.exec {
        commandLine("git", "rev-list", "--count", "HEAD")
    }.standardOutput.asText.get().trim()
    return result.toInt().also { println("VersionCode $it") }
}

// Bugsnag joins an uploaded mapping file to an incoming event on build UUID, falling back
// to applicationId + versionName + versionCode. Neither side was supplying one: the Gradle
// plugin emits the UUID as a string resource that bugsnag-android never reads (it looks for
// manifest meta-data only) and that resource shrinking strips anyway, and the mapping upload
// omits `build-uuid` unless it is set on the upload task below. The commit SHA gives both
// sides the same value — the app build and the upload task run against the same HEAD in the
// release workflow — and going through the manifest keeps it out of the shrinker's reach.
// Lazy, and wired only into non-debug variants (see onVariants below): Bugsnag is disabled for
// debug, and reading the SHA while configuring changed the debug manifest and invalidated the
// configuration cache on every commit.
val bugsnagBuildId: Provider<String> = providers.exec {
    commandLine("git", "rev-parse", "HEAD")
}.standardOutput.asText.map { it.trim() }

val contributorsSigningConfig = ContributorsSignatory(rootDir)
val appNamespace = "${Gradle.flipcashNamespace}.app.android"

val skipExpensiveReleaseTasks = providers.gradleProperty("skipExpensiveReleaseTasks")
    .orElse("false").get().toBooleanStrict()

android {
    // static namespace
    namespace = appNamespace
    compileSdk {
        version = release(libs.versions.android.compileSdk.get().toInt()) {
            minorApiLevel = libs.versions.android.compileSdkMinor.get().toInt()
        }
    }

    defaultConfig {
        versionCode = Packaging.Flipcash.versionCode ?: gitVersionCode()
        versionName = Packaging.Flipcash.versionName
        applicationId = appNamespace
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        testInstrumentationRunner = "com.flipcash.app.e2e.ScriptedTestRunner"

        buildConfigField("String", "VERSION_NAME", "\"${Packaging.Flipcash.versionName}\"")
        buildConfigField("String", "MIXPANEL_API_KEY", "\"${tryReadProperty(rootProject.rootDir, "MIXPANEL_API_KEY")}\"")
        buildConfigField("Boolean", "NOTIFY_ERRORS", "false")

        manifestPlaceholders["BUGSNAG_API_KEY"] = tryReadProperty(rootProject.rootDir, "BUGSNAG_API_KEY")
    }

    signingConfigs {
        create("contributors") {
            storeFile = contributorsSigningConfig.keystore
            storePassword = contributorsSigningConfig.keystorePassword
            keyAlias = contributorsSigningConfig.keyAlias
            keyPassword = contributorsSigningConfig.keyPassword
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
        resValues = true
    }

    buildTypes {
        getByName("release") {
            resValue("string", "applicationId", appNamespace)
            buildConfigField("Boolean", "NOTIFY_ERRORS", "true")
            isMinifyEnabled = !skipExpensiveReleaseTasks
            isShrinkResources = !skipExpensiveReleaseTasks
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        getByName("debug") {
            resValue("string", "applicationId", appNamespace)
            buildConfigField(
                "Boolean",
                "NOTIFY_ERRORS",
                tryReadProperty(rootProject.rootDir, "NOTIFY_ERRORS", "false")
            )
            signingConfig = signingConfigs.getByName("contributors")

            val debugMinifyEnabled = tryReadProperty(rootProject.rootDir, "DEBUG_MINIFY", "false").toBooleanStrictOrNull() ?: false
            isMinifyEnabled = debugMinifyEnabled
            isShrinkResources = debugMinifyEnabled

            if (debugMinifyEnabled) {
                proguardFiles(
                    getDefaultProguardFile("proguard-android-optimize.txt"),
                    "proguard-rules.pro"
                )
            }
        }
        create("benchmark") {
            initWith(getByName("debug"))
            isDebuggable = false
            signingConfig = signingConfigs.getByName("contributors")
            matchingFallbacks += listOf("debug")
        }
    }

    lint {
        checkReleaseBuilds = false
        checkDependencies = true
        baseline = file("lint-baseline.xml")
    }

    compileOptions {
        sourceCompatibility(libs.versions.android.java.get())
        targetCompatibility(libs.versions.android.java.get())
        isCoreLibraryDesugaringEnabled = true
    }

    packaging {
        resources.excludes += setOf("**/*.proto", "META-INF/LICENSE.md", "META-INF/LICENSE-notice.md", "META-INF/versions/9/OSGI-INF/MANIFEST.MF")
    }
}

configurations.all {
    // Crashlytics SDK is pulled transitively via firebase-bom but we use Bugsnag
    // for error reporting. Without the Crashlytics Gradle plugin the SDK crashes
    // at startup due to a missing build ID resource.
    exclude(group = "com.google.firebase", module = "firebase-crashlytics")
}

bugsnag {
    variants {
        release {
            autoCreateBuild = true
        }
        debug {
            enabled = false
        }
    }
}

// The build UUID goes on the mapping upload and generated build-id tasks, not through `buildUuid`
// in the block above. That property feeds `create-build`, which rejects `--build-uuid` in
// bugsnag-cli 3.10.x. Setting it on `bugsnagGenerateReleaseBuildId` as well replaces the plugin's
// default `UUID.randomUUID()` with the deterministic commit SHA so `bugsnag_android_build_uuid.xml`
// stays stable across runners and `:apps:flipcash:app:minifyReleaseWithR8` can hit Gradle's build
// cache. Both tasks are internal to the plugin, hence the lookup by task name.
tasks.matching {
    it.name == "bugsnagUploadReleaseProguardMapping" || it.name == "bugsnagGenerateReleaseBuildId"
}.configureEach {
    @Suppress("UNCHECKED_CAST")
    val buildUuid = javaClass.getMethod("getBuildUuid").invoke(this) as Property<String>
    buildUuid.set(bugsnagBuildId)
}

// The plugin extracts bugsnag-cli to a java.io.tmpdir temp file during configuration and
// stores that absolute path on each CLI task. A configuration cache entry restored on another
// machine (CI caches .gradle/configuration-cache across runs) points at a file that no longer
// exists, and the task fails with "A problem occurred starting process '/tmp/bugsnag-cli…'".
// Opting these tasks out keeps Gradle from storing entries for builds that run them.
// BugsnagCliTask is internal to the plugin, hence the lookup by superclass name.
tasks.matching { task ->
    generateSequence<Class<*>>(task.javaClass) { it.superclass }
        .any { it.name == "com.bugsnag.gradle.BugsnagCliTask" }
}.configureEach {
    notCompatibleWithConfigurationCache("bugsnag-cli path is a temp file extracted at configuration time")
}

composeCompiler {
    // Isolated Projects-safe root access (see AndroidLibraryComposeConventionPlugin).
    stabilityConfigurationFiles.add(
        isolated.rootProject.projectDirectory.file("compose_compiler_config.conf")
    )
}

kotlin {
    jvmToolchain {
        languageVersion.set(JavaLanguageVersion.of(libs.versions.android.java.get()))
    }

    compilerOptions {
        jvmTarget.set(JvmTarget.fromTarget(libs.versions.android.java.get()))
        optIn.addAll(
            "kotlin.time.ExperimentalTime",
            "kotlin.ExperimentalUnsignedTypes",
            "kotlin.RequiresOptIn"
        )
    }
}

// Fails when an asset the app can't start without is missing from the merged assets. A library on
// the KMP android target drops its assets unless it sets `androidResources { enable = true }`, and
// that build still succeeds: :libs:currency-math lost its curve tables that way in #1894, and every
// launch crashed (Bugsnag 6aadeebd).
abstract class CheckPackagedAssets : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val assetsDir: DirectoryProperty

    @get:Input
    abstract val required: ListProperty<String>

    @TaskAction
    fun check() {
        val dir = assetsDir.get().asFile
        val missing = required.get().filterNot { dir.resolve(it).isFile }
        if (missing.isNotEmpty()) {
            throw GradleException("Merged assets in $dir are missing: ${missing.joinToString()}")
        }
    }
}

// Expose Compose testTags as resource-ids (for UiAutomator/Maestro/baseline-profile
// generation) on every variant EXCEPT the shipping `release` — keeps internal ids like
// `seed_input_field` out of the production wallet build. Read in App.kt as
// BuildConfig.UI_TESTABLE. Refs Bugsnag 6a46563b.
androidComponents {
    onVariants { variant ->
        if (variant.buildType == "debug") {
            variant.manifestPlaceholders.put("BUGSNAG_BUILD_UUID", "debug")
        } else {
            variant.manifestPlaceholders.put("BUGSNAG_BUILD_UUID", bugsnagBuildId)
        }

        variant.buildConfigFields?.put(
            "UI_TESTABLE",
            BuildConfigField(
                "boolean",
                (variant.name != "release").toString(),
                "testTags exposed as resource-ids; false only for shipping release",
            ),
        )

        val checkCurveAssets = tasks.register<CheckPackagedAssets>(
            "check${variant.name.replaceFirstChar { it.uppercase() }}CurveAssets",
        ) {
            assetsDir.set(variant.artifacts.get(SingleArtifact.ASSETS))
            required.set(listOf("discrete_pricing_table.bin", "discrete_cumulative_table.bin"))
        }
        if (variant.name == "release") {
            tasks.matching { it.name == "bundleRelease" || it.name == "assembleRelease" }
                .configureEach { dependsOn(checkCurveAssets) }
        }
    }
}

dependencies {
    implementation(project(":apps:flipcash:core-ui"))
    implementation(project(":apps:flipcash:card-expand"))
    implementation(libs.bundles.haze)
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.jar"))))
    // KMP shared core — consumed transitively via :libs:encryption:base58 but declared
    // explicitly so the app's own code can reference com.flipcash.shared.* directly.
    implementation(project(":kmp:shared-core"))
    implementation(project(":services:flipcash-compose"))

    implementation(project(":apps:flipcash:core"))
    implementation(project(":apps:flipcash:shared:accesskey"))
    implementation(project(":apps:flipcash:shared:bills"))
    implementation(project(":apps:flipcash:shared:analytics"))
    implementation(project(":apps:flipcash:shared:appsettings"))
    implementation(project(":apps:flipcash:shared:appupdates"))
    implementation(project(":apps:flipcash:shared:authentication"))
    implementation(project(":apps:flipcash:shared:bill-customization"))
    implementation(project(":apps:flipcash:shared:featureflags"))
    implementation(project(":apps:flipcash:shared:userflags"))
    implementation(project(":apps:flipcash:shared:router"))
    implementation(project(":apps:flipcash:shared:session"))
    implementation(project(":apps:flipcash:shared:google-play-billing"))
    implementation(project(":apps:flipcash:shared:region-selection:core"))
    implementation(project(":apps:flipcash:shared:region-selection:ui"))
    implementation(project(":apps:flipcash:shared:contacts"))
    implementation(project(":apps:flipcash:shared:common-ui"))
    implementation(project(":apps:flipcash:shared:notifications"))
    implementation(project(":apps:flipcash:shared:chat"))
    implementation(project(":apps:flipcash:shared:chat-ui"))
    debugImplementation(project(":apps:flipcash:shared:persistence:sources"))
    implementation(project(":apps:flipcash:shared:onramp:coinbase"))
    implementation(project(":apps:flipcash:shared:onramp:deeplinks"))
    implementation(libs.phantom.connect) {
        exclude(group = "com.ionspin.kotlin", module = "multiplatform-crypto-libsodium-bindings-android-debug")
    }
    implementation(project(":apps:flipcash:shared:funding"))
    implementation(project(":apps:flipcash:shared:permissions"))
    implementation(project(":apps:flipcash:shared:phone"))
    implementation(project(":apps:flipcash:shared:shareable"))
    implementation(project(":apps:flipcash:shared:invite"))
    implementation(project(":apps:flipcash:shared:tipping"))
    implementation(project(":apps:flipcash:shared:tokens"))
    implementation(project(":apps:flipcash:shared:transaction-history"))
    implementation(project(":apps:flipcash:shared:web"))
    implementation(project(":apps:flipcash:shared:workers"))
    implementation(project(":apps:flipcash:features:login"))
    implementation(project(":apps:flipcash:features:purchase"))
    implementation(project(":apps:flipcash:features:scanner"))
    implementation(project(":apps:flipcash:features:cash"))
    implementation(project(":apps:flipcash:features:balance"))
    implementation(project(":apps:flipcash:features:menu"))
    implementation(project(":apps:flipcash:features:lab"))
    implementation(project(":apps:flipcash:features:device-logs"))
    implementation(project(":apps:flipcash:features:notification-status"))
    implementation(project(":apps:flipcash:features:appupdates"))
    implementation(project(":apps:flipcash:features:deposit"))
    implementation(project(":apps:flipcash:features:myaccount"))
    implementation(project(":apps:flipcash:features:backupkey"))
    implementation(project(":apps:flipcash:features:shareapp"))
    implementation(project(":apps:flipcash:features:withdrawal"))
    implementation(project(":apps:flipcash:features:contact-verification"))
    implementation(project(":apps:flipcash:features:tokens"))
    implementation(project(":apps:flipcash:features:transactions"))
    implementation(project(":apps:flipcash:features:bill-customization"))
    implementation(project(":apps:flipcash:features:currency-creator"))
    implementation(project(":apps:flipcash:features:messenger"))
    implementation(project(":apps:flipcash:features:invite"))
    implementation(project(":apps:flipcash:features:discovery"))
    implementation(project(":apps:flipcash:features:search"))
    implementation(project(":apps:flipcash:features:user-profile"))
    implementation(project(":apps:flipcash:features:userflags"))
    implementation(project(":apps:flipcash:features:chat-list"))
    implementation(project(":apps:flipcash:features:tipping"))

    implementation(project(":libs:crypto:solana"))
    implementation(project(":libs:datetime"))
    implementation(project(":libs:locale:bindings"))
    implementation(project(":libs:logging"))
    implementation(project(":libs:logging:grpc"))
    implementation(project(":libs:vibrator:bindings"))
    implementation(project(":libs:currency"))
    implementation(project(":libs:messaging"))
    implementation(project(":libs:network:connectivity:bindings"))
    implementation(project(":libs:permissions:bindings"))
    implementation(project(":libs:quickresponse"))
    implementation(project(":ui:biometrics"))
    implementation(project(":ui:components"))
    implementation(project(":ui:navigation"))
    implementation(project(":ui:scanner"))
    implementation(project(":ui:resources"))
    implementation(project(":ui:theme"))

    coreLibraryDesugaring(libs.android.desugaring)

    //standard libraries
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.core)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.work)
    implementation(libs.androidx.webkit)
    // Resources only: Theme.Code in res/values/themes.xml extends Theme.AppCompat.
    implementation(libs.androidx.appcompat)

    //hilt dependency injection
    implementation(libs.hilt.android)
    implementation(libs.hilt.worker)
    ksp(libs.hilt.android.compiler)
    ksp(libs.hilt.compiler)

    androidTestImplementation(libs.hilt.android)
    androidTestImplementation(libs.hilt.android.test)
    kspAndroidTest(libs.hilt.android.compiler)
    testImplementation(libs.hilt.android.test)
    kspTest(libs.hilt.android.compiler)

    androidTestImplementation(libs.mockk)

    //Jetpack compose
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    debugImplementation(libs.compose.ui.tools)

    // Scripted UI e2e (debug only): the in-process server speaks the generated service
    // definitions, so the debug build sees the protocol jars and the two service modules.
    debugImplementation(libs.grpc.inprocess)
    debugImplementation(libs.grpc.stub)
    debugImplementation(libs.grpc.protobuf.lite)
    debugImplementation(libs.flipcash2.client.protocol)
    debugImplementation(libs.ocp.client.protocol)
    debugImplementation(project(":services:opencode"))
    debugImplementation(project(":services:flipcash"))
    testDebugImplementation(libs.grpc.inprocess)
    testDebugImplementation(libs.grpc.stub)
    testDebugImplementation(libs.grpc.protobuf.lite)
    testDebugImplementation(libs.flipcash2.client.protocol)
    testDebugImplementation(libs.ocp.client.protocol)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.testing.androidx.compose.test.junit4)
    androidTestImplementation(libs.testing.androidx.test.rules)
    debugImplementation(libs.testing.compose.uiTestManifest)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material)
    implementation(libs.compose.material.icons.core)
    implementation(libs.compose.activities)
    implementation(libs.compose.view.models)

    implementation(libs.androidx.activity)

    implementation(libs.androidx.browser)

    implementation(libs.androidx.camerax.lifecycle)

    implementation(libs.slf4j)
    implementation(libs.grpc.android)

    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.analytics)
    implementation(libs.firebase.messaging)

    implementation(libs.mixpanel)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.espresso.core)
    androidTestImplementation(libs.espresso.contrib) {
        exclude(module = "protobuf-lite")
    }
    androidTestImplementation(libs.espresso.intents)

    implementation(libs.timber)
    implementation(libs.bugsnag)

    implementation(libs.androidx.profileinstaller)
    // Consumes the generated baseline profile from the benchmark module and packages it
    // into the APK (assets/dexopt/baseline.prof). Refs Bugsnag 6a46563b.
    baselineProfile(project(":apps:flipcash:benchmark"))

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockk)
    testImplementation(libs.robolectric)
    testImplementation(project(":apps:flipcash:startup-contract"))
}
