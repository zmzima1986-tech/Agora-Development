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

    @Test fun remoteRefAndFilePathsAreValidated() {
        assertEquals("developer/stage2", validateGitHubBranch("developer/stage2"))
        for (ref in listOf("", "HEAD", "refs//heads", "a..b", "a/.hidden", "a.lock", "a/", "a?b")) {
            assertTrue(ref, runCatching { validateGitHubBranch(ref) }.isFailure)
        }
        assertEquals("src/a%20b%3F.kt", encodeGitHubPath("src/a b?.kt"))
        for (path in listOf("", "/a", "../a", "a/.git/config", "a\\b", "a//b")) {
            assertTrue(path, runCatching { encodeGitHubPath(path) }.isFailure)
        }
        assertEquals("new", validateGitHubSha("new", true))
        assertTrue(runCatching { validateGitHubSha("new") }.isFailure)
        assertTrue(runCatching { validateGitHubSha("g".repeat(40)) }.isFailure)
    }

    @Test fun sourceDownloadRedirectsOnlyToCodeload() {
        assertTrue(safeGitHubSourceDownload(URL("https://codeload.github.com/owner/repo/legacy.zip/sha")))
        for (url in listOf("http://codeload.github.com/a", "https://codeload.github.com.evil.example/a",
            "https://user@codeload.github.com/a", "https://codeload.github.com:444/a", "https://evil.example/a")) {
            assertFalse(url, safeGitHubSourceDownload(URL(url)))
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
