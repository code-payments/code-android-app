plugins {
    `kotlin-dsl`
}

group = "com.getcode.buildlogic"

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    compileOnly(libs.android.gradle.plugin)
    compileOnly(libs.kotlin.gradle.plugin)
    compileOnly(libs.ksp.gradle.plugin)
    compileOnly(libs.hilt.gradle.plugin)
    compileOnly(libs.compose.compiler.gradle.plugin)
    compileOnly(libs.kotlin.serialization.gradle.plugin)
    compileOnly(libs.kover.gradle.plugin)

    implementation(libs.tomlj)

    testImplementation(kotlin("test-junit"))
}

// HostTestSourcesDriftTest reads the root settings script; declare it so an edit there reruns the test.
tasks.test {
    inputs.file(rootDir.resolve("../settings.gradle.kts"))
        .withPathSensitivity(PathSensitivity.NONE)
        .withPropertyName("rootSettingsScript")
}

gradlePlugin {
    plugins {
        register("androidLibrary") {
            id = "flipcash.android.library"
            implementationClass = "AndroidLibraryConventionPlugin"
        }
        register("androidLibraryCompose") {
            id = "flipcash.android.library.compose"
            implementationClass = "AndroidLibraryComposeConventionPlugin"
        }
        register("androidFeature") {
            id = "flipcash.android.feature"
            implementationClass = "AndroidFeatureConventionPlugin"
        }
        register("androidEd25519Shadow") {
            id = "flipcash.android.ed25519.shadow"
            implementationClass = "AndroidEd25519ShadowConventionPlugin"
        }
        register("kmpLibrary") {
            id = "flipcash.kmp.library"
            implementationClass = "KmpLibraryConventionPlugin"
        }
        register("kmpAppLibrary") {
            id = "flipcash.kmp.app.library"
            implementationClass = "KmpAppLibraryConventionPlugin"
        }
        register("kmpJs") {
            id = "flipcash.kmp.js"
            implementationClass = "KmpJsConventionPlugin"
        }
        register("kmpApple") {
            id = "flipcash.kmp.apple"
            implementationClass = "KmpAppleConventionPlugin"
        }
        register("kmpTestFixtures") {
            id = "flipcash.kmp.test.fixtures"
            implementationClass = "KmpTestFixturesConventionPlugin"
        }
        register("robolectricSdks") {
            id = "flipcash.robolectric.sdks"
            implementationClass = "RobolectricSdksConventionPlugin"
        }
        register("serviceBoundary") {
            id = "flipcash.service.boundary"
            implementationClass = "ServiceBoundaryConventionPlugin"
        }
        register("colourLiterals") {
            id = "flipcash.colour.literals"
            implementationClass = "ColourLiteralsConventionPlugin"
        }
        register("analyticsCatalogue") {
            id = "flipcash.analytics.catalogue"
            implementationClass = "AnalyticsCatalogueConventionPlugin"
        }
    }
}
