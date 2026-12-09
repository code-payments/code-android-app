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
// them together: a module whose test task is gone here but still listed there fails the aggregate
// task with "task not found".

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
