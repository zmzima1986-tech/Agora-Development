// SPDX-License-Identifier: GPL-3.0-only
package com.newoether.agora.developer

import java.io.File
import java.nio.file.Files
import java.nio.file.FileAlreadyExistsException
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/**
 * Android can expose the same application-private directory via /data/user/0
 * and /data/data. Resolve only the trusted OS-provided base, never a project
 * or staging path supplied by a caller or the guest.
 */
internal fun projectGitStageParent(base: File, projectId: String, create: Boolean = false): File {
    require(isDeveloperProject(projectId))
    var parent = base.canonicalFile.toPath()
    require(Files.isDirectory(parent, NOFOLLOW_LINKS)) { "Invalid private storage" }
    for (name in listOf("developer-git-transfer", projectId)) {
        parent = parent.resolve(name)
        if (create) try {
            Files.createDirectory(parent)
        } catch (_: FileAlreadyExistsException) {
            // Validate below, including existing symlinks and non-directories.
        }
        require(Files.isDirectory(parent, NOFOLLOW_LINKS) &&
            parent.toFile().canonicalFile == parent.toFile().absoluteFile) {
            "Invalid Git staging directory"
        }
    }
    return parent.toFile()
}

internal fun requireProjectGitStage(base: File, projectId: String, stage: File) {
    val parent = projectGitStageParent(base, projectId)
    require(stage.isAbsolute && stage.parentFile == parent &&
        stage.name.startsWith("operation-") &&
        Files.isDirectory(stage.toPath(), NOFOLLOW_LINKS) &&
        stage.canonicalFile == stage.absoluteFile) { "Invalid Git staging directory" }
}

/** GitHub tokens are opaque and can change format; permit bounded visible ASCII. */
internal fun validGitHubCredential(value: String): Boolean =
    value.length in 1..4096 && value.all { it.code in 33..126 }
