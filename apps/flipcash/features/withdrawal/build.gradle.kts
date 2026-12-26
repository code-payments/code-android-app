plugins {
    alias(libs.plugins.flipcash.android.feature)
}

android {
    namespace = "${Gradle.flipcashNamespace}.features.withdrawal"
}

// withdraw_v2.json is read from the repo's canonical test-vectors/ rather than copied in.
androidComponents {
    onVariants { variant ->
        val vectors = rootProject.file("test-vectors").path
        variant.hostTests.values.forEach { it.sources.resources?.addStaticSourceDirectory(vectors) }
    }
}

dependencies {
    // The preview activity renders under the production theme; tests assert against its tokens.
    debugImplementation(project(":apps:flipcash:shared:theme"))
    testImplementation(project(":apps:flipcash:shared:theme"))
    androidTestImplementation(project(":apps:flipcash:shared:theme"))

    testImplementation(kotlin("test"))
    testImplementation(libs.bundles.unit.testing)
    testImplementation(project(":ui:resources:test-fixtures"))
    testImplementation(libs.bundles.compose.ui.testing)
    testImplementation(project(":libs:currency-math:test-fixtures"))
    // The live-funding tests build the real `WithdrawalFunding`, which takes the currency preference controller.
    testImplementation(project(":apps:flipcash:shared:region-selection:core"))

    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.testing.androidx.compose.test.junit4)

    implementation(project(":apps:flipcash:shared:amount-entry"))
    implementation(project(":apps:flipcash:shared:featureflags"))
    implementation(project(":apps:flipcash:shared:transaction-history"))
    implementation(project(":apps:flipcash:shared:analytics"))
    implementation(project(":apps:flipcash:shared:tokens"))
    implementation(project(":apps:flipcash:shared:userflags"))
    implementation(project(":apps:flipcash:shared:payments"))
    implementation(project(":libs:messaging"))

    implementation(project(":services:flipcash"))

}
