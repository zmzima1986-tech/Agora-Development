package com.newoether.agora.developer

import java.net.URI
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35], application = android.app.Application::class)
class GitHubDeviceLoginTest {
    @Test fun tokenTemplateIsScopedToFixedGitHubHostAndPrefillsPermissions() {
        val uri = URI(githubTokenTemplate("owner/repo"))
        assertEquals("github.com", uri.host)
        assertEquals("https", uri.scheme)
        assertEquals("/settings/personal-access-tokens/new", uri.path)
        for (pair in listOf("target_name=owner", "contents=write", "actions=write",
            "workflows=write", "pull_requests=write", "expires_in=30")) {
            assertTrue(uri.rawQuery.split("&").contains(pair))
        }
        assertFalse(githubTokenTemplate("evil&admin=write/repo").contains("target_name="))
        assertFalse(validGitHubClientId(""))
        assertFalse(validGitHubClientId("client\n123"))
    }

    @Test fun pollHonorsPendingSlowDownDenialAndAppTokenType() {
        assertSame(GitHubDevicePoll.Pending,
            parseGitHubDevicePoll(JSONObject("""{"error":"authorization_pending"}"""), 5))
        assertEquals(GitHubDevicePoll.SlowDown(12),
            parseGitHubDevicePoll(JSONObject("""{"error":"slow_down","interval":12}"""), 5))
        assertTrue(parseGitHubDevicePoll(JSONObject("""{"error":"access_denied"}"""), 5) is GitHubDevicePoll.Failed)
        assertTrue(parseGitHubDevicePoll(JSONObject("""{"access_token":"ghp_invalid","token_type":"bearer"}"""), 5) is GitHubDevicePoll.Failed)
        val grant = parseGitHubDevicePoll(JSONObject("""{"access_token":"ghu_fixture123","token_type":"bearer"}"""), 5)
        assertTrue(grant is GitHubDevicePoll.Granted)
        assertFalse(grant.toString().contains("ghu_fixture123"))
    }
}
