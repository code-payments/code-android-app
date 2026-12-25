plugins {
    alias(libs.plugins.flipcash.android.feature)
}

android {
    namespace = "${Gradle.flipcashNamespace}.features.messenger"
}

// 229 test classes in one JVM make this the longest task of an all-modules unit-test run.
// Every other module is small enough that extra JVMs only add Robolectric startup. CI keeps one
// JVM: its 16 GB runner budgets four 2 GB test JVMs in total (ci.yml, "Run unit tests").
// A `--tests` run keeps one JVM too: each extra JVM pays its own startup (6 classes: 13.6 s vs 16.4 s).
// `-PunitTestForks=<n>` overrides all of it.
val filteredRun = gradle.startParameter.taskNames.any { it == "--tests" || it.startsWith("--tests=") }
tasks.withType<Test>().configureEach {
    maxParallelForks = providers.gradleProperty("unitTestForks").map(String::toInt)
        .orElse(if (filteredRun || providers.environmentVariable("CI").isPresent) 1 else 3)
        .get()
}

dependencies {
    implementation(project(":apps:flipcash:shared:analytics"))
    testImplementation(project(":apps:flipcash:shared:analytics:test-fixtures"))
    testImplementation(project(":libs:coroutines:test-fixtures"))
    implementation(project(":apps:flipcash:shared:blob"))
    implementation(project(":apps:flipcash:shared:bills"))
    implementation(project(":apps:flipcash:shared:blocklist"))
    implementation(project(":apps:flipcash:shared:chat"))
    implementation(project(":apps:flipcash:shared:chat-ui"))
    implementation(project(":apps:flipcash:shared:amount-entry"))
    implementation(project(":apps:flipcash:shared:appupdates"))
    implementation(project(":apps:flipcash:shared:common-ui"))
    implementation(project(":apps:flipcash:shared:contacts"))
    implementation(project(":apps:flipcash:shared:featureflags"))
    implementation(project(":apps:flipcash:shared:funding"))
    implementation(project(":libs:emojis"))
    implementation(project(":apps:flipcash:shared:menu"))
    implementation(project(":apps:flipcash:shared:payments"))
    // UserProfileDataSource, for the reactors sheet's cached-profile name resolution (decision 4).
    implementation(project(":apps:flipcash:shared:persistence:sources"))
    implementation(project(":apps:flipcash:shared:router"))
    implementation(project(":apps:flipcash:shared:session"))
    implementation(project(":apps:flipcash:shared:shareable"))
    implementation(project(":apps:flipcash:shared:tokens"))
    implementation(project(":apps:flipcash:shared:userflags"))
    implementation(project(":libs:vibrator:bindings"))
    implementation(project(":libs:messaging"))
    // LocalNetworkObserver, for the receive bill's wait on connectivity.
    implementation(project(":libs:network:connectivity:public"))
    implementation(project(":libs:reporting"))
    implementation(project(":services:flipcash"))
    implementation(project(":services:opencode"))
    implementation(project(":libs:datetime"))
    implementation(libs.compose.paging)
    implementation(libs.google.pay.compose.button)
    // ProcessLifecycleOwner, for re-asking about a claimable card on every foreground edge.
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.bundles.haze)
    // Stored link previews (PersistedLinkCardMemory) are JSON.
    implementation(libs.kotlinx.serialization.json)
    // HttpUrl parses and normalises outside links (WebLinks).
    implementation(libs.okhttp)

    testImplementation(libs.bundles.unit.testing)
    testImplementation(libs.mockito.kotlin)
    // A TLS MockWebServer, to see headers as OkHttp really sends and receives them (WebLinkLookupTest).
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.tls)
    testImplementation(libs.robolectric)
    testImplementation(libs.coil3.core)
    testImplementation(libs.androidx.paging.testing)
}
