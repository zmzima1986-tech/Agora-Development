package com.newoether.agora.developer

import java.net.URL
import org.junit.Assert.*
import org.junit.Test

class ProjectGitHubApiTest {
    @Test fun repositoryNamesRejectPathAndProtectedArchive() {
        assertEquals("Android-App_1", validateNewRepositoryName("Android-App_1"))
        for (name in listOf("", "../bad", "owner/repo", "a?b", "a\n", "AGORA-BACKUP", ".")) {
            assertTrue(name, runCatching { validateNewRepositoryName(name) }.isFailure)
        }
    }

    @Test fun onlyHttpsGitHubActionsStorageCanReceiveUnauthenticatedDownload() {
        assertTrue(safeGitHubDownload(URL("https://results.actions.githubusercontent.com/log")))
        assertTrue(safeGitHubDownload(URL("https://runner.blob.core.windows.net/log")))
        for (url in listOf("http://runner.blob.core.windows.net/log",
            "https://runner.blob.core.windows.net.evil.example/log", "https://evil.example/log",
            "https://user@runner.blob.core.windows.net/log", "https://runner.blob.core.windows.net:444/log")) {
            assertFalse(url, safeGitHubDownload(URL(url)))
        }
    }
}
