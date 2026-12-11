// SPDX-License-Identifier: GPL-3.0-only
package com.newoether.agora.developer

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** A device-wide presentation and project-tool admission preference. Existing projects are retained. */
internal object DeveloperWorkspaceMode {
    private const val NAME = "developer-workspace-mode"

    @Synchronized fun isEnabled(base: File): Boolean {
        val file = File(base, NAME)
        if (!file.exists()) return true
        return runCatching { file.length() == 2L && file.readText() == "on" }.getOrDefault(false)
    }

    @Synchronized fun setEnabled(base: File, enabled: Boolean) {
        check(base.isDirectory || base.mkdirs()) { "Workspace settings directory is unavailable" }
        val tmp = Files.createTempFile(base.toPath(), "workspace-mode-", ".tmp")
        try {
            tmp.toFile().writeText(if (enabled) "on" else "off")
            Files.move(tmp, File(base, NAME).toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            if (!enabled) projectPermissions.revokeAll(base)
        } finally { Files.deleteIfExists(tmp) }
    }
}
