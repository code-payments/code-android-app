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

// The npm package: services/sdk-js/npm (the entry, its types, the package.json template) beside the
// Kotlin/JS library build in kotlin/. The library's npm dependencies are merged into the template;
// the template adds libsodium-sumo, which the libsodium bindings require directly.
val npmPackageJson = tasks.register<MergeNpmDependencies>("npmPackageJson") {
    template.set(layout.projectDirectory.file("npm/package.json"))
    generated.set(layout.buildDirectory.file("dist/js/productionLibrary/package.json"))
    output.set(layout.buildDirectory.file("npmPackageJson/package.json"))
    dependsOn("jsNodeProductionLibraryDistribution")
}

tasks.register<Sync>("assembleNpmPackage") {
    description = "Stages the @flipcash/sdk npm package in build/npm for `npm pack`."
    from(layout.projectDirectory.dir("npm")) { exclude("package.json") }
    from(npmPackageJson)
    // Only the CommonJS build: the distribution folder can also hold .mjs files from an ES module build.
    from(layout.buildDirectory.dir("dist/js/productionLibrary")) {
        include("*.js")
        into("kotlin")
    }
    into(layout.buildDirectory.dir("npm"))
    dependsOn("jsNodeProductionLibraryDistribution")
}

/** Writes [template] with [generated]'s `dependencies` added; a version the template pins wins. */
abstract class MergeNpmDependencies : DefaultTask() {
    @get:InputFile abstract val template: RegularFileProperty
    @get:InputFile abstract val generated: RegularFileProperty
    @get:OutputFile abstract val output: RegularFileProperty

    @TaskAction
    fun merge() {
        val slurper = groovy.json.JsonSlurper()
        @Suppress("UNCHECKED_CAST")
        val pkg = slurper.parse(template.get().asFile) as MutableMap<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val library = (slurper.parse(generated.get().asFile) as Map<String, Any?>)["dependencies"] as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val pinned = (pkg["dependencies"] as? Map<String, Any?>).orEmpty()
        pkg["dependencies"] = (library + pinned).toSortedMap()
        output.get().asFile.writeText(groovy.json.JsonOutput.prettyPrint(groovy.json.JsonOutput.toJson(pkg)) + "\n")
    }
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
            implementation(libs.ocp.client.protocol.wire)
            implementation(libs.kotlinx.serialization.json)
        }
    }
}
