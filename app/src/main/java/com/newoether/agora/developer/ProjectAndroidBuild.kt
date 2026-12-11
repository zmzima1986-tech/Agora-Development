package com.newoether.agora.developer

internal object ProjectAndroidBuild {
    private val assembleTask = Regex("(?::(?:[A-Za-z0-9_][A-Za-z0-9_.-]*:)*|)assemble(?:[A-Z][A-Za-z0-9_]*)?")

    fun validateDirectory(directory: String) {
        require(directory.length in 1..160 && directory.split('/').all { it.matches(Regex("[a-zA-Z0-9_][a-zA-Z0-9_.-]*")) }) {
            "Expected a plain relative Gradle root"
        }
    }

    fun inDirectory(directory: String, script: String): String {
        if (directory.isEmpty()) return script
        validateDirectory(directory)
        return "cd './$directory' || exit 2\n$script"
    }

    fun validateTask(task: String): String {
        require(task.length in 1..160 && assembleTask.matches(task)) { "Expected a Gradle assemble task, e.g. :app:assembleDebug" }
        return task
    }

    fun assemble(task: String, sourceSha: String? = null): String {
        validateTask(task)
        val wrapper = "sh ./gradlew --no-daemon --console=plain '$task'"
        val checkWrapper = "test -f ./gradlew || { echo 'Missing Gradle wrapper' >&2; exit 2; }"
        if (sourceSha == null) return "set -eu\n$checkWrapper\nexec $wrapper"
        validateGitHubSha(sourceSha)
        return """set -eu
            |$checkWrapper
            |check_source() {
            |  head=$($PROJECT_GIT rev-parse --verify HEAD) || return 1
            |  changes=$($PROJECT_GIT status --porcelain=v1 --untracked-files=normal) || return 1
            |  test "${'$'}head" = '$sourceSha' && test -z "${'$'}changes"
            |}
            |check_source || { echo 'Expected clean source at $sourceSha before build' >&2; exit 3; }
            |$wrapper
            |check_source || { echo 'Source changed during build; inspect the worktree' >&2; exit 3; }
        """.trimMargin()
    }

    // local.properties may contain secrets. Report its presence without printing its contents.
    val environment: String = """
        |printf 'architecture='; uname -m || exit 1
        |for tool in java javac; do
        |  if command -v "${'$'}tool" >/dev/null 2>&1; then printf '%s=present\n' "${'$'}tool"; else printf '%s=missing\n' "${'$'}tool"; fi
        |done
        |for path in gradlew gradle/wrapper/gradle-wrapper.jar gradle/wrapper/gradle-wrapper.properties local.properties; do
        |  if [ -f "${'$'}path" ]; then printf '%s=present\n' "${'$'}path"; else printf '%s=missing\n' "${'$'}path"; fi
        |done
        |sdk="${'$'}{ANDROID_HOME:-${'$'}{ANDROID_SDK_ROOT:-}}"
        |if [ -n "${'$'}sdk" ] && [ -d "${'$'}sdk/platforms" ] && [ -d "${'$'}sdk/build-tools" ]; then
        |  printf 'sdk_from_environment=present\n'
        |else
        |  printf 'sdk_from_environment=unconfirmed\n'
        |fi
    """.trimMargin()
}
