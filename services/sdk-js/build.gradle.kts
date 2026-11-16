// The Node SDK (`@flipcash/sdk`): a thin @JsExport facade over :services:flipcash-client and
// :services:opencode-client, with the payment policy that gates every send. JS-only: everything it
// wraps is common code, and only this module touches Node APIs (process.env, fs, grpc-js through
// :services:opencode-transport's NodeGrpcTransport), so a browser build stays possible later.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.flipcash.kmp.js)
    alias(libs.plugins.flipcash.kmp.test.fixtures)
}

// The facade's event tests replay flipcash-client's recorded protobuf-java stream responses.
val stageTestVectors = tasks.register<Sync>("stageTestVectors") {
    from(rootProject.layout.projectDirectory.file("services/flipcash-client/src/commonTest/resources/flipcash_client.json"))
    into(layout.buildDirectory.dir("stagedTestVectors"))
}

testFixtures {
    packageName = "com.flipcash.sdk"
    fixtures.set(layout.dir(stageTestVectors.map { it.destinationDir }))
}

kotlin {
    js {
        outputModuleName.set("flipcash-sdk")
        nodejs()
        generateTypeScriptDefinitions()
        binaries.library()
    }

    sourceSets {
        all {
            languageSettings.optIn("com.getcode.opencode.annotations.InternalOpenCodeApi")
            languageSettings.optIn("kotlin.js.ExperimentalJsExport")
        }
        jsMain.dependencies {
            implementation(project(":services:flipcash-client"))
            implementation(project(":services:opencode-client"))
            implementation(project(":libs:encryption:mnemonic"))
            implementation(project(":libs:encryption:hmac"))
            implementation(libs.sodium.bindings.kmp)
            implementation(libs.kotlinx.coroutines.core)
        }
        jsTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
            // Fake servers answer with real Wire responses; tests only, not in the package.
            implementation(libs.flipcash2.client.protocol.wire)
            implementation(libs.kotlinx.serialization.json)
        }
    }
}
