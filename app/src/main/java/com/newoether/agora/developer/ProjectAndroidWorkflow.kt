package com.newoether.agora.developer

internal object ProjectAndroidWorkflow {
    const val PATH = ".github/workflows/agora-android-apk.yml"

    fun create(branch: String, task: String, apkPath: String, javaVersion: Int, directory: String): String {
        validateGitHubBranch(branch)
        ProjectAndroidBuild.validateTask(task)
        require(javaVersion in setOf(17, 21)) { "Choose JDK 17 or 21" }
        require(apkPath.length in 5..400 && apkPath.endsWith(".apk") &&
            apkPath.split('/').all { it.matches(Regex("[a-zA-Z0-9_][a-zA-Z0-9_.-]*")) }) {
            "Expected one plain project-relative APK path"
        }
        val root = if (directory.isEmpty()) "." else directory.also(ProjectAndroidBuild::validateDirectory)
        // All interpolated values are allowlisted; no GitHub expressions, globs or shell fragments.
        return """
            |name: Android APK
            |on:
            |  push:
            |    branches: ['$branch']
            |  workflow_dispatch:
            |permissions:
            |  contents: read
            |jobs:
            |  apk:
            |    runs-on: ubuntu-latest
            |    timeout-minutes: 60
            |    steps:
            |      - uses: actions/checkout@v4
            |        with:
            |          persist-credentials: false
            |      - uses: actions/setup-java@v4
            |        with:
            |          distribution: temurin
            |          java-version: '$javaVersion'
            |      - uses: android-actions/setup-android@v4
            |      - name: Assemble APK
            |        working-directory: '$root'
            |        run: sh ./gradlew --no-daemon --console=plain '$task'
            |      - uses: actions/upload-artifact@v4
            |        with:
            |          name: android-apk
            |          path: '$apkPath'
            |          if-no-files-found: error
            |          retention-days: 7
        """.trimMargin() + "\n"
    }
}
