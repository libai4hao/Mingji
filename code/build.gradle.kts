// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

// Detekt runs through its CLI instead of the Gradle plugin: the plugin's supported Gradle range lags
// behind the Gradle/AGP versions this project builds with, and the project only needs two rules.
val detektCli = configurations.create("detektCli")

dependencies {
    detektCli("io.gitlab.arturbosch.detekt:detekt-cli:1.23.8")
}

val detektInputs = listOf("app/src/main", "core/adb/src/main", "core/probe/src/main", "core/util/src/main")
val detektReport = layout.buildDirectory.file("reports/detekt/swallowed.xml")

tasks.register<JavaExec>("detekt") {
    group = "verification"
    description = "Fails on swallowed or overly generic caught exceptions in app and core main sources."
    classpath = detektCli
    mainClass.set("io.gitlab.arturbosch.detekt.cli.Main")
    inputs.files(file("config/detekt-swallowed.yml"), file("config/detekt-baseline.xml"))
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(detektInputs.map { file(it) })
        .withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.file(detektReport)
    args(
        "--input", detektInputs.joinToString(","),
        "--config", "config/detekt-swallowed.yml",
        "--baseline", "config/detekt-baseline.xml",
        "--report", "xml:${detektReport.get().asFile.absolutePath}"
    )
}
