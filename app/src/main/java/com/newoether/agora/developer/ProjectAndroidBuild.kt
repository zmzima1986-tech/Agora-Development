package com.newoether.agora.developer

internal object ProjectAndroidBuild {
    private val assembleTask = Regex("(?::(?:[A-Za-z0-9_][A-Za-z0-9_.-]*:)*|)assemble(?:[A-Z][A-Za-z0-9_]*)?")

    fun validateTask(task: String): String {
        require(task.length in 1..160 && assembleTask.matches(task)) { "Expected a Gradle assemble task, e.g. :app:assembleDebug" }
        return task
    }

    fun assemble(task: String): String {
        validateTask(task)
        return """set -eu
            |test -f ./gradlew || { echo 'Missing Gradle wrapper' >&2; exit 2; }
            |exec sh ./gradlew --no-daemon --console=plain '$task'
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
