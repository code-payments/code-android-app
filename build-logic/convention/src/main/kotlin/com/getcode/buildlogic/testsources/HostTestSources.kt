package com.getcode.buildlogic.testsources

import com.android.build.api.variant.AndroidComponentsExtension
import com.android.build.api.variant.HasHostTestsBuilder
import com.android.build.api.variant.HostTestBuilder
import org.gradle.api.Project

// Without these checks, a module with only `src/main` still runs the whole unit-test pipeline
// (Hilt sync, resource packaging, an empty test task) under `flipcashTestDebug`. The configuration
// cache records the existence checks, so adding a test directory brings the test task back.
//
// settings.gradle.kts repeats both lists to leave these modules out of `flipcashTestDebug`. Change
// them together. A name only in settings fails the aggregate task with "task not found"; a name
// only here keeps the module's test task but drops it from `flipcashTestDebug`, so its tests are
// silently skipped on a green build. HostTestSourcesDriftTest fails when the lists differ.

/** Source sets that feed an Android library's `testDebugUnitTest`. */
internal val ANDROID_UNIT_TEST_SOURCE_DIRS = listOf("test", "testDebug", "testRelease")

/** Source sets that feed a KMP Android target's `testAndroidHostTest`. */
internal val KMP_HOST_TEST_SOURCE_DIRS = listOf("androidHostTest", "androidUnitTest", "commonTest")

internal fun Project.hasTestSources(sourceDirs: List<String>): Boolean =
    sourceDirs.any { projectDir.resolve("src/$it").exists() }

/** Turns off an Android library's unit-test variant when it has no [ANDROID_UNIT_TEST_SOURCE_DIRS]. */
internal fun Project.disableUnitTestsWithoutSources() {
    if (hasTestSources(ANDROID_UNIT_TEST_SOURCE_DIRS)) return
    extensions.getByType(AndroidComponentsExtension::class.java).beforeVariants { variant ->
        (variant as? HasHostTestsBuilder)?.hostTests?.get(HostTestBuilder.UNIT_TEST_TYPE)?.enable = false
    }
}
