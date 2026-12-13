plugins {
    alias(libs.plugins.flipcash.android.feature)
}

android {
    namespace = "${Gradle.flipcashNamespace}.shared.appsettings"
}

dependencies {
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)

    implementation(project(":ui:biometrics"))
    // AppearanceStore migrates the retired Labs Appearance option through FeatureFlagController.
    api(project(":apps:flipcash:shared:featureflags"))

    implementation(libs.androidx.datastore)

    testImplementation(kotlin("test"))
    testImplementation(libs.bundles.unit.testing)
    testImplementation(libs.robolectric)
    testImplementation(project(":libs:coroutines:test-fixtures"))
}
