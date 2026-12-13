plugins {
    alias(libs.plugins.flipcash.kmp.app.library)
    alias(libs.plugins.compose.compiler)
}

kotlin {
    android {
        namespace = "com.getcode.theme"
        androidResources {
            enable = true
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(project(":libs:logging"))
            api(libs.jetbrains.compose.runtime)
            api(libs.jetbrains.compose.foundation)
            api(libs.jetbrains.compose.ui)
            api(libs.jetbrains.compose.material)
            api(libs.jetbrains.compose.material3)
            implementation(libs.jetbrains.compose.ui.tooling.preview)
        }
        androidMain.dependencies {
            implementation(project.dependencies.platform(libs.compose.bom))
            implementation(libs.compose.ui.tools.preview)
            implementation(libs.compose.material3)
            implementation(libs.androidx.appcompat)
            implementation(libs.androidx.core)
            implementation(libs.androidx.activity)
        }
        getByName("androidHostTest").dependencies {
            // RobotoFamilyTest draws each weight with Android's real text stack.
            implementation(libs.robolectric)
            // AccentRolesResolverTest composes the accent resolver.
            implementation(libs.testing.androidx.compose.test.junit4)
            implementation(libs.testing.compose.uiTestManifest)
        }
        // Desktop reads the same font files Android packages from res/font.
        jvmMain.get().resources.srcDir("src/androidMain/res")
    }
}
