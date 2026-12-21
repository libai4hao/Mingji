// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.libai4hao.mingji.adb"
    compileSdk = 37
    compileSdkMinor = 2
    buildToolsVersion = "37.0.0"
    defaultConfig { minSdk = 30 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":core:util"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.conscrypt.android)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
}
