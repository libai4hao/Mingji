// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// The public repository, owner/name, behind the About page's links and update checks. Left empty, the
// app links nowhere and never checks for updates.
val repository = providers.gradleProperty("mingjiRepository").getOrElse("").trim()
require(repository.isEmpty() || repository.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+"))) {
    "mingjiRepository must be owner/repository"
}

android {
    namespace = "com.libai4hao.mingji"
    compileSdk = 37
    compileSdkMinor = 2
    buildToolsVersion = "37.0.0"
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.libai4hao.mingji"
        minSdk = 30
        targetSdk = 36
        ndk { abiFilters += "arm64-v8a" }
        versionCode = 45
        versionName = "0.17.3"
        buildConfigField("String", "REPOSITORY", "\"$repository\"")
        externalNativeBuild { cmake { targets += "mingji_shell" } }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    // The shell launcher runs from the installer-owned native library directory.
    packaging { jniLibs.useLegacyPackaging = true }

    androidResources {
        localeFilters += listOf("en", "zh")
        // Lets Android list the app's languages in system settings.
        generateLocaleConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
        aidl = true
    }
    testOptions {
        // Robolectric tests build the real controller, which loads the bundled rule files as assets.
        unitTests.isIncludeAndroidResources = true
    }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

// Robolectric downloads its Android runtime jar itself from repo1.maven.org on first use, with no
// Gradle cache or retries, so one network failure fails every Robolectric test (as happened in CI).
// Resolve that jar as a normal dependency and point Robolectric's offline resolver at the copy.
val robolectricAndroidRuntime by configurations.creating
val robolectricAndroidRuntimeDirectory = layout.buildDirectory.dir("robolectric-android-runtime")
val prepareRobolectricAndroidRuntime by tasks.registering(Copy::class) {
    from(robolectricAndroidRuntime)
    into(robolectricAndroidRuntimeDirectory)
}
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    dependsOn(prepareRobolectricAndroidRuntime)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", robolectricAndroidRuntimeDirectory.get().asFile.absolutePath)
}

dependencies {
    implementation(project(":core:adb"))
    implementation(project(":core:probe"))
    implementation(project(":core:util"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    testImplementation(libs.robolectric)
    robolectricAndroidRuntime(libs.robolectric.android.all)
}

