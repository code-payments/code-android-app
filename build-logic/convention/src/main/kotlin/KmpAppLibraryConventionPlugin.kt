import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import com.getcode.buildlogic.robolectric.useGradleResolvedRobolectricSdks
import com.getcode.buildlogic.testsources.KMP_HOST_TEST_SOURCE_DIRS
import com.getcode.buildlogic.testsources.hasTestSources
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.plugins.ExtensionAware
import org.gradle.api.tasks.testing.Test
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

/**
 * Convention plugin for app-layer KMP modules that build for Android and the desktop JVM only.
 *
 * Unlike `flipcash.kmp.library` it declares no Kotlin/Native targets: these modules sit on Android
 * and JVM libraries (gRPC, Room, DataStore, OkHttp) with no native counterpart. Because every target
 * is a JVM, `commonMain` sees the JDK, so code that only needs `java.*` moves there unchanged and
 * only `android.*` uses need an `expect`/`actual` or an interface.
 *
 * Applies:
 *   - `org.jetbrains.kotlin.multiplatform`
 *   - `com.android.kotlin.multiplatform.library`
 *   - `org.jetbrains.kotlin.plugin.serialization`
 *   - `org.jetbrains.kotlin.plugin.parcelize` -- generates Android parcel code for classes marked
 *     with `com.getcode.libs.parcelable.Parcelize`, the common stand-in in `:libs:parcelable`
 *
 * and declares:
 *   - `android` -- compileSdk and minSdk from the version catalog, host tests enabled with the same
 *     options `flipcash.android.library` sets on unit tests (only when the module has
 *     `androidHostTest`, `androidUnitTest` or `commonTest` sources)
 *   - `jvm` -- the desktop client
 *
 * The AGP KMP library target is single-variant: it has no `buildTypes` and no `BuildConfig`, so a
 * value that differed between debug and release must come from the app at runtime.
 *
 * Usage in a module's `build.gradle.kts`:
 * ```
 * plugins {
 *     alias(libs.plugins.flipcash.kmp.app.library)
 * }
 *
 * kotlin {
 *     android {
 *         namespace = "com.example"
 *     }
 * }
 * ```
 */
class KmpAppLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            with(pluginManager) {
                apply("org.jetbrains.kotlin.multiplatform")
                apply("com.android.kotlin.multiplatform.library")
                apply("org.jetbrains.kotlin.plugin.serialization")
                apply("org.jetbrains.kotlin.plugin.parcelize")
            }

            val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")
            val compileSdkVersion = libs.findVersion("android-compileSdk").get().requiredVersion.toInt()
            val compileSdkMinorVersion = libs.findVersion("android-compileSdkMinor").get().requiredVersion.toInt()
            val minSdkVersion = libs.findVersion("android-minSdk").get().requiredVersion.toInt()
            val javaVersion = libs.findVersion("android-java").get().requiredVersion
            // A module without host-test sources gets no host test, so `flipcashTestDebug` skips the
            // empty testAndroidHostTest pipeline. settings.gradle.kts leaves it out of that task.
            val hasHostTests = hasTestSources(KMP_HOST_TEST_SOURCE_DIRS)

            extensions.configure<KotlinMultiplatformExtension> {
                jvmToolchain {
                    languageVersion.set(JavaLanguageVersion.of(javaVersion))
                }

                (this as ExtensionAware).extensions.configure<KotlinMultiplatformAndroidLibraryTarget> {
                    compileSdk {
                        version = release(compileSdkVersion) {
                            minorApiLevel = compileSdkMinorVersion
                        }
                    }
                    minSdk = minSdkVersion
                    // The single-variant KMP target picks one build type of each Android-library
                    // dependency, and AGP defaults that to release. Prefer debug: the host tests run
                    // under `flipcashTestDebug` next to the Android modules' debug unit tests, and
                    // selecting release made that task build a second, release copy of every Android
                    // library a KMP module reaches (25 modules, compileReleaseKotlin included). The
                    // app still resolves the release variants for its own release build.
                    localDependencySelection {
                        selectBuildTypeFrom.set(listOf("debug", "release"))
                    }
                    // Hilt's KSP processors emit Java (factories, hilt_aggregated_deps), which the
                    // KMP Android target only compiles when Java compilation is enabled.
                    withJava()
                    if (hasHostTests) {
                        withHostTestBuilder {}.configure {
                            isReturnDefaultValues = true
                            isIncludeAndroidResources = true
                        }
                    }
                    compilerOptions {
                        jvmTarget.set(JvmTarget.fromTarget(javaVersion))
                    }
                }

                jvm {
                    compilerOptions {
                        jvmTarget.set(JvmTarget.fromTarget(javaVersion))
                    }
                }

                // KGP compiles the Java its KSP processors emit (Dagger factories) against
                // jvmMainCompileClasspath, which does not ask for a platform type. With debug and
                // release both selectable above, a library that publishes android and jvm variants
                // (libsodium bindings) is ambiguous there. Ask for jvm.
                project.configurations.matching { it.name == "jvmMainCompileClasspath" }.configureEach {
                    attributes.attribute(KotlinPlatformType.attribute, KotlinPlatformType.jvm)
                }

                compilerOptions {
                    optIn.addAll(
                        "kotlin.time.ExperimentalTime",
                        "kotlin.ExperimentalUnsignedTypes",
                        "kotlin.RequiresOptIn",
                        "kotlin.ExperimentalMultiplatform"
                    )
                    freeCompilerArgs.addAll(
                        "-Xexpect-actual-classes",
                        "-P",
                        "plugin:org.jetbrains.kotlin.parcelize:additionalAnnotation=com.getcode.libs.parcelable.Parcelize"
                    )
                }

                sourceSets.named("commonMain") {
                    dependencies {
                        implementation(libs.findLibrary("kotlinx-coroutines-core").get())
                    }
                }
                sourceSets.named("androidMain") {
                    dependencies {
                        implementation(libs.findLibrary("timber").get())
                    }
                }
                if (hasHostTests) {
                    sourceSets.named("androidHostTest") {
                        dependencies {
                            implementation(libs.findLibrary("kotlin-test-junit").get())
                            // Provides robolectric.properties, which pins the Robolectric SDK level.
                            implementation(project(":libs:test-utils"))
                        }
                    }
                }
                sourceSets.named("jvmTest") {
                    dependencies {
                        implementation(libs.findLibrary("kotlin-test-junit").get())
                    }
                }
            }

            tasks.withType<Test> {
                failOnNoDiscoveredTests.set(false)
                maxHeapSize = "2g"
            }
            // Only the Android host tests run under Robolectric; jvmTest has no use for the jars.
            useGradleResolvedRobolectricSdks { it.name.contains("AndroidHostTest") }
        }
    }
}
