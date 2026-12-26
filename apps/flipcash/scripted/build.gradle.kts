plugins {
    id("flipcash.android.library")
    id("com.google.devtools.ksp")
    id("dagger.hilt.android.plugin")
}

android {
    namespace = "com.flipcash.app.e2e"
}

dependencies {
    implementation(libs.bundles.hilt)
    ksp(libs.bundles.hilt.compiler)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.grpc.inprocess)
    implementation(libs.grpc.stub)
    implementation(libs.grpc.protobuf.lite)
    implementation(libs.flipcash2.client.protocol)
    implementation(libs.ocp.client.protocol)
    implementation(project(":apps:flipcash:shared:authentication"))
    implementation(project(":apps:flipcash:shared:payments"))
    implementation(project(":libs:encryption:base58"))
    implementation(project(":libs:network:connectivity:bindings"))
    implementation(project(":services:opencode"))
    implementation(project(":services:flipcash"))

    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockk)
    testImplementation(project(":libs:currency-math:test-fixtures"))
}
